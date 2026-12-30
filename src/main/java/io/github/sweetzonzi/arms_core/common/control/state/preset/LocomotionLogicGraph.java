package io.github.sweetzonzi.arms_core.common.control.state.preset;

import cn.solarmoon.spark_core.state_machine.graph.StateCondition;
import cn.solarmoon.spark_core.state_machine.graph.StateMachineGraph;
import cn.solarmoon.spark_core.state_machine.graph.StateNode;
import cn.solarmoon.spark_core.state_machine.graph.StateTransition;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.SimpleVariableCondition;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode.*;
import static io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions.writeVar;

/** 与姿态图并行。所有请求在当前物理步一次求值，进入节点才交接操控权。 */
public final class LocomotionLogicGraph {
    private LocomotionLogicGraph() {}

    public static final StateMachineGraph GRAPH = build(ArmsFrame.Locomotion.DEFAULT);

    public static StateMachineGraph forFrame(ArmsFrame.Locomotion config) {
        return config.walk().transitions().isEmpty() && config.drive().transitions().isEmpty()
                && config.slide().transitions().isEmpty() && config.skim().isEmpty() && config.hover().isEmpty()
                && config.flight().isEmpty() ? GRAPH : build(config);
    }

    private static StateMachineGraph build(ArmsFrame.Locomotion config) {
        return new StateMachineGraph(ground(WALK, config.walk().transitions()),
                List.of(ground(DRIVE, config.drive().transitions()), ground(SLIDE, config.slide().transitions()),
                        ground(SKIM, config.skim()), air(HOVER, config.hover()),
                        air(FLIGHT, config.flight().map(ArmsFrame.Flight::transitions).orElse(List.of()))));
    }

    /** 物理线程切换空中驱动，保留入场时的地面模式。
     * @param mode 悬浮或飞行
     * @param configured 素体声明的有序转移
     * @return 驱动节点
     */
    private static StateNode air(LocomotionMode mode, List<StateTransition> configured) {
        var edges = new ArrayList<StateTransition>();
        edges.add(enterAir(mode == HOVER ? FLIGHT : HOVER));
        for (var ground : GROUND_MODES) edges.add(edge(ground, v -> {
            int available = v.get(LOCOMOTION_MODES);
            boolean land = mode == HOVER ? v.get(HOVER_LANDED) : v.get(POSTURE) != Posture.AIR;
            boolean leave = v.get(mode == HOVER ? EVENT_TOGGLE_FLY : EVENT_TOGGLE_FLIGHT);
            return (!mode.availableIn(available) || land || leave && canSwitch(v)
                    || v.get(POSTURE) == Posture.RIDING || v.get(POSTURE) == Posture.RAGDOLL)
                    && v.get(RETURN_MODE).groundFallback(available) == ground;
        }));
        appendConfigured(edges, configured);
        return new StateNode(mode.molangName(), List.copyOf(edges),
                List.of(writeVar(LOCOMOTION_MODE, mode)), List.of(), Map.of());
    }

    /** 物理线程只允许已离地的机体进入飞行。
     * @param mode 目标空中驱动
     * @return 手动开关对应的转移
     */
    private static StateTransition enterAir(LocomotionMode mode) {
        return edge(mode, v -> v.get(mode == HOVER ? EVENT_TOGGLE_FLY : EVENT_TOGGLE_FLIGHT)
                && mode.availableIn(v.get(LOCOMOTION_MODES)) && canSwitch(v)
                && (mode != FLIGHT || v.get(POSTURE) == Posture.AIR));
    }

    private static StateNode ground(LocomotionMode mode, List<StateTransition> configured) {
        var transitions = new ArrayList<StateTransition>();
        transitions.add(enterAir(FLIGHT));
        transitions.add(enterAir(HOVER));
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
        appendConfigured(transitions, configured);
        return new StateNode(mode.molangName(), List.copyOf(transitions),
                List.of(writeVar(LOCOMOTION_MODE, mode), writeVar(RETURN_MODE, mode)), List.of(), Map.of());
    }

    /** 内置回退和手动切换优先。每次判定都取本步连通的驱动源。 */
    private static void appendConfigured(List<StateTransition> edges, List<StateTransition> configured) {
        for (var edge : configured) {
            var target = java.util.Objects.requireNonNull(LocomotionMode.fromMolangName(edge.getTarget()));
            var allowed = new SimpleVariableCondition(v -> {
                if (!target.availableIn(v.get(LOCOMOTION_MODES))) return false;
                if (target == FLIGHT && (v.get(POSTURE) != Posture.AIR || !canSwitch(v))) return false;
                // 仅获准进入闪避的这一次事件可以联动换形，持续闪避期间锁住其余主动切换。
                if ("dodge".equals(edge.getEvent())) return v.get(GAIT) == Gait.DODGE;
                if ("sprint".equals(edge.getEvent()) && target == DRIVE && v.get(DRIVE_STEERING_ONLY)) return false;
                return canSwitch(v);
            });
            edges.add(new StateTransition(edge.getEvent(), edge.getTarget(),
                    new StateCondition.All(List.of(allowed, edge.getCondition()))));
        }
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
