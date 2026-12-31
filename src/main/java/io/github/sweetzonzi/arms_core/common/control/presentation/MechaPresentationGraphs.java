package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.state_machine.graph.StateAction;
import cn.solarmoon.spark_core.state_machine.graph.StateCondition;
import cn.solarmoon.spark_core.state_machine.graph.StateMachineGraph;
import cn.solarmoon.spark_core.state_machine.graph.StateNode;
import cn.solarmoon.spark_core.state_machine.graph.StateTransition;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.SimpleVariableCondition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static io.github.sweetzonzi.arms_core.common.control.state.graph.SimpleVariableCondition.*;

/**
 * 四台互斥的姿态机以及独立的持枪、闪避覆盖机。
 * <p>
 * 与逻辑层状态图（{@code common/control/state/preset/}）是两套独立的东西：逻辑层由输入与环境推进，
 * 产出姿态、步态、垂直状态和运动模式，表现图读取共享变量，
 * 只决定播哪个动画。两者共用同一个变量容器，因此条件的读取不需要额外拷贝。
 *
 * <h3>共同骨架</h3>
 * 每台机器一台图，结构相同：一个 {@link #INACTIVE} 初态 + 若干活跃态。四台机器每一个物理步都被推进，
 * 互斥靠各自回 {@code inactive} 完成——同一时刻只有一个姿态为真，因此只有一台机器离开 {@code inactive}。
 * <p>
 * 所有转移都是每步自动求值的（{@code StateTransition} 的 {@code event} 传 {@code null}），
 * 条件读共享变量。瞬时事件经 MotionTransitions 转为本地过渡标志。
 * <p>
 * 节点名取自它要播的动画语义，不取 gait 名：动画数量少于 gait 数量，两者不是一一对应。
 * <p>
 * <b>条件优先级</b>：STAND 优先选择 DRIVE 落地收腿，着地和残余滑行同帧成立时
 * 先播放收腿动作。其余地面选片由模式和 gait one-hot 决定。同模式内从移动切回待机要求 gait 回到 IDLE。
 * AIR / WATER / CROUCH 的活跃态条件覆盖各自姿态的状态。
 *
 * <h3>未映射的 gait</h3>
 * 姿态机对 {@code DODGE} / {@code STUN} / {@code HARD_LAND} 不设节点。同模式内保留当前循环动画，
 * 切换模式时使用目标模式的待机动画。三者的时长由逻辑层常量界定，表现层不重复计时。
 *
 * @author Sweetzonzi
 */
public final class MechaPresentationGraphs {

    /** 四台机器共同的待命态：不播任何动画，不设出边之外的任何动作。 */
    public static final String INACTIVE = "inactive";

    // ═══════════════════════════════════════════════
    // 空列表复用（必须先于下面的图常量初始化）
    // ═══════════════════════════════════════════════

    private static final List<StateAction> NO_ACTIONS = List.of();
    private static final Map<String, StateMachineGraph> NO_SUBGRAPHS = Map.of();

    // ═══════════════════════════════════════════════
    // 图常量
    // ═══════════════════════════════════════════════

    /** STAND 机器按运动模式和地面步态选片。 */
    public static final StateMachineGraph STAND = stand();

    /** AIR 机器：WALK 使用 {@code fall}，DRIVE 使用 {@code drive_jump_start} / {@code drive_jump_loop}。 */
    public static final StateMachineGraph AIR = air();

    /** WATER 机器：{@code inactive} + {@code float} / {@code swim}。 */
    public static final StateMachineGraph WATER = water();

    /** CROUCH 机器：{@code inactive} + {@code idle} / {@code move}。 */
    public static final StateMachineGraph CROUCH = crouch();

    public static final StateMachineGraph HOLD_GUN = holdGun();
    public static final StateMachineGraph DODGE = dodge();

    private MechaPresentationGraphs() {
    }

    /** 姿态图先推进，动作图按同一份权威快照独立选片。 */
    public static List<StateMachineGraph> all() {
        return List.of(STAND, AIR, WATER, CROUCH, HOLD_GUN, DODGE);
    }

    /** 操作模式独立于步态。切换移动速度、方向和腿型时沿用正在播放的持枪片段。 */
    private static StateMachineGraph holdGun() {
        var active = new SimpleVariableCondition(v -> v.get(OPERATOR_MODE) == OperatorMode.COMBAT
                && v.get(POSTURE) != Posture.RAGDOLL && v.get(POSTURE) != Posture.RIDING);
        var poses = new LinkedHashMap<String, StateCondition>();
        poses.put(MechaAnimPreset.READY, all(active, new SimpleVariableCondition(v -> v.get(COMBAT_POSE) == CombatPose.READY)));
        poses.put(MechaAnimPreset.HIP, all(active, new SimpleVariableCondition(v -> v.get(COMBAT_POSE) == CombatPose.HIP)));
        poses.put(MechaAnimPreset.AIM, all(active, new SimpleVariableCondition(v -> v.get(COMBAT_POSE) == CombatPose.AIM)));
        return compact(poses, active.not(),
                (clip, edges) -> new StateNode(clip, edges,
                        List.of(new MechaPlayAnimAction(clip, MechaAnimPreset.HOLD_BLEND_SECONDS)),
                        NO_ACTIONS, NO_SUBGRAPHS));
    }

    /** 同一模式和方向持续期间不重启。切换腿型时重新选片，退出仍由权威步态决定。 */
    private static StateMachineGraph dodge() {
        var states = new LinkedHashMap<String, StateCondition>();
        StateCondition walk = new SimpleVariableCondition(v -> v.get(LOCOMOTION_MODE) == LocomotionMode.WALK
                || v.get(LOCOMOTION_MODE) == LocomotionMode.SLIDE || v.get(LOCOMOTION_MODE) == LocomotionMode.HOVER);
        // SKIM 与 DRIVE 共用行驶闪避，悬浮与双足共用机体闪避。
        for (String prefix : List.of("", "drive_")) {
            var mode = prefix.isEmpty() ? walk : walk.not();
            states.put(prefix + "dash_F", all(mode, dodging(DodgeDirection.FORWARD)));
            states.put(prefix + "dash_B", all(mode, dodging(DodgeDirection.BACK)));
            states.put(prefix + "dash_L", all(mode, dodging(DodgeDirection.LEFT)));
            states.put(prefix + "dash_R", all(mode, dodging(DodgeDirection.RIGHT)));
        }
        return compact(states, dodging(DodgeDirection.NONE),
                (clip, edges) -> new StateNode(clip, edges,
                        List.of(new MechaPlayAnimAction(clip, 0.04f, 0.16f)), NO_ACTIONS, NO_SUBGRAPHS));
    }

    private static StateCondition dodging(DodgeDirection direction) {
        return new SimpleVariableCondition(v -> dodgeDirection(v) == direction);
    }

    private static DodgeDirection dodgeDirection(StateVariableContainer v) {
        if (!v.get(IS_DODGING)) {
            return DodgeDirection.NONE;
        }
        return switch (v.get(POSTURE)) {
            case STAND, AIR, CROUCH, PRONE -> v.get(DODGE_DIRECTION);
            default -> DodgeDirection.NONE;
        };
    }

    // ═══════════════════════════════════════════════
    // 四台机器
    // ═══════════════════════════════════════════════

    /** 物理失地的确认窗口保留地面动作，滑翔与飞行有独立的空中动作。 */
    static boolean showGround(StateVariableContainer v) {
        return v.get(LOCOMOTION_MODE) != LocomotionMode.HOVER && (v.get(IS_STANDING) || v.get(IS_AIRBORNE)
                && !v.get(IS_GLIDING) && !v.get(IS_HOVERING) && !v.get(IS_FLYING))
                && !v.get(AIR_CONFIRMED);
    }

    /** 地面动作按模式和步态选片，DRIVE 的滑行与着地动作有独立节点。 */
    private static StateMachineGraph stand() {
        var creeping = isTrue(IS_CREEPING);
        var jogging = isTrue(IS_JOGGING);
        var sprinting = isTrue(IS_SPRINTING_G);
        var nodes = new ArrayList<StateNode>();
        var entry = new ArrayList<StateTransition>();
        for (var mode : LocomotionMode.GROUND_MODES) {
            String prefix = MechaAnimPreset.groundPrefix(mode);
            StateCondition active = new SimpleVariableCondition(v -> showGround(v) && v.get(LOCOMOTION_MODE) == mode);
            if (mode == LocomotionMode.DRIVE) {
                entry.add(new StateTransition(null, "drive_jump_end", all(active, isTrue(PLAY_LANDING))));
                active = all(active, isFalse(PLAY_LANDING));
            }
            // 失地确认期间保持原地面动作，避免步态临时回到 IDLE 导致抽动。
            active = all(active, isTrue(IS_STANDING));
            if (mode != LocomotionMode.WALK) {
                entry.add(new StateTransition(null, prefix + "coast", all(active, isTrue(IS_DRIFTING))));
            }
            entry.add(new StateTransition(null, prefix + "sprint", all(active, sprinting)));
            entry.add(new StateTransition(null, prefix + "move", all(active, jogging)));
            entry.add(new StateTransition(null, prefix + "creep", all(active, creeping)));
            entry.add(new StateTransition(null, prefix + "idle", active));
        }

        for (var mode : LocomotionMode.GROUND_MODES) {
            String prefix = MechaAnimPreset.groundPrefix(mode);
            var stateNames = new ArrayList<>(List.of(prefix + "idle", prefix + "creep", prefix + "move", prefix + "sprint"));
            if (mode != LocomotionMode.WALK) stateNames.add(prefix + "coast");
            if (mode == LocomotionMode.DRIVE) stateNames.add("drive_jump_end");
            for (String name : stateNames) {
                var edges = new ArrayList<StateTransition>();
                edges.add(new StateTransition(null, INACTIVE, new SimpleVariableCondition(v -> !showGround(v))));
                for (var transition : entry) {
                    String target = transition.getTarget();
                    if (target.equals(name)) continue;
                    StateCondition condition = transition.getCondition();
                    if (!name.equals("drive_jump_end") && (target.endsWith("_idle") || target.equals("idle"))) {
                        // WALK 没有滑行片段。交接时若本模式没有匹配步态，必须离开另一模式的动画。
                        condition = all(condition, new SimpleVariableCondition(v ->
                                v.get(IS_IDLE) || v.get(LOCOMOTION_MODE) != mode));
                    }
                    edges.add(new StateTransition(null, target, condition));
                }
                nodes.add(animated(Posture.STAND, name, edges));
            }
        }
        return new StateMachineGraph(new StateNode(INACTIVE, entry, NO_ACTIONS, NO_ACTIONS, NO_SUBGRAPHS), nodes);
    }

    /** 轮履使用独立起跳与空中片段，其余地面模式共用通用空中动画。 */
    private static StateMachineGraph air() {
        Map<String, StateCondition> states = new LinkedHashMap<>();
        StateCondition hover = new SimpleVariableCondition(v -> v.get(LOCOMOTION_MODE) == LocomotionMode.HOVER
                && (v.get(IS_STANDING) || v.get(IS_AIRBORNE)));
        StateCondition airborne = new SimpleVariableCondition(v -> v.get(IS_AIRBORNE) && !showGround(v));
        StateCondition drive = new SimpleVariableCondition(v -> v.get(LOCOMOTION_MODE) == LocomotionMode.DRIVE);
        StateCondition commonAir = new SimpleVariableCondition(v -> {
            var m = v.get(LOCOMOTION_MODE);
            return m.isGroundMode() && m != LocomotionMode.DRIVE;
        });
        StateCondition fallOrBoost = any(isTrue(IS_FALLING), isTrue(IS_JUMP_BOOSTING),
                isTrue(IS_AIR_BOOSTING), isTrue(IS_DESCENT_ASSISTING));
        states.put("drive_jump_start", all(airborne, drive, fallOrBoost,
                isTrue(PLAY_TAKEOFF)));
        states.put("drive_jump_loop", all(airborne, drive, fallOrBoost,
                isFalse(PLAY_TAKEOFF)));
        states.put("fall", all(airborne, commonAir, fallOrBoost));
        states.put("glide", all(airborne, isTrue(IS_GLIDING)));
        states.put("fly", any(hover, all(airborne, any(isTrue(IS_HOVERING), isTrue(IS_FLYING)))));

        return compact(Posture.AIR, states, new SimpleVariableCondition(v -> (!v.get(IS_AIRBORNE) && !(v.get(IS_STANDING)
                && v.get(LOCOMOTION_MODE) == LocomotionMode.HOVER)) || showGround(v)));
    }

    /**
     * WATER 机器。两条活跃态把所在姿态的全部取值覆盖完（{@code IS_IDLE} 与其取反），
     * 因此 {@code DRIFT} / {@code DODGE} / {@code STUN} 期间的水中机体照常播移动动画。
     */
    private static StateMachineGraph water() {
        Map<String, StateCondition> states = new LinkedHashMap<>();
        states.put("float", all(isTrue(IN_WATER_POSTURE), isTrue(IS_IDLE)));
        states.put("swim", all(isTrue(IN_WATER_POSTURE), isFalse(IS_IDLE)));
        return compact(Posture.WATER, states, isFalse(IN_WATER_POSTURE));
    }

    /**
     * CROUCH 机器。与 WATER 同构：两条活跃态覆盖所在姿态的全部取值，蹲下时继续播移动动画。
     */
    private static StateMachineGraph crouch() {
        Map<String, StateCondition> states = new LinkedHashMap<>();
        states.put("idle", all(isTrue(IS_CROUCHING), isTrue(IS_IDLE)));
        states.put("move", all(isTrue(IS_CROUCHING), isFalse(IS_IDLE)));
        return compact(Posture.CROUCH, states, isFalse(IS_CROUCHING));
    }

    // ═══════════════════════════════════════════════
    // 构造辅助
    // ═══════════════════════════════════════════════

    /**
     * 生成 AIR / WATER / CROUCH 共用的紧凑图。
     * <p>
     * 这些图的活跃态进入条件已经覆盖所在姿态的全部取值且两两互斥，因此「按节点给的进入条件」与
     * 「按边给的出边条件」等价：每个活跃态从 {@code inactive} 与其它活跃态各有一条指向它的边，
     * 条件都是它自己的进入条件；每个活跃态另有一条回 {@code inactive} 的边，条件是不在该姿态。
     * <p>
     * STAND 不用这个生成器：它按模式、步态和落地时序选择动作，包含有优先级的边与地面兜底边。
     *
     * @param posture          所属姿态，用于查动画名映射
     * @param entryConditions  活跃态名 → 进入条件，保持插入顺序
     * @param notInPosture     该姿态之外的兜底条件（回 {@code inactive}）
     * @return 以 {@code inactive} 为初态的图
     */
    private static StateMachineGraph compact(Posture posture,
                                             Map<String, StateCondition> entryConditions,
                                             StateCondition notInPosture) {
        return compact(entryConditions, notInPosture, (name, edges) -> animated(posture, name, edges));
    }

    private static StateMachineGraph compact(Map<String, StateCondition> entryConditions, StateCondition notInPosture,
                                             BiFunction<String, List<StateTransition>, StateNode> buildNode) {
        List<StateNode> nodes = new ArrayList<>(entryConditions.size());
        for (String state : entryConditions.keySet()) {
            List<StateTransition> transitions = new ArrayList<>(entryConditions.size() + 1);
            for (Map.Entry<String, StateCondition> entry : entryConditions.entrySet()) {
                if (entry.getKey().equals(state)) continue;
                transitions.add(new StateTransition(null, entry.getKey(), entry.getValue()));
            }
            transitions.add(new StateTransition(null, INACTIVE, notInPosture));
            nodes.add(buildNode.apply(state, transitions));
        }

        List<StateTransition> inactiveTransitions = new ArrayList<>(entryConditions.size());
        for (Map.Entry<String, StateCondition> entry : entryConditions.entrySet()) {
            inactiveTransitions.add(new StateTransition(null, entry.getKey(), entry.getValue()));
        }
        StateNode inactiveNode = new StateNode(
                INACTIVE, inactiveTransitions, NO_ACTIONS, NO_ACTIONS, NO_SUBGRAPHS);

        return new StateMachineGraph(inactiveNode, nodes);
    }

    /**
     * 造一个活跃态：进入时播该姿态状态映射到的动画，无映射则不播（进入动作留空，不回退到绑定姿态以外的东西）。
     */
    private static StateNode animated(Posture posture, String state, List<StateTransition> transitions) {
        String animation = MechaAnimPreset.animationOf(posture, state);
        List<StateAction> onEntry = animation == null
                ? NO_ACTIONS
                : List.of(new MechaPlayAnimAction(
                        animation, MechaAnimPreset.POSTURE_BLEND_SECONDS));
        return new StateNode(state, transitions, onEntry, NO_ACTIONS, NO_SUBGRAPHS);
    }

    /** 逻辑或。 */
    private static StateCondition any(StateCondition... conditions) {
        return new StateCondition.Any(List.of(conditions));
    }

    /** 逻辑与。 */
    private static StateCondition all(StateCondition... conditions) {
        return new StateCondition.All(List.of(conditions));
    }
}
