package io.github.sweetzonzi.arms_core.common.control.state;

import cn.solarmoon.spark_core.gas.GameplayTagContainer;
import cn.solarmoon.spark_core.state_machine.graph.StateGraphController;
import cn.solarmoon.spark_core.state_machine.graph.StateNode;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import cn.solarmoon.spark_core.state_machine.graph.StateMachineGraph;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.preset.LocomotionLogicGraph;
import io.github.sweetzonzi.arms_core.common.debug.MechaStateTrace;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.preset.GaitSubGraphs;
import io.github.sweetzonzi.arms_core.common.control.state.preset.PostureLogicGraphs;
import io.github.sweetzonzi.arms_core.common.control.state.preset.VerticalSubGraphs;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/** 姿态树和驱动图共享同一份物理步输入。姿态变化只重启所属的步态和垂直子图。 */
public final class MechaLogicStateMachine {
    private final StateVariableContainer variables;
    private final StateGraphController postureGraph;
    private final StateGraphController locomotion;
    private final ArrayList<String> locomotionEvents = new ArrayList<>();
    private final Map<String, StateGraphController> childMachines;

    /**
     * 构造逻辑层控制器，包含 posture 顶层状态机及全部子控。
     * <p>
     * 子控键名需与 {@link PostureLogicGraphs} 中各节点声明的 subGraphs 键名一致。
     * 所有子控共享外部传入的 {@code variables} 和 {@code tags} 容器，
     * 确保快照写入（HAS_INPUT 等）与子控条件求值在同一容器上。
     *
     * @param variables 共享变量容器（由 MechaControl 创建，表现层也共用）
     * @param tags      共享标签容器
     */
    public MechaLogicStateMachine(StateVariableContainer variables, GameplayTagContainer tags) {
        this(variables, tags, ArmsFrame.Locomotion.DEFAULT);
    }

    public MechaLogicStateMachine(StateVariableContainer variables, GameplayTagContainer tags,
                                  ArmsFrame.Locomotion config) {
        this.variables = variables;
        childMachines = Map.of(
                "stand_gait",  new TracedGraph("logic.stand_gait", GaitSubGraphs.STAND, variables, tags),
                "stand_vert",  new TracedGraph("logic.stand_vert", VerticalSubGraphs.STAND, variables, tags),
                "air_gait",    new TracedGraph("logic.air_gait", GaitSubGraphs.AIR, variables, tags),
                "air_vert",    new TracedGraph("logic.air_vert", VerticalSubGraphs.AIR, variables, tags),
                "water_gait",  new TracedGraph("logic.water_gait", GaitSubGraphs.WATER, variables, tags),
                "crouch_gait", new TracedGraph("logic.crouch_gait", GaitSubGraphs.CROUCH, variables, tags),
                "prone_gait",  new TracedGraph("logic.prone_gait", GaitSubGraphs.PRONE, variables, tags)
        );
        postureGraph = new TracedGraph("logic.posture", PostureLogicGraphs.GRAPH, childMachines, variables, tags);
        locomotion = new TracedGraph("logic.locomotion", LocomotionLogicGraph.forFrame(config), variables, tags);
    }

    public StateVariableContainer getVariables() { return variables; }

    public void start() {
        postureGraph.start();
        locomotion.start();
        updateInputPermissions();
    }

    public void stop() {
        locomotionEvents.clear();
        locomotion.stop();
        postureGraph.stop();
    }

    public void reset() {
        stop();
        start();
    }

    /** 喷口与腿都未实际出力时，本步清退闪避，按当前输入重选步态。 */
    public void rejectDodge() {
        if (variables.get(GAIT) != Gait.DODGE) return;
        var gait = childMachines.get(variables.get(POSTURE).molangName() + "_gait");
        if (gait != null && gait.isStarted()) {
            gait.reset();
            gait.triggerEvent(null);
            updateInputPermissions();
        }
    }

    public void broadcastEvent(String event) {
        boolean dodging = variables.get(GAIT) == Gait.DODGE;
        postureGraph.broadcastEvent(event);
        // 闪避方向和冲量只在步态图首次接受请求时生效。拒绝和重复请求不能单独触发换形。
        if ("dodge".equals(event) && (dodging || variables.get(GAIT) != Gait.DODGE)) return;
        if (locomotion.getCurrentNode().getEventTransitions().containsKey(event)) locomotionEvents.add(event);
    }

    /** 当前逻辑树各控制器的节点名，停用的子图显式返回 inactive。 */
    public Map<String, String> snapshotStates() {
        Map<String, String> states = new LinkedHashMap<>();
        states.put("logic.posture", postureGraph.getCurrentNode().getName());
        states.put("logic.locomotion", locomotion.getCurrentNode().getName());
        for (Map.Entry<String, StateGraphController> entry : childMachines.entrySet()) {
            StateGraphController child = entry.getValue();
            states.put("logic." + entry.getKey(), child.isStarted()
                    ? child.getCurrentNode().getName() : "<inactive>");
        }
        return states;
    }

    /**
     * 完成所有活跃子机和 posture 推进后，再合并本帧最终输入许可。
     *
     * @param dt 本帧物理步长 (s)，透传给基类用于 stateTime / controllerTime 累积
     */
    public void progress(float dt) {
        Posture before = variables.get(POSTURE);
        boolean dodging = variables.get(GAIT) == Gait.DODGE;
        float modifier = dodging ? variables.get(MOVE_SPEED_MODIFIER) : 0f;
        postureGraph.progress(dt);
        Posture after = variables.get(POSTURE);
        if (dodging && (before == Posture.STAND && after == Posture.AIR
                || before == Posture.AIR && after == Posture.STAND)) {
            carryDodge(before, after, modifier);
        }
        var previousMode = variables.get(LOCOMOTION_MODE);
        locomotion.progress(dt);
        // 先处理失效、手动操作和自动边。只向原模式交付本步事件，首次成功后丢弃其余事件。
        if (previousMode == variables.get(LOCOMOTION_MODE)) {
            for (int i = 0; i < locomotionEvents.size(); i++) {
                if (locomotion.triggerEvent(locomotionEvents.get(i)).getTargetNode() != null) break;
            }
        }
        locomotionEvents.clear();
        if (previousMode != variables.get(LOCOMOTION_MODE)) {
            // 模式选择依赖本步姿态。切换后只重判活跃步态的自动边，不能再累计一次动作时长。
            var gait = childMachines.get(variables.get(POSTURE).molangName() + "_gait");
            if (gait != null && gait.isStarted()) gait.triggerEvent(null);
        }
        // air_vert 可能刚在姿态转换时启动，本步就要选到驱动图对应的空中状态。
        if (after == Posture.AIR) {
            var mode = variables.get(LOCOMOTION_MODE);
            if ((mode == LocomotionMode.HOVER) != variables.get(IS_HOVERING)
                    || (mode == LocomotionMode.FLIGHT) != variables.get(IS_FLYING)) {
                childMachines.get("air_vert").triggerEvent("propulsion");
            } else if (previousMode != mode || before != after) {
                // 离地或切换地面驱动时，按目标模式的喷口权限判定本步持续助推。
                childMachines.get("air_vert").triggerEvent(null);
            }
        }
        updateInputPermissions();
    }

    /**
     * 物理线程交接斜向闪避。姿态图先推进子图再换姿态，退出图的驻留时间已包含本步。
     * 只在新步态图恢复节点和计时，动作请求、换形、蹬地和点火都只在首次进入时发生。
     * @param before 本步开始时的站立或空中姿态
     * @param after 本步切入的空中或站立姿态
     * @param modifier 进入闪避时保留的控制力倍率
     */
    private void carryDodge(Posture before, Posture after, float modifier) {
        var previous = childMachines.get(before.molangName() + "_gait");
        if (!previous.getCurrentNode().getName().equals(Gait.DODGE.molangName())) return;
        var current = childMachines.get(after.molangName() + "_gait");
        variables.set(MOVE_SPEED_MODIFIER, modifier);
        current.triggerEvent("dodge");
        current.progress(previous.getStateTime());
    }

    /**
     * 合并 posture、gait 和 vertical 的输入许可。
     * 没有 vertical 子机的 posture 不读取上一个 vertical 子机遗留的输出。
     */
    private void updateInputPermissions() {
        Posture posture = variables.get(POSTURE);
        boolean postureAllowsMove = posture != Posture.RIDING && posture != Posture.RAGDOLL;
        // 土狼宽限只在离地后的 air 姿态补位，不放开 crouch / prone / water / ragdoll 等其它姿态。
        boolean coyoteAllowsJump = variables.get(COYOTE_JUMP_AVAILABLE) && posture == Posture.AIR;
        boolean postureAllowsJump = posture == Posture.STAND || coyoteAllowsJump;
        boolean hasVerticalMachine = posture == Posture.STAND || posture == Posture.AIR;

        boolean verticalAllowsMove = !hasVerticalMachine || variables.get(VERTICAL_CAN_MOVE);
        boolean verticalAllowsJump = !hasVerticalMachine || variables.get(VERTICAL_CAN_JUMP) || coyoteAllowsJump;

        LocomotionMode mode = variables.get(LOCOMOTION_MODE);
        boolean mobile = mode.availableIn(variables.get(LOCOMOTION_MODES));
        // 滑行中按下或松开方向键都可能留在同一节点，控制力倍率随本步输入更新。
        if (variables.get(GAIT) == Gait.DRIFT) {
            variables.set(MOVE_SPEED_MODIFIER, GaitSubGraphs.driveGear(variables).bit() != 0
                    ? posture.speedModifier() : 0f);
        }
        variables.set(CAN_MOVE,
                postureAllowsMove && variables.get(GAIT_CAN_MOVE) && verticalAllowsMove
                        && GaitSubGraphs.requestedGear(variables) != Gait.IDLE);
        variables.set(CAN_JUMP,
                mobile && (mode == LocomotionMode.WALK || mode == LocomotionMode.DRIVE || mode == LocomotionMode.SLIDE)
                        && variables.get(HAS_JUMP_IMPULSE) && postureAllowsJump
                        && variables.get(GAIT_CAN_JUMP) && verticalAllowsJump);
    }

    /** 当前逻辑状态是否允许水平移动。 */
    public boolean canMove() {
        return getVariables().get(CAN_MOVE);
    }

    /** 当前逻辑状态是否允许开始跳跃。 */
    public boolean canJump() {
        return getVariables().get(CAN_JUMP);
    }

    private static final class TracedGraph extends StateGraphController {
        private final MechaStateTrace.TransitionHook traceHook;
        private LogicMolangContext context;

        @Override
        public LogicMolangContext getMolangContext() {
            if (context == null) context = new LogicMolangContext(getVariables());
            return context;
        }

        private TracedGraph(String name, StateMachineGraph graph,
                            StateVariableContainer variables, GameplayTagContainer tags) {
            this(name, graph, Map.of(), variables, tags);
        }

        private TracedGraph(String name, StateMachineGraph graph, Map<String, StateGraphController> children,
                            StateVariableContainer variables, GameplayTagContainer tags) {
            super(graph, children, variables, tags);
            this.traceHook = new MechaStateTrace.TransitionHook(name);
        }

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
            traceHook.onExit(node);
            super.onExit(node);
        }
    }
}
