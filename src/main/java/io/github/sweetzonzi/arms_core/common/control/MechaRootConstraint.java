package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyQuaternion;

import java.util.Objects;

/**
 * 用运动学锚点约束一个动态根刚体。所有操作在物理线程执行，维度关闭后的本地引用清理除外。
 * 控制器和根刚体均由调用方持有；本类只登记和移除锚点及根关节。
 */
public final class MechaRootConstraint {
    /** 约束策略只控制关节限位，控制器的水平位置和驱动力由持有者协调。 */
    public enum Policy { LOCKED, HORIZONTAL_FREE }

    /** 根姿态的误差增益（每秒）和补偿速度上限（弧度每秒）。 */
    private static final float ROOT_ANGULAR_GAIN = 30f;
    private static final float ROOT_MAX_ANGULAR_SPEED = 40f;
    /** 平移误差增益（每秒）和补偿速度上限（米每秒）。 */
    private static final float ROOT_POSITION_GAIN = 25f;
    private static final float ROOT_MAX_POSITION_SPEED = 6f;
    /** 身体模型的正面是局部 -Z，控制器的前轴是局部 +Z。 */
    private static final Quaternion BODY_FACING = new Quaternion(0f, 1f, 0f, 0f);
    private final PhysicsRigidBody controller;
    private Policy policy;
    /** 给核心约束提供可逐步移动和转向的运动学端点，约束冲量由该端点承担。 */
    private final PhysicsRigidBody anchor;
    private final New6Dof rootJoint;
    private final float coreHeightOffset;
    private final Transform targetPose = new Transform();
    private final Vector3f targetVelocity = new Vector3f();
    private final Vector3f positionCorrection = new Vector3f();
    private final Matrix3f relativeRotation = new Matrix3f();
    private final Quaternion rotationError = new Quaternion();
    /**
     * 本步写进锚点的线速度 / 角速度副本。
     * <p>
     * 运动学刚体的 {@code getLinearVelocity} 在 Minie 里带 {@code assert isDynamic()}，读不回来；
     * 这两个字段保存的是「求解器这一步看到的目标速度」，调试录制用它代替读取。
     */
    private final Vector3f anchorLinearVelocity = new Vector3f();
    private final Vector3f anchorAngularVelocity = new Vector3f();

    public MechaRootConstraint(PhysicsRigidBody controller, PhysicsRigidBody root, float coreHeightOffset) {
        this.controller = controller;
        this.coreHeightOffset = coreHeightOffset;
        anchor = new PhysicsRigidBody(new BoxCollisionShape(0.01f), 0f);
        anchor.setKinematic(true);
        anchor.setCollisionGroup(CollisionGroups.TRIGGER);
        anchor.setCollideWithGroups(CollisionGroups.NONE);
        anchor.setContactResponse(false);
        anchor.setPhysicsTransform(bodyTarget(controller.getTransform(targetPose), coreHeightOffset));

        // Y 不作中间轴，避免快速偏航超过 90° 时被分解成俯仰和侧滚。
        rootJoint = new New6Dof(anchor, root, Vector3f.ZERO, Vector3f.ZERO,
                new Matrix3f(), new Matrix3f(), RotationOrder.YXZ);
        setPolicy(Policy.LOCKED);
    }

    /**
     * 在求解前切换。Bullet 以下限大于上限表示自由轴，相等表示锁定。
     * 重新锁定前，持有者应对齐控制器与根刚体的水平位置和速度，避免关节瞬间纠偏。
     */
    public void setPolicy(Policy next) {
        Objects.requireNonNull(next);
        if (next == policy) return;
        for (int axis = 0; axis < 6; axis++) {
            boolean free = next == Policy.HORIZONTAL_FREE && (axis == 0 || axis == 2);
            rootJoint.set(MotorParam.LowerLimit, axis, free ? 1f : 0f);
            rootJoint.set(MotorParam.UpperLimit, axis, 0f);
        }
        policy = next;
    }

    /** 调用方先将根刚体加入同一空间。 */
    public void enter(PhysicsSpace space) {
        if (!space.contains(rootJoint.getBodyB())) throw new IllegalStateException("根刚体尚未加入目标物理空间");
        space.addCollisionObject(anchor);
        space.addJoint(rootJoint);
    }

    /** 运动学锚点刚体；调试录制需要读它的真实位姿。 */
    public PhysicsRigidBody anchor() {
        return anchor;
    }

    /** 本步写进锚点的线速度副本（运动学刚体的速度读不回来，见字段注释）。 */
    public Vector3f anchorLinearVelocity(Vector3f store) {
        return (store == null ? new Vector3f() : store).set(anchorLinearVelocity);
    }

    /** 本步写进锚点的角速度副本。 */
    public Vector3f anchorAngularVelocity(Vector3f store) {
        return (store == null ? new Vector3f() : store).set(anchorAngularVelocity);
    }

    /** 在控制器消费本步输入之后、Bullet 求解之前更新约束目标。 */
    public void followControllerStep() {
        followControllerStep(Transform.IDENTITY);
    }

    /** 每步从控制器重建目标，根动画只改变身体相对控制器的姿态。 */
    public void followControllerStep(Transform localPose) {
        bodyTarget(controller.getTransform(targetPose), coreHeightOffset);
        MyQuaternion.rotate(targetPose.getRotation(), localPose.getTranslation(), positionCorrection);
        if (policy == Policy.HORIZONTAL_FREE) {
            targetPose.getTranslation().y += positionCorrection.y;
            // Bullet 沿锚点局部 Y 约束高度。让锚点保持直立，用关节角限位传递身体倾角。
            anchor.setPhysicsTransform(targetPose);
            localPose.getRotation().toRotationMatrix(relativeRotation);
            RotationOrder.YXZ.matrixToEuler(relativeRotation, targetVelocity);
            for (int i = 0; i < 3; i++) {
                rootJoint.set(MotorParam.LowerLimit, 3 + i, targetVelocity.get(i));
                rootJoint.set(MotorParam.UpperLimit, 3 + i, targetVelocity.get(i));
            }
        } else {
            targetPose.getTranslation().addLocal(positionCorrection);
        }
        targetPose.getRotation().multLocal(localPose.getRotation()).normalizeLocal();
        if (policy == Policy.LOCKED) anchor.setPhysicsTransform(targetPose);
        var root = rootJoint.getBodyB();
        // 越障等直接位移不会体现在控制器速度里；用限速补偿追上位置误差。
        root.getPhysicsLocation(positionCorrection);
        targetPose.getTranslation().subtract(positionCorrection, positionCorrection);
        if (policy == Policy.HORIZONTAL_FREE) {
            // 只用竖直误差计算补偿，水平距离不占用限速额度。
            positionCorrection.x = positionCorrection.z = 0f;
        }
        positionCorrection.multLocal(ROOT_POSITION_GAIN);
        float correctionSpeed = positionCorrection.length();
        if (correctionSpeed > ROOT_MAX_POSITION_SPEED) {
            positionCorrection.multLocal(ROOT_MAX_POSITION_SPEED / correctionSpeed);
        }
        anchor.setLinearVelocity(controller.getLinearVelocity(targetVelocity).addLocal(positionCorrection));
        anchorLinearVelocity.set(targetVelocity);

        // 世界系最短旋转 target · inverse(actual)，限速作用于整个角速度修正向量。
        root.getPhysicsRotation(rotationError);
        MyQuaternion.conjugate(rotationError, rotationError);
        targetPose.getRotation().mult(rotationError, rotationError);
        float x = rotationError.getX(), y = rotationError.getY(), z = rotationError.getZ(), w = rotationError.getW();
        float length = (float) Math.sqrt(x * x + y * y + z * z);
        float angle = 2f * (float) Math.atan2(length, Math.abs(w));
        float gain = length < 1e-6f ? 2f * ROOT_ANGULAR_GAIN
                : Math.min(ROOT_MAX_ANGULAR_SPEED, angle * ROOT_ANGULAR_GAIN) / length;
        if (w < 0f) gain = -gain;
        controller.getAngularVelocity(targetVelocity).addLocal(x * gain, y * gain, z * gain);
        anchor.setAngularVelocity(targetVelocity);
        anchorAngularVelocity.set(targetVelocity);
        root.activate();
    }

    /** 就地把控制器位姿换算成根刚体目标。高度偏移沿世界 Y，模型前轴与控制器相反。 */
    public static Transform bodyTarget(Transform pose, float coreHeightOffset) {
        pose.getRotation().multLocal(BODY_FACING);
        pose.getTranslation().y += coreHeightOffset;
        return pose;
    }

    /** 持有者同步平移控制器与装配体，这里只平移锚点。 */
    public void warp(Vector3f delta) {
        anchor.setPhysicsLocation(anchor.getPhysicsLocation(null).addLocal(delta));
        controller.getLinearVelocity(anchorLinearVelocity);
        anchor.setLinearVelocity(anchorLinearVelocity);
    }

    /** 先拆关节再移除锚点，也可回滚只加入锚点的情况。 */
    public void leave(PhysicsSpace space) {
        if (rootJoint.getPhysicsSpace() == space) space.removeJoint(rootJoint);
        if (anchor.getCollisionSpace() == space) space.removeCollisionObject(anchor);
    }

    /** 离世或物理空间关闭后调用一次，解除两端刚体对关节的引用。 */
    public void release() {
        rootJoint.destroy();
    }
}
