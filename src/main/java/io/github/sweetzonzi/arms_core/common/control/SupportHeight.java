package io.github.sweetzonzi.arms_core.common.control;

/** 步行与行驶共用的根约束高度轨迹，所有高度均相对当前支撑面（m）。 */
final class SupportHeight {
    static final float MAX_SPEED = 3f;

    private SupportHeight() {}

    /**
     * 收步时越棱目标可能退到脚下。沿用上步的实际竖直行程，以重力为加速度尺度制动后再反向。
     * 令下一步行程为 s、每步减量为 a，按 s + (s-a) + … 的制动距离反解可停住的行程。
     */
    static float settleDelta(float gap, float previous, float gravity, float dt) {
        float a = gravity * dt * dt;
        if (!(a > 0)) return gap;
        float stop = (float) (Math.sqrt(a * (2 * Math.abs(gap) + .25f * a)) - .5f * a);
        float goal = Math.copySign(Math.min(Math.abs(gap), stop), gap);
        return Math.clamp(goal, previous - a, previous + a);
    }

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
