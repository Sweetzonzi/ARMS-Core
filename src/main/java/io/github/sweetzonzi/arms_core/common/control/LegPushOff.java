package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;

/** 物理线程按承重腿汇总的一次蹬地能力。起跳和闪避只能选一个方向。 */
final class LegPushOff {
    float jumpImpulse, boostForce;
    float dodgeImpulse, dodgeLift;

    void clear() {
        jumpImpulse = boostForce = dodgeImpulse = dodgeLift = 0f;
    }

    void add(LocomotionAttr.PushOff leg) {
        jumpImpulse += leg.verticalImpulse();
        boostForce += leg.boostForce();
        if (leg.dodgeAngle() == 0f) {
            dodgeImpulse += leg.horizontalImpulse();
            return;
        }
        double angle = Math.toRadians(leg.dodgeAngle());
        dodgeImpulse += (float) (leg.horizontalImpulse() * Math.cos(angle));
        dodgeLift += (float) (leg.horizontalImpulse() * Math.sin(angle));
    }

    /**
     * 以支撑面为参考系，优先消去侧向和反向动量。冲量足够时，侧向抵消量和沿目标轴的
     * 加速量正交，平方和等于水平冲量预算的平方。预算不足时只沿待消动量的反方向蹬地。
     */
    Vector3f dodge(WorldDirection direction, float mass, float vx, float vz, Vector3f out) {
        double x = direction.x(), z = direction.z();
        double along = mass * (vx * x + vz * z);
        double side = mass * (vz * x - vx * z);
        double reverse = Math.min(0, along);
        double unwanted = Math.hypot(side, reverse);
        double forward;
        if (unwanted > dodgeImpulse) {
            double scale = dodgeImpulse / unwanted;
            forward = -reverse * scale;
            side *= scale;
        } else {
            forward = Math.sqrt(Math.max(0, (double) dodgeImpulse * dodgeImpulse - side * side));
        }
        return out.set((float) (forward * x + side * z), dodgeLift, (float) (forward * z - side * x));
    }
}
