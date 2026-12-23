package io.github.sweetzonzi.arms_core.common.control.state.preset;

import cn.solarmoon.spark_core.state_machine.graph.StateMachineGraph;
import cn.solarmoon.spark_core.state_machine.graph.StateNode;
import cn.solarmoon.spark_core.state_machine.graph.StateTransition;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.SimpleVariableCondition;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode.*;
import static io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions.writeVar;

/** 与姿态图并行。所有请求在当前物理步一次求值，进入节点才交接操控权。 */
public final class LocomotionLogicGraph {
    private LocomotionLogicGraph() {}

    public static final StateMachineGraph GRAPH = new StateMachineGraph(ground(WALK),
            List.of(ground(DRIVE), ground(SKIM), new StateNode(HOVER.molangName(),
                    List.of(land(WALK), land(DRIVE), land(SKIM)), List.of(writeVar(LOCOMOTION_MODE, HOVER)),
                    List.of(), Map.of())));

    private static StateNode ground(LocomotionMode mode) {
        var transitions = new java.util.ArrayList<StateTransition>();
        transitions.add(edge(HOVER, v -> v.get(EVENT_TOGGLE_FLY) && HOVER.availableIn(v.get(LOCOMOTION_MODES))
                && canSwitch(v)));
        for (var other : GROUND_MODES) {
            if (other == mode) continue;
            transitions.add(edge(other, v -> {
                int available = v.get(LOCOMOTION_MODES);
                if (!other.availableIn(available)) return false;
                if (!mode.availableIn(available)) return mode.groundFallback(available) == other;
                return v.get(EVENT_TOGGLE_DRIVE) && v.get(POSTURE) != Posture.WATER && canSwitch(v)
                        && mode.nextGroundMode(available) == other;
            }));
        }
        return new StateNode(mode.molangName(), List.copyOf(transitions),
                List.of(writeVar(LOCOMOTION_MODE, mode), writeVar(RETURN_MODE, mode)), List.of(), Map.of());
    }

    /** 主动关闭即刻撤力。被动失效和落地退出不受操作硬直阻塞。 */
    private static StateTransition land(LocomotionMode mode) {
        return edge(mode, v -> {
            int available = v.get(LOCOMOTION_MODES);
            return (!HOVER.availableIn(available) || v.get(HOVER_LANDED)
                    || v.get(POSTURE) == Posture.RIDING || v.get(POSTURE) == Posture.RAGDOLL
                    || v.get(EVENT_TOGGLE_FLY) && canSwitch(v))
                    && v.get(RETURN_MODE).groundFallback(available) == mode;
        });
    }

    private static boolean canSwitch(StateVariableContainer v) {
        Posture p = v.get(POSTURE);
        return (p == Posture.STAND || p == Posture.AIR || p == Posture.WATER)
                && v.get(GAIT_CAN_MOVE) && v.get(GAIT) != Gait.DODGE;
    }

    private static StateTransition edge(LocomotionMode mode, Predicate<StateVariableContainer> condition) {
        return new StateTransition(null, mode.molangName(), new SimpleVariableCondition(condition));
    }
}
