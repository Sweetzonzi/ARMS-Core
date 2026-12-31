package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;

import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/** 一次性动作只在本地计时。每步校验当前姿态，缺片或没有结束回调时也能退出。 */
final class MotionTransitions {
    private MotionEvent playing;
    private float remaining;

    void advance(StateVariableContainer v, float dt, List<MotionEvent> events, boolean reset) {
        if (playing != null) {
            remaining -= dt;
            if (reset || remaining <= 1e-6f) playing = null;
        }
        for (MotionEvent event : events) {
            if (event != MotionEvent.JUMP && event != MotionEvent.LAND) continue;
            playing = event;
            remaining = event == MotionEvent.JUMP ? MechaAnimPreset.DRIVE_JUMP_START_SECONDS
                    : MechaAnimPreset.DRIVE_JUMP_END_SECONDS;
        }
        // 同批可经历多次起落，只有最终姿态仍允许的过渡可以播放。
        if (v.get(LOCOMOTION_MODE) != LocomotionMode.DRIVE
                || playing == MotionEvent.JUMP && !(v.get(IS_AIRBORNE) && v.get(AIR_CONFIRMED)
                        && (v.get(IS_FALLING) || v.get(IS_JUMP_BOOSTING) || v.get(IS_AIR_BOOSTING)
                            || v.get(IS_DESCENT_ASSISTING)))
                || playing == MotionEvent.LAND && !MechaPresentationGraphs.showGround(v)) {
            playing = null;
        }
        v.set(PLAY_TAKEOFF, playing == MotionEvent.JUMP);
        v.set(PLAY_LANDING, playing == MotionEvent.LAND);
    }
}
