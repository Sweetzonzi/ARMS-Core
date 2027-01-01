package io.github.sweetzonzi.arms_core.common;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent;
import cn.solarmoon.spark_core.pack.diagnostic.PackLoadContext;
import cn.solarmoon.spark_core.pack.diagnostic.event.PackAllFinishedEvent;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.LocomotionAssembly;
import io.github.sweetzonzi.arms_core.common.control.MechaCharacter;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.debug.MechaStateTrace;
import io.github.sweetzonzi.arms_core.common.debug.MechaTelemetry;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntities;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import io.github.sweetzonzi.arms_core.network.payload.ArmsAssemblySyncPayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreCreatePayload;
import io.github.sweetzonzi.arms_core.network.payload.WalkDebugPayload;
import net.minecraft.core.Rotations;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * {@link ArmsCore} 的生命周期、物理步与主线程同步。
 * <p>
 * 各相位的职责：
 * <ul>
 *   <li>{@code PhysicsLevelTickEvent.Pre}（物理线程，两端）：按 Level 扇出
 *       {@link ArmsCore#prePhysicsTick(double)}，每步恰好一次。两端各有自己的物理级别
 *       （服务端 {@code tps = 100}、客户端 {@code tps = 60}），而 {@code dt = 1f / tps} 是同一个
 *       公式，因此动画在两端都按物理子步推进。与 {@code VehicleCore} 的
 *       {@code ObjectManager.onPrePhysicsTick} 同相位。</li>
 *   <li>{@code PhysicsSnapshotReadyEvent}（维度主线程）：通知机体刷新物理几何，服务端采集控制量。</li>
 *   <li>{@code LevelTickEvent.Post}（主线程，两端）：服务端读逻辑状态和根部件位置 →
 *       写 {@code syncedData} → {@code packDirty()} → 广播增量和事件。客户端处理待创建的快照。</li>
 * </ul>
 * <p>
 * 两端都注册的根据是本类不标注 {@code Dist}，而两个事件在客户端同样触发：物理级别由
 * Spark-Core 在客户端建立（{@code ClientPhysicsLevelApplier}），{@code LevelTickEvent} 由
 * {@code Minecraft#tick} 与 {@code MinecraftServer#tickChildren(BooleanSupplier)} 两处发出。
 * 客户端的 {@link ArmsCore} 实例由创建包构造，因此客户端注册表也可用。
 * <p>
 * Spark-Core 在 {@code LevelTickEvent.Pre / HIGHEST} 请求步进。机体通过
 * {@code PhysicsSnapshotReadyEvent} 在刚体与查询世界同步完成后、地形消费前交付控制输入。
 *
 * @author Sweetzonzi
 */
@EventBusSubscriber(modid = ARMS.MOD_ID)
public final class ArmsCoreServerEvents {

    /** 服务端主线程只在世界资源尚未就绪时暂存，玩家退场或完成一次装配尝试后清理。 */
    private static final Set<ServerPlayer> WAITING_PLAYERS = new HashSet<>();

    private ArmsCoreServerEvents() {
    }

    /** 内容包全部发布后，已入场的机体按新片段重建步态。新机体随装配加载。 */
    @SubscribeEvent
    public static void onPacksLoaded(PackAllFinishedEvent event) {
        if (event.getContext() != PackLoadContext.SERVER_LOCAL) return;
        LocomotionAssembly.clearFrameCycles();
        for (var level : MechaCoreRegistry.serverLevels()) {
            SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
                for (var core : MechaCoreRegistry.snapshot(level)) {
                    if (core.isInLevel()) core.getMechaControl().getLocomotion().loadWalkCycles(null);
                }
                return null;
            });
        }
    }

    // ==========================================
    // 物理线程：唯一的物理步驱动
    // ==========================================

    /**
     * 按 Level 扇出物理步。
     * <p>
     * 驱动源是 Level 级注册表而不是宿主：宿主形态各异、驱动时机不同，漏调一次就停摆。
     * <p>
     * {@code dt} 取 {@code 1d / tps}：单步 dt 是恒定值，负载自适应调整的是每 tick 的步数。
     */
    @SubscribeEvent
    public static void onPrePhysicsTick(PhysicsLevelTickEvent.Pre event) {
        Level level = event.getLevel().getMcLevel();
        int tps = event.getLevel().getTps();
        if (tps <= 0) return;
        double dt = 1d / tps;
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            core.prePhysicsTick(dt);
        }
        if (level.isClientSide()) MechaCoreRegistry.advanceEntityMirrors(level, (float) dt);
    }

    /** 求解后从身体重建物理线程的探针位置和整机速度。 */
    @SubscribeEvent
    public static void onPostPhysicsTick(PhysicsLevelTickEvent.Post event) {
        PhysicsLevel physicsLevel = event.getLevel();
        Level level = physicsLevel.getMcLevel();
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            core.postPhysicsTick();
        }
    }


    // ==========================================
    // 主线程：同步写包
    // ==========================================

    /**
     * 主线程在业务订阅者查询前使本维度的机体物理几何失效。
     * @param event 刚体和查询世界已同步的维度
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void invalidatePhysicsGeometry(PhysicsSnapshotReadyEvent event) {
        Level level = event.getPhysicsLevel().getMcLevel();
        for (var core : MechaCoreRegistry.all(level)) {
            if (core.getLevel() == level) core.getAssemblyGeometry().invalidatePhysics();
        }
        if (level.isClientSide()) MechaCoreRegistry.invalidateMirrorGeometry(level);
    }

    /**
     * 服务端主线程在刚体采样后处理地形保活，采集根部件之外的控制量。
     * @param event 本轮物理步进前的快照就绪通知
     */
    @SubscribeEvent
    public static void onSnapshotReady(PhysicsSnapshotReadyEvent event) {
        Level level = event.getPhysicsLevel().getMcLevel();
        if (level.isClientSide()) return;
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            core.updateTerrainHold();
            if (!core.isInLevel()) continue;
            core.getBody().captureSyncState();
            // 此时已执行的传送会体现在本轮根位姿里。下一轮才执行的传送仍需保护当前 tick。
            HostPositionIntake intake = core.getPositionIntake();
            var pin = intake.getPin();
            if (pin != null && pin.landed()) intake.clearPin();
        }
    }

    /**
     * 主线程每 tick 一次，服务端在同步前处理等待入场的玩家。
     * <p>
     * 权威侧：采样位姿与逻辑状态，按脏数据发包。
     * <p>
     * 客户端刷新待创建的机体。下行状态在整批字段应用后交给 {@link ArmsCore#receiveMotion}。
     * <p>
     * 客户端呈现位姿须在实体 tick 前推进。
     * @param event 当前维度的刻末事件
     */
    // MM 在 NORMAL 发布 SubPart 的主线程位姿，宿主回写和发包都要等它完成。
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onPostTick(LevelTickEvent.Post event) {
        Level level = event.getLevel();
        if (level.isClientSide()) {
            MechaCoreRegistry.flushClientSnapshots(level);
            for (ArmsCore core : MechaCoreRegistry.clientPresentationCores(level)) {
                core.tickBody();
                MechaTelemetry.onClientMainTick(core);
            }
            MechaTelemetry.flushClient();
            return;
        }
        if (!WAITING_PLAYERS.isEmpty()) {
            WAITING_PLAYERS.removeIf(player -> player.isRemoved() || player.level() == level
                    && restorePlayer(player, (IArmsHost) player));
        }
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            if (!core.isInLevel()) continue;
            core.tickBody();
            syncToClients(core);
            WalkDebugPayload.sendIfRequested(core);
            // Machine-Max 在同一 Post 相位的 NORMAL 优先级结算全部 SubPart 并回调 onPartDamage；
            // 本订阅者是 LOW，因此到这里本 tick 的零件伤害已经全部入账，可以汇总投递回壳。
            core.deliverPendingDamage();
        }
        MechaTelemetry.flushServer();
        MechaStateTrace.flush();
    }

    /** 主线程在整批增量写入后解码完整状态。未知枚举保留上一份快照。 */
    static MechaControl.LogicStateSnapshot readLogicState(SynchedEntityData data) {
        Posture posture = Posture.fromMolangName(data.get(ArmsCore.DATA_POSTURE));
        Gait gait = Gait.fromMolangName(data.get(ArmsCore.DATA_GAIT));
        Vertical vertical = Vertical.fromMolangName(data.get(ArmsCore.DATA_VERTICAL));
        LocomotionMode mode = LocomotionMode.fromMolangName(data.get(ArmsCore.DATA_LOCOMOTION_MODE));
        OperatorMode operatorMode = OperatorMode.fromMolangName(data.get(ArmsCore.DATA_OPERATOR_MODE));
        if (posture == null || gait == null || vertical == null || mode == null || operatorMode == null) return null;
        return new MechaControl.LogicStateSnapshot(posture, gait, vertical, data.get(ArmsCore.DATA_ENERGY),
                mode, data.get(ArmsCore.DATA_LOCOMOTION_MODES), data.get(ArmsCore.DATA_AIR_CONFIRMED),
                DodgeDirection.fromId(data.get(ArmsCore.DATA_DODGE_DIRECTION)), operatorMode,
                CombatPose.fromId(data.get(ArmsCore.DATA_COMBAT_POSE)), data.get(ArmsCore.DATA_HOVER_DEPLOYMENT),
                data.get(ArmsCore.DATA_FLIGHT_INPUT));
    }

    /**
     * 服务端主线程以根部件的已发布位置为准，同一次换算同时用于宿主和网络同步。
     * @param core 已入场的权威机体
     */
    public static void syncToClients(ArmsCore core) {
        MechaControl control = core.getMechaControl();
        if (control == null) return;
        MechaCharacter body = control.getBody();
        if (body == null) return;
        var stateForSync = body.syncState();
        // 入世时用出生点初始化根位姿，随后与子件位姿一起写入机体同步包。
        HostPositionIntake.PinView pin = core.getPositionIntake().getPin();
        Vector3f position = pin == null
                ? stateForSync.bottomCenterAt(core.getRootSubPart().transform.getTranslation(), MechaBodyPreset.HALF_TOTAL)
                : new Vector3f(pin.x(), pin.y(), pin.z());
        Vector3f velocity = stateForSync.velocity();
        float yawDegrees = (float) Math.toDegrees(stateForSync.yaw());
        core.getSyncedData().set(ArmsCore.DATA_POS, toJoml(position));
        core.getSyncedData().set(ArmsCore.DATA_VEL, toJoml(velocity));
        core.getSyncedData().set(ArmsCore.DATA_MOVE_INTENT, stateForSync.moveIntent().packed());
        core.getSyncedData().set(ArmsCore.DATA_YAW, new Rotations(0f, yawDegrees, 0f));

        core.getSyncedData().set(ArmsCore.DATA_HEAD, control.getHeadRotation());
        applyPoseToHost(core, yawDegrees, position, velocity);

        // 主线程只读物理线程发布的不可变快照。
        var motion = core.drainMotion();
        MechaControl.LogicStateSnapshot state = motion.state();
        if (state != null) {
            core.getSyncedData().set(ArmsCore.DATA_POSTURE, state.posture().molangName());
            core.getSyncedData().set(ArmsCore.DATA_GAIT, state.gait().molangName());
            core.getSyncedData().set(ArmsCore.DATA_VERTICAL, state.vertical().molangName());
            core.getSyncedData().set(ArmsCore.DATA_ENERGY, state.energy());
            core.getSyncedData().set(ArmsCore.DATA_LOCOMOTION_MODE, state.locomotionMode().molangName());
            core.getSyncedData().set(ArmsCore.DATA_LOCOMOTION_MODES, state.availableModes());
            core.getSyncedData().set(ArmsCore.DATA_AIR_CONFIRMED, state.airConfirmed());
            core.getSyncedData().set(ArmsCore.DATA_DODGE_DIRECTION, state.dodgeDirection().id());
            core.getSyncedData().set(ArmsCore.DATA_WALK_RATE, motion.walkRate());
            core.getSyncedData().set(ArmsCore.DATA_OPERATOR_MODE, state.operatorMode().molangName());
            core.getSyncedData().set(ArmsCore.DATA_COMBAT_POSE, state.combatPose().id());
            core.getSyncedData().set(ArmsCore.DATA_HOVER_DEPLOYMENT, state.hoverDeployment());
            core.getSyncedData().set(ArmsCore.DATA_FLIGHT_INPUT, state.flightInput());
        }

        // 宿主实体的冲刺旗标与逻辑层同源：原版对它的三处消费（视野缩放、攻击击退、疾跑速度修饰符）
        // 在受控宿主上都应当与机体同义。每 tick 断言一次是必须的——原版的取消条件读宿主实体自己的
        // 碰撞与输入，而受控宿主的位移由控制器写回，那些条件与机体无关。
        // 幂等性由宿主实现负责（IArmsHost#applySprinting）。
        IArmsHost host = core.getHost();
        if (host != null) {
            host.applySprinting(core.isSprintGait());
        }
        ArmsEntity entityHost = host instanceof ArmsEntity entity ? entity : null;

        // 每 tick 发送一次，核心与身体共用位姿复用标志，动作事件随本轮样本投递。
        int shellId = entityHost == null ? ArmsCoreCreatePayload.NO_HOST_ENTITY : entityHost.getId();
        PacketDistributor.sendToPlayersInDimension((ServerLevel) core.getLevel(),
                ArmsAssemblySyncPayload.collectChanges(core, shellId, motion.events(), motion.reset(), motion.phases()));
        MechaTelemetry.onServerMainTick(core, motion.phases());

        // 物理交接可能因过载跳过，传送超时仍按游戏 tick 计。
        core.getPositionIntake().tickPinBudget();

        // 只读断言：作用域深度必须归零。非零说明某个注入点的压栈没配对，不修改任何状态
        assertScopeBalanced(core);
    }

    /**
     * 每 tick 的只读断言：作用域深度必须归零。
     * <p>
     * 作用域的平衡由两个 {@code @WrapMethod} 包装体与两端运行时回写（{@code applyPoseToHost}、
     * {@code client/ClientHostPoseEvents.java#applySyncedPose}）的 {@code try/finally} 保证，
     * 因此这里只报告、不清状态。清理会把「某个注入点没配对」这个状态错误藏起来，而它的
     * 后果是此后<b>每一次</b>位置写入都被当作已知镜像、外部位移永远不再被摄入。
     */
    private static void assertScopeBalanced(ArmsCore core) {
        HostPositionIntake intake = core.getPositionIntake();
        int depth = intake.getScopeDepth();
        if (depth != 0) {
            ARMS.LOGGER.warn("[ARMS-Core] {} 的作用域栈在本 tick 结束时深度为 {}（栈顶类别={}）；"
                            + "说明某个位置写入的作用域压栈没配对，此后的外部位移将不再被摄入",
                    core.getAssemblyId(), depth,
                    HostPositionIntake.scopeName(intake.topScopeReason()));
        }
    }

    private static org.joml.Vector3f toJoml(Vector3f source) {
        return new org.joml.Vector3f(source.x, source.y, source.z);
    }


    /**
     * 把身体采样的位姿与速度写进宿主实体，并按固定间隔记录刚体与宿主实体的偏移。
     * <p>
     * 位置按 {@code 宿主位置 = 探针中心 − MechaBodyPreset.HALF_TOTAL} 换算到包围盒底面，换算由
     * 宿主实现负责（{@code IArmsHost#applyPose} 的入参就是探针中心）。直接把探针中心写进实体位置
     * 会把宿主整体抬高 {@code HALF_TOTAL}，当前素体取值下为 {@code 1.2 m}。
     * <p>
     * 速度也写：{@code noPhysics} 为真时 {@code Entity#move} 不参与碰撞求解，写进去的
     * {@code deltaMovement} 不产生实际位移，作用只是让外部查询（动画、其它模组、调试）看到控制器的
     * 真实速度，因此它与位置回写不构成两个运动权威。
     * <p>
     * <b>换算因子不必再传。</b> 刚体的速度三个轴统一是 m/s，而 {@code deltaMovement} 的三个分量统一是
     * 每 tick 位移，换算就是 {@code ÷ 20}（1 tick = 1/20 s），与物理空间自己的 {@code baseStep} 无关。
     * <p>
     * 宿主引用为 {@code null}（尚未绑定宿主、或客户端实例）时整个回写是 no-op。
     */
    private static void applyPoseToHost(ArmsCore core, float yRot,
                                        Vector3f position, Vector3f velocity) {
        IArmsHost host = core.getHost();
        if (host == null) return;
        Vec3 entityBefore = host.getHostEntity().position();
        // 第 4 类作用域（本模组运行时回写）：本模组自己写的这一笔不能被判成外部位移，否则每 tick 一次误判。
        // 用 try/finally 而不是「每个返回点各注入一次」——异常路径也要把栈弹干净。
        // 类别码只影响日志标注与锚点推进：判定只看栈空不空，见 common/HostPositionIntake.java#isInScope
        int outerDepth = core.getPositionIntake()
                .enterScope(HostPositionIntake.SCOPE_RUNTIME_WRITEBACK);
        try {
            host.applyPose(new Vec3(position.x, position.y, position.z), yRot, yRot + core.getSyncedData().get(ArmsCore.DATA_HEAD).getY());
        } finally {
            core.getPositionIntake().exitScope(outerDepth);
        }
        host.applyVelocity(new Vec3(velocity.x, velocity.y, velocity.z));
        logHostDrift(core, host, entityBefore, position, velocity);
    }

    /** 宿主偏移日志的采样间隔（tick） */
    private static final int HOST_DRIFT_LOG_INTERVAL = 40;

    /** 上述日志的全局节流计数 */
    private static long hostDriftTicks;

    /**
     * 记录宿主实体回写前后的位置与身体采样位置，用于定位「刚体与宿主不同步」的成因。
     * <p>
     * 三个数各自回答一个问题：
     * <ul>
     *   <li><b>实体自走量</b>（回写前后位置之差）：本 tick 期间实体自己走了多远。应当接近 0；
     *       明显非零说明实体仍有独立的运动来源，例如上一步写进去的 {@code deltaMovement}。</li>
     *   <li><b>刚体-to-实体 before</b>：回写前实体与刚体的偏移。它的<b>水平分量</b>持续增大说明刚体没有
     *       跟着实体走（回写没生效，或刚体被别的写入拉回）；<b>垂直分量</b>持续增大说明刚体在持续
     *       下坠（着地判据没接住它）。</li>
     *   <li><b>刚体速度</b>：判断刚体是在自己走，还是停在原地被拖。</li>
     * </ul>
     */
    private static void logHostDrift(ArmsCore core, IArmsHost host,
                                     Vec3 entityBefore, Vector3f body, Vector3f velocity) {
        if (++hostDriftTicks % HOST_DRIFT_LOG_INTERVAL != 0) return;
        Vec3 entityAfter = host.getHostEntity().position();
        double dx = body.x - entityBefore.x;
        double dy = body.y - entityBefore.y;
        double dz = body.z - entityBefore.z;
        ARMS.LOGGER.info(
                "[ARMS-Core] 宿主偏移 {}：水平={} 垂直={} 分量=({}, {}, {})；实体自走量=({}, {}, {})；"
                        + "控制器速度=({}, {}, {})",
                core.getAssemblyId(),
                fmt(Math.sqrt(dx * dx + dz * dz)), fmt(Math.abs(dy)),
                fmt(dx), fmt(dy), fmt(dz),
                fmt(entityAfter.x - entityBefore.x),
                fmt(entityAfter.y - entityBefore.y),
                fmt(entityAfter.z - entityBefore.z),
                fmt(velocity.x), fmt(velocity.y), fmt(velocity.z));
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    // ==========================================
    // 登录 / 换维度 / 重生补发
    // ==========================================

    /**
     * 服务端主线程在登录、重生或跨维度入场时恢复宿主。跨维度传送复用玩家对象，须先注销出发维度的机体。
     * @param event 玩家加入目标世界的事件
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlayerJoinLevel(EntityJoinLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel) || !(event.getEntity() instanceof ServerPlayer player)) return;
        if (player instanceof IArmsHost host) {
            ArmsCore previous = host.getControlledArmsCore();
            if (previous != null && previous.getLevel() != event.getLevel()) host.releaseArmsBody(true);
            if (!restorePlayer(player, host)) WAITING_PLAYERS.add(player);
            else WAITING_PLAYERS.remove(player);
        }
        MechaCoreRegistry.sendAllTo(player);
    }

    /**
     * 服务端主线程等待世界资源就绪，装配失败的附件保留到下次入场。
     * @param player 当前玩家
     * @param host 玩家的宿主接口
     * @return 世界资源尚未就绪时返回假，完成尝试后返回真
     */
    private static boolean restorePlayer(ServerPlayer player, IArmsHost host) {
        try {
            return host.restoreArmsBody();
        } catch (RuntimeException failure) {
            ARMS.LOGGER.error("[ARMS-Core] 玩家 {} 恢复机体失败，保留存档数据", player.getUUID(), failure);
            return true;
        }
    }

    /** 实体生成数据与逐 tick 采样各有时点，开始跟踪后用下一轮完整位姿对齐。 */
    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer && event.getTarget() instanceof ArmsEntity entity) {
            ArmsCore core = entity.getControlledArmsCore();
            if (core != null) core.getSyncPoses().invalidate();
        }
    }

    /**
     * 服务端主线程在维度切换完成后补发已入场的机体。
     * @param event 玩家换维度事件
     */
    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) MechaCoreRegistry.sendAllTo(player);
    }

    /**
     * 服务端主线程在原版保存玩家前提取最终数据，注销物理核心。
     * @param event 玩家离线事件
     */
    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        Player player = event.getEntity();
        WAITING_PLAYERS.remove(player);
        if (player instanceof IArmsHost host) {
            host.releaseArmsBody(!player.isDeadOrDying() || keepsBodyOnDeath(player));
        }
    }

    /**
     * 服务端主线程在 NeoForge 的附件复制后清理离场实例。末地返回由框架复制，死亡按物品保留规则交接。
     * @param event 玩家实体替换事件
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onPlayerClone(PlayerEvent.Clone event) {
        Player original = event.getOriginal();
        WAITING_PLAYERS.remove(original);
        if (!(original instanceof IArmsHost host)) return;
        boolean transfer = event.isWasDeath() && keepsBodyOnDeath(original);
        host.releaseArmsBody(transfer);
        if (transfer) {
            var body = original.removeData(ArmsEntities.ARMS_BODY);
            if (body != null) event.getEntity().setData(ArmsEntities.ARMS_BODY, body);
        }
    }

    /**
     * 服务端主线程沿用玩家物品的死亡保留条件。
     * @param player 死亡时的玩家
     * @return 旁观者或开启保留物品规则时为真
     */
    private static boolean keepsBodyOnDeath(Player player) {
        return player.isSpectator() || player.level().getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY);
    }

    // ==========================================
    // 维度卸载
    // ==========================================

    /**
     * 主线程在维度卸载时清空注册表与等待恢复的玩家。
     * <p>
     * 服务端卸载与客户端退出共用同一入口：客户端换维度时同样会卸载旧的 {@code ClientLevel}，
     * 此时清空本地表，随后由服务端补发的创建包重新填充。
     * @param event 维度卸载事件
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof Level level)) return;
        if (!level.isClientSide()) WAITING_PLAYERS.removeIf(player -> player.level() == level);
        MechaTelemetry.stopAll();
        MechaStateTrace.stopAll();
        MechaCoreRegistry.onLevelUnload(level);
    }
}
