package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;

/** 创造推进器的速度控制。输入是世界水平单位方向和独立的升降轴，速度单位为 m/s。 */
final class HoverController {
    private static final float CRUISE = 9f;
    private static final float SPRINT = 18f;
    private static final float CLIMB = 6f;
    private static final float RESPONSE_SECONDS = 0.125f;
    private static final float HORIZONTAL_ACCEL = 40f;
    private static final float VERTICAL_ACCEL = 32f;

    private HoverController() {}

    /** 返回重力积分前应施加的速度增量。水平按合矢量限幅，升降不占用平移额度。 */
    static Vector3f impulsePerMass(Vector3f velocity, float x, float z, float lift, boolean sprint,
                                   float gravity, float dt, Vector3f result) {
        float speed = sprint ? SPRINT : CRUISE;
        float dx = x * speed - velocity.x;
        float dz = z * speed - velocity.z;
        float dy = lift * CLIMB - velocity.y;
        float alpha = (float) -Math.expm1(-dt / RESPONSE_SECONDS);
        float lateral = Math.min(alpha, HORIZONTAL_ACCEL * dt / Math.max(1e-6f, (float) Math.hypot(dx, dz)));
        float limit = VERTICAL_ACCEL * dt;
        return result.set(dx * lateral, gravity * dt + Math.clamp(dy * alpha, -limit, limit), dz * lateral);
    }
}
