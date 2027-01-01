package io.github.sweetzonzi.arms_core.common.entity;

import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.HostPositionIntake;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyData;
import io.github.sweetzonzi.arms_core.network.payload.ArmsAssemblySyncPayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsEntityMirrorReadyPayload;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolveResult;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolver;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import net.minecraft.Util;
import net.minecraft.core.Rotations;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.entity.IEntityWithComplexSpawn;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * 无人承载机体的专用宿主壳。壳提供原版可生成、追踪、选取受击与持久化的 {@link LivingEntity}
 * 身份；运动与部件状态由它拥有的 {@link ArmsCore} 承担。客户端收到实体生成数据时建立只读镜像，
 * 之后只按实体范围的增量更新该镜像，不参加以玩家为宿主的全局核心创建流程。
 */
public final class ArmsEntity extends LivingEntity implements IArmsHost, IEntityWithComplexSpawn, BFHitResolver {
    /** 实体生成包的协议版本。 */
    public static final int SPAWN_DATA_VERSION = 1;
    /** 服务端为权威核心，客户端为实体独占的呈现镜像。 */
    private volatile @Nullable ArmsCore controlledCore;
    private boolean serverRestoreFailed;

    /** 客户端按生成包的装配体身份校验随后收到的增量。 */
    private @Nullable UUID clientCoreId;
    /** 客户端在部件定义就绪前持有生成包的身体标签和已合并的同步字段。 */
    private @Nullable CompoundTag pendingBody;
    private @Nullable ArmsAssemblySyncPayload.Pending pendingSync;

    public ArmsEntity(EntityType<? extends LivingEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
        this.blocksBuilding = false;
    }

    /**
     * 服务端主线程在命令位置创建机体，绑定宿主后才向世界发布。
     * @param level 生成维度
     * @param frameId 素体注册名
     * @param controllerCenter 控制器中心世界坐标，单位格
     * @param yawDegrees 身体偏航角，单位度
     * @return 成功登记的实体，失败时释放已构造的核心并抛出异常
     */
    public static ArmsEntity spawn(ServerLevel level, ResourceLocation frameId,
                                   Vector3f controllerCenter, float yawDegrees) {
        if (level.isClientSide()) throw new IllegalArgumentException("ArmsEntity 只能由服务端生成");
        UUID coreId = UUID.randomUUID();
        Transform rootPose = new Transform(controllerCenter.clone(), new Quaternion());
        ArmsCore core = ArmsCore.fromFrame(level, coreId, frameId, rootPose);
        core.initializePlacementState(controllerCenter, yawDegrees);
        ArmsEntity entity = new ArmsEntity(ArmsEntities.ARMS_ENTITY.get(), level);
        entity.placeShellRaw(controllerCenter, yawDegrees);
        boolean added = false;
        try {
            entity.setControlledArmsCore(core);
            if (!MechaCoreRegistry.addServer(core, entity.getId())) {
                throw new IllegalStateException("服务端已存在同 UUID 装配体 " + coreId);
            }
            added = level.addFreshEntity(entity);
            if (!added) throw new IllegalStateException("ArmsEntity 添加世界失败");
            MechaCoreRegistry.enterPhysicsSpace(core, controllerCenter);
            return entity;
        } catch (RuntimeException | Error failure) {
            if (added) {
                MechaCoreRegistry.removeServer(core);
            } else if (entity.controlledCore == core) {
                entity.releaseRuntimeCore(false);
            } else {
                core.disposeBody();
            }
            throw failure;
        }
    }

    /**
     * 主线程读取装配体身份。服务端在机体入场前即可从附件取得身份。
     * @return 当前机体的 UUID，宿主未携带机体时为空
     */
    public @Nullable UUID getCoreId() {
        if (level().isClientSide()) return clientCoreId;
        ArmsBodyData data = getExistingDataOrNull(ArmsEntities.ARMS_BODY);
        return data == null ? null : data.assemblyId();
    }

    /**
     * 客户端主线程将等待部件定义期间的增量并入初值。
     * @param payload 收到的装配增量
     * @return 存在待创建镜像且身份匹配时为真
     */
    public boolean queueClientDelta(ArmsAssemblySyncPayload payload) {
        if (pendingSync == null || !payload.common().assemblyId().equals(clientCoreId)) return false;
        pendingSync.merge(payload);
        return true;
    }

    /**
     * 主线程在注册客户端镜像时核对装配体身份。
     * @return 当前装配体 UUID，缺少身份时抛出异常
     */
    public UUID getAssemblyId() {
        UUID id = getCoreId();
        if (id == null) throw new IllegalStateException("ArmsEntity 缺少装配体 UUID");
        return id;
    }

    @Override
    public LivingEntity getHostEntity() {
        return this;
    }

    @Override
    public @Nullable ArmsCore getControlledArmsCore() {
        return controlledCore;
    }

    /**
     * 主线程绑定或释放机体，由宿主接口管理服务端附件。
     * @param core 待绑定的核心，空值表示解绑
     */
    @Override
    public void setControlledArmsCore(@Nullable ArmsCore core) {
        IArmsHost.rebind(this, controlledCore, core, value -> controlledCore = value);
    }

    @Override
    public void applyPose(Vec3 controllerCenter, float yRot, float yHeadRot) {
        ArmsCore core = controlledCore;
        HostPositionIntake intake = core == null ? null : core.getPositionIntake();
        int depth = intake == null ? -1 : intake.enterScope(HostPositionIntake.SCOPE_RUNTIME_WRITEBACK);
        try {
            writeShellPose(controllerCenter.x, controllerCenter.y, controllerCenter.z, yRot, yHeadRot);
        } finally {
            if (intake != null) intake.exitScope(depth);
        }
    }

    @Override
    public void applyVelocity(Vec3 velocity) {
        double scale = 1.0 / 20.0;
        boolean finite = Double.isFinite(velocity.x) && Double.isFinite(velocity.y) && Double.isFinite(velocity.z);
        setDeltaMovement(finite ? velocity.x * scale : 0.0,
                finite ? velocity.y * scale : 0.0,
                finite ? velocity.z * scale : 0.0);
    }

    /** Spark 默认物理体代理的开关；壳的碰撞由机体部件承担，不另建默认刚体。 */
    public boolean shouldCreateDefaultPhysicsBody() {
        return false;
    }

    /**
     * 将带命中几何的 incoming 伤害解析到本机实际 SubPart，而不是直接作用于壳。
     * <p>
     * 只实现 {@link BFHitResolver}、不实现协议伤害目标：协议拦截器据此走代理路由，把第一趟伤害
     * 交给命中的 SubPart 结算；结算完成后的汇总由 {@link ArmsCore#deliverPendingDamage()} 再投递回
     * 壳的原版生命值。无源位置伤害没有可复检几何，仍由原版路径直接作用于壳。
     *
     * @param hitPoint 世界坐标射线起点
     * @param delta    搜索矢量
     * @return 命中零件的结算结果；无核心、客户端或几何未命中时为 {@code null}
     */
    @Override
    public @Nullable BFHitResolveResult resolveHit(Vec3 hitPoint, Vec3 delta) {
        ArmsCore core = controlledCore;
        if (core == null || level().isClientSide() || core.getHost() != this) return null;
        return core.resolveHitFor(hitPoint, delta);
    }

    // ==========================================
    // 原版运动与生命周期
    // ==========================================

    /** 主线程在实体刻处理服务端入场或客户端镜像的创建、呈现与释放。 */
    @Override
    public void tick() {
        if (level().isClientSide()) {
            super.tick();
            if (isRemoved()) return;
            if (isDeadOrDying()) {
                releaseClientMirror(controlledCore);
                return;
            }
            ensureClientMirror();
            ArmsCore core = controlledCore;
            if (core != null) applyClientPresentation(core);
            return;
        }
        ensureServerRuntime();
        super.tick();
        noPhysics = true;
        setNoGravity(true);
    }

    @Override
    public void onAddedToLevel() {
        super.onAddedToLevel();
        if (!level().isClientSide()) ensureServerRuntime();
    }

    /** 主线程在区块卸载时保留独立的机体数据，销毁实体时清空附件。 */
    @Override
    public void onRemovedFromLevel() {
        ARMS.LOGGER.debug("[ARMS-Core][ArmsEntity] onRemovedFromLevel id={} coreId={} core={} ticking={}",
                getId(), getCoreId(), controlledCore != null, isAlwaysTicking());
        RemovalReason reason = getRemovalReason();
        releaseRuntimeCore(reason != null && !reason.shouldDestroy());
        super.onRemovedFromLevel();
    }

    /**
     * 主线程根据实体退场原因选择是否保留机体。
     * @param reason 原版退场原因
     */
    @Override
    public void remove(@NotNull RemovalReason reason) {
        ARMS.LOGGER.debug("[ARMS-Core][ArmsEntity] remove id={} coreId={} reason={}", getId(), getCoreId(), reason);
        releaseRuntimeCore(!reason.shouldDestroy());
        super.remove(reason);
    }

    /**
     * 主线程在致命伤确认后结束机体生命周期。
     * @param source 致命伤害来源
     */
    @Override
    public void die(@NotNull DamageSource source) {
        ARMS.LOGGER.debug("[ARMS-Core][ArmsEntity] die id={} coreId={} health={}", getId(), getCoreId(), getHealth());
        super.die(source);
        if (!level().isClientSide() && isDeadOrDying()) releaseRuntimeCore(false);
    }

    /** 由注册表在管理员注销核心时移除仍存在的壳；核心一侧已先解绑。 */
    public void discardFromCoreRemoval() {
        if (!isRemoved()) discard();
    }

    /** 原版方块位移积分不改变壳；位置唯一写入点是核心的主线程回写或客户端呈现回写。 */
    @Override
    public void move(@NotNull MoverType type, @NotNull Vec3 movement) {
        // 有意为空：机体位移由 ArmsCore 负责。
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
        if (controlledCore != null) {
            lerpSteps = 0;
            lerpHeadSteps = 0;
            return;
        }
        super.lerpTo(x, y, z, yRot, xRot, steps);
    }

    @Override
    public boolean shouldDropLoot() {
        return false;
    }

    @Override
    public boolean shouldDropExperience() {
        return false;
    }

    @Override
    protected void dropEquipment() {
    }

    @Override
    public @NotNull Iterable<ItemStack> getArmorSlots() {
        return List.of();
    }

    @Override
    public @NotNull ItemStack getItemBySlot(@NotNull EquipmentSlot slot) {
        return ItemStack.EMPTY;
    }

    @Override
    public void setItemSlot(@NotNull EquipmentSlot slot, @NotNull ItemStack stack) {
    }

    @Override
    public @NotNull HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
    }

    // ==========================================
    // 服务端附件恢复
    // ==========================================

    /** 服务端主线程等待入场条件，装配失败时保留附件供下次加载。 */
    private void ensureServerRuntime() {
        if (controlledCore != null || serverRestoreFailed) return;
        try {
            restoreArmsBody();
        } catch (RuntimeException failure) {
            serverRestoreFailed = true;
            ARMS.LOGGER.error("[ARMS-Core] ArmsEntity {} 恢复装配体 {} 失败", getId(), getCoreId(), failure);
        }
    }

    /**
     * 主线程释放本端实例，死亡和主动销毁的实体不能携带可复活的机体。
     * @param keepBody 是否为存活的离场实体保留数据
     */
    private void releaseRuntimeCore(boolean keepBody) {
        if (level().isClientSide()) releaseClientMirror(controlledCore);
        else releaseArmsBody(keepBody && !isDeadOrDying());
    }

    // ==========================================
    // 客户端镜像与呈现
    // ==========================================

    /** 客户端主线程在定义就绪后消费生成数据，装配失败时释放镜像并停止接收增量。 */
    private void ensureClientMirror() {
        if (pendingBody == null || pendingSync == null || !PartDefinitions.isReady(true)) return;
        ArmsCore mirror = null;
        try {
            ArmsBodyData data = ArmsBodyData.codec(true).parse(NbtOps.INSTANCE, pendingBody).getOrThrow();
            mirror = ArmsCore.newClientInstance(level(), getAssemblyId(), data);
            MechaCoreRegistry.addClientEntityMirror(this, mirror);
            pendingSync.apply(mirror);
            pendingBody = null;
            pendingSync = null;
            setControlledArmsCore(mirror);
            PacketDistributor.sendToServer(new ArmsEntityMirrorReadyPayload(mirror.getAssemblyId()));
        } catch (RuntimeException | Error failure) {
            ARMS.LOGGER.error("[ARMS-Core] ArmsEntity {} 客户端建立装配体 {} 镜像失败",
                    getId(), clientCoreId, failure);
            releaseClientMirror(mirror);
        }
    }

    private void applyClientPresentation(ArmsCore core) {
        org.joml.Vector3f target = new org.joml.Vector3f();
        if (!core.lerpPresentationPosition(1f, target)) {
            target.set(core.getSyncedData().get(ArmsCore.DATA_POS));
        }
        float yaw = core.lerpPresentationYaw(1f);
        float head = yaw + core.getSyncedData().get(ArmsCore.DATA_HEAD).getY();
        applyPose(new Vec3(target.x, target.y, target.z), yaw, head);
        var velocity = core.getSyncedData().get(ArmsCore.DATA_VEL);
        applyVelocity(new Vec3(velocity.x, velocity.y, velocity.z));
        applySprinting(core.isSprintGait());
    }

    /**
     * 客户端主线程丢弃尚未消费的生成数据，按实例释放镜像。
     * @param owned 正在构造或已绑定的镜像，尚未构造时为空
     */
    private void releaseClientMirror(@Nullable ArmsCore owned) {
        pendingBody = null;
        pendingSync = null;
        clientCoreId = null;
        if (owned == null) return;
        if (controlledCore == owned) setControlledArmsCore(null);
        if (!MechaCoreRegistry.removeClientEntityMirror(level(), owned.getAssemblyId(), owned)) {
            owned.disposeBody();
        }
    }

    /** 把壳底面位置直接写到实体，不经过绑定回写；用于生成前的初始落点。 */
    private void placeShellRaw(Vector3f controllerCenter, float yawDegrees) {
        writeShellPose(controllerCenter.x, controllerCenter.y, controllerCenter.z, yawDegrees, yawDegrees);
    }

    private void writeShellPose(double centerX, double centerY, double centerZ, float yRot, float yHeadRot) {
        setPos(centerX, MechaBodyPreset.feetYFromControllerCenter(centerY), centerZ);
        setYRot(yRot);
        setYBodyRot(yRot);
        setYHeadRot(yHeadRot);
    }

    // ==========================================
    // 复杂生成数据
    // ==========================================

    /**
     * 服务端主线程在追踪开始时采集机体和同步初值。网络裁剪只操作本次发送的副本。
     * @param buffer 实体生成缓冲区
     */
    @Override
    public void writeSpawnData(@NotNull RegistryFriendlyByteBuf buffer) {
        ArmsBodyData data = getExistingDataOrNull(ArmsEntities.ARMS_BODY);
        buffer.writeVarInt(SPAWN_DATA_VERSION);
        buffer.writeUUID(data == null ? Util.NIL_UUID : data.assemblyId());
        boolean present = data != null && !serverRestoreFailed;
        buffer.writeBoolean(present);
        if (!present) return;

        ArmsCore core = controlledCore;
        if (core != null) {
            buffer.writeNbt(ArmsCore.networkBody(core.saveBodyTag()));
            AssemblySync.writeValues(buffer, core.withPoseHeartbeat(core.getSyncedData().getNonDefaultValues()));
            return;
        }
        // 追踪可能早于部件定义发布。此时用附件中的组成和宿主脚底位置构造初值。
        var body = (CompoundTag) ArmsBodyData.DISK_CODEC.encodeStart(NbtOps.INSTANCE, data).getOrThrow();
        buffer.writeNbt(ArmsCore.networkBody(body));
        var center = new org.joml.Vector3f((float) getX(), MechaBodyPreset.controllerCenterYFromFeet(getY()), (float) getZ());
        AssemblySync.writeValues(buffer, List.of(
                SynchedEntityData.DataValue.create(ArmsCore.DATA_POS, center),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_YAW, new Rotations(0f, getYRot(), 0f))));
    }

    /**
     * 客户端主线程接收实体生成字段，身体标签等部件定义就绪后解码。
     * @param buffer 实体生成缓冲区，版本不匹配或缺少声明的身体数据时拒绝解码
     */
    @Override
    public void readSpawnData(@NotNull RegistryFriendlyByteBuf buffer) {
        int version = buffer.readVarInt();
        if (version != SPAWN_DATA_VERSION) {
            throw new IllegalArgumentException("不支持的 ArmsEntity 生成数据版本：" + version);
        }
        UUID id = buffer.readUUID();
        if (!buffer.readBoolean()) return;
        CompoundTag body = buffer.readNbt();
        if (body == null) throw new IllegalArgumentException("ArmsEntity 生成数据缺少身体组成");
        pendingSync = new ArmsAssemblySyncPayload.Pending(AssemblySync.readValues(buffer));
        pendingBody = body;
        clientCoreId = id;
    }

    @Override
    public @NotNull Component getName() {
        return controlledCore == null ? super.getName() : Component.literal(controlledCore.getAssemblyName());
    }
}
