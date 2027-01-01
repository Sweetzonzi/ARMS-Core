package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.SkeletonPose;
import cn.solarmoon.spark_core.gas.GameplayTagContainer;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMotionInputs;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPresenter;
import io.github.sweetzonzi.arms_core.common.control.state.MechaLogicStateMachine;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import io.github.sweetzonzi.arms_core.common.control.state.preset.GaitSubGraphs;
import io.github.sweetzonzi.arms_core.common.part.RootBonePose;
import io.github.sweetzonzi.arms_core.util.control.GearResponse;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import jme3utilities.math.MyQuaternion;
import lombok.Getter;
import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;

import lombok.Setter;
import net.minecraft.core.Rotations;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/**
 * 机甲运动控制编排器核心。
 * <p>
 * MechaControl 是 ARMS-Core 角色运动系统的唯一编排器，聚合以下职责：
 * <ol>
 *   <li><b>输入消费</b> — 接收外部写入的 {@link MechaConditionSnapshot} 和 {@link MechaEvent}，
 *       连同控制器内部采集的物理状态，汇入统一的 {@code StateVariableContainer}</li>
 *   <li><b>状态机驱动</b> — 管理逻辑层状态机树（posture + gait/vertical 子机），每物理帧推进状态转移</li>
 *   <li>在伺服目标更新后，由中央探针查询支撑面并将控制量交给身体。</li>
 *   <li><b>反向控制</b> — {@link #bypassObservation} 默认关闭：状态机照常运行并产出变量，
 *       并经 CAN_MOVE / CAN_JUMP 门控控制器；置 true 可旁路门控直通原始输入用于对照调试</li>
 * </ol>
 * <p>
 * 线程模型：
 * <ul>
 *   <li>主线程（或输入采集线程）：{@link #applyConditionSnapshot} 和 {@link #postEvent} 原子发布连续输入和离散事件。</li>
 *   <li>物理线程：{@link #onPhysicsStep} 帧首原子取走整批事件（{@code pendingEvents}），
 *       之后的所有状态机读写均在物理线程内完成，无需再加锁</li>
 * </ul>
 * <p>
 * 不依赖 Machine-Max 信号总线（ISignalBus）。输入由装配体直接传入。
 * 各推进子系统直接作用于所依附的真实部件，以保留局部施力带来的力矩。
 *
 * <h3>双端权威不变量</h3>
 * 本类在两端都被构造，但职责不同。以下三条是后续改动的边界，不要越过：
 * <ol>
 *   <li><b>客户端实例没有身体、没有权威。</b> 客户端的 {@link #body} 恒为 {@code null}，
 *       {@link #logicStateMachine} 也不构造；客户端不推进逻辑状态机、不施力、不写刚体、
 *       不产生任何会被回传服务端的量。</li>
 *   <li><b>客户端的逻辑九项只能来自下行通道。</b> {@link #variables} 里的 POSTURE / GAIT /
 *       VERTICAL / ENERGY / LOCOMOTION_MODE / LOCOMOTION_MODES / AIR_CONFIRMED / DODGE_DIRECTION / OPERATOR_MODE / COMBAT_POSE 及其 one-hot 派生由 {@link #applySyncedLogicState(LogicStateSnapshot)}
 *       发布、{@link #applySyncedLogicState()} 在物理步帧首写入，不得由客户端本地的任何状态机推导。
 *       客户端因此也不调用 {@link #logicStateMachine} 的 reset——构造期那次写入会把样式表默认值
 *       变成一次本地产出。</li>
 *   <li><b>表现层是单向消费者。</b> {@link #presentation} 读取逻辑输出，只写本地过渡标志、驱动动画，
 *       不写任何会被回传服务端的量。</li>
 * </ol>
 *
 * @author Sweetzonzi
 */
@Getter
public class MechaControl {

    // ==========================================
    // 常量
    // ==========================================

    /**
     * 初始能量值。
     * <p>
     * sprint 等能量门控条件（{@code ENERGY > 0}）在运行时依赖此值；
     * 当前阶段仅初始化满值，消耗/恢复系统后续实现。
     */
    public static final float INITIAL_ENERGY = 100f;

    /** 闪避无敌时长 (s) */
    public static final float DODGE_INVULNERABLE_SECONDS = 0.4f;

    // ==========================================
    // 持有关系
    // ==========================================

    /** 静态控制参数：圆柱尺寸、质量、步高与根关节偏航伺服。 */
    @Getter
    private final MechaControlAttr attr;
    @Getter
    private final LocomotionAssembly locomotion = new LocomotionAssembly();

    private final @Nullable FlightControl flight;
    private final RootBonePose rootPose = new RootBonePose();
    private final DirectionRamp movement = new DirectionRamp();
    private final DirectionRamp facing = new DirectionRamp();

    /** 权威物理线程把相邻的连续方向指令沿短弧展开到一个游戏刻。移动和朝向分别持有进度。 */
    private static final class DirectionRamp {
        private static final float DURATION = 1f / 20;
        private static final float SNAP_COS_45 = .707107f;
        private WorldDirection target = WorldDirection.NONE;
        private WorldDirection current = WorldDirection.NONE;
        private float remaining;

        /**
         * 物理线程从已交付方向转向最新样本。方向变化达到 45°、起步与松键直接生效。
         * @param next 本步世界方向，零表示没有输入
         * @param dt 正物理步长，单位为秒
         * @return 本步单位方向或零，最后一步精确交付输入样本
         */
        WorldDirection step(WorldDirection next, float dt) {
            if (!target.equals(next)) {
                float dot = target.x() * next.x() + target.z() * next.z();
                remaining = dot > SNAP_COS_45 ? DURATION : 0;
                target = next;
            }
            if (remaining <= dt + 1e-6f) {
                remaining = 0;
                return current = target;
            }
            float yaw = current.yawDegrees();
            float arc = Mth.wrapDegrees(target.yawDegrees() - yaw);
            current = WorldDirection.relative(yaw + arc * (dt / remaining), 1, 0);
            remaining -= dt;
            return current;
        }

        /** 物理线程在控制权、运动模式或位姿发生跳变时清空插值。 */
        void reset() {
            current = target = WorldDirection.NONE;
            remaining = 0;
        }
    }

    /** 独立逻辑单测注入的当步可用运动模式；生产路径为 {@code null}，由装配连通性刷新给出。 */
    private final @Nullable IntSupplier availableModesOverride;

    /** 服务端主线程按实际游戏模式授予，独立于装配体和防悬空检测的宿主属性。 */
    @Setter
    private volatile boolean creativeFlight;
    /** 关闭悬浮的第二次按下不能在接地后重新起跳。 */
    private boolean waitForJumpRelease;
    /** 下降着地后继续按住潜行键不会立刻蹲伏。 */
    private boolean waitForCrouchRelease;

    /** 最近一次由连通支撑几何求得的有效站高偏移（m）；没有有效样本时为 NaN。 */
    private float lastValidOffsetY = Float.NaN;


    /**
     * 档位响应的权重状态。
     * <p>
     * 只在这里持有：它属于控制编排，不属于刚体。{@code null} 表示上一步没有驱动源，
     * 下一步见到驱动源时从全零开始建立出力。
     */
    private double[] driveWeights;

    /**
     * 离世界的中央探针。动态身体承担质量与运动，探针只保留查询形状和采样结果。
     * <p>
     * 客户端实例为 {@code null}：客户端没有输入权威与地形权威，本地建的刚体会在台阶与边缘处得出
     * 与服务端不同的着地结论，同一个 GAIT 因此在两端落到不同动画上，比一个网络往返的延迟更难排查。
     * 为空的成本是零——表现层首版不求控制器产出的任何状态量。判空统一走 {@link #hasBody()}。
     */
    @Getter
    private final @Nullable MechaCharacter body;

    /** 逻辑层共享变量容器；父状态机和全部活跃子机共用。 */
    private final StateVariableContainer variables;

    /** 逻辑层共享 GameplayTag 容器。 */
    private final GameplayTagContainer tags;

    /**
     * posture + gait/vertical 子机组成的逻辑状态机树。
     * <p>
     * 客户端实例为 {@code null}：客户端不推进逻辑树（逻辑项来自下行通道），而构造它就要在构造期
     * {@code reset()} 一次，那会把 POSTURE 一类产出写成主线程的本地写入。见类注释的不变量 2。
     */
    @Getter
    private final @Nullable MechaLogicStateMachine logicStateMachine;

    /** 最新下行状态供相机和宿主立即读取，表现随位姿游标推进。 */
    private volatile @Nullable LogicStateSnapshot syncedLogicState;
    private final MotionChannel presentationInput = new MotionChannel();
    private @Nullable MechaMotionInputs.Sample presentedMotion;

    /** 客户端物理线程当前使用的呈现样本，供同一步的调试录制读取。 */
    public @Nullable MechaMotionInputs.Sample presentedMotion() { return presentedMotion; }
    private List<MotionEvent> motionEvents = List.of();
    private float hipRemaining;
    private final java.util.concurrent.atomic.AtomicBoolean mainWeaponShot = new java.util.concurrent.atomic.AtomicBoolean();
    private boolean resetPresentation;

    public List<MotionEvent> motionEvents() { return motionEvents; }

    /**
     * 表现层编排器：常驻并行动画层与四台姿态状态机。
     * <p>
     * 两端都由 {@link #onPhysicsStep(float, ControllerState)} 推进。AllBody 姿态图广播到中央动画目标及各 Part，
     * 关节执行由 Part 自身的 Machine-Max 子系统负责。
     */
    @Getter
    private final MechaAnimPresenter presentation;

    /** 采集控制器速度时复用，避免物理帧内分配临时向量。 */
    private final Vector3f stateVelocity = new Vector3f();

    // ==========================================
    // 输入缓冲（跨线程发布）
    // ==========================================

    /** 发布后的事件集合只读，投递端复制后追加，物理线程可持有同一批直到本步结束。 */
    private static final Set<MechaEvent> NO_EVENTS = Set.of();

    /** 请求边沿与连续输入一起发布。两次物理步之间的松开再按下也能产生一次新请求。 */
    private record EventBatch(Set<MechaEvent> events, WorldDirection dodgeWorld,
                              MechaConditionSnapshot conditionSnapshot, boolean sprintStarted, boolean walkStarted) {
        EventBatch withInput(MechaConditionSnapshot next) {
            if (next == conditionSnapshot) return this;
            var batch = new EventBatch(events, dodgeWorld, next,
                    next.trySprint() && (sprintStarted || !conditionSnapshot.trySprint()),
                    next.tryWalk() && (walkStarted || !conditionSnapshot.tryWalk()));
            return next.jumpPressed() && !conditionSnapshot.jumpPressed()
                    ? batch.withEvent(MechaEvent.JUMP_PRESS, WorldDirection.NONE) : batch;
        }

        EventBatch withEvent(MechaEvent event, WorldDirection direction) {
            if (events.contains(event)) return this;
            Set<MechaEvent> next = EnumSet.noneOf(MechaEvent.class);
            next.addAll(events);
            next.add(event);
            return new EventBatch(next, event == MechaEvent.DODGE ? direction : dodgeWorld,
                    conditionSnapshot, sprintStarted, walkStarted);
        }

        EventBatch drained() {
            if (events.isEmpty() && !sprintStarted && !walkStarted) return this;
            return new EventBatch(NO_EVENTS, WorldDirection.NONE, conditionSnapshot, false, false);
        }
    }
    private static final EventBatch EMPTY_BATCH =
            new EventBatch(NO_EVENTS, WorldDirection.NONE, MechaConditionSnapshot.EMPTY, false, false);
    private final AtomicReference<EventBatch> pendingEventBuffer = new AtomicReference<>(EMPTY_BATCH);
    private WorldDirection pendingDodge = WorldDirection.NONE;

    private static final Rotations REST_HEAD = new Rotations(0, 0, 0);
    /** 头部相对机体的目标姿态（度），X 为低头正俯仰，Y 为向右正偏航。 */
    @Getter
    private volatile Rotations headRotation = REST_HEAD;
    /** 同一次举枪竖直瞄准时沿用的相对偏航（度，左正），仅物理线程读写。 */
    private float aimYaw;
    /** 客户端本地观察方向与同步机体偏航，供无身体的一侧推导原始观察角。 */
    private volatile Vec3 clientLookWorld = Vec3.ZERO;
    private volatile float clientBodyYaw;
    private boolean turningForInteraction;
    private boolean manualDrive;
    private boolean vehicleSteering;
    private float wheelThrottle;
    private boolean wheelControlEnabled;
    private final Vector3f wheelForward = new Vector3f();
    private final Quaternion wheelRotation = new Quaternion();

    /**
     * 发布客户端本地观察方向与同步机体偏航。只在没有身体的客户端实例上生效，
     * 不参与任何上行或权威状态。
     */
    public void applyClientLook(Vec3 lookWorld, float bodyYawDegrees) {
        if (hasBody()) return;
        this.clientLookWorld = lookWorld == null ? Vec3.ZERO : lookWorld;
        this.clientBodyYaw = bodyYawDegrees;
    }
    private static final float FOLLOW_YAW = 55;
    private static final float RETURN_YAW = 85;
    private static final float GLANCE_START = 145;
    private static final float GLANCE_FULL = 165;

    /**
     * 本帧事件批（物理线程帧内快照，仅物理线程访问）。
     * <p>
     * -- GETTER --
     * 本帧待处理事件（帧内快照，只读；跨帧请勿持有）。
     */
    private Set<MechaEvent> pendingEvents = NO_EVENTS;

    /** 上一帧是否处于 dodge，用于检出「刚进入 dodge」的那一帧（物理线程独占）。 */
    private boolean dodgingLastFrame;

    // ==========================================
    // 模式开关与调试
    // ==========================================

    /**
     * 旁路观测模式：状态机照常运行并产出变量，但不应用 CAN_MOVE / CAN_JUMP 门控。
     * <p>
     * 默认关闭，玩家输入经状态机许可门控；置 true 仅用于对照调试。
     * -- GETTER --
     * 当前是否处于旁路观测模式。
     * -- SETTER --
     *  切换旁路观测模式。
     *  <p>
     */
    @Setter
    private volatile boolean bypassObservation = false;

    /** 调试日志开关（仅状态变化时打印一行，不每帧打印） */
    @Setter
    private volatile boolean debugLog = false;

    /** 状态变化日志缓存（物理线程独占） */
    private Posture lastLoggedPosture;
    private Gait lastLoggedGait;
    private Vertical lastLoggedVertical;

    // ==========================================
    // 构造
    // ==========================================

    /**
     * @param attr 控制器的静态参数，不可为 null
     * @param body 权威侧的动力学角色控制器；客户端传 {@code null}（见类注释的不变量 1）
     */
    public MechaControl(MechaControlAttr attr, @Nullable MechaCharacter body) {
        this(attr, body, null);
    }

    /** 独立逻辑测试可注入当步可用模式，不构造装配或世界。 */
    MechaControl(MechaControlAttr attr, @Nullable MechaCharacter body, @Nullable IntSupplier availableModes) {
        this.attr = java.util.Objects.requireNonNull(attr, "attr");
        this.availableModesOverride = availableModes;
        this.body = body;
        this.flight = body == null ? null : attr.locomotion().flight().map(FlightControl::new).orElse(null);
        this.variables = new StateVariableContainer();
        this.tags = new GameplayTagContainer();
        // 表现层与逻辑层共用同一对容器，因此先建它、再建逻辑树；两者都只被物理线程读写
        this.presentation = new MechaAnimPresenter(variables, tags, locomotion, body == null);
        if (body != null) {
            this.logicStateMachine = new MechaLogicStateMachine(variables, tags, attr.locomotion());
            this.logicStateMachine.reset();
            // 能量初始化为满值，sprint 等能量门控立即可用（消耗/恢复后续实现）
            this.variables.set(ENERGY, INITIAL_ENERGY);
        } else {
            // 客户端：不构造、不启动逻辑树。逻辑项与 one-hot 由下行通道写入（不变量 2）
            this.logicStateMachine = null;
        }
    }

    /**
     * 本实例是否持有角色控制器 —— 权威分支的开关。
     * <p>
     * 权威侧持有探针和逻辑状态机，物理线程驱动实际身体。
     * 客户端：两者都没有，物理步只跑下行状态写入与表现层推进。
     *
     * @return {@code body != null}
     */
    public boolean hasBody() {
        return body != null;
    }

    // ==========================================
    // 输入 API
    // ==========================================

    /** 最新发布的不可变快照，读取时保留等待物理线程消费的事件。 */
    public MechaConditionSnapshot getConditionSnapshot() {
        return pendingEventBuffer.get().conditionSnapshot();
    }

    /**
     * 写入本帧条件快照（每帧覆盖）。
     * <p>
     * 快照必须为不可变对象（本实现使用 record）；调用方不得在发布后继续修改。
     *
     * @param snapshot 本帧由装配体采集的条件快照
     */
    public void applyConditionSnapshot(MechaConditionSnapshot snapshot) {
        pendingEventBuffer.getAndUpdate(batch -> batch.withInput(snapshot));
    }

    /** 初始化或重建时直接对齐持续状态，丢弃此前过渡。 */
    public void applySyncedLogicState(LogicStateSnapshot snapshot) {
        receiveLogicState(snapshot);
        presentLogicState(snapshot, List.of(), true);
    }

    public void receiveLogicState(LogicStateSnapshot snapshot) {
        if (!snapshot.equals(syncedLogicState)) syncedLogicState = snapshot;
    }

    public void presentLogicState(LogicStateSnapshot snapshot, List<MotionEvent> events, boolean reset) {
        presentLogicState(snapshot, events, reset, 1f);
    }

    public void presentLogicState(LogicStateSnapshot snapshot, List<MotionEvent> events, boolean reset, float walkRate) {
        presentLogicState(snapshot, events, reset, walkRate, ByteImmutableList.of(), null);
    }

    public void presentLogicState(LogicStateSnapshot snapshot, List<MotionEvent> events, boolean reset, float walkRate,
                                  ByteImmutableList phases, @Nullable MechaMotionInputs.Sample motion) {
        presentationInput.publish(snapshot, events, reset, walkRate, phases, motion);
    }

    /**
     * 下行通道送来的那一份逻辑状态；权威侧恒为 {@code null}。
     * <p>
     * 与 {@link #getCurrentGait()} 的区别是线程：那个方法读状态变量容器（物理线程独占），本方法读的是
     * 主线程写入的不可变引用，因此主线程可以直接读。消费者是宿主的冲刺旗标
     * （{@link io.github.sweetzonzi.arms_core.common.IArmsHost#applySprinting(boolean)}），
     * 它在主线程每个 tick 跑一次。
     *
     * @return 最近一次投影的逻辑状态；尚未收到任何同步数据时为 {@code null}
     */
    public @Nullable LogicStateSnapshot getSyncedLogicState() {
        return syncedLogicState;
    }

    /**
     * 把下行逻辑状态写进变量容器（物理步帧首）。
     * <p>
     * one-hot 派生复用状态机动作的同一份实现（{@link MechaStateActions} 的容器级入口），
     * 不另写一遍：姿态机的条件读的正是一批 one-hot 布尔。
     * <p>
     * gait 用「保留倍率」那一支：客户端不消费 MOVE_SPEED_MODIFIER，写它只会让客户端出现一个
     * 没有消费者的数值。
     * <p>
     * 本方法在权威侧是 no-op：那边从不发布到 {@link #syncedLogicState}，它们的逻辑项由逻辑树
     * 自己写入，若在这里再覆盖一次就会用上一 tick 的陈旧值盖掉本步产出。
     */
    private void applySyncedLogicState() {
        var frame = presentationInput.drain();
        motionEvents = frame.events();
        resetPresentation = frame.reset();
        presentedMotion = frame.motion();
        presentation.setSyncedWalk(frame.walkRate(), frame.phases(),
                presentedMotion == null ? -1 : presentedMotion.index());
        LogicStateSnapshot state = frame.state();
        if (state == null) return;
        MechaStateActions.writePostureFlags(variables, state.posture());
        MechaStateActions.writeGaitPreservingFlags(variables, state.gait());
        MechaStateActions.writeVerticalFlags(variables, state.vertical());
        variables.set(ENERGY, state.energy());
        variables.set(LOCOMOTION_MODE, state.locomotionMode());
        variables.set(LOCOMOTION_MODES, state.availableModes());
        variables.set(AIR_CONFIRMED, state.airConfirmed());
        variables.set(DODGE_DIRECTION, state.dodgeDirection());
        variables.set(OPERATOR_MODE, state.operatorMode());
        variables.set(COMBAT_POSE, state.combatPose());
        variables.set(HOVER_DEPLOYMENT, state.hoverDeployment());
        variables.set(FLIGHT_INPUT, state.flightInput());
    }

    /**
     * 投递离散事件（latch 到下一物理帧消费）。
     * <p>
     * 线程安全：copy-on-write 追加，重复投递同一事件仅保留一个（Set 去重）。
     *
     * @param event 事件类型
     */
    public void postEvent(MechaEvent event) {
        if (event == MechaEvent.DODGE) {
            // 非玩家事件没有观察参考系，在投递时冻结移动方向或当前机头方向。
            var snap = getConditionSnapshot();
            var fallback = snap.facingWorld().present() ? snap.facingWorld()
                    : WorldDirection.relative((float) Math.toDegrees(body.getCurrentYaw()), 1, 0);
            postDodge(snap.moveWorld().present() ? snap.moveWorld() : fallback);
        } else {
            enqueue(event, WorldDirection.NONE);
        }
    }

    /**
     * 将方向和闪避边沿作为一次原子写入交给物理线程。
     * @param direction 按下瞬间的世界水平单位方向，空方向不产生事件
     */
    public void postDodge(WorldDirection direction) {
        if (direction.present()) enqueue(MechaEvent.DODGE, direction);
    }

    /**
     * 同一步的同类事件只消费一次，保留首个边沿携带的方向。
     * @param event 事件类型
     * @param direction 闪避的世界方向，其余事件传空方向
     */
    private void enqueue(MechaEvent event, WorldDirection direction) {
        pendingEventBuffer.getAndUpdate(current -> current.withEvent(event, direction));
    }

    // ==========================================
    // 物理步主流程
    // ==========================================

    /** 无外部关节驱动时推进逻辑与表现。装配体在伺服写入后单独提交物理控制。 */
    public void onPhysicsStep(float dt, ControllerState state) {
        beginPhysicsStep(dt, false, state);
        if (hasBody()) updateCombatPose(dt, false, state == ControllerState.ACTIVE);
        finishPhysicsStep(dt, state);
    }

    /**
     * 控制器失能时冻结逻辑树并丢弃本步与积压的输入事件。
     * 表现层继续推进，物理步由 {@link #updateRootConstraint(MechaRootConstraint, float,
     * IPartAssembly, ControllerState, SkeletonPose)} 释放约束并采样。
     */
    public void beginPhysicsStep(float dt, boolean warped, ControllerState state) {
        if (!hasBody()) {
            applySyncedLogicState();
            return;
        }
        if (warped || state != ControllerState.ACTIVE) {
            movement.reset();
            facing.reset();
        }
        if (hasThrusters()) body.thrusters.begin(dt, !warped && state == ControllerState.ACTIVE);
        if (state == ControllerState.DISABLED) {
            resetFlightInput();
            if (hasThrusters()) body.thrusters.sample(false);
            pendingEventBuffer.getAndUpdate(EventBatch::drained);
            pendingDodge = WorldDirection.NONE;
            pendingEvents = NO_EVENTS;
            motionEvents = List.of();
            resetPresentation = warped;
            return;
        }
        // 上一次求解的运动结果与本步逻辑图读取的接地状态属于同一物理样本。
        resetPresentation = warped;
        frameLogic(dt);
        if (resetLocomotion()) body.resetFlight();
        if (hasThrusters()) body.thrusters.sample(!resetLocomotion() && !variables.get(StateVariableKeys.IS_DEAD)
                && getCurrentLocomotionMode().availableIn(variables.get(LOCOMOTION_MODES)));
        variables.set(AIR_CONFIRMED, body.isAirConfirmed());
        motionEvents = body.takeMotionEvents();
    }

    /** 入水等姿态持续清除起落和腿部状态，武器层只在位姿历史重置时重新对齐。 */
    private boolean resetLocomotion() {
        Posture posture = variables.get(POSTURE);
        return resetPresentation || posture == Posture.RIDING || posture == Posture.WATER || posture == Posture.RAGDOLL;
    }

    /** 服务端主线程提交主手动作。两次物理采样间的齐射和连射共用一次动作。 */
    public void onMainWeaponShot() {
        mainWeaponShot.set(true);
    }

    /** 物理线程在动画混合前消费扣弹请求。按住主扳机只负责举枪。 */
    public void updateCombatPose(float dt, boolean held, boolean active) {
        boolean shot = mainWeaponShot.getAndSet(false) && !resetPresentation;
        Posture posture = variables.get(POSTURE);
        if (!active || variables.get(OPERATOR_MODE) != OperatorMode.COMBAT
                || posture == Posture.RAGDOLL || posture == Posture.RIDING) {
            hipRemaining = 0;
            variables.set(COMBAT_POSE, CombatPose.READY);
            return;
        }
        // 松开扳机后保留一秒腰射姿态，点射间隔内不用反复放下手臂。
        hipRemaining = held || shot ? 1f : Math.max(0f, hipRemaining - dt);
        boolean aim = getConditionSnapshot().aiming();
        variables.set(COMBAT_POSE, aim ? CombatPose.AIM : hipRemaining > 1e-5f ? CombatPose.HIP : CombatPose.READY);
        if (shot) {
            var fire = aim ? MotionEvent.AIM_FIRE : MotionEvent.HIP_FIRE;
            if (motionEvents.isEmpty()) motionEvents = List.of(fire);
            else {
                var events = new java.util.ArrayList<>(motionEvents);
                events.add(fire);
                motionEvents = List.copyOf(events);
            }
        }
    }

    /**
     * 物理线程在没有单独武器输入时以观察方向完成本步。
     * @param dt 物理步长，单位为秒
     * @param state 本步控制器的可用状态
     */
    public void finishPhysicsStep(float dt, ControllerState state) {
        finishPhysicsStep(dt, state, Vec3.ZERO, Float.NaN);
    }

    /**
     * 物理线程按本步逻辑输出更新机构、动画与地面驱动。各部件提交关节目标后才实际施力。
     * @param dt 物理步长，单位为秒
     * @param state 本步控制器的可用状态
     * @param weaponDirection 双端武器输入的世界方向，无输入时用观察方向
     * @param rootYaw 服务端根刚体实际偏航（度，向右为正），客户端传 NaN 并采用呈现帧
     */
    public void finishPhysicsStep(float dt, ControllerState state, Vec3 weaponDirection, float rootYaw) {
        var snap = getConditionSnapshot();
        float yaw = hasBody() ? (float) Math.toDegrees(body.getCurrentYaw())
                : presentedMotion == null ? clientBodyYaw : presentedMotion.yaw();
        Vec3 sight = hasBody() ? snap.lookWorld() : clientLookWorld;
        Rotations look = hasBody() && snap.isDead() ? REST_HEAD : solveLook(yaw, sight);
        Rotations aim = REST_HEAD;
        var pose = getCurrentCombatPose();
        if (pose != CombatPose.READY && state == ControllerState.ACTIVE && !snap.isDead()) {
            Vec3 direction = weaponDirection.lengthSqr() > 1e-8 ? weaponDirection : sight;
            // 精瞄时控制器可立即对准目标，根刚体仍在追赶。用当前身姿的偏差驱动上身。
            if (presentedMotion != null) rootYaw = presentedMotion.rootYaw();
            float baseYaw = pose == CombatPose.AIM && Float.isFinite(rootYaw) ? rootYaw : yaw;
            aim = solveLook(baseYaw, direction, resetPresentation ? 0f : aimYaw);
        }
        aimYaw = aim.getY();
        presentation.setLookRotation(look);
        presentation.setAimRotation(aim);
        presentation.setHeadRotation(headRotation);
        if (hasBody()) presentation.setWalkSpeedScale(body.getWalkPathScale());
        if (hasBody() && state == ControllerState.ACTIVE) {
            // 机构进度与动画采样、点火门控和客户端首次跟踪共用一个权威读数。
            float stroke = attr.locomotion().hoverDeploymentTime();
            boolean expand = !getCurrentLocomotionMode().isGroundMode();
            float progress = variables.get(HOVER_DEPLOYMENT);
            float delta = stroke > 0 ? dt / stroke : 1f;
            float next = Math.clamp(progress + (expand ? delta : -delta), 0f, 1f);
            if (progress != next) variables.set(HOVER_DEPLOYMENT, next);
        }
        // 采样前让升力喷口转向下方。空中推进和缓降只驱动机构，不产生起跳事件。
        boolean airLift = variables.get(IS_AIRBORNE)
                && (variables.get(IS_AIR_BOOSTING) || variables.get(IS_DESCENT_ASSISTING));
        variables.set(JUMP_DRIVE, hasBody()
                ? state == ControllerState.ACTIVE && !resetPresentation && getCurrentLocomotionMode().isGroundMode() && (body.isJumpHeld() || airLift)
                : motionEvents.contains(MotionEvent.JUMP) || variables.get(IS_JUMP_BOOSTING) || airLift);
        presentation.progress(dt, motionEvents, resetPresentation);

        if (hasBody()) {
            if (state == ControllerState.ACTIVE) {
                pushDriveInput(dt, snap);
            } else {
                driveWeights = null;
                body.clearActiveControl();
            }
        }
    }

    /** 服务端装配时绑定有序设备列表，重绑后每台只接受所属部件的授权。 */
    public void bindThrusters(SubsystemController controller) {
        body.thrusters = controller.getThrusters().isEmpty() ? null : new ThrusterDrive(controller, locomotion, variables);
    }

    /** @return 权威机体是否需要在支撑求解后提交动力。 */
    public boolean hasThrusters() { return body != null && body.thrusters != null; }

    /** 服务端物理线程，在部件动画开始混合前登记腿部任务。 */
    public void prepareLegs(float dt, boolean active) {
        if (hasBody()) body.prepareLegs(locomotion, dt, getCurrentLocomotionMode(), getCurrentGait(),
                GaitSubGraphs.driveGear(variables), variables.get(WALK_OVERSPEED),
                active && !resetLocomotion(), variables.get(POSTURE) == Posture.STAND, presentation);
    }

    /**
     * 各部件已经写入本步关节目标，此时才可计算腿长。损坏但连通的腿保留被动支撑，
     * 已脱落的腿不能用默认高度隔空托住身体。{@code state == ControllerState.DISABLED} 时
     * 仍采样支撑与动画目标，但身体不施加主动力，根关节六个自由度全部放开且偏航伺服关闭。
     *
     * @param constraint     绑定运动参考根的根约束
     * @param dt             物理步长（s）
     * @param riddenAssembly 本步宿主乘坐的载具装配体，没有则为 {@code null}；由宿主每步解析一次
     * @param state          本步控制器状态
     * @param basePose       本步参与定位的骨架基础姿态，无定位任务时为空
     */
    public void updateRootConstraint(MechaRootConstraint constraint, float dt,
                                     @Nullable IPartAssembly riddenAssembly, ControllerState state,
                                     @Nullable SkeletonPose basePose) {
        var root = locomotion.reference();
        if (root == null) throw new IllegalStateException("运动参考根尚未绑定");
        var pose = rootPose.sample(root);
        var mode = getCurrentLocomotionMode();
        float halfHeight = attr.height() * 0.5f;
        var supportMode = !mode.isGroundMode()
                ? variables.get(RETURN_MODE).groundFallback(variables.get(LOCOMOTION_MODES)) : mode;
        // skim 高度基准与倾转表现动画解耦，始终采用直立根旋转求底面参考偏移。
        var supportRotation = supportMode == LocomotionMode.SKIM
                ? com.jme3.math.Quaternion.IDENTITY : pose.getRotation();
        // WALK 直立由 FootGaitCoordinator 接管双腿时（含原地转身及淡出过渡），使用加载期 idle 站高基准，
        // 避免 turn_left/turn_right 自带的屈膝帧与 Root 蹲伏位移拖低骨盆；跨阶落差继续由 LegHeight 协调。
        boolean standingIk = body.isIdleFeet();
        float offset = standingIk ? locomotion.idleSupportOffsetY(halfHeight) : Float.NaN;
        if (standingIk) {
            pose.getTranslation().zero();
        }
        if (!Float.isFinite(offset)) {
            offset = locomotion.supportOffsetY(supportMode, supportRotation, halfHeight, basePose);
        }
        boolean canSupport = Float.isFinite(offset) || !locomotion.requiresFootShape();
        float rawOffset;
        if (Float.isFinite(offset)) {
            lastValidOffsetY = offset;
            rawOffset = offset;
        } else if (!locomotion.requiresFootShape()) {
            // 完全未声明支撑几何：根动画的竖直位移提供站高，初始偏移为零。
            rawOffset = pose.getTranslation().y;
        } else {
            // 声明过实体支撑但当前模式没有连通几何：沿用最近有效偏移，首次无值取零。
            rawOffset = Float.isFinite(lastValidOffsetY) ? lastValidOffsetY : 0f;
        }
        if (mode == LocomotionMode.FLIGHT) {
            var step = root.part.assembly.getSubsystemController().dynamics();
            if (hasThrusters()) body.thrusters.deliverFlight(flight, step);
            else if (flight != null && step != null) {
                flight.torqueDemand(step);
                flight.assist(step, Vector3f.ZERO, Vector3f.ZERO);
            }
        }
        body.prePhysicsTick(dt, locomotion.motion, root.body, constraint, pose, rawOffset,
                canSupport, mode.availableIn(variables.get(LOCOMOTION_MODES)),
                riddenAssembly, mode, state);
        if (hasThrusters() && body.thrusters.rejected()) {
            logicStateMachine.rejectDodge();
            variables.set(DODGE_DIRECTION, DodgeDirection.NONE);
            dodgingLastFrame = false;
        }
        // 仅根约束承重时，肢体的自重需要经关节传给根。悬浮升力按质量直接分配到各刚体。
        if (constraint.isSupporting() && riddenAssembly == null && !resetLocomotion()) {
            locomotion.applyGravityFeedforward();
        }
    }

    /**
     * 入世前按实际布放姿态和初始有效模式求根相对控制器中心的站高偏移（m）。
     * 无有效几何或模式时取零，并把有效结果记为运行时最近有效偏移。
     */
    public float initialSupportOffsetY() {
        if (!locomotion.isBound()) {
            lastValidOffsetY = Float.NaN;
            return 0f;
        }
        int modes = refreshAvailableLocomotionModes();
        LocomotionMode initial = LocomotionMode.WALK.groundFallback(modes);
        float offset = initial.availableIn(modes)
                ? locomotion.initialSupportOffsetY(initial, attr.height() * 0.5f) : Float.NaN;
        if (!Float.isFinite(offset)) {
            lastValidOffsetY = Float.NaN;
            return 0f;
        }
        lastValidOffsetY = offset;
        return offset;
    }

    /** 求解结束后发布身体速度与根位置，禁止把探针的临时位姿写回身体。 */
    public void sampleBody() {
        var root = locomotion.reference();
        if (root == null) throw new IllegalStateException("运动参考根尚未绑定");
        body.sampleBody(locomotion.motion, root.body);
    }

    /**
     * 物理线程每步刷新整机可用运动模式。已绑定装配时由连通性与动力路径决定；
     * 未绑定的独立控制器保留兼容步行，独立逻辑测试可注入当步结果。
     */
    public int refreshAvailableLocomotionModes() {
        return refreshAvailableLocomotionModes(getConditionSnapshot());
    }

    private int refreshAvailableLocomotionModes(MechaConditionSnapshot snap) {
        int modes = availableModesOverride != null ? availableModesOverride.getAsInt()
                : locomotion.isBound() ? locomotion.refresh() : LocomotionMode.WALK.bit();
        if (availableModesOverride == null && locomotion.isBound() && snap.inWater()
                && !creativeFlight && !locomotion.hasUnderwaterHoverLift()) {
            modes &= ~LocomotionMode.HOVER.bit();
        }
        if (flight == null || snap.inWater() || snap.isDead()) modes &= ~LocomotionMode.FLIGHT.bit();
        return creativeFlight ? modes | LocomotionMode.HOVER.bit() : modes;
    }

    /**
     * 帧逻辑推进（不含控制器的物理步）。
     * <p>
     * 包内可见以便单元测试在不触碰 jme3 native（sweepTest 等）的前提下验证接线：
     * 事件 latch → 变量汇入 → 朝向写入 → 状态机推进 → 输入转发 → 状态变化日志。
     *
     * @param dt 物理步长 (s)
     */
    void frameLogic(float dt) {
        // —— 帧首：原子取走主线程投递的事件批 ——
        var batch = pendingEventBuffer.getAndUpdate(EventBatch::drained);
        pendingEvents = batch.events();
        pendingDodge = batch.dodgeWorld();
        var snap = batch.conditionSnapshot();

        // —— 1. 汇入快照与步进前的控制器状态 ——
        float safeDt = Math.max(dt, 1.0e-6f);
        int available = refreshAvailableLocomotionModes(snap);
        variables.set(LOCOMOTION_MODES, available);
        if (locomotion.isBound()) {
            variables.set(WALK_GEARS, locomotion.gaitMask(LocomotionMode.WALK));
            variables.set(DRIVE_GEARS, locomotion.gaitMask(LocomotionMode.DRIVE));
        }
        // 活跃姿态先消费步态意图，动力学与方向投影交由本步选中的模式。
        var previous = getCurrentLocomotionMode();
        boolean mobile = previous.availableIn(available);
        if (locomotion.isBound()) body.samplePushOff(locomotion, previous);
        writeStateInputs(mobile, snap);

        // —— 2. 事件广播到当前活跃状态树 ——
        if (!snap.isDead()) {
            broadcastPendingEvents();
            if (batch.sprintStarted() && snap.moveWorld().present() && !snap.tryWalk() && variables.get(ENERGY) > 0f) {
                logicStateMachine.broadcastEvent("sprint");
            }
            if (batch.walkStarted() && variables.get(TRY_WALK)) logicStateMachine.broadcastEvent("walk");
        }

        // —— 3. 推进整棵状态树，并由逻辑机合并最终输入许可 ——
        logicStateMachine.progress(safeDt);

        updateOperatorMode(snap);

        // —— 3b. 逻辑层产出回写到控制器（速度倍率、闪避）——
        // 必须在 progress 之后：本步产出的 gait / posture 才是本帧要生效的值
        applyLogicOutput();

        // —— 4. 按旁路/反向模式转发输入到控制器 ——
        if (!previous.isGroundMode() && getCurrentLocomotionMode().isGroundMode()) {
            waitForJumpRelease = snap.jumpPressed();
            waitForCrouchRelease = snap.tryCrouch();
        }
        var mode = getCurrentLocomotionMode();
        var move = snap.moveWorld();
        var heading = snap.facingWorld().present() ? snap.facingWorld() : move;
        if (mode == LocomotionMode.HOVER || mode == LocomotionMode.SLIDE) {
            boolean continuous = mode.availableIn(available) && !snap.isDead() && getCurrentGait() != Gait.DODGE;
            if (previous != mode || !continuous) {
                movement.reset();
                facing.reset();
            }
            if (continuous) {
                move = movement.step(move, safeDt);
                heading = facing.step(heading, safeDt);
            }
        }
        forwardInput(snap, move);
        if (mode == LocomotionMode.FLIGHT) {
            manualDrive = vehicleSteering = turningForInteraction = false;
            headRotation = REST_HEAD;
            var root = locomotion.reference();
            if (root != null) body.setBodyYaw(referenceYaw((float) Math.toDegrees(body.getCurrentYaw())));
            if (flight != null && root != null && !resetPresentation && !snap.isDead() && canMove()) {
                variables.set(FLIGHT_INPUT, flight.plan(root.body, locomotion.motion, snap, safeDt));
            } else {
                resetFlightInput();
            }
        } else if (mode == LocomotionMode.DRIVE) {
            applyDriveFacing(snap);
        } else {
            manualDrive = vehicleSteering = false;
            applyFacing(snap, heading);
        }

        if (previous == LocomotionMode.FLIGHT && mode != LocomotionMode.FLIGHT) resetFlightInput();
        if (mode != previous) writeMovementAxes(snap);
        // —— 状态变化日志 ——
        logStateChanges();
    }

    /** 物理线程释放飞行姿态伺服，同时清空本步动画舵量。 */
    private void resetFlightInput() {
        if (flight != null) flight.reset();
        variables.set(FLIGHT_INPUT, REST_HEAD);
    }

    /**
     * 操作模式由权威端独占写入：死亡、骑乘或失去操作权时回到探索模式，其余情况下响应切换事件。
     * 布娃娃姿态与控制器暂时失能都保持当前模式。操作模式与姿态、步态、运动模式互相独立。
     */
    private void updateOperatorMode(MechaConditionSnapshot snap) {
        OperatorMode current = variables.get(OPERATOR_MODE);
        OperatorMode next = current;
        Posture posture = variables.get(POSTURE);
        if (snap.isDead() || posture == Posture.RIDING
                || pendingEvents.contains(MechaEvent.EXIT_OPERATOR_MODE)) {
            next = OperatorMode.EXPLORE;
        } else if (pendingEvents.contains(MechaEvent.TOGGLE_OPERATOR_MODE)) {
            next = current.toggle();
        }
        if (next != current) variables.set(OPERATOR_MODE, next);
    }

    /** 姿态修正缩放连续控制力，闪避冲量只在状态进入时投递一次，二者独立。 */
    private void applyLogicOutput() {
        // —— ① 姿态控制力修正 ——
        Float speedMod = variables.get(MOVE_SPEED_MODIFIER);
        body.setMoveSpeedModifier(speedMod == null ? 1.0f : speedMod);

        // 站高随关节动画的目标姿态改变，圆柱查询形状本身保持不变。
        // 只在「刚进入 dodge」的那一物理步投递一次：dodgingLastFrame 记录上一步是否在闪避，
        // 因此同一次闪避不会逐步重复投递，而 dodge 退出后再次进入又会投递一次。
        Gait gait = variables.get(GAIT);
        boolean dodgingNow = gait == Gait.DODGE;
        if (!dodgingNow) variables.set(DODGE_DIRECTION, DodgeDirection.NONE);
        if (dodgingNow && !dodgingLastFrame && getCurrentLocomotionMode().availableIn(variables.get(LOCOMOTION_MODES))) {
            var dir = resolveDodgeDirection();
            if (dir.present()) {
                float yaw = referenceYaw((float) Math.toDegrees(body.getCurrentYaw()));
                variables.set(DODGE_DIRECTION, DodgeDirection.relativeTo(dir, yaw));
                body.requestDodgeImpulse(dir);
            }
        }
        dodgingLastFrame = dodgingNow;
    }

    /** @return 当前事件批冻结的世界闪避方向，未获准的请求随批次失效 */
    private WorldDirection resolveDodgeDirection() {
        return pendingDodge;
    }

    /**
     * 物理线程发布本步移动、起跳、空中推进和缓降请求。手动驾驶时纯转向不会触发前进步态。
     * @param mobile 是否具有可用运动模式
     * @param snap 本物理步的连续输入
     */
    private void writeStateInputs(boolean mobile, MechaConditionSnapshot snap) {
        var move = snap.moveWorld();
        // 同一物理步可能交接模式，保留原始方向与行驶时的纯转向判据。
        writeMovementAxes(snap);
        variables.set(HAS_INPUT, move.present());
        variables.set(DRIVE_STEERING_ONLY, move.present() && snap.facingWorld().present()
                && DriveIntent.manualThrottle(move, snap.facingWorld()) == 0);
        variables.set(TRY_SPRINT, snap.trySprint());
        variables.set(StateVariableKeys.IS_DEAD, snap.isDead());
        boolean hovering = getCurrentLocomotionMode() == LocomotionMode.HOVER;
        variables.set(HOVER_LANDED, hovering && snap.tryCrouch() && !snap.jumpPressed() && body.isSupported());
        if (!snap.tryCrouch()) waitForCrouchRelease = false;
        else if (body.isOnGround() && variables.get(IS_AIRBORNE) && variables.get(TRY_CROUCH)) {
            // 空中按住下降穿过接地边沿时，下一次按下才是下蹲。
            waitForCrouchRelease = true;
        }
        boolean groundMode = getCurrentLocomotionMode().isGroundMode();
        variables.set(TRY_WALK, groundMode && snap.tryWalk());
        variables.set(IN_WATER, snap.inWater());
        variables.set(TRY_CROUCH, groundMode && !waitForCrouchRelease && snap.tryCrouch());

        variables.set(StateVariableKeys.ON_GROUND, body.isOnGround());
        variables.set(HAS_JUMP_IMPULSE, body.pushOff.jumpImpulse > 0f);
        variables.set(COYOTE_JUMP_AVAILABLE, body.isCoyoteJumpAvailable());
        // 直接读取整机质心速度（m/s），其中包含上一步的蹬地冲量。
        body.getHorizontalVelocity(stateVelocity);
        float horizontalSpeed = (float) Math.sqrt(
                stateVelocity.x * stateVelocity.x + stateVelocity.z * stateVelocity.z);
        variables.set(StateVariableKeys.SPEED, horizontalSpeed);
        // 模式切换发生在步态图推进期间，切回步行的第一步也要能读取超速判据。
        variables.set(WALK_OVERSPEED, GaitSubGraphs.walkOverspeed(horizontalSpeed * body.getWalkPathScale(),
                locomotion.walkSpeedLimit(), variables.get(WALK_OVERSPEED)));
        // 落地限位已经消掉入射速度，逻辑层需要看到接触前的相对速度来判断硬直。
        variables.set(StateVariableKeys.VERTICAL_SPEED, body.getLandingSpeed() > 0f ? -body.getLandingSpeed() : stateVelocity.y);
        boolean released = !snap.jumpPressed() || pendingEvents.contains(MechaEvent.JUMP_RELEASE);
        if (released) waitForJumpRelease = false;
        variables.set(KCC_JUMP_BOOSTING, body.isBoosting() && !released);
        boolean airborne = groundMode && !snap.isDead() && !snap.inWater()
                && !body.isOnGround() && !variables.get(KCC_JUMP_BOOSTING) && hasThrusters();
        int available = variables.get(LOCOMOTION_MODES);
        variables.set(AIR_BOOST_REQUEST, airborne && snap.jumpPressed() && !waitForJumpRelease
                ? body.thrusters.liftModes(Vertical.AIR_BOOST) & available : 0);
        // 从悬浮或飞行切回地面驱动时，按住的下降键在空中可继续缓降，落地才需要松键。
        variables.set(DESCENT_ASSIST_REQUEST, airborne && !snap.jumpPressed() && snap.tryCrouch()
                ? body.thrusters.liftModes(Vertical.DESCENT_ASSIST) & available : 0);

        variables.set(EVENT_DODGE, mobile && getCurrentLocomotionMode() != LocomotionMode.FLIGHT
                && pendingEvents.contains(MechaEvent.DODGE)
                && (hasThrusters() ? body.thrusters.canRequest(body.canDodge()) : body.canDodge()));
        variables.set(EVENT_TOGGLE_PRONE, pendingEvents.contains(MechaEvent.TOGGLE_PRONE));
        variables.set(EVENT_TOGGLE_DRIVE, pendingEvents.contains(MechaEvent.TOGGLE_DRIVE));
        variables.set(EVENT_TOGGLE_FLIGHT, pendingEvents.contains(MechaEvent.TOGGLE_FLIGHT));
        variables.set(EVENT_TOGGLE_FLY, pendingEvents.contains(MechaEvent.TOGGLE_FLY));
    }

    /**
     * 物理线程在判定条件前写入驾驶轴。交接时按目标模式重算，供喷口授权读取。
     * @param snap 本物理步的驾驶输入
     */
    private void writeMovementAxes(MechaConditionSnapshot snap) {
        var move = snap.moveWorld();
        var mode = getCurrentLocomotionMode();
        if (mode == LocomotionMode.FLIGHT) {
            variables.set(StateVariableKeys.INPUT_FORWARD, snap.flightThrottle());
            variables.set(StateVariableKeys.INPUT_STRAFE, -snap.flightStrafe());
            return;
        }
        double yaw = mode == LocomotionMode.DRIVE
                ? Math.toRadians((snap.facingWorld().present() ? snap.facingWorld() : move).yawDegrees())
                : body.getCurrentYaw();
        double sin = Math.sin(yaw), cos = Math.cos(yaw);
        variables.set(StateVariableKeys.INPUT_FORWARD, (float) (move.z() * cos - move.x() * sin));
        variables.set(StateVariableKeys.INPUT_STRAFE, (float) (move.x() * cos + move.z() * sin));
    }

    /**
     * 广播逻辑层事件。死亡时忽略普通输入事件，让 ragdoll 自动转移拥有绝对优先级。
     */
    private void broadcastPendingEvents() {
        for (MechaEvent event : pendingEvents) {
            String eventType = switch (event) {
                case TOGGLE_PRONE -> "prone";
                case DODGE -> variables.get(EVENT_DODGE) ? "dodge" : null;
                case STUN -> "stun";
                case MOUNT -> "mount";
                case DISMOUNT -> "dismount";
                default -> null;
            };
            if (eventType != null) {
                logicStateMachine.broadcastEvent(eventType);
            }
        }
    }

    // ==========================================
    // 朝向与输入转发（私有）
    // ==========================================

    /** 根刚体的水平朝向（度），扣除动画自身的倾斜与扭身。无有效根时使用控制器朝向。 */
    private float referenceYaw(float held) {
        var root = locomotion.reference();
        float actual = held;
        if (root != null) {
            root.body.getPhysicsRotation(wheelRotation);
            var local = rootPose.sample(root).getRotation();
            wheelRotation.multLocal(local.inverse());
            MyQuaternion.rotate(wheelRotation, Vector3f.UNIT_Z, wheelForward).negateLocal();
            if (Math.hypot(wheelForward.x, wheelForward.z) > 1e-5) {
                actual = (float) Math.toDegrees(Math.atan2(-wheelForward.x, wheelForward.z));
            }
        }
        return actual;
    }

    /**
     * 物理线程按本步输入选择轮足行驶方向。方向驾驶精瞄时允许倒车，松键时保持实际车头。
     * @param snap 本步输入，带朝向参考轴时按手动驾驶解码
     */
    private void applyDriveFacing(MechaConditionSnapshot snap) {
        turningForInteraction = false;
        float held = (float) Math.toDegrees(body.getCurrentYaw());
        float actual = referenceYaw(held);
        double radians = Math.toRadians(actual);
        wheelForward.set((float) -Math.sin(radians), 0, (float) Math.cos(radians));
        boolean manual = snap.facingWorld().present();
        wheelControlEnabled = !snap.isDead() && acceptsHorizontalInput();
        var move = wheelControlEnabled ? snap.moveWorld() : WorldDirection.NONE;
        // 持枪姿态在物理步后段更新，驾驶按当前输入和已生效的战斗模式判定。
        boolean aimed = !manual && move.present() && snap.aiming() && variables.get(OPERATOR_MODE) == OperatorMode.COMBAT;
        var intent = aimed
                ? DriveIntent.directional(move, actual, held, snap.driveLongitudinal())
                : DriveIntent.resolve(move, snap.facingWorld(), actual, held, vehicleSteering || manual && !manualDrive,
                        attr.locomotion().drive().steeringSpeedAt(body.getHSpeed()));
        manualDrive = manual;
        vehicleSteering = aimed || intent.steering();
        wheelThrottle = intent.throttle();
        body.setBodyYaw(intent.yaw());
        headRotation = snap.isDead() ? REST_HEAD : solveHead(actual, snap.lookWorld(), snap.glanceWorld());
    }

    /**
     * 物理线程按本步机体朝向驱动根伺服，静止或死亡时保留末次朝向。
     * @param snap 本步原始输入，瞄准与交互使用即时视线
     * @param heading 处理后的显式朝向或移动方向，零表示没有指定方向
     */
    private void applyFacing(MechaConditionSnapshot snap, WorldDirection heading) {
        if (snap.isDead()) {
            turningForInteraction = false;
            headRotation = REST_HEAD;
            return;
        }
        float yaw = heading.present() ? heading.yawDegrees() : (float) Math.toDegrees(body.getCurrentYaw());
        Vec3 look = snap.lookWorld();
        // 仅水平超限触发协助。持续交互时锁住这一次转身，避免移动方向在相邻物理步抢回控制权。
        turningForInteraction = snap.interacting() && !snap.facingWorld().present()
                && (turningForInteraction || Math.abs(relativeYaw(look, yaw)) > FOLLOW_YAW);
        if (turningForInteraction && look.horizontalDistanceSqr() > 1e-8) yaw += relativeYaw(look, yaw);
        if (heading.present() || turningForInteraction) body.setBodyYaw(yaw);
        headRotation = solveHead(yaw, look, snap.interacting() ? Vec3.ZERO : snap.glanceWorld());
    }

    /** @return 控制源最新指定的世界观察单位方向，未指定时为零，独立于颈部偏转限制 */
    public Vec3 getLookWorld() {
        return getConditionSnapshot().lookWorld();
    }

    /** @param rotation 服务端下发的相对头部角（度），客户端主线程发布给物理线程 */
    public void setSyncedHeadRotation(Rotations rotation) {
        if (!hasBody()) headRotation = rotation;
    }

    /**
     * @param direction 世界观察方向，竖直观察时沿用身体偏航
     * @param yaw 身体世界偏航（度）
     * @return 相对身体的最短偏航差（度）
     */
    private static float relativeYaw(Vec3 direction, float yaw) {
        if (direction.horizontalDistanceSqr() < 1e-8) return 0;
        return Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-direction.x, direction.z)) - yaw);
    }

    /**
     * @param yaw 身体世界偏航（度）
     * @param look 眼位到观察目标的世界单位方向，零向量表示回正
     * @param glance 自由回望时可选的世界单位方向，零向量表示禁用
     * @return 动画使用的相对头部角度，独立于观察射线及物理关节的实际角度
     */
    static Rotations solveHead(float yaw, Vec3 look, Vec3 glance) {
        if (look.lengthSqr() == 0) return REST_HEAD;
        float relative = relativeYaw(look, yaw);
        float angle = Math.abs(relative);
        // 侧后方先回正，再渐入回望。权重只取偏航差的绝对值，跨过正后方也不会翻转。
        float weight = 1 - fade(angle, FOLLOW_YAW, RETURN_YAW);
        if (angle > GLANCE_START && glance.lengthSqr() > 0) {
            look = glance;
            relative = relativeYaw(look, yaw);
            weight = fade(angle, GLANCE_START, GLANCE_FULL) * (1 - fade(Math.abs(relative), FOLLOW_YAW, RETURN_YAW));
        }
        if (weight == 0) return REST_HEAD;
        float pitch = (float) Math.toDegrees(Math.atan2(-look.y, look.horizontalDistance()));
        return new Rotations(Mth.clamp(pitch, -45, 50) * weight, relative * weight, 0);
    }

    /**
     * 把眼位观察方向换算为相对机体的原始观察目标角，不做 YSM 的 ±85° 偏航限幅。
     * 偏航取世界观察偏航相对机体偏航的最短角并向左为正，俯仰向上为正；
     * 二者均未套用只转头的回退衰减。偏航范围为 (-180, 180]，俯仰范围为 [-90, 90]；
     * 零向量或近零向量返回零角，竖直观察的水平偏航取 0。
     *
     * @param bodyYawDegrees 机体基准世界偏航（度）
     * @param look 从眼位指向观察目标的世界方向，零向量表示没有观察输入
     * @return X 为俯仰（上正）、Y 为相对偏航（左正）、Z 为 0 的角度
     */
    static Rotations solveLook(float bodyYawDegrees, Vec3 look) {
        return solveLook(bodyYawDegrees, look, 0f);
    }

    /** 物理线程在视线与竖直轴重合时用指定的相对偏航角（度）维持水平姿态。 */
    private static Rotations solveLook(float bodyYawDegrees, Vec3 look, float verticalYaw) {
        if (look == null || !(look.lengthSqr() > 1e-8)) return REST_HEAD;
        double horizontal = look.horizontalDistance();
        float pitch = -(float) Math.toDegrees(Math.atan2(-look.y, horizontal));
        float yaw = verticalYaw;
        if (horizontal > 1e-8) {
            float lookYaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
            float relative = Mth.wrapDegrees(lookYaw - bodyYawDegrees);
            yaw = -relative;
        }
        return new Rotations(pitch, yaw, 0f);
    }

    /** @param angle 偏航差绝对值（度）
     * @param start 过渡起点（度）
     * @param end 过渡终点（度）
     * @return 两端斜率为零的混合权重
     */
    private static float fade(float angle, float start, float end) {
        float t = Mth.clamp((angle - start) / (end - start), 0, 1);
        return t * t * (3 - 2 * t);
    }

    /** 旁路允许跳过动作许可，驱动部件与冲刺条件仍决定有无可用档位。 */
    private boolean acceptsHorizontalInput() {
        return bypassObservation ? GaitSubGraphs.requestedGear(variables) != Gait.IDLE : canMove();
    }

    /**
     * 物理线程按运动许可传递世界移动意图，跳跃松键从单帧事件批取出。
     * @param snap 本步的原始输入
     * @param move 本步物理移动方向，零表示松键
     */
    private void forwardInput(MechaConditionSnapshot snap, WorldDirection move) {
        boolean jumpRelease = pendingEvents.contains(MechaEvent.JUMP_RELEASE);

        if (!getCurrentLocomotionMode().availableIn(variables.get(LOCOMOTION_MODES))) {
            body.setMoveIntent(WorldDirection.NONE);
            body.setJumpInput(false, body.isBoosting());
            return;
        }
        if (getCurrentLocomotionMode() == LocomotionMode.FLIGHT) {
            body.setMoveIntent(acceptsHorizontalInput() ? move : WorldDirection.NONE);
            body.setJumpInput(false, false);
            body.cancelBoost();
            return;
        }
        if (getCurrentLocomotionMode() == LocomotionMode.HOVER) {
            boolean enabled = !snap.isDead() && (bypassObservation || canMove());
            body.setMoveIntent(enabled ? move : WorldDirection.NONE);
            // 在支撑面开启悬浮时主动起飞，离地后按升降键控制。
            boolean rise = snap.jumpPressed() || (body.isSupported() && !snap.tryCrouch());
            body.setHoverInput(enabled && rise, enabled && snap.tryCrouch(),
                    enabled && snap.trySprint());
            return;
        }
        body.setMoveIntent(acceptsHorizontalInput() ? move : WorldDirection.NONE);
        // 两次物理采样之间完成的轻点只给首步冲量。离地后 CAN_JUMP 关闭，按住仍可维持助推。
        boolean tap = pendingEvents.contains(MechaEvent.JUMP_PRESS) && !snap.jumpPressed();
        boolean jumpHeld = !waitForJumpRelease && (snap.jumpPressed() || tap)
                && (bypassObservation || variables.get(CAN_JUMP) || body.isBoosting());
        body.setJumpInput(jumpHeld, tap || (jumpRelease && (bypassObservation || body.isBoosting())));
    }

    /**
     * 把本步的驱动输入交给控制器：有效驱动源 + 按当前档位递推的权重。
     *
     * <p>步行按连通腿汇总，轮履在足底承重时按有动力的轮组分配牵引。两种模式共享档位响应，
     * 全部失效后清空权重，下次从零开始建立出力。重力、碰撞与推进器不经过这层低通。
     *
     * @param dt 物理步长（s）
     */
    private void pushDriveInput(float dt, MechaConditionSnapshot snap) {
        var mode = getCurrentLocomotionMode();
        if (mode == LocomotionMode.SLIDE || mode == LocomotionMode.FLIGHT || !mode.availableIn(variables.get(LOCOMOTION_MODES))) {
            driveWeights = null;
            body.clearDriveInput();
            return;
        }
        boolean inWater = snap.inWater() || variables.get(POSTURE) == Posture.WATER;
        if (mode == LocomotionMode.HOVER) {
            var hoverParts = locomotion.hoverParts();
            if (!creativeFlight && hoverParts.isEmpty()) {
                driveWeights = null;
                body.clearDriveInput();
                return;
            }
            if (driveWeights == null) {
                driveWeights = GearResponse.zeroWeights();
            }
            int target = snap.trySprint() ? 2 : (snap.tryWalk() ? 0 : 1);
            driveWeights = GearResponse.step(driveWeights,
                    GearResponse.alpha(dt, MechaWalkingAttr.RESPONSE_TAU), target);
            body.setHoverDriveInput(hoverParts, driveWeights, locomotion.maxHoverProbeRange(), creativeFlight, inWater);
            return;
        }
        if (mode == LocomotionMode.SKIM) {
            var skimParts = locomotion.skimParts();
            if (skimParts.isEmpty()) {
                driveWeights = null;
                body.clearDriveInput();
                return;
            }
            if (driveWeights == null) {
                driveWeights = GearResponse.zeroWeights();
            }
            int target = GearResponse.GEARS.indexOf(getCurrentGait());
            if (target >= 0) {
                driveWeights = GearResponse.step(driveWeights,
                        GearResponse.alpha(dt, MechaWalkingAttr.RESPONSE_TAU), target);
            }
            boolean crouching = variables.get(POSTURE) == Posture.CROUCH || body.isOnGround() && variables.get(TRY_CROUCH);
            body.setSkimInput(skimParts, driveWeights, crouching, locomotion.maxSkimHeight(),
                    locomotion.hasSkimOverWater(), inWater, locomotion.hasUnderwaterSkimLift());
            return;
        }
        boolean driving = mode == LocomotionMode.DRIVE;
        List<LegDriveAttr> attrs = locomotion.walkingLegs();
        int mask = GaitSubGraphs.gearMask(variables);
        if (mask == 0 || !driving && attrs.isEmpty()) {
            driveWeights = null;
            body.clearDriveInput();
            return;
        }
        if (driveWeights == null) {
            driveWeights = GearResponse.zeroWeights();
        } else {
            // 支撑腿变化和切换模式都可能收窄档位。施力和足迹预测共用筛选后的权重。
            GearResponse.retainGears(driveWeights, mask);
        }
        var gait = GaitSubGraphs.driveGear(variables);
        int target = (mask & gait.bit()) != 0 ? GearResponse.GEARS.indexOf(gait) : -1;
        if (target >= 0) {
            driveWeights = GearResponse.step(driveWeights,
                    GearResponse.alpha(dt, MechaWalkingAttr.RESPONSE_TAU), target);
        }
        if (driving) {
            body.setWheelInput(locomotion, wheelForward, wheelThrottle, wheelControlEnabled, driveWeights);
        } else {
            body.setDriveInput(attrs, driveWeights);
        }
    }

    // ==========================================
    // 事件分发到本地状态机（私有）
    // ==========================================

    /**
     * 将 pendingEvents 中的事件分发给对应 SubPart 的本地 AnimStateMachine。
     * <p>
     * 事件映射：
     * <ul>
     *   <li>USE_ITEM → 主手 SubPart 的 "use" 状态机 triggerEvent("use")</li>
     *   <li>HURT → 全体 SubPart triggerEvent("hurt")</li>
     *   <li>MOUNT/DISMOUNT → passenger 中央状态机处理</li>
     * </ul>
     */
    private void dispatchEventsToLocalMachines() {
        // TODO:
        // for (MechaEvent event : pendingEvents) {
        //     switch (event) {
        //         case HURT:
        //             // for allAnimatables:
        //             //     target.animController.stateMachines["hit"].triggerEvent("hurt")
        //             break;
        //         // ...
        //     }
        // }
    }

    // ==========================================
    // 调试日志
    // ==========================================

    private void logStateChanges() {
        if (!debugLog) return;
        Posture posture = variables.get(POSTURE);
        Gait gait = variables.get(GAIT);
        Vertical vertical = variables.get(VERTICAL);
        if (posture == lastLoggedPosture && gait == lastLoggedGait && vertical == lastLoggedVertical) {
            return;
        }
        lastLoggedPosture = posture;
        lastLoggedGait = gait;
        lastLoggedVertical = vertical;
        MechaConditionSnapshot snap = getConditionSnapshot();
        ARMS.LOGGER.info("[MechaCtrl] posture={} gait={} vertical={} | input=({}, {}) sprint={} jump={} "
                        + "| ground={} hSpeed={} vSpeed={}",
                posture.molangName(), gait.molangName(), vertical.molangName(),
                snap.moveWorld().x(), snap.moveWorld().z(), snap.trySprint(), snap.jumpPressed(),
                body.isOnGround(), variables.get(StateVariableKeys.SPEED),
                variables.get(StateVariableKeys.VERTICAL_SPEED));
    }
    // ==========================================
    // 查询 API
    // ==========================================

    /**
     * 当前合并后的水平移动许可。
     * <p>
     * 仅权威侧有逻辑树；客户端返回 {@code false}。这条许可只服务权威侧的门控，客户端不消费它。
     */
    public boolean canMove() {
        return logicStateMachine != null && logicStateMachine.canMove();
    }

    /** 当前合并后的开始跳跃许可。同 {@link #canMove()}，客户端没有逻辑树时返回 {@code false}。 */
    public boolean canJump() {
        return logicStateMachine != null && logicStateMachine.canJump();
    }

    /** 本帧是否有待处理事件（物理线程帧内视图）。 */
    public boolean hasPendingEvent(MechaEvent event) {
        return pendingEvents.contains(event);
    }

    /**
     * 自主移动时的姿态控制力修正，闪避保留进入前的值，其余非驱动状态为零。
     * <p>
     * 读取注意：变量容器由物理线程写、本方法可能被主线程调用（调试与自检），因此读到的是
     * 最近一次物理步的结果。这是只读诊断用途，不要在物理决策中依赖它。
     *
     * @return 修正系数；变量容器尚无该键时返回 1.0（中性值）
     */
    public float getMoveSpeedModifier() {
        Float value = variables.get(MOVE_SPEED_MODIFIER);
        return value == null ? 1.0f : value;
    }

    /**
     * 逻辑层本帧的姿态。同 {@link #getMoveSpeedModifier()} 的读取注意。
     * <p>
     * 权威侧是逻辑树的本步产出；客户端是下行通道写入的值，两者默认值都是键自带的默认值
     * （POSTURE 默认 STAND、GAIT 默认 IDLE）。
     */
    public Posture getCurrentPosture() {
        return variables.get(POSTURE);
    }

    /** 逻辑层本帧的水平移动模式。语义与空值行为同 {@link #getCurrentPosture()}。 */
    public Gait getCurrentGait() {
        return variables.get(GAIT);
    }

    /** 物理线程读取本步的持续持枪姿态，和表现图在同一步切换。 */
    public CombatPose getCurrentCombatPose() {
        return variables.get(COMBAT_POSE);
    }

    /** 物理线程读取本步生效的运动模式。 */
    public LocomotionMode getCurrentLocomotionMode() {
        return variables.get(LOCOMOTION_MODE);
    }

    /**
     * 逻辑层状态的不可变快照 —— 物理线程 → 主线程的跨线程出口。
     * <p>
     * 这些逻辑项住在 {@link StateVariableContainer}（物理线程独占），主线程不得读写该容器。
     * 本 record 与 {@link MechaConditionSnapshot} 是同一模式
     * （不可变 record + volatile 引用），方向相反：本类是物理线程发布、主线程读取。
     * <p>
     * 唯一的消费者是同步写包路径——主线程据它填 `DATA_POSTURE` / `DATA_GAIT` /
     * `DATA_VERTICAL` / `DATA_ENERGY`、运动模式、腾空确认和闪避方向字段。
     * <b>同一 record 在下行通道上方向相反。</b> 权威侧方向是产出：容器由逻辑树写、快照由
     * {@link #snapshotLogicState()} 读出，供主线程写同步数据。客户端方向是输入：主线程从同步数据
     * 读出字段、组装成同一个 record 后经 {@link #applySyncedLogicState(LogicStateSnapshot)}
     * 发布，物理线程在帧首把它写回容器。客户端因此不读本快照，也不从容器反推状态。
     * <p>
     * 它不属于网络协议类型，因此与 {@code MechaConditionSnapshot} 同放在
     * {@code common/control/} 下，作为 {@link MechaControl} 的嵌套类型。
     *
     * @param posture  当前姿态
     * @param gait     当前水平移动模式
     * @param vertical 当前垂直模式
     * @param energy   当前能量值
     * @param locomotionMode 当前运动模式
     * @param availableModes 整机可用模式位，零表示失去主动移动能力
     * @param airConfirmed 已确认腾空
     * @param dodgeDirection 闪避生效时冻结的机体相对方向
     * @param operatorMode 当前操作模式
     * @param combatPose 当前持续持枪姿态
     * @param hoverDeployment 空中机构展开比例，范围 [0,1]
     * @param flightInput 飞行俯仰、偏航、滚转控制量，各轴范围 [-1,1]
     */
    public record LogicStateSnapshot(
            Posture posture,
            Gait gait,
            Vertical vertical,
            float energy,
            LocomotionMode locomotionMode,
            int availableModes,
            boolean airConfirmed,
            DodgeDirection dodgeDirection,
            OperatorMode operatorMode,
            CombatPose combatPose,
            float hoverDeployment,
            Rotations flightInput
    ) {
        /** 主线程或物理线程创建无飞行舵量的状态样本，展开进度取值范围为 [0,1]。 */
        public LogicStateSnapshot(Posture posture, Gait gait, Vertical vertical, float energy,
                                  LocomotionMode locomotionMode, int availableModes, boolean airConfirmed,
                                  DodgeDirection dodgeDirection, OperatorMode operatorMode, CombatPose combatPose,
                                  float hoverDeployment) {
            this(posture, gait, vertical, energy, locomotionMode, availableModes, airConfirmed,
                    dodgeDirection, operatorMode, combatPose, hoverDeployment, REST_HEAD);
        }

        public LogicStateSnapshot(Posture posture, Gait gait, Vertical vertical, float energy,
                                  LocomotionMode locomotionMode, int availableModes, boolean airConfirmed,
                                  DodgeDirection dodgeDirection, OperatorMode operatorMode, CombatPose combatPose) {
            this(posture, gait, vertical, energy, locomotionMode, availableModes, airConfirmed,
                    dodgeDirection, operatorMode, combatPose, 0f);
        }

        public LogicStateSnapshot(Posture posture, Gait gait, Vertical vertical, float energy,
                                  LocomotionMode locomotionMode, int availableModes, boolean airConfirmed,
                                  DodgeDirection dodgeDirection, OperatorMode operatorMode) {
            this(posture, gait, vertical, energy, locomotionMode, availableModes, airConfirmed,
                    dodgeDirection, operatorMode, CombatPose.READY);
        }

        public LogicStateSnapshot(Posture posture, Gait gait, Vertical vertical, float energy,
                                  LocomotionMode locomotionMode, int availableModes, boolean airConfirmed,
                                  DodgeDirection dodgeDirection) {
            this(posture, gait, vertical, energy, locomotionMode, availableModes, airConfirmed,
                    dodgeDirection, OperatorMode.EXPLORE);
        }

        public LogicStateSnapshot(Posture posture, Gait gait, Vertical vertical, float energy,
                                  LocomotionMode locomotionMode, int availableModes, boolean airConfirmed) {
            this(posture, gait, vertical, energy, locomotionMode, availableModes, airConfirmed,
                    DodgeDirection.NONE, OperatorMode.EXPLORE);
        }

        public LogicStateSnapshot(Posture posture, Gait gait, Vertical vertical, float energy,
                                  LocomotionMode locomotionMode, int availableModes) {
            this(posture, gait, vertical, energy, locomotionMode, availableModes, posture == Posture.AIR,
                    DodgeDirection.NONE, OperatorMode.EXPLORE);
        }
    }

    /**
     * 在物理线程读取状态变量容器，构造一份不可变的 {@link LogicStateSnapshot}。
     * <p>
     * 只允许在物理线程（即 {@code onPhysicsStep} / {@link #frameLogic(float)} 的调用线程）内调用：
     * 读取的 {@code variables} 是物理线程独占的可变容器。
     *
     * @return 本时刻的逻辑层状态副本
     */
    public LogicStateSnapshot snapshotLogicState() {
        return new LogicStateSnapshot(
                variables.get(POSTURE),
                variables.get(GAIT),
                variables.get(VERTICAL),
                variables.get(ENERGY),
                variables.get(LOCOMOTION_MODE),
                variables.get(LOCOMOTION_MODES), variables.get(AIR_CONFIRMED), variables.get(DODGE_DIRECTION),
                variables.get(OPERATOR_MODE), variables.get(COMBAT_POSE), variables.get(HOVER_DEPLOYMENT),
                variables.get(FLIGHT_INPUT));
    }

    /** 当前逻辑树与表现图的状态名快照，仅供物理线程调试采样。 */
    public Map<String, String> snapshotMachineStates() {
        Map<String, String> states = new LinkedHashMap<>();
        if (logicStateMachine != null) states.putAll(logicStateMachine.snapshotStates());
        states.putAll(presentation.snapshotStates());
        return states;
    }

    /**
     * 与 {@link #snapshotLogicState()} 相同，但各项与 {@code previous} 全同时**原样返回
     * {@code previous}**、不新建对象。
     * <p>
     * 给物理线程用来发布逻辑状态：逻辑层每个物理子步推进一次，而主线程每 tick 才取一次读，
     * 多数子步的各项与上一步相同。读取端（{@code common/ArmsCoreServerEvents.java#syncToClients}）
     * 只取组件值、不比较引用，因此"值相同就沿用旧对象"对它不可见。
     * <p>
     * 每个变量各读一次，因此未变的那些步既不分配、也不比 {@link #snapshotLogicState()} 多读。
     *
     * @param previous 上一次发布的快照
     * @return 任一项变化时是新建的快照，否则就是 {@code previous} 本身
     */
    public LogicStateSnapshot snapshotLogicStateIfChanged(LogicStateSnapshot previous) {
        Posture posture = variables.get(POSTURE);
        Gait gait = variables.get(GAIT);
        Vertical vertical = variables.get(VERTICAL);
        float energy = variables.get(ENERGY);
        LocomotionMode mode = variables.get(LOCOMOTION_MODE);
        int available = variables.get(LOCOMOTION_MODES);
        boolean confirmed = variables.get(AIR_CONFIRMED);
        DodgeDirection dodge = variables.get(DODGE_DIRECTION);
        OperatorMode operatorMode = variables.get(OPERATOR_MODE);
        CombatPose combatPose = variables.get(COMBAT_POSE);
        float deployment = variables.get(HOVER_DEPLOYMENT);
        Rotations input = variables.get(FLIGHT_INPUT);
        if (deployment == previous.hoverDeployment() && input.equals(previous.flightInput())
                && mode == previous.locomotionMode() && available == previous.availableModes()
                && confirmed == previous.airConfirmed() && dodge == previous.dodgeDirection()
                && operatorMode == previous.operatorMode() && combatPose == previous.combatPose()
                && posture == previous.posture()
                && gait == previous.gait()
                && vertical == previous.vertical()
                && Float.compare(energy, previous.energy()) == 0) {
            return previous;
        }
        return new LogicStateSnapshot(posture, gait, vertical, energy, mode, available, confirmed, dodge, operatorMode,
                combatPose, deployment, input);
    }
}
