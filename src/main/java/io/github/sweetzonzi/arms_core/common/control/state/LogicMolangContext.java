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

    /** 物理线程读取飞行俯仰输入。
     * @return 归一化值 [-1,1]，抬头为正，飞行外为零
     */
    @QueryBinding("pitch_input")
    public double pitchInput() {
        return variables.get(FLIGHT_INPUT).getX();
    }

    /** 物理线程读取飞行偏航输入。
     * @return 归一化值 [-1,1]，右转为正，飞行外为零
     */
    @QueryBinding("yaw_input")
    public double yawInput() {
        return variables.get(FLIGHT_INPUT).getY();
    }

    /** 物理线程读取飞行滚转输入。
     * @return 归一化值 [-1,1]，右滚为正，飞行外为零
     */
    @QueryBinding("roll_input")
    public double rollInput() {
        return variables.get(FLIGHT_INPUT).getZ();
    }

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

    /**
     * 物理线程读取这一步的驾驶纵轴。
     * @return [-1, 1]，正值前推，负值反推，未输入为零
     */
    @QueryBinding("input_forward")
    public double inputForward() { return variables.get(StateVariableKeys.INPUT_FORWARD); }

    /**
     * 物理线程读取合速度，飞行时采用对地速度近似静风空速。
     * @return 三维速率（m/s），包含爬升和下落
     */
    @QueryBinding("air_speed")
    public double airSpeed() { return Math.hypot(groundSpeed(), verticalSpeed()); }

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
