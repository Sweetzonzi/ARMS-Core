package io.github.sweetzonzi.arms_core.common;

import io.github.sweetzonzi.arms_core.common.control.DriveMotion;
import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent;
import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.MechaCharacter;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.debug.MechaTelemetry;
import io.github.sweetzonzi.arms_core.network.payload.MechaCoreSyncPayload;
import net.minecraft.core.Rotations;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@link ArmsCore} 的生命周期、物理步与主线程同步。
 * <p>
 * 各相位的职责：
 * <ul>
 *   <li>{@code PhysicsLevelTickEvent.Pre}（物理线程，两端）：按 Level 扇出
 *       {@link ArmsCore#prePhysicsTick(float)}，每步恰好一次。两端各有自己的物理级别
 *       （服务端 {@code tps = 100}、客户端 {@code tps = 60}），而 {@code dt = 1f / tps} 是同一个
 *       公式，因此动画在两端都按物理子步推进。与 {@code VehicleCore} 的
 *       {@code ObjectManager.onPrePhysicsTick} 同相位。</li>
 *   <li>{@code PhysicsSnapshotReadyEvent}（服务端主线程）：记录根位姿之外的控制量。</li>
 *   <li>{@code LevelTickEvent.Post}（主线程，两端）：服务端读逻辑状态和根部件位置 →
 *       写 {@code syncedData} → {@code packDirty()} → 非空则广播；客户端从 {@code syncedData}
 *       读出七项 → 翻成枚举 → 发布到下行通道（{@link #projectLogicState(ArmsCore)}）。</li>
 * </ul>
 * <p>
 * 两端都注册的根据是本类不标注 {@code Dist}，而两个事件在客户端同样触发：物理级别由
 * Spark-Core 在客户端建立（{@code ClientPhysicsLevelApplier}），{@code LevelTickEvent} 由
 * {@code Minecraft#tick} 与 {@code MinecraftServer#tickChildren(BooleanSupplier)} 两处发出。
 * 客户端的 {@link ArmsCore} 实例由创建包构造，因此客户端注册表也可用。
 * <p>
 * 不在 {@code LevelTickEvent.Pre} 做同步：Spark-Core 自身在该相位（{@code HIGH}）调用
 * {@code physicsLevel.requestStep()}，避开与请求步进竞争。
 *
 * @author Sweetzonzi
 */
@EventBusSubscriber(modid = ARMS.MOD_ID)
public final class ArmsCoreServerEvents {

    private ArmsCoreServerEvents() {
    }

    // ==========================================
    // 物理线程：唯一的物理步驱动
    // ==========================================

    /**
     * 按 Level 扇出物理步。
     * <p>
     * 驱动源是 Level 级注册表而不是宿主：宿主形态各异、驱动时机不同，漏调一次就停摆。
     * <p>
     * {@code dt} 取 {@code 1f / tps}：单步 dt 是恒定值，负载自适应调整的是每 tick 的步数。
     */
    @SubscribeEvent
    public static void onPrePhysicsTick(PhysicsLevelTickEvent.Pre event) {
        Level level = event.getLevel().getMcLevel();
        float dt = 1f / event.getLevel().getTps();
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            core.prePhysicsTick(dt);
        }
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
     * Spark 在上一轮求解结束、下一轮尚未启动时交接数据。此时各刚体的主线程位姿还未刷新，
     * 只取根部件本身不包含的量，等 MM 发布根位姿后再换算探针中心。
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
     * 主线程每 tick 一次，两端各做一件事。
     * <p>
     * 权威侧：采样位姿与逻辑状态，按脏数据发包。
     * <p>
     * 客户端：把同步数据里的七项投影进本地变量容器（{@link #projectLogicState(ArmsCore)}）。
     * 这一遍是客户端唯一的逻辑状态来源，也是表现层能按姿态选片的前提。
     * <p>
     * 呈现位姿的推进<b>不在</b>本相位：它必须早于实体 tick，见
     * {@code client/MechaPoseDelayTick.java#onClientTickPre}。
     */
    // MM 在 NORMAL 发布 SubPart 的主线程位姿，宿主回写和发包都要等它完成。
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onPostTick(LevelTickEvent.Post event) {
        Level level = event.getLevel();
        if (level.isClientSide()) {
            MechaCoreRegistry.flushClientSnapshots(level);
            for (ArmsCore core : MechaCoreRegistry.all(level)) {
                core.tickBody();
                projectLogicState(core);
                MechaTelemetry.onClientMainTick(core);
            }
            MechaTelemetry.flushClient();
            return;
        }
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            if (!core.isInLevel()) continue;
            core.tickBody();
            syncToClients(core);
            MechaTelemetry.onServerMainTick(core);
        }
        MechaTelemetry.flushServer();
    }

    /**
     * 客户端主线程投影：把同步数据里的七项读出来、翻成枚举，发布到下行通道。
     * <p>
     * 四个字符串字段的换算走各枚举的 fromMolangName；任一字段暂时读不出枚举（同步数据还没到过、
     * 或服务端写入了本端不认识的取值）就整份跳过，保留上一次发布的快照，不把 {@code null}
     * 写进容器。能量是浮点，直接透传。
     * <p>
     * 发布本身按值比较，七项都没变时不替换引用（见
     * {@code common/control/MechaControl.java#applySyncedLogicState(LogicStateSnapshot)}），
     * 因此这里的每 tick 调用不会持续产生新对象。
     */
    private static void projectLogicState(ArmsCore core) {
        MechaControl control = core.getMechaControl();
        if (control == null) return;

        SynchedEntityData data = core.getSyncedData();
        Posture posture = Posture.fromMolangName(data.get(ArmsCore.DATA_POSTURE));
        Gait gait = Gait.fromMolangName(data.get(ArmsCore.DATA_GAIT));
        Vertical vertical = Vertical.fromMolangName(data.get(ArmsCore.DATA_VERTICAL));
        LocomotionMode mode = LocomotionMode.fromMolangName(data.get(ArmsCore.DATA_LOCOMOTION_MODE));
        if (posture == null || gait == null || vertical == null || mode == null) return;

        DriveMotion.Phase phase;
        try {
            phase = DriveMotion.Phase.valueOf(data.get(ArmsCore.DATA_DRIVE_PHASE));
        } catch (IllegalArgumentException unknownPhase) {
            return;
        }
        control.applySyncedLogicState(new MechaControl.LogicStateSnapshot(
                posture, gait, vertical, data.get(ArmsCore.DATA_ENERGY), mode, data.get(ArmsCore.DATA_LOCOMOTION_MODES),
                new DriveMotion.Sample(phase, data.get(ArmsCore.DATA_DRIVE_PHASE_TIME))));
    }

    /** 以根部件的主线程位置为准，同一次换算同时用于宿主和网络同步。 */
    public static void syncToClients(ArmsCore core) {
        MechaControl control = core.getMechaControl();
        if (control == null) return;
        MechaCharacter body = control.getBody();
        if (body == null) return;
        var stateForSync = body.syncState();
        // 根位姿在入世时已按出生点初始化，随后与 MM 发给客户端的子部件位姿一起推进。
        HostPositionIntake.PinView pin = core.getPositionIntake().getPin();
        Vector3f position = pin == null
                ? stateForSync.bottomCenterAt(core.getRootSubPart().transform.getTranslation(), MechaBodyPreset.HALF_TOTAL)
                : new Vector3f(pin.x(), pin.y(), pin.z());
        Vector3f velocity = stateForSync.velocity();
        float yawDegrees = (float) Math.toDegrees(stateForSync.yaw());
        core.getSyncedData().set(ArmsCore.DATA_POS, toJoml(position));
        core.getSyncedData().set(ArmsCore.DATA_VEL, toJoml(velocity));
        core.getSyncedData().set(ArmsCore.DATA_YAW, new Rotations(0f, yawDegrees, 0f));

        core.getSyncedData().set(ArmsCore.DATA_HEAD, control.getHeadRotation());
        applyPoseToHost(core, yawDegrees, position, velocity);

        // 逻辑层七项：主线程不得读 StateVariableContainer，只读物理线程发布的不可变快照
        MechaControl.LogicStateSnapshot state = core.getLogicState();
        if (state != null) {
            core.getSyncedData().set(ArmsCore.DATA_POSTURE, state.posture().molangName());
            core.getSyncedData().set(ArmsCore.DATA_GAIT, state.gait().molangName());
            core.getSyncedData().set(ArmsCore.DATA_VERTICAL, state.vertical().molangName());
            core.getSyncedData().set(ArmsCore.DATA_ENERGY, state.energy());
            core.getSyncedData().set(ArmsCore.DATA_LOCOMOTION_MODE, state.locomotionMode().molangName());
            core.getSyncedData().set(ArmsCore.DATA_LOCOMOTION_MODES, state.availableModes());
            core.getSyncedData().set(ArmsCore.DATA_DRIVE_PHASE, state.driveMotion().phase().name());
            core.getSyncedData().set(ArmsCore.DATA_DRIVE_PHASE_TIME, state.driveMotion().elapsed());
        }

        // 宿主实体的冲刺旗标与逻辑层同源：原版对它的三处消费（视野缩放、攻击击退、疾跑速度修饰符）
        // 在受控宿主上都应当与机体同义。每 tick 断言一次是必须的——原版的取消条件读宿主实体自己的
        // 碰撞与输入，而受控宿主的位移由控制器写回，那些条件与机体无关。
        // 幂等性由宿主实现负责（IArmsHost#applySprinting）。
        IArmsHost host = core.getHost();
        if (host != null) {
            host.applySprinting(core.isSprintGait());
        }

        // 位姿心跳：这条包同时喂客户端的呈现缓冲，而缓冲按「每 tick 一个样本」播放，
        // 样本只认「包里出现过 DATA_POS 或 DATA_YAW」，不认值有没有变（见
        // `common/ArmsCore.java#onSyncedDataUpdated(List)`）。判断因此必须落在键上：
        // 按「脏列表是否为空」不够——只有速度或逻辑项在变的 tick 会发出包、却不含位姿，
        // 客户端不入队样本，缓冲挨饿；挨饿会把它已积累的呈现滞后吃掉一格且不再补回
        // （见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/PoseDelayBuffer.java#advance`），
        // 于是模型锚点与机体的呈现滞后逐渐分叉。
        SynchedEntityData syncedData = core.getSyncedData();
        List<SynchedEntityData.DataValue<?>> dirty = syncedData.packDirty();
        List<SynchedEntityData.DataValue<?>> payload =
                dirty == null ? new ArrayList<>(2) : new ArrayList<>(dirty);
        int positionId = ArmsCore.DATA_POS.id();
        int yawId = ArmsCore.DATA_YAW.id();
        boolean hasPosition = false;
        boolean hasYaw = false;
        for (SynchedEntityData.DataValue<?> value : payload) {
            int id = value.id();
            if (id == positionId) hasPosition = true;
            else if (id == yawId) hasYaw = true;
        }
        if (!hasPosition) payload.add(SynchedEntityData.DataValue.create(ArmsCore.DATA_POS, syncedData.get(ArmsCore.DATA_POS)));
        if (!hasYaw) payload.add(SynchedEntityData.DataValue.create(ArmsCore.DATA_YAW, syncedData.get(ArmsCore.DATA_YAW)));
        PacketDistributor.sendToPlayersInDimension((ServerLevel) core.getLevel(),
                new MechaCoreSyncPayload(core.getAssemblyId(), payload));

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
     * 玩家登录或换维度后把所在维度的装配体逐个补发。
     * <p>
     * 用 {@link EntityJoinLevelEvent} 而不是 {@code PlayerLoggedInEvent}：前者在玩家实体真正
     * 加入维度后触发，此时 {@code player.level()} 已是目标维度，正是创建包需要校验的维度。
     * 换维度路径同时由 {@link PlayerEvent.PlayerChangedDimensionEvent} 覆盖（重生也走该事件）。
     */
    @SubscribeEvent
    public static void onPlayerJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        MechaCoreRegistry.sendAllTo(player);
    }

    /** 换维度 / 重生：清掉该玩家的绑定，再补发新维度。 */
    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        releaseCoresControlledBy(event.getEntity());
        if (event.getEntity() instanceof ServerPlayer player) {
            MechaCoreRegistry.sendAllTo(player);
        }
    }

    /**
     * 断线：该玩家控制的装配体必须回到空快照，否则状态机卡在最后一帧（R11）。
     * <p>
     * 同时解绑：玩家实体即将退场，绑定字段留在它上面没有意义，而 {@code ArmsCore} 侧的宿主引用
     * 若继续指向这个实体，位姿回写会写到一个已经不在世界里的对象上（静默无效）。
     */
    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        releaseCoresControlledBy(event.getEntity());
    }

    /**
     * 释放某个玩家承载的装配体。
     * <p>
     * 判据取自绑定字段本身（{@link IArmsHost#getControlledArmsCore}），因此不需要按玩家 UUID
     * 反查「他控制着哪些装配体」——那个方向的信息就是绑定字段。
     */
    private static void releaseCoresControlledBy(Entity entity) {
        if (!(entity instanceof IArmsHost host)) return;
        ArmsCore core = host.getControlledArmsCore();
        if (core != null) {
            host.setControlledArmsCore(null);
        }
    }

    // ==========================================
    // 维度卸载
    // ==========================================

    /**
     * 维度卸载时清空注册表。
     * <p>
     * 服务端卸载与客户端退出共用同一入口：客户端换维度时同样会卸载旧的 {@code ClientLevel}，
     * 此时清空本地表，随后由服务端补发的创建包重新填充。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof Level level)) return;
        MechaTelemetry.stopAll();
        MechaCoreRegistry.onLevelUnload(level);
    }
}
