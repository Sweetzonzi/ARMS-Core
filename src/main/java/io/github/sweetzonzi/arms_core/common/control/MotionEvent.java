package io.github.sweetzonzi.arms_core.common.control;

/** 权威动作结果，按发生顺序随增量包交付。开火事件保留出膛当步的姿态。 */
public enum MotionEvent {
    JUMP, LAND, HIP_FIRE, AIM_FIRE
}
