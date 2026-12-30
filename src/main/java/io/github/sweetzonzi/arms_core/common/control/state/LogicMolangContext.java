package io.github.sweetzonzi.arms_core.common.control.state;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.molang.SparkMolangContext;
import cn.solarmoon.spark_core.molang.runtime.binding.QueryBinding;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/** 服务端转移条件读取当前物理步的共享变量，独立于动画进度和客户端插值。 */
public final class LogicMolangContext extends SparkMolangContext<IAnimatable<?>> {
    private final StateVariableContainer variables;

    /** 引擎通过公开无参构造扫描查询绑定。 */
    public LogicMolangContext() {
        this(new StateVariableContainer());
    }

    public LogicMolangContext(StateVariableContainer variables) {
        this.variables = variables;
    }

    @QueryBinding("is_posture")
    public double isPosture(String name) { return variables.get(POSTURE).molangName().equals(name) ? 1 : 0; }

    @QueryBinding("is_gait")
    public double isGait(String name) { return variables.get(GAIT).molangName().equals(name) ? 1 : 0; }

    @QueryBinding("is_vertical")
    public double isVertical(String name) { return variables.get(VERTICAL).molangName().equals(name) ? 1 : 0; }

    @QueryBinding("hover_deployment")
    public double hoverDeployment() { return variables.get(HOVER_DEPLOYMENT); }

    @QueryBinding("is_locomotion_mode")
    public double isMode(String name) { return variables.get(LOCOMOTION_MODE).molangName().equals(name) ? 1 : 0; }

    @QueryBinding("has_locomotion_mode")
    public double hasMode(String name) {
        var mode = LocomotionMode.fromMolangName(name);
        return mode != null && mode.availableIn(variables.get(LOCOMOTION_MODES)) ? 1 : 0;
    }

    @QueryBinding("is_on_ground")
    public double onGround() { return variables.get(StateVariableKeys.ON_GROUND) ? 1 : 0; }

    @QueryBinding("is_in_water")
    public double inWater() { return variables.get(IN_WATER) ? 1 : 0; }

    @QueryBinding("ground_speed")
    public double groundSpeed() { return variables.get(StateVariableKeys.SPEED); }

    @QueryBinding("vertical_speed")
    public double verticalSpeed() { return variables.get(StateVariableKeys.VERTICAL_SPEED); }

    @QueryBinding("energy")
    public double energy() { return variables.get(ENERGY); }

    @QueryBinding("has_input")
    public double hasInput() { return variables.get(HAS_INPUT) ? 1 : 0; }

    @QueryBinding("try_sprint")
    public double trySprint() { return variables.get(TRY_SPRINT) ? 1 : 0; }

    @QueryBinding("try_walk")
    public double tryWalk() { return variables.get(TRY_WALK) ? 1 : 0; }
}
