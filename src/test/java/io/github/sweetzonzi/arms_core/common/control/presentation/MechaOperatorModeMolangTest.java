package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.molang.MolangContextRegistry;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MechaOperatorModeMolangTest {
    @Test
    void operatorModeQueryFollowsSharedVariables() {
        var context = new MechaMolangContext();
        assertEquals(0, eval(context, "q.is_combat_mode"),
                "尚未注入变量容器时查询返回 0");
        assertEquals(0, eval(context, "q.is_explore_mode"),
                "尚未注入变量容器时查询返回 0");

        var vars = new StateVariableContainer();
        context.attachVariables(vars);
        assertEquals(1, eval(context, "q.is_explore_mode"));
        assertEquals(0, eval(context, "q.is_combat_mode"));

        vars.set(MechaStateVariableKeys.OPERATOR_MODE, OperatorMode.COMBAT);
        assertEquals(1, eval(context, "q.is_combat_mode"));
        assertEquals(0, eval(context, "q.is_explore_mode"));

        vars.set(MechaStateVariableKeys.OPERATOR_MODE, OperatorMode.EXPLORE);
        assertEquals(1, eval(context, "q.is_explore_mode"));
        assertEquals(0, eval(context, "q.is_combat_mode"));
    }

    private static double eval(MechaMolangContext context, String expression) {
        return MolangContextRegistry.compile(expression, context).evaluate(context);
    }
}
