package io.github.sweetzonzi.arms_core.common.control;

/** 步行根约束的高度轨迹，所有高度均相对当前支撑面（m）。 */
final class SupportHeight {
    private static final float MAX_SPEED = 3f;

    private SupportHeight() {}

    /**
     * 从上步指令继续追踪动画。单向限位无法向下拉，起身末段按半个重力加速度预留制动距离。
     * 低顶压住髋部时还要限制指令领先实测高度的距离，避免解除遮挡后一次释放积累的误差。
     */
    static float advance(float command, float target, float measured, float gravity, float dt) {
        float error = target - command;
        float speed = error > 0f ? Math.min(MAX_SPEED, (float) Math.sqrt(gravity * error)) : MAX_SPEED;
        float next = command + Math.clamp(error, -speed * dt, speed * dt);
        return Math.min(next, measured + MAX_SPEED * dt / MechaRootConstraint.FLOOR_ERP);
    }
}
