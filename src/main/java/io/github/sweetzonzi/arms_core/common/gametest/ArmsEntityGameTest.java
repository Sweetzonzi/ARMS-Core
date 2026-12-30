package io.github.sweetzonzi.arms_core.common.gametest;

import com.jme3.math.Vector3f;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntities;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntitySnapshot;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CompletableFuture;

/** ArmsEntity 专用实体：真实生命值、绑定、NBT 恢复、核心重建与死亡清理。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ArmsEntityGameTest {
    private static final String BATCH = "armsEntity";
    private static final ResourceLocation FRAME =
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");

    private ArmsEntityGameTest() {
    }

    private record TargetHitBox(SubPart subPart, HitBox hitBox) {
    }

    private static @Nullable TargetHitBox findHitBox(ArmsCore core, String key) {
        for (AbstractPart<?> part : core.getPartMap().values()) {
            for (SubPart subPart : part.subParts.values()) {
                if (subPart.isRemoved() || subPart.isDestroyed()) continue;
                for (HitBox hitBox : subPart.hitBoxes.values()) {
                    if (hitBox.isActive() && key.equals(hitBox.getHitBoxKey())) {
                        return new TargetHitBox(subPart, hitBox);
                    }
                }
            }
        }
        return null;
    }

    private static Map<BlockPos, BlockState> buildStonePad(ServerLevel level, BlockPos support) {
        Map<BlockPos, BlockState> previous = new HashMap<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos block = support.offset(dx, 0, dz);
                previous.put(block, level.getBlockState(block));
                level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
            }
        }
        return previous;
    }

    private static ArmsEntity spawnOnSupport(ServerLevel level, BlockPos support, float yaw) {
        Vector3f center = new Vector3f(support.getX() + 0.5f,
                MechaBodyPreset.controllerCenterYFromFeet(support.getY() + 1), support.getZ() + 0.5f);
        return ArmsEntity.spawn(level, FRAME, center, yaw);
    }

    private static String entryWaitDetail(ServerLevel level, UUID coreId, ArmsCore core) {
        var physics = SparkLevel.getPhysicsLevel(level);
        return "（已登记=" + (MechaCoreRegistry.get(level, coreId) == core)
                + "，游戏时间=" + level.getGameTime()
                + "，物理 tick=" + physics.getTickCount()
                + "，累计掉步=" + physics.getSkippedRequests()
                + "，每 tick " + physics.getDynamicRepeat() + " 步）";
    }

    private static void assertDisposed(GameTestHelper helper, ServerLevel level, UUID coreId,
                                       ArmsEntity shell, ArmsCore core, String message) {
        helper.assertTrue(MechaCoreRegistry.get(level, coreId) == null
                        && core.disposeBody().isDone(),
                message + "：核心");
        helper.assertTrue(shell.isRemoved() && shell.getControlledArmsCore() == null,
                message + "：壳");
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 1600)
    public static void shellOwnsCorePersistsAndDies(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(68, 159, -84);
        ChunkPos supportChunk = new ChunkPos(support);
        boolean wasForced = level.getForcedChunks().contains(supportChunk.toLong());
        level.setChunkForced(supportChunk.x, supportChunk.z, true);
        Map<BlockPos, BlockState> previous = buildStonePad(level, support);
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();

        var shellRef = new AtomicReference<ArmsEntity>();
        var coreRef = new AtomicReference<ArmsCore>();
        var coreIdRef = new AtomicReference<UUID>();
        var rootPartIdRef = new AtomicReference<UUID>();
        var partIdsRef = new AtomicReference<Set<UUID>>();
        var savedTag = new AtomicReference<CompoundTag>();
        var savedHealth = new AtomicReference<Float>();
        var restoredShell = new AtomicReference<ArmsEntity>();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待无人壳落脚地板刷新");
                })
                .thenExecute(() -> {
                    ArmsEntity shell = spawnOnSupport(level, support, 90f);
                    ArmsCore core = shell.getControlledArmsCore();
                    UUID coreId = shell.getCoreId();
                    shellRef.set(shell);
                    coreRef.set(core);
                    coreIdRef.set(coreId);
                    rootPartIdRef.set(core.getCorePart().uuid);
                    partIdsRef.set(Set.copyOf(core.getPartMap().keySet()));

                    helper.assertTrue(core.getAssemblyId().equals(coreId), "壳拥有的核心 UUID 应与实体身份一致");
                    helper.assertTrue(MechaCoreRegistry.get(level, coreId) == core, "新实体核心应登记在该维度");
                    helper.assertTrue(Math.abs(shell.getMaxHealth() - 500.0f) < 1.0e-4f
                                    && Math.abs(shell.getHealth() - 500.0f) < 1.0e-4f,
                            "无人壳的测试生命值应为 500，实际 " + shell.getHealth() + " / " + shell.getMaxHealth());
                    helper.assertTrue(shell.noPhysics && shell.isNoGravity() && !shell.shouldCreateDefaultPhysicsBody(),
                            "无人壳不建默认物理体，也不由原版重力/位移推动");
                    float beforeHurt = shell.getHealth();
                    shell.invulnerableTime = 0;
                    helper.assertTrue(shell.hurt(level.damageSources().generic(), 3f)
                                    && Math.abs(shell.getHealth() - (beforeHurt - 3f)) < 0.001f,
                            "真实原版伤害应改变壳的生命值");
                })
                .thenWaitUntil(() -> helper.assertTrue(coreRef.get().isInLevel(),
                        "等待无人壳核心入世" + entryWaitDetail(level, coreIdRef.get(), coreRef.get())))
                .thenExecuteAfter(5, () -> {
                    ArmsEntity shell = shellRef.get();
                    UUID coreId = coreIdRef.get();
                    CompoundTag tag = new CompoundTag();
                    helper.assertTrue(shell.save(tag), "实体应能保存自身 NBT");
                    helper.assertTrue(tag.contains(ArmsEntitySnapshot.NBT_CORE_ID), "存档应保存装配体身份");
                    helper.assertTrue(tag.contains(ArmsEntitySnapshot.NBT_KEY), "存档应保存版本化装配体快照");
                    ArmsEntitySnapshot snapshot = ArmsEntitySnapshot.fromDiskTag(
                            tag.getCompound(ArmsEntitySnapshot.NBT_KEY));
                    helper.assertTrue(snapshot.assemblyId().equals(coreId)
                                    && snapshot.decodeBody(false).assemblyId().equals(coreId),
                            "实体快照与身体数据应携带同一个稳定 UUID");
                    savedTag.set(tag.copy());
                    savedHealth.set(shell.getHealth());
                    shell.discard();
                })
                .thenWaitUntil(() -> assertDisposed(helper, level, coreIdRef.get(), shellRef.get(), coreRef.get(),
                        "移除壳应注销核心并等待物理资源释放"))
                .thenExecute(() -> {
                    UUID coreId = coreIdRef.get();
                    ArmsEntity restored = new ArmsEntity(ArmsEntities.ARMS_ENTITY.get(), level);
                    restored.load(savedTag.get());
                    helper.assertTrue(coreId.equals(restored.getCoreId()), "读档后应保留原装配体 UUID");
                    helper.assertTrue(restored.save(new CompoundTag()), "读档后的壳应可再次保存");
                    helper.assertTrue(level.addFreshEntity(restored), "读档后的壳应能加入服务端维度");
                    restoredShell.set(restored);
                })
                .thenWaitUntil(() -> {
                    ArmsEntity shellAfter = restoredShell.get();
                    ArmsCore rebuilt = shellAfter.getControlledArmsCore();
                    helper.assertTrue(rebuilt != null && rebuilt != coreRef.get(),
                            "读档应重建新的运行期核心，而不是复用已释放实例");
                    helper.assertTrue(rebuilt.isInLevel(),
                            "读档核心应在服务端物理空间就绪后重新入世" + entryWaitDetail(level, coreIdRef.get(), rebuilt));
                })
                .thenExecute(() -> {
                    UUID coreId = coreIdRef.get();
                    ArmsEntity shellAfter = restoredShell.get();
                    ArmsCore rebuilt = shellAfter.getControlledArmsCore();
                    helper.assertTrue(MechaCoreRegistry.get(level, coreId) == rebuilt,
                            "重载后维度内只能登记一份同 UUID 核心");
                    helper.assertTrue(rebuilt.getCorePart().uuid.equals(rootPartIdRef.get())
                                    && Set.copyOf(rebuilt.getPartMap().keySet()).equals(partIdsRef.get()),
                            "重载应保持核心零件与成员 UUID");
                    helper.assertTrue(Math.abs(shellAfter.getHealth() - savedHealth.get()) < 0.001f,
                            "读档应保留壳的真实生命值");
                    shellAfter.invulnerableTime = 0;
                    shellAfter.setHealth(1f);
                    helper.assertTrue(shellAfter.hurt(level.damageSources().generic(), 5f)
                                    && shellAfter.isDeadOrDying(),
                            "致命伤应进入原版死亡流程");
                    helper.assertTrue(MechaCoreRegistry.get(level, coreId) == null,
                            "死亡时应立即注销运行期核心");
                })
                .thenWaitUntil(() -> {
                    ArmsEntity shellAfter = restoredShell.get();
                    helper.assertTrue(shellAfter.isRemoved() && shellAfter.getControlledArmsCore() == null,
                            "死亡动画结束后应移除壳且不留下运行期核心引用");
                })
                .thenExecute(() -> {
                    previous.forEach(level::setBlockAndUpdate);
                    if (!wasForced) level.setChunkForced(supportChunk.x, supportChunk.z, false);
                })
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 600)
    public static void debugEntitySpawnCreatesManagedShell(GameTestHelper helper) throws Exception {
        ServerLevel level = helper.getLevel();
        BlockPos feet = helper.absolutePos(new BlockPos(2, 1, 2));
        Vec3 position = new Vec3(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
        CommandSourceStack source = level.getServer().createCommandSourceStack()
                .withLevel(level).withPosition(position).withRotation(new Vec2(0f, 60f)).withPermission(4);
        int result = level.getServer().getCommands().getDispatcher()
                .execute("arms entity spawn arms_core:regular", source);
        helper.assertTrue(result == 1, "调试命令应成功生成一台无人壳，实际返回值 " + result);
        var shells = level.getEntitiesOfClass(ArmsEntity.class, new AABB(feet).inflate(4.0));
        helper.assertTrue(shells.size() == 1, "命令应只生成一个 ArmsEntity，实际 " + shells.size());
        ArmsEntity shell = shells.getFirst();
        ArmsCore core = shell.getControlledArmsCore();
        helper.assertTrue(core != null && MechaCoreRegistry.get(level, shell.getCoreId()) == core,
                "命令生成的壳应绑定并登记自己的核心");
        helper.assertTrue(Math.abs(shell.getYRot() - 60f) < 0.001f, "壳初始偏航应取命令源朝向");
        helper.assertTrue(Math.abs(shell.getY() - (feet.getY())) < 0.01, "壳的实体位置应为脚底基准");
        shell.discard();
        helper.startSequence()
                .thenWaitUntil(() -> assertDisposed(helper, level, core.getAssemblyId(), shell, core,
                        "注销后命令生成的壳和核心都应被清理"))
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 2000)
    public static void spawnedShellWalksAndCarriesHost(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(12, 159, 12);
        Map<BlockPos, BlockState> previous = new HashMap<>();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos block = support.offset(dx, 0, dz);
                previous.put(block, level.getBlockState(block));
                level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
            }
        }
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();
        float feet = support.getY() + 1f;
        Vector3f center = new Vector3f(12.5f, feet + MechaBodyPreset.HALF_TOTAL, 12.5f);
        var shellRef = new AtomicReference<ArmsEntity>();
        var coreRef = new AtomicReference<ArmsCore>();
        var coreIdRef = new AtomicReference<UUID>();
        var moved = new CompletableFuture<Boolean>();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待自建地板刷新");
                })
                .thenExecute(() -> {
                    ArmsEntity shell = ArmsEntity.spawn(level, FRAME, center, 0f);
                    shellRef.set(shell);
                    coreRef.set(shell.getControlledArmsCore());
                    coreIdRef.set(shell.getCoreId());
                })
                .thenWaitUntil(() -> helper.assertTrue(coreRef.get().isInLevel(),
                        "等待无人壳核心在自建地板入世" + entryWaitDetail(level, coreIdRef.get(), coreRef.get())))
                .thenExecute(() -> {
                    ArmsCore core = coreRef.get();
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder()
                            .moveWorld(new WorldDirection(0, 1)).build());
                    physics.submitDelayedTask(PPhase.POST, 40, () -> {
                        // 物理线程核对第 40 步的真实位置，同步位姿只在主线程按刻刷新。
                        moved.complete(core.getRootSubPart().body.getPhysicsLocation(null).z > center.z + 0.1f);
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(moved.isDone(), "等待 40 个物理步完成"))
                .thenExecute(() -> {
                    ArmsEntity shell = shellRef.get();
                    ArmsCore core = coreRef.get();
                    helper.assertTrue(moved.join(), "无人壳核心应能由服务端输入驱动前进，当前根 z="
                            + core.getRootSubPart().getPosition().z);
                    var synced = core.getSyncedData().get(ArmsCore.DATA_POS);
                    helper.assertTrue(Math.abs(shell.getZ() - synced.z) < 1e-4,
                            "服务端壳位置应来自核心同 tick 同步采样");
                    helper.assertTrue(Math.abs(shell.getY() - (synced.y - MechaBodyPreset.HALF_TOTAL)) < 1e-4,
                            "服务端壳脚底应为探针中心减 HALF_TOTAL");
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        coreRef.get().getMechaControl().getBody().getLastAppliedForce().lengthSquared() > 1.0e-4f,
                        "有效控制应产生主动行走力"))
                .thenExecute(() -> {
                    ArmsCore core = coreRef.get();
                    helper.assertTrue(core.getControllerSubsystem().isActive()
                                    && !core.getBodyPhysics().rootConstraint().isSuspended(),
                            "有效中枢应保持根约束接合");
                    core.getControllerSubsystem().setActive(false);
                })
                .thenWaitUntil(() -> {
                    ArmsCore core = coreRef.get();
                    var body = core.getMechaControl().getBody();
                    helper.assertTrue(core.getBodyPhysics().rootConstraint().isSuspended(),
                            "中枢失效后应放开根约束的六个自由度并关闭偏航伺服");
                    helper.assertTrue(body.getLastAppliedForce().lengthSquared() == 0f,
                            "中枢失效后不得继续施加行走或轮履辅助力");
                    helper.assertTrue(body.getTractionLegCount() == 0, "中枢失效后轮腿不得参与牵引");
                    helper.assertTrue(body.getLastEffectiveLoad() == 0d, "中枢失效后不得生成主动附着载荷");
                })
                .thenExecute(() -> coreRef.get().getControllerSubsystem().setActive(true))
                .thenWaitUntil(() -> {
                    ArmsCore core = coreRef.get();
                    helper.assertTrue(!core.getBodyPhysics().rootConstraint().isSuspended(),
                            "中枢恢复后应重新接回根约束与偏航伺服");
                    helper.assertTrue(core.getMechaControl().getBody().getLastAppliedForce().lengthSquared() > 1.0e-4f,
                            "中枢恢复后应按当前连续输入重新施加行走力");
                })
                .thenExecute(() -> {
                    ArmsCore core = coreRef.get();
                    core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
                    MechaCoreRegistry.removeServer(core);
                })
                .thenWaitUntil(() -> assertDisposed(helper, level, coreIdRef.get(), shellRef.get(), coreRef.get(),
                        "走行验证结束应清理核心与壳"))
                .thenExecute(() -> previous.forEach(level::setBlockAndUpdate))
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 4000)
    public static void incomingHitRoutesThroughSubPartThenDeliversToShell(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(100, 159, -84);
        Map<BlockPos, BlockState> previous = buildStonePad(level, support);
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();

        var shellRef = new AtomicReference<ArmsEntity>();
        var coreRef = new AtomicReference<ArmsCore>();
        var coreIdRef = new AtomicReference<UUID>();
        var target = new AtomicReference<TargetHitBox>();
        var durabilityBefore = new AtomicReference<Float>();
        var healthBefore = new AtomicReference<Float>();

        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待受击验证地板刷新");
                })
                .thenExecute(() -> {
                    ArmsEntity shell = spawnOnSupport(level, support, 0f);
                    shellRef.set(shell);
                    coreRef.set(shell.getControlledArmsCore());
                    coreIdRef.set(shell.getCoreId());
                })
                .thenWaitUntil(() -> helper.assertTrue(coreRef.get().isInLevel(),
                        "等待无人壳核心入世并进入物理快照" + entryWaitDetail(level, coreIdRef.get(), coreRef.get())))
                .thenExecuteAfter(20, () -> {
                    ArmsEntity shell = shellRef.get();
                    ArmsCore core = coreRef.get();
                    TargetHitBox chest = findHitBox(core, "ChestHitBox");
                    helper.assertTrue(chest != null, "regular 素体应有可命中的 ChestHitBox");
                    target.set(chest);
                    Vec3 aim = chest.hitBox().point(1f);
                    // 从正南向胸箱中心发射一根未入世的箭。伤害来源提供投射物起点与速度，
                    // BFHitResolver.searchRay 会据此构造复检射线；箭本身不参与飞行或重力。
                    Arrow arrow = new Arrow(EntityType.ARROW, level);
                    arrow.setPos(aim.add(0.0, 0.0, 2.0));
                    arrow.setDeltaMovement(new Vec3(0.0, 0.0, -1.0));
                    DamageSource source = level.damageSources().arrow(arrow, null);
                    var projectileContext = chest.subPart().createContextFromVanilla(source, 6f);
                    helper.assertTrue(projectileContext.hitVelocity().z < -1.0
                                    && Math.abs(projectileContext.hitVelocity().x) < 1.0e-4
                                    && Math.abs(projectileContext.hitVelocity().y) < 1.0e-4,
                            "原版投射物来源应补出飞行方向的命中速度，实际 " + projectileContext.hitVelocity());
                    Zombie attacker = new Zombie(EntityType.ZOMBIE, level);
                    attacker.setYRot(180f);
                    Vec3 view = attacker.getViewVector(1.0f);
                    var meleeContext = chest.subPart().createContextFromVanilla(
                            level.damageSources().mobAttack(attacker), 6f);
                    helper.assertTrue(meleeContext.hitVelocity().lengthSqr() > 0.5
                                    && meleeContext.hitVelocity().dot(view) > 0.99,
                            "站立近战来源应补出攻击者视线方向，不依赖攻击者位移，实际 " + meleeContext.hitVelocity());
                    durabilityBefore.set(chest.subPart().getDurability());
                    healthBefore.set(shell.getHealth());
                    shell.invulnerableTime = 0;
                    boolean accepted = shell.hurt(source, 6f);
                    helper.assertTrue(accepted, "带几何的 incoming 伤害应被协议解析并转发给零件");
                    helper.assertTrue(Math.abs(shell.getHealth() - healthBefore.get()) < 1.0e-4f,
                            "第一趟只应把伤害交给 SubPart，壳的生命值必须等零件结算后才变化");
                    helper.assertTrue(Math.abs(chest.subPart().getDurability() - durabilityBefore.get()) < 1.0e-4f,
                            "SubPart 耐久在主线程结算前不应被同步改写");
                })
                .thenExecuteAfter(2, () -> {
                    ArmsEntity shell = shellRef.get();
                    TargetHitBox chest = target.get();
                    helper.assertTrue(chest != null, "应已解析 ChestHitBox");
                    float durabilityLoss = durabilityBefore.get() - chest.subPart().getDurability();
                    float healthLoss = healthBefore.get() - shell.getHealth();
                    helper.assertTrue(durabilityLoss > 0.1f,
                            "伤害应实际消耗被命中 SubPart 的耐久，实际 " + durabilityLoss);
                    helper.assertTrue(healthLoss > 0.1f,
                            "零件结算后应把 damage 投递回壳的原版生命值，实际 " + healthLoss);
                    helper.assertTrue(Math.abs(healthLoss - durabilityLoss) < 0.02f,
                            "壳生命值损失应与零件上账的装配体伤害一致：" + healthLoss + " / " + durabilityLoss);
                    shell.discard();
                })
                .thenWaitUntil(() -> assertDisposed(helper, level, coreIdRef.get(), shellRef.get(), coreRef.get(),
                        "受击验证结束应注销核心并移除壳"))
                .thenExecute(() -> previous.forEach(level::setBlockAndUpdate))
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 2000)
    public static void destroyedSubPartRemainsResolvableAndHittable(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(132, 159, -84);
        Map<BlockPos, BlockState> previous = buildStonePad(level, support);
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();

        var shellRef = new AtomicReference<ArmsEntity>();
        var coreRef = new AtomicReference<ArmsCore>();
        var coreIdRef = new AtomicReference<UUID>();
        var target = new AtomicReference<TargetHitBox>();

        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待残骸验证地板刷新");
                })
                .thenExecute(() -> {
                    ArmsEntity shell = spawnOnSupport(level, support, 0f);
                    shellRef.set(shell);
                    coreRef.set(shell.getControlledArmsCore());
                    coreIdRef.set(shell.getCoreId());
                })
                .thenWaitUntil(() -> helper.assertTrue(coreRef.get().isInLevel(),
                        "等待无人壳核心入世并进入物理快照" + entryWaitDetail(level, coreIdRef.get(), coreRef.get())))
                .thenExecuteAfter(20, () -> {
                    TargetHitBox chest = findHitBox(coreRef.get(), "ChestHitBox");
                    helper.assertTrue(chest != null, "regular 素体应有可命中的 ChestHitBox");
                    target.set(chest);
                    chest.subPart().setDurability(0f);
                })
                .thenWaitUntil(() -> helper.assertTrue(target.get().subPart().isDestroyed(),
                        "耐久归零后应标记为已摧毁"))
                .thenExecute(() -> {
                    ArmsEntity shell = shellRef.get();
                    ArmsCore core = coreRef.get();
                    TargetHitBox chest = target.get();
                    helper.assertTrue(!chest.subPart().isRemoved(), "已摧毁但倒计时未结束的 SubPart 仍应留在世界");
                    Vec3 aim = chest.hitBox().point(1f);
                    var resolved = core.resolveHitFor(aim.add(0.0, 0.0, 2.0), new Vec3(0.0, 0.0, -4.0));
                    helper.assertTrue(resolved != null && resolved.actualTarget() == chest.subPart(),
                            "已摧毁且命中箱仍激活的 SubPart 应继续被路由解析到");

                    Arrow arrow = new Arrow(EntityType.ARROW, level);
                    arrow.setPos(aim.add(0.0, 0.0, 2.0));
                    arrow.setDeltaMovement(new Vec3(0.0, 0.0, -1.0));
                    DamageSource source = level.damageSources().arrow(arrow, null);
                    shell.invulnerableTime = 0;
                    float healthBefore = shell.getHealth();
                    helper.assertTrue(shell.hurt(source, 6f), "命中已摧毁残骸仍应被协议接受");
                    helper.assertTrue(Math.abs(shell.getHealth() - healthBefore) < 1.0e-4f,
                            "第一趟仍只登记残骸命中，壳生命值等待零件结算后回投");
                })
                .thenExecuteAfter(2, () -> shellRef.get().discard())
                .thenWaitUntil(() -> assertDisposed(helper, level, coreIdRef.get(), shellRef.get(), coreRef.get(),
                        "残骸命中验证结束应注销核心并移除壳"))
                .thenExecute(() -> previous.forEach(level::setBlockAndUpdate))
                .thenSucceed();
    }

}
