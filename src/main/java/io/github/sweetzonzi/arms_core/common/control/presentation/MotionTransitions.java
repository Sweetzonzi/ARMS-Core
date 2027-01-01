package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent.Kind;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;

import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/** 一次性动作只在本地计时。每步校验当前姿态，缺片或没有结束回调时也能退出。 */
final class MotionTransitions {
    private Kind playing;
    private float remaining;

    /**
     * 双端物理线程按动作先后选择起落过渡，着地力度只影响声音。
     * @param v 本步表现变量
     * @param dt 物理步长（秒）
     * @param events 本步交付的有序动作
     * @param reset 是否清空过渡
     */
    void advance(StateVariableContainer v, float dt, List<MotionEvent> events, boolean reset) {
        if (playing != null) {
            remaining -= dt;
            if (reset || remaining <= 1e-6f) playing = null;
        }
        for (MotionEvent event : events) {
            if (event.kind() != Kind.JUMP && !event.isLanding()) continue;
            playing = event.kind() == Kind.JUMP ? Kind.JUMP : Kind.LAND;
            remaining = playing == Kind.JUMP ? MechaAnimPreset.DRIVE_JUMP_START_SECONDS
                    : MechaAnimPreset.DRIVE_JUMP_END_SECONDS;
        }
        // 同批可经历多次起落，只有最终姿态仍允许的过渡可以播放。
        if (v.get(LOCOMOTION_MODE) != LocomotionMode.DRIVE
                || playing == Kind.JUMP && !(v.get(IS_AIRBORNE) && v.get(AIR_CONFIRMED)
                        && (v.get(IS_FALLING) || v.get(IS_JUMP_BOOSTING) || v.get(IS_AIR_BOOSTING)
                            || v.get(IS_DESCENT_ASSISTING)))
                || playing == Kind.LAND && !MechaPresentationGraphs.showGround(v)) {
            playing = null;
        }
        v.set(PLAY_TAKEOFF, playing == Kind.JUMP);
        v.set(PLAY_LANDING, playing == Kind.LAND);
    }
}
