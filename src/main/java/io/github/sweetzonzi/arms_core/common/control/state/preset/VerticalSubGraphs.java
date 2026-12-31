package io.github.sweetzonzi.arms_core.common.control.state.preset;

import cn.solarmoon.spark_core.state_machine.graph.*;
import cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.graph.SimpleVariableCondition;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static io.github.sweetzonzi.arms_core.common.control.state.graph.SimpleVariableCondition.*;

/**
 * vertical（垂直）子状态机图常量。
 *
 * <pre>
 * 各 posture 的 vertical 支持范围：
 *   stand:  ground（离地后 posture 切 air，stand_vert 自然停用）
 *   air:    fall / jump_boost / air_boost / descent_assist / glide / hover / fly
 *   water:  无（水中不受重力约束）
 *   crouch: 无（跳跃被禁用，永远停在 ground）
 *   prone:  无（跳跃被禁用，永远停在 ground）
 * </pre>
 *
 * <p>
 * 地面起跳只施加一次冲量。离地后由 KCC 的蹬伸窗口优先控制 jump_boost，
 * 窗口外按住跳跃键请求 air_boost，下落时按住下降键请求 descent_assist。
 * 跳跃优先于缓降，闪避期间暂停两种持续喷口动作。
 *
 * <p>
 * 上升/下降的区分移交给表现层：air posture + fall vertical 统一表示空中无推力阶段，
 * 模组作者通过 {@code vertical_speed} 变量自行分支选择动画。
 *
 * @author Sweetzonzi
 */
public final class VerticalSubGraphs {

    private VerticalSubGraphs() {}

    // ═══════════════════════════════════════════════
    // 条件
    // ═══════════════════════════════════════════════

    private static final StateCondition COND_KCC_BOOSTING = isTrue(KCC_JUMP_BOOSTING);
    private static final StateCondition COND_KCC_NOT_BOOSTING = isFalse(KCC_JUMP_BOOSTING);

    // ═══════════════════════════════════════════════
    // 空常量复用
    // ═══════════════════════════════════════════════

    private static final List<StateTransition> NO_TRANSITIONS = List.of();
    private static final List<StateAction> NO_ACTIONS = List.of();
    private static final Map<String, StateMachineGraph> NO_SUBGRAPHS = Map.of();

    // ═══════════════════════════════════════════════
    // stand 的 vertical 图（仅 ground）
    // ═══════════════════════════════════════════════

    /** stand posture 的 vertical 子机：ground */
    public static final StateMachineGraph STAND = buildStandVert();

    private static StateMachineGraph buildStandVert() {
        // ground: 着地中；起跳冲量由 KCC 在 stand 姿态下即时施放，离地后 posture 切 air
        StateNode groundNode = new StateNode(
                Vertical.GROUND.molangName(),
                NO_TRANSITIONS,
                List.of(MechaStateActions.verticalFlags(Vertical.GROUND),
                        MechaStateActions.enableVerticalInput()),
                NO_ACTIONS, NO_SUBGRAPHS);

        return new StateMachineGraph(groundNode, List.of());
    }

    // ═══════════════════════════════════════════════
    // air 的 vertical 图
    // ═══════════════════════════════════════════════

    /** air posture 的 vertical 子机。 */
    public static final StateMachineGraph AIR = buildAirVert();

    /**
     * 构造物理线程运行的空中垂直图，悬浮由独立的驱动切换事件接管。
     * @return 以无动力飞行为入口的垂直图
     */
    private static StateMachineGraph buildAirVert() {
        var setFall      = MechaStateActions.verticalFlags(Vertical.FALL);
        var setJumpBoost = MechaStateActions.verticalFlags(Vertical.JUMP_BOOST);
        var setAirBoost  = MechaStateActions.verticalFlags(Vertical.AIR_BOOST);
        var setGlide     = MechaStateActions.verticalFlags(Vertical.GLIDE);
        var setHover     = MechaStateActions.verticalFlags(Vertical.HOVER);
        var fly = new StateTransition("propulsion", Vertical.FLY.molangName(),
                new SimpleVariableCondition(v -> v.get(LOCOMOTION_MODE) == LocomotionMode.FLIGHT));
        var coast = new StateTransition("propulsion", Vertical.FALL.molangName(),
                new SimpleVariableCondition(v -> v.get(LOCOMOTION_MODE).isGroundMode()));
        var engage = new StateTransition("propulsion", Vertical.HOVER.molangName(),
                new SimpleVariableCondition(v -> v.get(LOCOMOTION_MODE) == LocomotionMode.HOVER));

        Predicate<StateVariableContainer> canThrust = v -> !v.get(KCC_JUMP_BOOSTING)
                && v.get(GAIT_CAN_MOVE) && !v.get(IS_DODGING);
        var request = canThrust.and(v -> v.get(LOCOMOTION_MODE).availableIn(v.get(AIR_BOOST_REQUEST)));
        var descent = canThrust.and(v -> v.get(StateVariableKeys.VERTICAL_SPEED) < 0
                && !v.get(LOCOMOTION_MODE).availableIn(v.get(AIR_BOOST_REQUEST))
                && v.get(LOCOMOTION_MODE).availableIn(v.get(DESCENT_ASSIST_REQUEST)));
        var boost = new StateTransition(null, Vertical.AIR_BOOST.molangName(), new SimpleVariableCondition(request));
        var assist = new StateTransition(null, Vertical.DESCENT_ASSIST.molangName(), new SimpleVariableCondition(descent));
        var jump = new StateTransition(null, Vertical.JUMP_BOOST.molangName(), COND_KCC_BOOSTING);

        StateNode fallNode = new StateNode(
                Vertical.FALL.molangName(),
                List.of(
                        jump, boost, assist,
                        new StateTransition("glide_activate", Vertical.GLIDE.molangName(),
                                StateCondition.True.INSTANCE),
                        engage, fly
                ),
                List.of(setFall, MechaStateActions.enableVerticalMoveOnly()),
                NO_ACTIONS, NO_SUBGRAPHS);

        // 蹬伸结束时直接交接喷口，持续按住无需额外按键。
        StateNode jumpBoostNode = new StateNode(
                Vertical.JUMP_BOOST.molangName(),
                List.of(engage, fly, boost, assist,
                        new StateTransition(null, Vertical.FALL.molangName(), COND_KCC_NOT_BOOSTING)
                ),
                List.of(setJumpBoost, MechaStateActions.enableVerticalMoveOnly()),
                NO_ACTIONS, NO_SUBGRAPHS);

        StateNode airBoostNode = new StateNode(
                Vertical.AIR_BOOST.molangName(),
                List.of(engage, fly, jump, assist,
                        new StateTransition(null, Vertical.FALL.molangName(), new SimpleVariableCondition(request.negate()))),
                List.of(setAirBoost, MechaStateActions.enableVerticalMoveOnly()),
                NO_ACTIONS, NO_SUBGRAPHS);

        StateNode descentNode = new StateNode(
                Vertical.DESCENT_ASSIST.molangName(),
                List.of(engage, fly, jump, boost,
                        new StateTransition(null, Vertical.FALL.molangName(), new SimpleVariableCondition(descent.negate()))),
                List.of(MechaStateActions.verticalFlags(Vertical.DESCENT_ASSIST), MechaStateActions.enableVerticalMoveOnly()),
                NO_ACTIONS, NO_SUBGRAPHS);

        // glide: 鞘翅滑翔
        StateNode glideNode = new StateNode(
                Vertical.GLIDE.molangName(),
                List.of(
                        new StateTransition("glide_deactivate", Vertical.FALL.molangName(),
                                StateCondition.True.INSTANCE),
                        engage, fly
                ),
                List.of(setGlide, MechaStateActions.enableVerticalMoveOnly()),
                NO_ACTIONS, NO_SUBGRAPHS);

        StateNode hoverNode = new StateNode(Vertical.HOVER.molangName(), List.of(coast, fly),
                List.of(setHover, MechaStateActions.enableVerticalMoveOnly()), NO_ACTIONS, NO_SUBGRAPHS);
        StateNode flyNode = new StateNode(Vertical.FLY.molangName(), List.of(coast, engage),
                List.of(MechaStateActions.verticalFlags(Vertical.FLY), MechaStateActions.enableVerticalMoveOnly()),
                NO_ACTIONS, NO_SUBGRAPHS);
        return new StateMachineGraph(fallNode, List.of(jumpBoostNode, airBoostNode, descentNode, glideNode, hoverNode, flyNode));
    }
}
