package io.github.sweetzonzi.arms_core.common.entity;

import cn.solarmoon.spark_core.api.SparkLevel;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolveResult;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolver;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.HostPositionIntake;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyData;
import io.github.sweetzonzi.arms_core.network.payload.ArmsEntitySyncPayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsEntityMirrorReadyPayload;
import io.github.sweetzonzi.arms_core.network.SyncedDataCodec;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 无人承载机体的专用宿主壳。壳提供原版可生成、追踪、选取受击与持久化的 {@link LivingEntity}
 * 身份；运动与部件状态由它拥有的 {@link ArmsCore} 承担。客户端收到实体生成数据时建立只读镜像，
 * 之后只按实体范围的增量更新该镜像，不参加以玩家为宿主的全局核心创建流程。
 */
public final class ArmsEntity extends LivingEntity implements IArmsHost, IEntityWithComplexSpawn, BFHitResolver {
    /** 实体存档中的稳定装配体身份；与壳自己的原版 UUID 不同。 */
    private @Nullable UUID coreId;
    /** 服务端是当前入世或待入世的权威核心；客户端是由生成快照建立的只读呈现镜像。 */
    private volatile @Nullable ArmsCore controlledCore;
    /** 服务端最近一个稳定同步拍的快照，客户端是尚未水合的生成快照。 */
    private @Nullable ArmsEntitySnapshot savedSnapshot;
    private boolean hydrationFailed;
    private @Nullable String dormantReason;
    /** 客户端实体已收到、但镜像仍等待部件定义就绪时暂存的最新同步值；不创建核心。 */
    private final Map<Integer, SynchedEntityData.DataValue<?>> pendingInitialValues = new LinkedHashMap<>();
    private final List<MotionEvent> pendingMotionEvents = new ArrayList<>();
    private boolean pendingMotionReset;

    public ArmsEntity(EntityType<? extends LivingEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
        this.blocksBuilding = false;
    }

    /**
     * 服务端在命令位置创建一台新机体，登记核心并生成唯一的壳。
     * 先建立完整生成快照再让实体加入世界与开始追踪，客户端无需等待另一条创建包。
     */
    public static ArmsEntity spawn(ServerLevel level, ResourceLocation frameId,
                                   Vector3f controllerCenter, float yawDegrees) {
        if (level.isClientSide()) throw new IllegalArgumentException("ArmsEntity 只能由服务端生成");
        UUID coreId = UUID.randomUUID();
        Transform rootPose = new Transform(controllerCenter.clone(), new Quaternion());
        ArmsCore core = ArmsCore.fromFrame(level, coreId, frameId, rootPose);
        core.initializePlacementState(controllerCenter, yawDegrees);
        ArmsEntity entity = new ArmsEntity(ArmsEntities.ARMS_ENTITY.get(), level);
        entity.coreId = coreId;
        entity.placeShellRaw(controllerCenter, yawDegrees);
        entity.setControlledArmsCore(core);
        entity.savedSnapshot = ArmsEntitySnapshot.capture(core);
        boolean added = false;
        try {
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
            } else {
                entity.releaseRuntimeCore();
            }
            throw failure;
        }
    }

    public @Nullable UUID getCoreId() {
        return coreId;
    }

    /**
     * 客户端：实体已持有自己的生成快照、但镜像尚待定义就绪时，把增量并入这份待物化初值。
     * 已失败的实体不接受增量，也不会由增量创建镜像。
     */
    public boolean queueClientDelta(ArmsEntitySyncPayload payload) {
        if (!level().isClientSide() || hydrationFailed || controlledCore != null || savedSnapshot == null
                || coreId == null || !coreId.equals(payload.coreId())) return false;
        for (SynchedEntityData.DataValue<?> value : payload.dirty()) {
            pendingInitialValues.put(value.id(), value);
        }
        if (payload.reset()) {
            pendingMotionEvents.clear();
            pendingMotionReset = true;
        }
        if (pendingMotionEvents.size() < 256) pendingMotionEvents.addAll(payload.events());
        return true;
    }

    public UUID getAssemblyId() {
        if (coreId == null) throw new IllegalStateException("ArmsEntity 缺少装配体 UUID");
        return coreId;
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
     * 一个壳至多拥有一个核心；与玩家宿主相同的双向绑定规则，但不做飞行许可或玩家位移策略。
     * 解绑会清输入与位置摄入状态，避免旧绑定留下的按键或作用域被下一份核心继承。
     */
    @Override
    public void setControlledArmsCore(@Nullable ArmsCore core) {
        IArmsHost.rebind(this, this.controlledCore, core, value -> this.controlledCore = value);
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

    @Override
    public void tick() {
        if (level().isClientSide()) {
            super.tick();
            if (isRemoved()) return;
            if (isDeadOrDying()) {
                releaseClientMirror();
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

    @Override
    public void onRemovedFromLevel() {
        ARMS.LOGGER.debug("[ARMS-Core][ArmsEntity] onRemovedFromLevel id={} coreId={} core={} ticking={}",
                getId(), coreId, controlledCore != null, isAlwaysTicking());
        releaseRuntimeCore();
        super.onRemovedFromLevel();
    }

    @Override
    public void remove(@NotNull RemovalReason reason) {
        ARMS.LOGGER.debug("[ARMS-Core][ArmsEntity] remove id={} coreId={} reason={}", getId(), coreId, reason);
        releaseRuntimeCore();
        super.remove(reason);
    }

    @Override
    public void die(@NotNull DamageSource source) {
        ARMS.LOGGER.debug("[ARMS-Core][ArmsEntity] die id={} coreId={} health={}", getId(), coreId, getHealth());
        super.die(source);
        if (!level().isClientSide() && isDeadOrDying()) releaseRuntimeCore();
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
    // 服务端存档与延迟水合
    // ==========================================

    /** 主线程稳定同步拍更新落盘缓存；不在存档回调里访问物理线程对象。 */
    public void updateServerCheckpoint(ArmsCore core) {
        if (level().isClientSide() || controlledCore != core || !(level() instanceof ServerLevel)) return;
        try {
            savedSnapshot = ArmsEntitySnapshot.capture(core);
        } catch (RuntimeException failure) {
            // 保留上一份完整快照，避免一次采样异常把存档写成半份数据。
            ARMS.LOGGER.error("[ARMS-Core] 更新实体 {} 装配体 {} 检查点失败", getId(), coreId, failure);
        }
    }

    @Override
    public void addAdditionalSaveData(@NotNull CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (isDeadOrDying()) return;
        if (coreId != null) tag.putUUID(ArmsEntitySnapshot.NBT_CORE_ID, coreId);
        ArmsEntitySnapshot snapshot = savedSnapshot;
        if (snapshot != null && !level().isClientSide()) {
            tag.put(ArmsEntitySnapshot.NBT_KEY, snapshot.toDiskTag());
        }
    }

    @Override
    public void readAdditionalSaveData(@NotNull CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.hasUUID(ArmsEntitySnapshot.NBT_CORE_ID)) coreId = tag.getUUID(ArmsEntitySnapshot.NBT_CORE_ID);
        if (!tag.contains(ArmsEntitySnapshot.NBT_KEY, Tag.TAG_COMPOUND)) {
            if (coreId != null) failDormant("实体 NBT 缺少装配体快照");
            return;
        }
        try {
            ArmsEntitySnapshot snapshot = ArmsEntitySnapshot.fromDiskTag(tag.getCompound(ArmsEntitySnapshot.NBT_KEY));
            if (coreId == null) coreId = snapshot.assemblyId();
            if (!coreId.equals(snapshot.assemblyId())) {
                throw new IllegalArgumentException("实体核心 UUID 与存档快照不一致");
            }
            savedSnapshot = snapshot;
        } catch (RuntimeException failure) {
            failDormant("读取装配体快照失败：" + failure.getMessage());
        }
    }

    private void ensureServerRuntime() {
        if (level().isClientSide() || hydrationFailed || isRemoved() || isDeadOrDying()
                || controlledCore != null || coreId == null) return;
        if (!(level() instanceof ServerLevel)) return;
        ArmsEntitySnapshot snapshot = savedSnapshot;
        if (snapshot == null) {
            failDormant("没有可恢复的装配体快照");
            return;
        }
        // 物理级别在维度加载阶段建立；尚未就绪时保持惰性，下一 tick 再试。
        if (SparkLevel.getPhysicsLevelOrNull(level()) == null) return;
        ArmsCore restored = null;
        try {
            ArmsBodyData data = snapshot.decodeBody(false);
            if (!coreId.equals(data.assemblyId())) throw new IllegalArgumentException("身体快照 UUID 与实体核心身份不一致");
            Vector3f center = new Vector3f((float) getX(),
                    MechaBodyPreset.controllerCenterYFromFeet(getY()), (float) getZ());
            restored = new ArmsCore(level(), data);
            restored.initializePlacementState(center, getYRot());
            setControlledArmsCore(restored);
            if (!MechaCoreRegistry.addServer(restored, getId())) {
                throw new IllegalStateException("服务端已有同 UUID 装配体");
            }
            savedSnapshot = ArmsEntitySnapshot.capture(restored);
            MechaCoreRegistry.enterPhysicsSpace(restored, center);
        } catch (RuntimeException | Error failure) {
            ArmsCore failed = restored;
            if (failed != null) {
                if (controlledCore == failed) {
                    if (!MechaCoreRegistry.detachOwnedServerCore(failed)) {
                        setControlledArmsCore(null);
                        failed.disposeBody();
                    }
                } else {
                    failed.disposeBody();
                }
            }
            failDormant("恢复装配体失败：" + failure.getMessage());
            ARMS.LOGGER.error("[ARMS-Core] ArmsEntity {} 恢复装配体 {} 失败", getId(), coreId, failure);
        }
    }

    private void failDormant(String reason) {
        if (dormantReason != null) return;
        hydrationFailed = true;
        dormantReason = reason;
        ARMS.LOGGER.error("[ARMS-Core] ArmsEntity {} 进入惰性态，装配体 {}：{}", getId(), coreId, reason);
    }

    private void releaseRuntimeCore() {
        ArmsCore owned = controlledCore;
        if (owned == null) return;
        if (level().isClientSide()) {
            releaseClientMirror();
            return;
        }
        if (!MechaCoreRegistry.detachOwnedServerCore(owned)) {
            setControlledArmsCore(null);
            owned.disposeBody();
        }
    }

    // ==========================================
    // 客户端：生成快照、镜像与呈现
    // ==========================================

    private void ensureClientMirror() {
        if (controlledCore != null || savedSnapshot == null || hydrationFailed) return;
        if (!PartDefinitions.isReady(true)) return;
        ArmsCore mirror = null;
        try {
            ArmsBodyData data = savedSnapshot.decodeBody(true);
            if (coreId == null) coreId = data.assemblyId();
            if (!coreId.equals(data.assemblyId())) throw new IllegalArgumentException("生成数据身份与身体快照不一致");
            mirror = ArmsCore.newClientInstance(level(), data);
            MechaCoreRegistry.addClientEntityMirror(this, mirror);
            try {
                List<SynchedEntityData.DataValue<?>> initial = savedSnapshot.initial();
                if (!pendingInitialValues.isEmpty()) {
                    Map<Integer, SynchedEntityData.DataValue<?>> merged = new LinkedHashMap<>();
                    for (var value : initial) merged.put(value.id(), value);
                    merged.putAll(pendingInitialValues);
                    initial = List.copyOf(merged.values());
                }
                List<MotionEvent> events = List.copyOf(pendingMotionEvents);
                boolean reset = pendingMotionReset;
                mirror.getSyncedData().assignValues(initial);
                mirror.receiveMotion(events, reset);
                pendingInitialValues.clear();
                pendingMotionEvents.clear();
                pendingMotionReset = false;
            } catch (RuntimeException failure) {
                MechaCoreRegistry.removeClientEntityMirror(level(), mirror.getAssemblyId(), mirror);
                throw failure;
            }
            setControlledArmsCore(mirror);
            PacketDistributor.sendToServer(new ArmsEntityMirrorReadyPayload(mirror.getAssemblyId()));
        } catch (RuntimeException | Error failure) {
            hydrationFailed = true;
            dormantReason = "客户端建立镜像失败：" + failure.getMessage();
            pendingInitialValues.clear();
            pendingMotionEvents.clear();
            ARMS.LOGGER.error("[ARMS-Core] ArmsEntity {} 客户端建立装配体 {} 镜像失败",
                    getId(), coreId, failure);
            if (mirror != null) {
                if (controlledCore == mirror) releaseClientMirror();
                else mirror.disposeBody();
            }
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

    private void releaseClientMirror() {
        ArmsCore owned = controlledCore;
        if (owned == null) return;
        setControlledArmsCore(null);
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

    @Override
    public void writeSpawnData(@NotNull RegistryFriendlyByteBuf buffer) {
        UUID id = coreId;
        if (id == null) throw new IllegalStateException("ArmsEntity 缺少装配体 UUID");
        ArmsEntitySnapshot snapshot = savedSnapshot;
        ArmsCore core = controlledCore;
        if (!level().isClientSide() && core != null && (snapshot == null || snapshot.initial().isEmpty())) {
            snapshot = ArmsEntitySnapshot.capture(core);
        }
        buffer.writeVarInt(ArmsEntitySnapshot.SPAWN_DATA_VERSION);
        buffer.writeUUID(id);
        boolean present = snapshot != null && id.equals(snapshot.assemblyId());
        buffer.writeBoolean(present);
        if (!present) return;
        ArmsEntitySnapshot effective = snapshot.initial().isEmpty()
                ? snapshot.withPlacementSeed(position(), getYRot()) : snapshot;
        buffer.writeNbt(effective.body());
        SyncedDataCodec.writeValues(buffer, effective.initial());
    }

    @Override
    public void readSpawnData(@NotNull RegistryFriendlyByteBuf buffer) {
        int version = buffer.readVarInt();
        if (version != ArmsEntitySnapshot.SPAWN_DATA_VERSION) {
            throw new IllegalArgumentException("不支持的 ArmsEntity 生成数据版本：" + version);
        }
        UUID id = buffer.readUUID();
        coreId = id;
        boolean present = buffer.readBoolean();
        if (!present) {
            failDormant("生成数据不包含装配体快照");
            return;
        }
        CompoundTag body = buffer.readNbt();
        if (body == null) throw new IllegalArgumentException("ArmsEntity 生成数据缺少身体快照");
        List<SynchedEntityData.DataValue<?>> initial = SyncedDataCodec.readValues(buffer);
        savedSnapshot = new ArmsEntitySnapshot(ArmsEntitySnapshot.SCHEMA_VERSION, id, initial, body);
    }

    @Override
    public @NotNull Component getName() {
        return controlledCore == null ? super.getName() : Component.literal(controlledCore.getAssemblyName());
    }
}
