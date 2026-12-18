package io.github.sweetzonzi.arms_core.common.control.state;

import cn.solarmoon.spark_core.gas.GameplayTagContainer;
import cn.solarmoon.spark_core.state_machine.graph.StateGraphController;
import cn.solarmoon.spark_core.state_machine.graph.StateNode;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.debug.MechaStateTrace;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.preset.GaitSubGraphs;
import io.github.sweetzonzi.arms_core.common.control.state.preset.PostureLogicGraphs;
import io.github.sweetzonzi.arms_core.common.control.state.preset.VerticalSubGraphs;

import java.util.LinkedHashMap;
import java.util.Map;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/**
 * 机娘逻辑层控制器 —— 封装 posture 顶层状态机及其子控制器。
 *
 * <p>
 * 生命周期要求：构造完成后控制器处于 <b>stopped</b> 状态，必须先调用
 * {@link #reset()} 或 {@link #start()} 才能接收事件或推进。
 * </p>
 *
 * <p>
 * 子控制器激活/关闭机制（继承自 {@link StateGraphController}）：
 * <ol>
 *   <li>构造时传入全部子控制器到 {@code children} Map（均为 stopped 状态）</li>
 *   <li>posture 状态机进入某节点时，查找该节点声明的 {@code subGraphs} 键名</li>
 *   <li>匹配的 children 被 {@code start()} 并加入 {@code activeChildren}</li>
 *   <li>离开节点时，活跃子控全部 {@code stop()} + 清空</li>
 * </ol>
 *
 * <p>
 * 使用方式（MechaControl 端）：
 * <pre>
 *   // 1. 构造（容器由 MechaControl 创建，表现层也共用）
 *   StateVariableContainer vars = new StateVariableContainer();
 *   GameplayTagContainer tags = new GameplayTagContainer();
 *   MechaLogicStateMachine logic = new MechaLogicStateMachine(vars, tags);
 *
 *   // 2. 启动（stopped → 进入初始节点）
 *   logic.reset();  // 或 start()
 *
 *   // 3. 每帧：写入快照 + 控制器状态到 variables
 *   logic.getVariables().set(ON_GROUND, body.isOnGround());
 *   logic.getVariables().set(HAS_INPUT, snapshot.moveWorld().present());
 *   logic.getVariables().set(TRY_CROUCH, snapshot.tryCrouch()); // 蹲伏请求是连续量，由姿态图决定 stand ↔ crouch
 *   // ...
 *
 *   // 4. 注入离散事件（broadcastEvent 沿活跃树递归传播）
 *   if (pendingEvents.contains(TOGGLE_PRONE)) logic.broadcastEvent("prone");
 *   if (pendingEvents.contains(DODGE))        logic.broadcastEvent("dodge");
 *   if (pendingEvents.contains(TOGGLE_FLY))   logic.broadcastEvent("fly");
 *
 *   // 5. 驱动状态机（dt 为物理步长，驱动 stateTime / controllerTime 累积）
 *   logic.progress(dt);  // 递归驱动子控 + 自身 auto 转移
 *
 *   // 6. 读取产出变量
 *   Posture posture = logic.getVariables().get(POSTURE);
 *   Gait gait       = logic.getVariables().get(GAIT);
 *   Vertical vert   = logic.getVariables().get(VERTICAL);
 * </pre>
 *
 * @author Sweetzonzi
 */
public class MechaLogicStateMachine extends StateGraphController {

    private final MechaStateTrace.TransitionHook traceHook =
            new MechaStateTrace.TransitionHook("logic.posture");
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
        this(variables, tags, Map.of(
                "stand_gait",  new TracedChild("logic.stand_gait", GaitSubGraphs.STAND, variables, tags),
                "stand_vert",  new TracedChild("logic.stand_vert", VerticalSubGraphs.STAND, variables, tags),
                "air_gait",    new TracedChild("logic.air_gait", GaitSubGraphs.AIR, variables, tags),
                "air_vert",    new TracedChild("logic.air_vert", VerticalSubGraphs.AIR, variables, tags),
                "water_gait",  new TracedChild("logic.water_gait", GaitSubGraphs.WATER, variables, tags),
                "crouch_gait", new TracedChild("logic.crouch_gait", GaitSubGraphs.CROUCH, variables, tags),
                "prone_gait",  new TracedChild("logic.prone_gait", GaitSubGraphs.PRONE, variables, tags)
        ));
    }

    private MechaLogicStateMachine(StateVariableContainer variables, GameplayTagContainer tags,
                                   Map<String, StateGraphController> childMachines) {
        super(PostureLogicGraphs.GRAPH, childMachines, variables, tags);
        this.childMachines = childMachines;
    }

    /** 当前逻辑树各控制器的节点名，停用的子图显式返回 inactive。 */
    public Map<String, String> snapshotStates() {
        Map<String, String> states = new LinkedHashMap<>();
        states.put("logic.posture", getCurrentNode().getName());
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
    @Override
    public void progress(float dt) {
        super.progress(dt);
        updateInputPermissions();
        resolveLocomotion();
    }

    /**
     * 合并 posture、gait 和 vertical 的输入许可。
     * 没有 vertical 子机的 posture 不读取上一个 vertical 子机遗留的输出。
     */
    private void updateInputPermissions() {
        StateVariableContainer variables = getVariables();
        Posture posture = variables.get(POSTURE);
        boolean postureAllowsMove = posture != Posture.RIDING && posture != Posture.RAGDOLL;
        // 土狼宽限只在离地后的 air 姿态补位，不放开 crouch / prone / water / ragdoll 等其它姿态。
        boolean coyoteAllowsJump = variables.get(COYOTE_JUMP_AVAILABLE) && posture == Posture.AIR;
        boolean postureAllowsJump = posture == Posture.STAND || coyoteAllowsJump;
        boolean hasVerticalMachine = posture == Posture.STAND || posture == Posture.AIR;

        boolean verticalAllowsMove = !hasVerticalMachine || variables.get(VERTICAL_CAN_MOVE);
        boolean verticalAllowsJump = !hasVerticalMachine || variables.get(VERTICAL_CAN_JUMP) || coyoteAllowsJump;

        boolean mobile = variables.get(LOCOMOTION_MODES) != 0;
        variables.set(CAN_MOVE,
                mobile && postureAllowsMove && variables.get(GAIT_CAN_MOVE) && verticalAllowsMove);
        variables.set(CAN_JUMP,
                mobile && postureAllowsJump && variables.get(GAIT_CAN_JUMP) && verticalAllowsJump);
    }

    /** 姿态树完成裁决后消费一次切换请求。能力丢失即使在硬直中也生效。 */
    private void resolveLocomotion() {
        var vars = getVariables();
        int available = vars.get(LOCOMOTION_MODES);
        boolean cycle = vars.get(EVENT_TOGGLE_DRIVE) && vars.get(POSTURE) == Posture.STAND
                && canMove() && vars.get(GAIT) != Gait.DODGE;
        vars.set(LOCOMOTION_MODE, vars.get(LOCOMOTION_MODE).select(available, cycle));
    }

    /** 当前逻辑状态是否允许水平移动。 */
    public boolean canMove() {
        return getVariables().get(CAN_MOVE);
    }

    /** 当前逻辑状态是否允许开始跳跃。 */
    public boolean canJump() {
        return getVariables().get(CAN_JUMP);
    }

    // ═══════════════════════════════════════════════
    // 调试日志（生产环境关闭）
    // ═══════════════════════════════════════════════

    private static final boolean DEBUG_LOG = false;

    @Override
    public void onTriggered(ActionEvent event, StateNode source, StateNode target) {
        super.onTriggered(event, source, target);
        traceHook.onTriggered(event, source, target);
        if (DEBUG_LOG && target != null && event.getType() != null) {
            ARMS.LOGGER.debug("[MechaLogic] {} --({})--> {}",
                    source != null ? source.getName() : "?",
                    event.getType(),
                    target.getName());
        }
    }

    @Override
    public void onEntry(StateNode node) {
        super.onEntry(node);
        // StateGraphController.start() 不可重载；在根节点 entry 后覆盖 start/reset 路径。
        updateInputPermissions();
        traceHook.onEntry(node);
        if (DEBUG_LOG) {
            ARMS.LOGGER.debug("[MechaLogic] >> 进入 {}", node.getName());
        }
    }

    @Override
    public void onExit(StateNode node) {
        traceHook.onExit(node);
        if (DEBUG_LOG) {
            ARMS.LOGGER.debug("[MechaLogic] << 离开 {}", node.getName());
        }
        super.onExit(node);
    }

    private static final class TracedChild extends StateGraphController {
        private final MechaStateTrace.TransitionHook traceHook;

        private TracedChild(String name, cn.solarmoon.spark_core.state_machine.graph.StateMachineGraph graph,
                            StateVariableContainer variables, GameplayTagContainer tags) {
            super(graph, Map.of(), variables, tags);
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
