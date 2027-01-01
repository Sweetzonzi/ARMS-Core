package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimGroups;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimLayer;
import cn.solarmoon.spark_core.animation.anim.BlendMode;
import net.minecraft.core.Rotations;
import cn.solarmoon.spark_core.animation.anim.AnimState;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.Loop;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.gas.GameplayTagContainer;
import cn.solarmoon.spark_core.molang.SparkMolangContext;
import cn.solarmoon.spark_core.state_machine.graph.StateMachineGraph;
import cn.solarmoon.spark_core.state_machine.graph.StateNode;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaModelPreset;
import io.github.sweetzonzi.arms_core.common.debug.MechaStateTrace;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import it.unimi.dsi.fastutil.bytes.ByteArrays;
import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import org.jetbrains.annotations.Nullable;

import io.github.sweetzonzi.arms_core.common.control.LocomotionAssembly;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.WalkCycle;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 机娘表现层编排器 —— 常驻并行动画层、姿态和闪避状态机的持有者与推进者。
 * <p>
 * {@link io.github.sweetzonzi.arms_core.common.control.MechaControl#finishPhysicsStep} 在物理线程
 * 推进表现图，条件读取本步已提交的逻辑状态。
 * 装配体构造时通过 {@link #attach(List)} 注入 {@link IAnimatable} 动画目标。
 *
 * <h3>职责</h3>
 * <ol>
 *   <li><b>常驻并行动画层</b>：每个槽位一个独立层，各放一个永不停下的循环实例。这些实例负责只在
 *       {@code pre_parallel*} 里出现的骨骼（表情、挂架、装甲），姿态机的层覆盖不到它们。</li>
 *   <li><b>四台姿态状态机</b>：每台一台 {@link MultiAnimStateMachine}，共用
 *       {@link MechaAnimGroups#LOCOMOTION} 层，靠各自 {@code inactive} 实现互斥。</li>
 *   <li><b>时间推进</b>：部件由 MM 生命周期调用 {@code AnimController#physTick()}，本类推进其余目标。
 *       状态机只负责在各目标上起实例，不负责推进它们的时间与权重
 *       （{@code ../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/animation/state/MultiAnimStateMachine.kt#MultiAnimStateMachine}）。</li>
 *   <li><b>就绪守卫与重建</b>：三个就绪条件到达顺序不保证，且内容包重载会让已入层的实例持有的资源
 *       对象失效，因此入口写成幂等，失效时整体清空并重建。</li>
 * </ol>
 *
 * <h3>线程模型</h3>
 * {@link #attach(List)} 发布一个不可变目标列表。
 * {@link #progress(float)} 由物理线程调用，其余字段都只被物理线程访问。
 *
 * 中央姿态图广播到整机各 Part。每个目标依次查找部件、素体、标准人形动画集中的同名动作。
 * Part 的本地控制器仍由 Machine-Max 的 Part 生命周期推进。
 *
 * @author Sweetzonzi
 */
public final class MechaAnimPresenter {

    private static final List<String> MACHINE_NAMES = List.of("stand", "air", "water", "crouch", "hold_gun", "dodge");

    /** 服务端按实际播放的运动参考根片段取步态，客户端使用随呈现位姿到达的倍率。 */
    private final @Nullable LocomotionAssembly locomotion;
    private final boolean syncedRate;
    private final @Nullable WalkPhases presented;
    private ByteImmutableList phases = ByteImmutableList.of();
    private long poseIndex;
    @Getter
    private float walkRate = 1f;
    /** 沿斜坡/楼梯的 3D 弧长相对水平投影的倍率（1 / cos θ），平地为 1。 */
    private float walkSpeedScale = 1f;
    private Map<String, WalkCycle> sampledCycles = Map.of();
    private @Nullable OAnimation sampledClip;
    private @Nullable WalkCycle sampledCycle;
    private @Nullable AnimInstance activeWalk;
    private List<AnimInstance> walkInstances = List.of();
    private @Nullable WalkPlayback playback;
    private final List<WalkPlayback> fadingWalks = new ArrayList<>();
    private float walkDt;
    private boolean turningInPlace;

    /** 物理线程在部件采样前预检本步是否可能进入稳定 WALK 片段。 */
    public boolean hasActiveWalk() {
        return activeWalk != null && sampledCycle != null;
    }

    /** 物理线程读取根刚体平滑偏航角速度（rad/s，右转为正、左转为负，与 bodyYaw 增向一致）。 */
    public float yawSpeedRadians() {
        return molangContext instanceof MechaMolangContext context
                ? (float) Math.toRadians(context.queryYawSpeed()) : 0f;
    }

    /** 物理线程在部件采样前查询本步是否正在播放原地转向片段，供站立贴地 IK 让出抬脚控制权。 */
    public boolean isTurningInPlace() {
        return turningInPlace;
    }

    /** 混入期间即可读取目标片段，调度时间独立于混合权重。 */
    public @Nullable WalkCycle activeWalkCycle() {
        return activeWalk != null ? sampledCycle : null;
    }

    /** 调试录制按活动实例查询原片。 */
    public String walkClip() {
        if (activeWalk != null) {
            var animations = activeWalk.getHolder().getAnimController().getOriginAnimations().getAnimations();
            for (var entry : animations.entrySet()) if (entry.getValue() == activeWalk.getOrigin()) return entry.getKey();
        }
        return "";
    }

    /** 录制实际播放的共享相位。 */
    public float walkPhase() {
        return activeWalk == null ? Float.NaN : activeWalk.getTypedTime() / activeWalk.getOrigin().getAnimationLength();
    }

    /** 发布本物理步最终绑定的共享轨道与腿部局部取时。 */
    public byte[] packWalkPhases(byte[] reuse) {
        return playback == null || activeWalk == null ? ByteArrays.EMPTY_ARRAY : playback.pack(reuse);
    }

    /** 在调试录制中区分实际采样和收到的右端样本。 */
    public void appendWalkSamples(StringBuilder out) {
        if (!syncedRate || locomotion == null || playback == null) return;
        var hips = locomotion.walkHips();
        if (phases.size() != hips.size() + 1) return;
        out.append("|walk_target=").append(Byte.toUnsignedInt(phases.getByte(0)));
        for (int i = 0; i < hips.size(); i++) {
            out.append("|walk_sample_").append(hips.get(i)).append('=')
                    .append(playback.legPhase(i)).append('/').append(Byte.toUnsignedInt(phases.getByte(i + 1)));
        }
    }

    public void setSyncedWalk(float rate, ByteImmutableList phases, long index) {
        if (!syncedRate) return;
        walkRate = rate;
        this.phases = phases;
        poseIndex = index;
    }

    /** 服务端物理线程写入当前步行沿坡 3D 弧长倍率，使上/下阶步频与实际 3D 步幅一致。 */
    public void setWalkSpeedScale(float scale) {
        walkSpeedScale = Float.isFinite(scale) && scale >= 1f ? scale : 1f;
    }

    /** 四台姿态状态机与逻辑层共用的变量容器 */
    private final StateVariableContainer variables;
    private final MotionTransitions transitions = new MotionTransitions();
    private final WeaponAnimations weapons = new WeaponAnimations();
    private OperatorMode previousMode = OperatorMode.EXPLORE;

    /** 四台姿态状态机与逻辑层共用的标签容器 */
    private final GameplayTagContainer tags;

    /** 注入的动画目标（主线程写、物理线程读） */
    @Getter
    private volatile List<IAnimatable<?>> targets = List.of();

    /** 物理线程持有的目标快照。组成同步可以发布同 UUID 的新部件实例。 */
    private List<IAnimatable<?>> activeTargets = List.of();

    /** 姿态、持枪与闪避状态机，按 {@link MechaPresentationGraphs#all()} 的顺序 */
    private final List<MultiAnimStateMachine> machines = new ArrayList<>(MACHINE_NAMES.size());

    /** Spark 在退出混合时只推进权重。闪避收势需要同步推进关键帧。 */
    private final List<AnimInstance> recovering = new ArrayList<>();

    /** 常驻层实例；与姿态机同寿命，资源失效时一并清空 */
    private final List<AnimInstance> persistentInstances = new ArrayList<>();
    private final List<AnimInstance> deployments = new ArrayList<>();

    /** 建立时观察到的资源对象：每个目标绑定的动画集与模型 */
    private final Map<IAnimatable<?>, ResourceStamp> resourceStamps = new IdentityHashMap<>();

    /** 姿态机持有的标准集引用，资源重载时与部件资源一起检查。 */
    private OAnimationSet humanoidAnimations = OAnimationSet.getEMPTY();

    /** 四台机器共用的 MoLang 上下文；首版的条件与动作都不求值 MoLang，建好备用 */
    private SparkMolangContext<?> molangContext;

    /** 常驻层与四台机器是否已就位 */
    @Getter
    private boolean started;


    public MechaAnimPresenter(StateVariableContainer variables, GameplayTagContainer tags) {
        this(variables, tags, null);
    }

    /**
     * @param variables 逻辑层与表现层共用的变量容器；必须与逻辑状态机是同一个实例，
     *                  否则姿态机的条件读不到逻辑层的产出
     * @param tags 共用标签容器
     * @param locomotion 装配的步态数据源，无装配时传 {@code null}
     */
    public MechaAnimPresenter(StateVariableContainer variables, GameplayTagContainer tags,
                              @Nullable LocomotionAssembly locomotion) {
        this(variables, tags, locomotion, locomotion == null);
    }

    public MechaAnimPresenter(StateVariableContainer variables, GameplayTagContainer tags,
                              @Nullable LocomotionAssembly locomotion, boolean syncedRate) {
        this.syncedRate = syncedRate;
        this.presented = syncedRate ? new WalkPhases() : null;
        this.locomotion = locomotion;
        this.variables = variables;
        this.tags = tags;
    }

    // ==========================================
    // 注入
    // ==========================================

    /**
     * 注入动画目标，幂等。
     * <p>
     * 注入中央动画体（若有）及装配体所有 Part。
     * <p>
     * 空列表无效：它表达的是「还没准备好」，不是一次注入。
     *
     * @param newTargets 动画目标列表
     */
    public void attach(List<IAnimatable<?>> newTargets) {
        if (newTargets == null || newTargets.isEmpty()) return;
        var next = List.copyOf(newTargets);
        var previous = targets;
        if (next.size() == previous.size()) {
            int i = 0;
            while (i < next.size() && next.get(i) == previous.get(i)) i++;
            if (i == next.size()) return;
        }
        for (IAnimatable<?> target : next) {
            if (target.getMolangContext() instanceof MechaMolangContext context) {
                context.attachVariables(variables);
            }
        }
        targets = next;
    }

    // ==========================================
    // 每物理步
    // ==========================================

    /**
     * 每物理步推进一次：就绪守卫 → 资源失效检查 → 惰性建立 → 中央状态机推进。
     * <p>
     * <b>必须按物理子步调用，不能按游戏刻调用。</b> {@code AnimInstance#physTick} 每次只推进
     * {@code speed / tps} 秒，而客户端 {@code tps = 60}、游戏刻是 20 Hz：每游戏刻调用一次会让动画以
     * 三分之一速度播放，并让按秒计时的驻留判据差三倍。
     *
     * @param dt 物理步长 (s)
     */
    public void progress(float dt) {
        progress(dt, List.of(), false);
    }

    public void progress(float dt, List<MotionEvent> events, boolean reset) {
        walkDt = dt > 0f && Float.isFinite(dt) ? dt : 0f;
        if (reset) clearWalk();
        activeWalk = null;
        turningInPlace = false;
        if (!syncedRate) walkRate = 1f;
        List<IAnimatable<?>> current = targets;
        if (current.isEmpty()) return;

        if (activeTargets != current) {
            if (started) stopLayers();
            activeTargets = current;
        }
        for (IAnimatable<?> target : current) {
            if (!isTargetReady(target)) return;
        }
        OAnimationSet standard = OAnimationSet.getOrEmpty(MechaModelPreset.HUMANOID_ANIMATIONS);
        if (started && (standard != humanoidAnimations || resourcesReplaced(current))) {
            stopLayers();
            current.forEach(MechaAnimPresenter::rebuildModel);
            ARMS.LOGGER.info("[ARMS-Core] 动画或模型资源已更新，等待重建表现层");
            return;
        }
        // 目标未就绪的帧不积攒事件。更换资源后直接按当前快照进入持续动作。
        boolean entering = !started;
        transitions.advance(variables, dt, events, reset || entering);
        if (!started) start(current, standard);
        for (int i = 0; i < deployments.size(); i++) {
            var anim = deployments.get(i);
            anim.setTime(anim.getMaxLength() * variables.get(MechaStateVariableKeys.HOVER_DEPLOYMENT));
        }

        syncPartContexts(current);
        OperatorMode mode = variables.get(MechaStateVariableKeys.OPERATOR_MODE);
        for (MultiAnimStateMachine machine : machines) {
            var previous = machine.getCurrentNode();
            TurnInPlace previousTurn = TurnInPlace.NONE;
            TurnInPlace nextTurn = TurnInPlace.NONE;
            if (machine.getStateMachineGraph() == MechaPresentationGraphs.STAND
                    && molangContext instanceof MechaMolangContext context) {
                previousTurn = TurnInPlace.current(machine);
                nextTurn = TurnInPlace.update(machine, context, dt, reset || entering);
                WalkDirection.advance(machine, context, reset);
            }
            machine.progress(dt);
            if (machine.getStateMachineGraph() == MechaPresentationGraphs.STAND) {
                boolean stayed = previous == machine.getCurrentNode();
                if (stayed && TurnInPlace.supportsNode(previous.getName())
                        && (nextTurn != previousTurn || mode != previousMode)) {
                    MechaPlayAnimAction.changeTurn(machine, previousTurn, nextTurn);
                } else if (mode != previousMode && stayed) {
                    MechaPlayAnimAction.refreshGround(machine);
                }
                applyWalkRate(machine);
                applyTurnRate(machine);
            } else if (machine.getStateMachineGraph() == MechaPresentationGraphs.HOLD_GUN) {
                weapons.advance(machine, events, entering || reset, walkDt);
            }
        }
        for (int i = fadingWalks.size() - 1; i >= 0; i--) {
            if (!fadingWalks.get(i).fade(walkDt)) fadingWalks.remove(i);
        }
        if (activeWalk == null) releaseWalk();
        else if (syncedRate) samplePresentedWalk(reset || entering);
        previousMode = mode;
        advanceRecovery(recovering, dt);
        for (IAnimatable<?> target : current) {
            if (!(target instanceof AbstractPart<?>)) target.getAnimController().physTick();
        }
    }

    /** 切档或换向后、Spark 采样前更新本节点实例。保留当前步相，其他层和退场片段各自推进。 */
    private void applyWalkRate(MultiAnimStateMachine stand) {
        String node = stand.getCurrentNode().getName();
        if (!node.equals("creep") && !node.equals("move") && !node.equals("sprint")) {
            return;
        }
        var active = stand.getActiveAnimInstances();
        if (locomotion != null && molangContext instanceof MechaMolangContext context) {
            var root = locomotion.reference();
            var cycles = locomotion.walkCycles();
            if (root != null && (syncedRate || !cycles.isEmpty())) {
                for (int i = 0; i < active.size(); i++) {
                    var anim = active.get(i);
                    if (anim.getHolder() != root.part) continue;
                    if (syncedRate) {
                        if (anim.getOrigin().getAnimationLength() > 0f) {
                            activeWalk = anim;
                            walkInstances = active;
                        }
                        break;
                    }
                    var cycle = resolveCycle(anim, cycles);
                    if (cycle != null) {
                        activeWalk = anim;
                        walkInstances = active;
                        boolean activeMove = !Boolean.TRUE.equals(variables.get(MechaStateVariableKeys.IS_DRIFTING));
                        double speed = context.queryGroundSpeed() * walkSpeedScale;
                        // 没有驱动轨迹时的基础倍率。调度器接管后由 sampleWalk 写入实际采样节奏。
                        walkRate = cycle.playbackRate(speed, activeMove);
                    }
                    break;
                }
            }
        }
        // 同一姿态广播给整机，防止腿、腰和摆臂各自以不同倍率推进。
        for (int i = 0; i < active.size(); i++) active.get(i).setSpeed(walkRate);
    }

    /**
     * 在部件物理采样前写入本步时钟。组映射只在换片或装配重建时绑定。
     * 混合权重由 Spark 推进，独立动作层不参与。
     */
    public void sampleWalk(double clock, float[] seconds, float rate) {
        if (sampledCycle != null) sampleWalk(clock, seconds, rate, sampledCycle.period());
    }

    private void samplePresentedWalk(boolean reset) {
        if (presented == null || locomotion == null || phases.isEmpty() || phases.size() != locomotion.walkHips().size() + 1) {
            releaseWalk();
            return;
        }
        float period = activeWalk.getOrigin().getAnimationLength();
        boolean rebind = reset || playback == null || !playback.matches(walkInstances, presented.seconds);
        if (presented.sample(phases, poseIndex, period, walkDt, rebind)) releaseWalk();
        sampleWalk(presented.shared, presented.seconds, walkRate, period);
    }

    private void sampleWalk(double clock, float[] seconds, float rate, float period) {
        if (locomotion == null || activeWalk == null) return;
        walkRate = rate;
        if (playback != null && playback.matches(walkInstances, seconds)) {
            playback.sample(clock, rate, walkDt);
            return;
        }
        releaseWalk();
        playback = new WalkPlayback(walkInstances, activeWalk, period, seconds, clock, rate,
                anim -> anim.getHolder() instanceof AbstractPart<?> part ? locomotion.walkTrackGroups(part.uuid) : Map.of(),
                anim -> {
                    if (!(anim.getHolder() instanceof AbstractPart<?>)) return false;
                    for (var clip : anim.getHolder().getAnimController().getOriginAnimations().getAnimations().values()) {
                        if (clip == anim.getOrigin()) return true;
                    }
                    return false;
                });
    }

    /** 无有效步态映射时交还实例；淡出中的片段独立推进且静默。 */
    public void releaseWalk() {
        if (playback != null && playback.fade(walkDt)) fadingWalks.add(playback);
        playback = null;
    }

    private void clearWalk() {
        if (playback != null) playback.release(false);
        playback = null;
        for (var fade : fadingWalks) fade.release(false);
        fadingWalks.clear();
    }

    static void bindWalk(AnimInstance anim, Map<String, Integer> groups, float[] seconds, float time) {
        anim.bindTrackTimes(groups, seconds);
        anim.setSelfDriving(true);
        if (time != 0f || anim.getTime() != 0f) anim.seek(time);
    }

    /** 仅对实际播放转向片段的部件按角速度温和调制步频，回退到待机/步态的部件保持各自原速。 */
    private void applyTurnRate(MultiAnimStateMachine stand) {
        if (!TurnInPlace.supportsNode(stand.getCurrentNode().getName())) return;
        TurnInPlace turn = TurnInPlace.current(stand);
        if (turn == TurnInPlace.NONE) return;
        float rate = molangContext instanceof MechaMolangContext context
                ? TurnInPlace.playbackRate(context.queryYawSpeed()) : 1f;
        var active = stand.getActiveAnimInstances();
        for (int i = 0; i < active.size(); i++) {
            var anim = active.get(i);
            if (TurnInPlace.isTurnClip(stand, anim, turn)) {
                anim.setSpeed(rate);
                turningInPlace = true;
            }
        }
    }

    /** Spark 原片没有名字。只在换片或重载后匹配对象身份，兼容方向片段与缺档回退。 */
    private @Nullable WalkCycle resolveCycle(AnimInstance anim, Map<String, WalkCycle> cycles) {
        if (sampledClip == anim.getOrigin() && sampledCycles == cycles) return sampledCycle;
        sampledClip = anim.getOrigin();
        sampledCycles = cycles;
        sampledCycle = null;
        for (var entry : cycles.entrySet()) {
            if (findAnimation(anim.getHolder(), entry.getKey()) == sampledClip) {
                sampledCycle = entry.getValue();
                break;
            }
        }
        return sampledCycle;
    }

    // ==========================================
    // 就绪判据
    // ==========================================

    /**
     * 目标是否可用于建立表现层。两个条件：
     * <ol>
     *   <li><b>模型已就绪</b>——动画集可缺省，因为中央回退集可能为目标补足动画。</li>
     *   <li><b>物理级别已建立</b>——用可空入口判空，不用捕获
     *       {@code getPhysicsLevel()} 的异常：后者在未就绪时抛 IllegalStateException，
     *       拿它做流程控制既慢又会吞掉真正的初始化错误。</li>
     * </ol>
     */
    private static boolean isTargetReady(IAnimatable<?> target) {
        ModelIndex index = target.getDefaultModelIndex();
        if (!OModel.getORIGINS().containsKey(index)) return false;
        ModelInstance model = target.getModelController().getModel();
        if (model == null || model.getPose().getBonePoseList().isEmpty()) return false;

        Level level = target.getAnimLevel();
        return level != null && SparkLevel.getPhysicsLevelOrNull(level) != null;
    }

    // ==========================================
    // 建立
    // ==========================================

    private boolean autoHeadRotation = true;
    private Rotations headRotation = new Rotations(0, 0, 0);
    private Rotations lookRotation = new Rotations(0, 0, 0);
    private Rotations aimRotation = new Rotations(0, 0, 0);

    /** @param enabled 素体是否在基础动画上叠加标准头部观察层，首次绑定前设置 */
    public void setAutoHeadRotation(boolean enabled) {
        autoHeadRotation = enabled;
    }

    /** @param rotation 相对机体的头部目标角（度），每个物理步在动画采样前更新 */
    public void setHeadRotation(Rotations rotation) {
        headRotation = rotation;
    }

    /** @param rotation 相对机体的原始观察目标角（X 俯仰向上为正，Y 偏航向左为正且未限幅），每个物理步在动画采样前更新 */
    public void setLookRotation(Rotations rotation) {
        lookRotation = rotation;
    }

    /** @param rotation 双端物理线程采用的持枪角（度，X 向上为正，Y 相对机体向左为正） */
    public void setAimRotation(Rotations rotation) {
        aimRotation = rotation;
    }

    /**
     * 物理线程在动画目标就绪后绑定整机步行档位并启动各层。
     *
     * @param readyTargets 已完成模型绑定的动画目标，首个目标提供整机上下文
     * @param standard 标准人形动画集
     */
    private void start(List<IAnimatable<?>> readyTargets, OAnimationSet standard) {
        humanoidAnimations = standard;
        molangContext = readyTargets.get(0).getMolangContext();
        OAnimationSet fallbackAnimations = findCentralFallback(readyTargets);
        if (locomotion != null && locomotion.isBound()) {
            variables.set(MechaStateVariableKeys.WALK_ANIMATION_GEARS, locomotion.declaredWalkGaits());
        }

        startPersistentLayers(readyTargets, fallbackAnimations);
        startMachines(readyTargets, fallbackAnimations);
        if (autoHeadRotation) startHeadLayer(readyTargets, standard);
        captureResourceStamps(readyTargets);
        started = true;
    }

    /**
     * 在姿态与动作层之后叠加一次头部旋转，强制覆盖层仍可接管。
     * @param targets 已完成模型绑定的动画目标
     * @param standard 标准人形动画集，无头部片段时保留内容自身的姿态
     */
    private void startHeadLayer(List<IAnimatable<?>> targets, OAnimationSet standard) {
        int group = AnimGroups.ACTION + 1;
        for (var target : targets) {
            if (!(target.getMolangContext() instanceof MechaMolangContext)
                    || target.getModelController().getModel().getOrigin().getBone("Head") == null) continue;
            // 内容包可在自己的动画集中覆写 head_look；未提供时沿用标准人形头部层。
            OAnimation animation = findAnimation(target, "head_look", standard);
            if (animation == null) continue;
            // 使用混合器的独立加法层，LOD 跳帧时不会在已有结果上重复旋转。
            target.getAnimController().getLayers().computeIfAbsent(group, ignored -> new AnimLayer())
                    .setBlendMode(BlendMode.ADDITIVE);
            AnimInstance instance = new AnimInstance(target, animation);
            instance.setGroup(group);
            instance.setWeight(1f);
            instance.setInTransitionTime(0f);
            instance.setOutTransitionTime(0f);
            instance.enter();
            persistentInstances.add(instance);
        }
    }

    /** 自带部件动画按声明顺序分层。整机人形动画只向缺少同名片段的目标补充预设层。 */
    private void startPersistentLayers(List<IAnimatable<?>> readyTargets, @Nullable OAnimationSet fallbackAnimations) {
        for (var target : readyTargets) {
            var controller = target.getAnimController();
            var clips = controller.getOriginAnimations().getAnimations();
            if (target instanceof AbstractPart<?>) {
                // 悬浮展开的时间游标由整机进度驱动，切换方向时从当前姿态反向采样。
                var deployment = clips.get("hover_deploy");
                if (deployment != null && !controller.getControllerAnimations().contains("hover_deploy")) {
                    var instance = startLoop(target, deployment, AnimGroups.OVERRIDE, BlendMode.OVERRIDE);
                    instance.setSpeed(0);
                    deployments.add(instance);
                }
                int before = -clips.size();
                int after = AnimGroups.OVERRIDE + 1;
                for (var entry : clips.entrySet()) {
                    String name = entry.getKey();
                    if (entry.getValue().getLoop() != Loop.TRUE || controller.getControllerAnimations().contains(name)) continue;
                    if (name.startsWith("pre_parallel")) startLoop(target, entry.getValue(), before++, BlendMode.OVERRIDE);
                    else if (name.startsWith("parallel")) startLoop(target, entry.getValue(), after++, BlendMode.ADDITIVE);
                }
            }
            if (fallbackAnimations == null) continue;
            for (var slot : MechaAnimPreset.PERSISTENT_SLOT_ANIMATIONS.entrySet()) {
                if (target instanceof AbstractPart<?> && clips.containsKey(slot.getValue())) continue;
                var animation = fallbackAnimations.getAnimation(slot.getValue());
                if (animation != null) startLoop(target, animation, AnimGroups.INSTANCE.persistent(slot.getKey()), BlendMode.OVERRIDE);
            }
        }
    }

    private AnimInstance startLoop(IAnimatable<?> target, OAnimation animation, int group, BlendMode mode) {
        target.getAnimController().getLayers().computeIfAbsent(group, ignored -> new AnimLayer()).setBlendMode(mode);
        AnimInstance instance = new AnimInstance(target, animation);
        instance.setGroup(group);
        instance.setWeight(1f);
        instance.setInTransitionTime(0f);
        instance.setOutTransitionTime(0f);
        instance.enter();
        persistentInstances.add(instance);
        return instance;
    }

    /**
     * 建立姿态和动作状态机。
     * <p>
     * 姿态图通过 {@link MultiAnimStateMachine} 启动整机片段。AllBody 的各部件共享混合输出。
     * <p>
     * 变量与标签容器传的是 {@link #variables} / {@link #tags}（外部实例），不是 null：
     * 传 null 会让控制器自建一个空容器，条件就读不到逻辑层写下的值。
     */
    private void startMachines(List<IAnimatable<?>> readyTargets, @Nullable OAnimationSet fallbackAnimations) {
        List<StateMachineGraph> graphs = MechaPresentationGraphs.all();
        for (int i = 0; i < graphs.size(); i++) {
            StateMachineGraph graph = graphs.get(i);
            String machineName = "presentation." + MACHINE_NAMES.get(i);
            int group = MechaAnimGroups.LOCOMOTION;
            if (graph == MechaPresentationGraphs.HOLD_GUN) group = MechaAnimGroups.HOLD_GUN;
            if (graph == MechaPresentationGraphs.DODGE) group = MechaAnimGroups.DODGE;
            MultiAnimStateMachine machine = new MultiAnimStateMachine(
                    graph,
                    readyTargets,
                    () -> molangContext,
                    fallbackAnimations,
                    humanoidAnimations,
                    group,
                    Map.of(),
                    variables,
                    tags) {
                private final MechaStateTrace.TransitionHook traceHook =
                        new MechaStateTrace.TransitionHook(machineName);

                @Override
                public void onTriggered(ActionEvent event, StateNode source, StateNode target) {
                    super.onTriggered(event, source, target);
                    traceHook.onTriggered(event, source, target);
                }

                @Override
                public void onEntry(StateNode node) {
                    super.onEntry(node);
                    traceHook.onEntry(node);
                }

                @Override
                public void onExit(StateNode node) {
                    if (graph == MechaPresentationGraphs.DODGE || graph == MechaPresentationGraphs.HOLD_GUN) {
                        for (var anim : getActiveAnimInstances()) {
                            // 中途退出从本步权重淡出，避免还没举完就先跳到满权重。
                            anim.setWeight(anim.getCurrentWeight());
                            if (graph == MechaPresentationGraphs.DODGE) recovering.add(anim);
                        }
                    }
                    traceHook.onExit(node);
                    super.onExit(node);
                }
            };
            machine.reset();
            machines.add(machine);
        }
    }

    private void captureResourceStamps(List<IAnimatable<?>> readyTargets) {
        resourceStamps.clear();
        for (IAnimatable<?> target : readyTargets) {
            ModelIndex index = target.getDefaultModelIndex();
            resourceStamps.put(target, new ResourceStamp(
                    target.getAnimController().getOriginAnimations(),
                    OModel.getORIGINS().get(index)));
        }
    }

    // ==========================================
    // 资源失效与重建
    // ==========================================

    /** 逐目标检查动画集和模型的对象身份。共用模型的部件可以各自绑定不同的动画集。 */
    private boolean resourcesReplaced(List<IAnimatable<?>> ready) {
        if (resourceStamps.isEmpty()) return false;
        for (IAnimatable<?> target : ready) {
            ModelIndex index = target.getDefaultModelIndex();
            ResourceStamp stamp = resourceStamps.get(target);
            if (stamp == null) continue;
            if (target.getAnimController().getOriginAnimations() != stamp.animations) return true;
            if (OModel.getORIGINS().get(index) != stamp.model) return true;
        }
        return false;
    }

    /** 退出权重由 Spark 推进，收势时间最多推进到片段末帧。 */
    static void advanceRecovery(List<AnimInstance> instances, float dt) {
        for (int i = instances.size() - 1; i >= 0; i--) {
            var anim = instances.get(i);
            if (anim.getState() == AnimState.IDLE) {
                instances.remove(i);
            } else if (anim.getState() == AnimState.EXIT) {
                anim.setTime(Math.min(anim.getMaxLength(), anim.getTime() + dt * anim.getSpeed()));
            }
        }
    }

    /** 物理线程撤销整机持有的实例，保留部件本地控制器。 */
    private void stopLayers() {
        weapons.clear();
        clearWalk();
        activeWalk = null;
        turningInPlace = false;
        walkInstances = List.of();
        sampledCycles = Map.of();
        sampledCycle = null;
        sampledClip = null;
        for (MultiAnimStateMachine machine : machines) {
            if (machine.isStarted()) machine.stop();
        }
        for (AnimInstance instance : persistentInstances) {
            if (instance.getState() != AnimState.IDLE) instance.exit();
        }
        machines.clear();
        recovering.clear();
        persistentInstances.clear();
        deployments.clear();
        resourceStamps.clear();
        humanoidAnimations = OAnimationSet.getEMPTY();
        molangContext = null;
        started = false;
    }

    private static void rebuildModel(IAnimatable<?> target) {
        ModelController controller = target.getModelController();
        ModelInstance previous = controller.getModel();
        ResourceLocation texture = previous == null ? null : previous.getTextureLocation();

        ModelInstance rebuilt = new ModelInstance(target, target.getDefaultModelIndex());
        if (texture != null) {
            rebuilt.setTextureLocation(texture);
        }
        controller.setModel(rebuilt);
    }

    // ==========================================
    // 诊断
    // ==========================================

    /** 各姿态机的活跃实例总数。整机广播时，每个能找到片段的目标各有一份实例。 */
    public int activePostureInstanceCount() {
        int count = 0;
        for (MultiAnimStateMachine machine : machines) {
            if (machine.getAnimGroup() == MechaAnimGroups.LOCOMOTION) count += machine.getActiveAnimInstances().size();
        }
        return count;
    }

    /** 常驻层当前持有的实例数，用于确认槽位有没有起起来。 */
    public int persistentInstanceCount() {
        return persistentInstances.size();
    }

    /** 当前姿态与动作图节点名，资源尚未就绪时标记为 not_ready。 */
    public Map<String, String> snapshotStates() {
        Map<String, String> states = new LinkedHashMap<>();
        for (int i = 0; i < MACHINE_NAMES.size(); i++) {
            String machineName = "presentation." + MACHINE_NAMES.get(i);
            if (i >= machines.size()) {
                states.put(machineName, "not_ready");
                continue;
            }
            MultiAnimStateMachine machine = machines.get(i);
            states.put(machineName, machine.isStarted()
                    ? machine.getCurrentNode().getName() : "<inactive>");
        }
        return states;
    }

    // ==========================================
    // 辅助
    // ==========================================

    /** 在目标自身的动画集里查动画；查不到返回 {@code null}，调用方可跳过或回退。 */
    private static @Nullable OAnimation findAnimation(IAnimatable<?> target, String name) {
        OAnimationSet set = target.getAnimController().getOriginAnimations();
        return set == null ? null : set.getAnimation(name);
    }

    private static @Nullable OAnimation findAnimation(IAnimatable<?> target, String name,
                                                       @Nullable OAnimationSet fallbackAnimations) {
        OAnimation animation = findAnimation(target, name);
        return animation != null || fallbackAnimations == null ? animation : fallbackAnimations.getAnimation(name);
    }

    @Nullable
    private static OAnimationSet findCentralFallback(List<IAnimatable<?>> targets) {
        for (IAnimatable<?> target : targets) {
            if (target instanceof MechaBodyAnimation animation) {
                OAnimationSet set = animation.getAnimController().getOriginAnimations();
                return set == OAnimationSet.getEMPTY() ? null : set;
            }
        }
        return null;
    }

    private void syncPartContexts(List<IAnimatable<?>> current) {
        if (!(molangContext instanceof MechaMolangContext source)) return;
        source.setHeadRotation(headRotation.getX(), headRotation.getY());
        source.setLookRotation(lookRotation.getX(), lookRotation.getY());
        source.setAimRotation(aimRotation.getX(), aimRotation.getY());
        for (IAnimatable<?> target : current) {
            if (target.getMolangContext() instanceof MechaMolangContext context) {
                context.copyCoreValuesFrom(source);
            }
        }
    }

    /** 建立时观察到的资源对象引用。 */
    private static final class ResourceStamp {
        final OAnimationSet animations;
        final OModel model;

        ResourceStamp(OAnimationSet animations, OModel model) {
            this.animations = animations;
            this.model = model;
        }
    }
}
