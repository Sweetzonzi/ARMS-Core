package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableKey;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.preset.GaitSubGraphs;
import kotlin.jvm.JvmClassMappingKt;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/** 慢走和常跑共用四向选择，正向片段由步态决定。方向保存在每台机体的表现变量中。 */
enum WalkDirection {
    FORWARD(MechaAnimPreset.WALK, 0f),
    BACK(MechaAnimPreset.WALK_BACK, .5f),
    LEFT(MechaAnimPreset.WALK_LEFT, .5f),
    RIGHT(MechaAnimPreset.WALK_RIGHT, 0f);

    private static final StateVariableKey<WalkDirection> DIRECTION = new StateVariableKey<>(
            ResourceLocation.fromNamespaceAndPath("arms_core", "walk_direction"),
            JvmClassMappingKt.getKotlinClass(WalkDirection.class), FORWARD);
    final String clip;
    // 以正走右脚迈出为第一个半周期。后退和左移的第一个摆动脚是左脚。
    final float phaseOffset;

    WalkDirection(String clip, float phaseOffset) {
        this.clip = clip;
        this.phaseOffset = phaseOffset;
    }

    /** 起步按主轴选择。换轴时要求另一轴速度超过当前轴的 1.2 倍，避免沿对角线反复切换。 */
    static WalkDirection select(double left, double forward, @Nullable WalkDirection previous) {
        double x = Math.abs(left), z = Math.abs(forward);
        double stop = GaitSubGraphs.STOP_SPEED_THRESHOLD;
        if (x * x + z * z < stop * stop) return previous != null ? previous : FORWARD;
        WalkDirection side = left > 0 ? LEFT : RIGHT;
        WalkDirection longitudinal = forward > 0 ? FORWARD : BACK;
        if (previous == side && z <= x * 1.2) return side;
        if (previous == longitudinal && x <= z * 1.2) return longitudinal;
        return x > z ? side : longitudinal;
    }

    static WalkDirection current(MultiAnimStateMachine machine) {
        return machine.getVariables().get(DIRECTION);
    }

    /** 进入新档位由节点动作起播，同档换向才需要手动对齐步相。 */
    static void advance(MultiAnimStateMachine stand, MechaMolangContext context, boolean reset) {
        var v = stand.getVariables();
        if (v.get(LOCOMOTION_MODE) != LocomotionMode.WALK || !v.get(IS_STANDING)
                || !MechaPresentationGraphs.showGround(v) || !(v.get(IS_CREEPING) || v.get(IS_JOGGING))) return;
        boolean moving = stand.getCurrentNode().getName().equals(v.get(IS_JOGGING) ? "move" : "creep");
        WalkDirection previous = current(stand);
        var velocity = context.localVelocity();
        // 逻辑档位可先于实速建立。只在方向尚不可测时用获准输入给首个片段定向。
        float stop = GaitSubGraphs.STOP_SPEED_THRESHOLD;
        boolean starting = (!moving || reset) && velocity.x() * velocity.x() + velocity.z() * velocity.z() < stop * stop;
        WalkDirection next = starting ? select(velocity.intentLeft(), velocity.intentForward(), null)
                : select(velocity.x(), velocity.z(), moving && !reset ? previous : null);
        if (next == previous) return;
        v.set(DIRECTION, next);
        if (moving) MechaPlayAnimAction.changeWalk(stand, previous, next,
                v.get(IS_JOGGING) ? MechaAnimPreset.RUN : MechaAnimPreset.WALK);
    }
}
