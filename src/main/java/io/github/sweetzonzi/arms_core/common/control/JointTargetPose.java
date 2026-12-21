package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import io.github.sweetzonzi.machine_max.common.mech.assembly.JointFrames;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/** 从关节安装帧和动画或伺服目标还原无外力时的子刚体目标。工作区由单个控制器复用。 */
public final class JointTargetPose {
    private final float[] coordinates = new float[6];
    private New6Dof bound;
    private JointFrames frames;

    /** 每个运动关节独享一份。驱动接管和释放都可能改变 Bullet 的旋转顺序。 */
    public void compose(Matrix4f parent, New6Dof joint, @Nullable AdvancedConnector drive, boolean fromA, Matrix4f child) {
        var order = joint.getRotationOrder();
        if (bound != joint || frames.order != order) {
            frames = new JointFrames(joint, order);
            bound = joint;
        }
        for (int i = 0; i < coordinates.length; i++) coordinates[i] = target(joint, drive, i);
        frames.compose(parent, fromA, coordinates, child);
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
