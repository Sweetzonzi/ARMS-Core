package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.joints.JointEnd;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AdvancedConnector;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/** 从关节安装帧和动画或伺服目标还原无外力时的子刚体目标。工作区由单个控制器复用。 */
final class JointTargetPose {
    private final Transform frame = new Transform();
    private final Matrix4f mount = new Matrix4f();
    private final Matrix4f relative = new Matrix4f();

    void compose(Matrix4f parent, New6Dof joint, @Nullable AdvancedConnector drive, boolean fromA, Matrix4f child) {
        relative.translation(target(joint, drive, 0), target(joint, drive, 1), target(joint, drive, 2));
        // Bullet 的目标角按旋转顺序分解逆相对旋转。复原 B 在 A 中的姿态时逆序、反号。
        String order = joint.getRotationOrder().name();
        for (int i = 2; i >= 0; i--) {
            switch (order.charAt(i)) {
                case 'X' -> relative.rotateX(-target(joint, drive, 3));
                case 'Y' -> relative.rotateY(-target(joint, drive, 4));
                case 'Z' -> relative.rotateZ(-target(joint, drive, 5));
            }
        }
        if (!fromA) relative.invertAffine();
        // T_B = T_A · frameA · relative · inverse(frameB)，逆向经过关节时交换两端。
        parent.mul(mount(joint, fromA ? JointEnd.A : JointEnd.B), child);
        child.mul(relative).mul(mount(joint, fromA ? JointEnd.B : JointEnd.A).invertAffine());
    }

    private Matrix4f mount(New6Dof joint, JointEnd end) {
        joint.getFrameTransform(end, frame);
        var v = frame.getTranslation();
        var q = frame.getRotation();
        return mount.translationRotate(v.x, v.y, v.z, q.getX(), q.getY(), q.getZ(), q.getW());
    }

    private static float target(New6Dof joint, @Nullable AdvancedConnector drive, int axis) {
        // 弹簧驱动可独立于伺服工作。被动平衡点不参与站高预测。
        if (drive != null) {
            float target = drive.animationTarget(axis);
            if (Float.isFinite(target)) return target;
        }
        if (joint.isMotorEnabled(axis) && joint.isServoEnabled(axis)) return joint.get(MotorParam.ServoTarget, axis);
        // 无目标的轮轴取中性姿态，锁定轴保留安装限位。
        float low = joint.get(MotorParam.LowerLimit, axis);
        float high = joint.get(MotorParam.UpperLimit, axis);
        return low <= high ? Math.clamp(0f, low, high) : 0f;
    }
}
