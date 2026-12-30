package io.github.sweetzonzi.arms_core.common.control.state.preset;

import cn.solarmoon.spark_core.state_machine.graph.*;
import cn.solarmoon.spark_core.state_machine.graph.conditions.StateTimeCondition;
import cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import io.github.sweetzonzi.arms_core.common.control.state.graph.SimpleVariableCondition;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static io.github.sweetzonzi.arms_core.common.control.state.graph.SimpleVariableCondition.*;

/**
 * gait（水平移动模式）子状态机图常量。
 *
 * <p>
 * 所有姿态共用同一 {@link Gait} 词表，各姿态的 gait 图参数不同。
 * 自主移动时只写入姿态的控制力修正，三档的动力差异由部件力速曲线决定。
 * 闪避保留先前的修正，其余非驱动状态写零。
 *
 * <pre>
 * 各 posture 的 gait 支持范围：
 *   stand:  idle / creep / jog / sprint / drift / dodge / stun / hard_land
 *   air:    idle / creep / jog / sprint / drift / dodge / stun
 *   water:  idle / creep / jog / sprint / drift / dodge / stun
 *   crouch: idle / creep / jog / sprint / drift / dodge / stun
 *   prone:  idle / creep / jog / drift / dodge / stun
 * </pre>
 *
 * <p>
 * drift 是"有残余水平速度但无自主输入"的状态，与 idle (速度≈0) 区分。
 * 所有姿态均支持 drift，特别在 air 和 water 中极为常见。
 *
 * @author Sweetzonzi
 */
public final class GaitSubGraphs {

    private GaitSubGraphs() {}

    /** 低于此水平速度（m/s）视为已经停止。 */
    public static final float STOP_SPEED_THRESHOLD = 0.05f;

    /** idle 只有超过此速度（m/s）才进入 drift，形成滞回区间。 */
    public static final float DRIFT_ENTRY_SPEED_THRESHOLD = 0.15f;

    /** stun 硬直持续时间 (s)，到时按输入/速度分支退出。 */
    public static final float STUN_DURATION = 0.8f;

    /** dodge 闪避持续时间 (s)，到时按输入/速度分支退出。 */
    public static final float DODGE_DURATION = 0.4f;

    /** hard_land 重落地恢复持续时间 (s)，到时按输入/速度分支退出（可被 dodge 提前取消）。 */
    public static final float HARD_LAND_DURATION = 1.0f;

    /** 到时按本步可用档位和残余速度退出，只有冲刺档的驱动也能从独立动作直接恢复。 */
    private static List<StateTransition> timedExits(float duration, boolean hasSprint) {
        StateCondition time = new StateTimeCondition(duration);
        var exits = new ArrayList<StateTransition>();
        exits.add(new StateTransition(null, Gait.IDLE.molangName(), new StateCondition.All(List.of(time, COND_STOPPED))));
        exits.add(new StateTransition(null, Gait.DRIFT.molangName(), new StateCondition.All(List.of(time, COND_COASTING))));
        exits.add(new StateTransition(null, Gait.CREEP.molangName(), new StateCondition.All(List.of(time, COND_CREEP))));
        exits.add(new StateTransition(null, Gait.JOG.molangName(), new StateCondition.All(List.of(time, COND_JOG))));
        if (hasSprint) exits.add(new StateTransition(null, Gait.SPRINT.molangName(), new StateCondition.All(List.of(time, COND_SPRINT))));
        return exits;
    }

    // ═══════════════════════════════════════════════
    // 通用条件
    // ═══════════════════════════════════════════════

    /** 当前模式的整机档位。地效和悬浮有独立的推进器，按完整的三档接收输入。 */
    public static int gearMask(StateVariableContainer v) {
        var mode = v.get(LOCOMOTION_MODE);
        if (!mode.availableIn(v.get(LOCOMOTION_MODES))) return 0;
        return switch (mode) {
            case WALK -> v.get(WALK_GEARS);
            case DRIVE -> v.get(DRIVE_GEARS);
            case SLIDE, SKIM, HOVER, FLIGHT -> Gait.ALL_GEARS;
        };
    }

    /** 给定当前按键、能量和姿态，可用于水平推进的档位。无可用档位时只允许滑行或待机。 */
    public static Gait requestedGear(StateVariableContainer v) {
        int mask = gearMask(v);
        if (v.get(TRY_WALK) && v.get(StateVariableKeys.ON_GROUND) && v.get(LOCOMOTION_MODE) != LocomotionMode.HOVER) {
            return (mask & Gait.CREEP.bit()) != 0 ? Gait.CREEP : Gait.defaultGear(mask);
        }
        if ((mask & Gait.SPRINT.bit()) != 0 && v.get(TRY_SPRINT) && v.get(ENERGY) > 0f
                && v.get(POSTURE) != Posture.PRONE) return Gait.SPRINT;
        return Gait.defaultGear(mask);
    }

    private static Gait nextGear(StateVariableContainer v) {
        if (!v.get(HAS_INPUT) || v.get(LOCOMOTION_MODE) == LocomotionMode.DRIVE && v.get(DRIVE_STEERING_ONLY)) {
            return Gait.IDLE;
        }
        Gait target = requestedGear(v);
        // 有常速档时先进入常速再加速。缺少常速档时，获准的冲刺直接接管。
        if (target == Gait.SPRINT && (gearMask(v) & Gait.JOG.bit()) != 0
                && v.get(GAIT) != Gait.JOG && v.get(GAIT) != Gait.SPRINT) return Gait.JOG;
        return target;
    }

    private static final StateCondition COND_NO_INPUT = new SimpleVariableCondition(v -> nextGear(v) == Gait.IDLE);
    private static final StateCondition COND_CREEP = new SimpleVariableCondition(v -> nextGear(v) == Gait.CREEP);
    private static final StateCondition COND_JOG = new SimpleVariableCondition(v -> nextGear(v) == Gait.JOG);
    private static final StateCondition COND_SPRINT = new SimpleVariableCondition(v -> nextGear(v) == Gait.SPRINT);

    /** 无输入且已经停止。 */
    private static final StateCondition COND_STOPPED = new StateCondition.All(List.of(
            COND_NO_INPUT,
            floatLe(StateVariableKeys.SPEED, STOP_SPEED_THRESHOLD)
    ));

    /** 无输入但仍有可见残余速度。 */
    private static final StateCondition COND_COASTING = new StateCondition.All(List.of(
            COND_NO_INPUT,
            floatGt(StateVariableKeys.SPEED, STOP_SPEED_THRESHOLD)
    ));

    /** idle 使用更高的进入阈值，避免在停止边界附近与 drift 抖动。 */
    private static final StateCondition COND_IDLE_TO_DRIFT = new StateCondition.All(List.of(
            COND_NO_INPUT,
            floatGt(StateVariableKeys.SPEED, DRIFT_ENTRY_SPEED_THRESHOLD)
    ));

    // ═══════════════════════════════════════════════
    // 空常量复用
    // ═══════════════════════════════════════════════

    private static final List<StateAction> NO_ACTIONS = List.of();
    private static final Map<String, StateMachineGraph> NO_SUBGRAPHS = Map.of();

    // ═══════════════════════════════════════════════
    // 各姿态 gait 图声明
    // ═══════════════════════════════════════════════

    public static final StateMachineGraph STAND  = buildGaitGraph(Posture.STAND, true, true);
    public static final StateMachineGraph AIR    = buildGaitGraph(Posture.AIR, true, false);
    public static final StateMachineGraph CROUCH = buildGaitGraph(Posture.CROUCH, true, false);
    public static final StateMachineGraph PRONE  = buildGaitGraph(Posture.PRONE, false, false);
    public static final StateMachineGraph WATER  = buildGaitGraph(Posture.WATER, true, false);

    // ═══════════════════════════════════════════════
    // 通用 gait 图工厂
    // ═══════════════════════════════════════════════

    /**
     * 根据姿态参数构造 gait 状态机图。
     *
     * @param posture   姿态枚举（携带 speedModifier）
     * @param hasSprint 此姿态是否支持 sprint
     * @param hasHardLand 此姿态是否支持重落地恢复（仅 stand）
     */
    private static StateMachineGraph buildGaitGraph(
            Posture posture, boolean hasSprint, boolean hasHardLand) {

        float postureScale = posture.speedModifier();
        var setIdle     = MechaStateActions.gaitWithModifier(Gait.IDLE, 0f);
        var setCreep    = MechaStateActions.gaitWithModifier(Gait.CREEP, postureScale);
        var setJog      = MechaStateActions.gaitWithModifier(Gait.JOG, postureScale);
        var setSprint   = MechaStateActions.gaitWithModifier(Gait.SPRINT, postureScale);
        var setDrift    = MechaStateActions.gaitWithModifier(Gait.DRIFT, 0f);
        var setDodge    = MechaStateActions.gaitPreservingModifier(Gait.DODGE);
        var setStun     = MechaStateActions.gaitWithModifier(Gait.STUN, 0f);
        var setHardLand = MechaStateActions.gaitWithModifier(Gait.HARD_LAND, 0f);

        // ═══ idle — 速度≈0，无输入 ═══
        var idleTransitions = new java.util.ArrayList<StateTransition>();
        idleTransitions.add(new StateTransition(null, Gait.CREEP.molangName(), COND_CREEP));
        idleTransitions.add(new StateTransition(null, Gait.JOG.molangName(), COND_JOG));
        if (hasSprint)
            idleTransitions.add(new StateTransition(null, Gait.SPRINT.molangName(), COND_SPRINT));
        // 无输入 + 有残余速度 → drift
        idleTransitions.add(new StateTransition(null, Gait.DRIFT.molangName(), COND_IDLE_TO_DRIFT));
        idleTransitions.add(new StateTransition("dodge", Gait.DODGE.molangName(),
                StateCondition.True.INSTANCE));
        idleTransitions.add(new StateTransition("stun", Gait.STUN.molangName(),
                StateCondition.True.INSTANCE));

        var idleActions = new java.util.ArrayList<StateAction>();
        idleActions.add(setIdle);
        idleActions.add(MechaStateActions.enableGaitInput());

        StateNode idleNode = new StateNode(Gait.IDLE.molangName(),
                idleTransitions, idleActions, NO_ACTIONS, NO_SUBGRAPHS);

        // ═══ creep — 低速精细移动 ═══
        var creepTransitions = new java.util.ArrayList<StateTransition>();
        creepTransitions.add(new StateTransition(null, Gait.IDLE.molangName(), COND_STOPPED));
        creepTransitions.add(new StateTransition(null, Gait.DRIFT.molangName(), COND_COASTING));
        creepTransitions.add(new StateTransition(null, Gait.JOG.molangName(), COND_JOG));
        if (hasSprint)
            creepTransitions.add(new StateTransition(null, Gait.SPRINT.molangName(), COND_SPRINT));
        creepTransitions.add(new StateTransition("dodge", Gait.DODGE.molangName(),
                StateCondition.True.INSTANCE));
        creepTransitions.add(new StateTransition("stun", Gait.STUN.molangName(),
                StateCondition.True.INSTANCE));

        StateNode creepNode = new StateNode(Gait.CREEP.molangName(),
                creepTransitions, List.of(setCreep), NO_ACTIONS, NO_SUBGRAPHS);

        // ═══ jog — 常速移动 ═══
        var jogTransitions = new java.util.ArrayList<StateTransition>();
        jogTransitions.add(new StateTransition(null, Gait.IDLE.molangName(), COND_STOPPED));
        jogTransitions.add(new StateTransition(null, Gait.DRIFT.molangName(), COND_COASTING));
        jogTransitions.add(new StateTransition(null, Gait.CREEP.molangName(), COND_CREEP));
        if (hasSprint)
            jogTransitions.add(new StateTransition(null, Gait.SPRINT.molangName(), COND_SPRINT));
        jogTransitions.add(new StateTransition("dodge", Gait.DODGE.molangName(),
                StateCondition.True.INSTANCE));
        jogTransitions.add(new StateTransition("stun", Gait.STUN.molangName(),
                StateCondition.True.INSTANCE));

        StateNode jogNode = new StateNode(Gait.JOG.molangName(),
                jogTransitions, List.of(setJog), NO_ACTIONS, NO_SUBGRAPHS);

        // ═══ sprint — 高速移动 ═══
        StateNode sprintNode = null;
        if (hasSprint) {
            var sprintTransitions = new java.util.ArrayList<StateTransition>();
            sprintTransitions.add(new StateTransition(null, Gait.IDLE.molangName(), COND_STOPPED));
            sprintTransitions.add(new StateTransition(null, Gait.DRIFT.molangName(), COND_COASTING));
            sprintTransitions.add(new StateTransition(null, Gait.CREEP.molangName(), COND_CREEP));
            sprintTransitions.add(new StateTransition(null, Gait.JOG.molangName(), COND_JOG));
            sprintTransitions.add(new StateTransition("dodge", Gait.DODGE.molangName(),
                    StateCondition.True.INSTANCE));
            sprintTransitions.add(new StateTransition("stun", Gait.STUN.molangName(),
                    StateCondition.True.INSTANCE));
            sprintNode = new StateNode(Gait.SPRINT.molangName(),
                    sprintTransitions, List.of(setSprint), NO_ACTIONS, NO_SUBGRAPHS);
        }

        // ═══ drift — 惯性滑行（所有姿态均有）════
        var driftTransitions = new java.util.ArrayList<StateTransition>();
        // 速度归零 → idle
        driftTransitions.add(new StateTransition(null, Gait.IDLE.molangName(), COND_STOPPED));
        // 恢复输入时按当前可用档位起步。
        driftTransitions.add(new StateTransition(null, Gait.CREEP.molangName(), COND_CREEP));
        driftTransitions.add(new StateTransition(null, Gait.JOG.molangName(), COND_JOG));
        if (hasSprint)
            driftTransitions.add(new StateTransition(null, Gait.SPRINT.molangName(), COND_SPRINT));
        driftTransitions.add(new StateTransition("dodge", Gait.DODGE.molangName(),
                StateCondition.True.INSTANCE));
        driftTransitions.add(new StateTransition("stun", Gait.STUN.molangName(),
                StateCondition.True.INSTANCE));

        StateNode driftNode = new StateNode(Gait.DRIFT.molangName(),
                driftTransitions, List.of(setDrift), NO_ACTIONS, NO_SUBGRAPHS);

        // ═══ dodge — 闪避/翻滚/推进器/空中 dash ═══
        // 驻留 DODGE_DURATION 后按输入/速度分支退出；可被 stun 中断。
        var dodgeTransitions = timedExits(DODGE_DURATION, hasSprint);
        dodgeTransitions.add(new StateTransition("stun", Gait.STUN.molangName(),
                StateCondition.True.INSTANCE));

        StateNode dodgeNode = new StateNode(Gait.DODGE.molangName(),
                dodgeTransitions, List.of(setDodge), NO_ACTIONS, NO_SUBGRAPHS);

        // ═══ stun — 硬直（禁止水平输入），驻留 STUN_DURATION 后自动解除 ═══
        StateNode stunNode = new StateNode(Gait.STUN.molangName(),
                timedExits(STUN_DURATION, hasSprint),
                List.of(setStun, MechaStateActions.disableGaitInput()),
                List.of(MechaStateActions.enableGaitInput()), NO_SUBGRAPHS);

        // ═══ hard_land — 重落地恢复（驻留 HARD_LAND_DURATION，可被 dodge 取消）════
        StateNode hardLandNode = null;
        if (hasHardLand) {
            var hardLandTransitions = timedExits(HARD_LAND_DURATION, hasSprint);
            hardLandTransitions.add(new StateTransition("dodge", Gait.DODGE.molangName(),
                    StateCondition.True.INSTANCE)); // dodge 提前取消
            hardLandTransitions.add(new StateTransition("stun", Gait.STUN.molangName(),
                    StateCondition.True.INSTANCE));

            hardLandNode = new StateNode(Gait.HARD_LAND.molangName(),
                    hardLandTransitions,
                    List.of(setHardLand, MechaStateActions.disableGaitInput()),
                    List.of(MechaStateActions.enableGaitInput()), NO_SUBGRAPHS);
        }

        // 组装非 idle 节点列表（剔除 null）
        var extraNodes = new java.util.ArrayList<StateNode>();
        extraNodes.add(creepNode);
        extraNodes.add(jogNode);
        extraNodes.add(driftNode);
        extraNodes.add(dodgeNode);
        extraNodes.add(stunNode);
        if (sprintNode != null) extraNodes.add(sprintNode);
        if (hardLandNode != null) extraNodes.add(hardLandNode);

        return new StateMachineGraph(idleNode, extraNodes);
    }
}
