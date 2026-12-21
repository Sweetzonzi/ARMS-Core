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
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame.Locomotion;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame.Mode;
import lombok.Getter;

/**
 * 用运动学锚点约束一个动态根刚体。所有操作在物理线程执行，维度关闭后的本地引用清理除外。
 * 控制器和根刚体均由调用方持有；本类只登记和移除锚点及根关节。
 */
public final class MechaRootConstraint {
    /** 单向限位每步修正的高度误差比例，供承重指令限制最大纠偏速度。 */
    static final float FLOOR_ERP = 0.2f;

    /** 在常用活动范围内近似无上界，避免无限值进入求解器的误差计算。 */
    private static final float FREE_HEIGHT = 1024f;
    private static final Quaternion BODY_FACING = new Quaternion(0f, 1f, 0f, 0f);
    private final PhysicsRigidBody controller;
    private final PhysicsRigidBody anchor;
    private final New6Dof rootJoint;
    private final Locomotion locomotion;
    private final Transform targetPose = new Transform();
    private final Vector3f targetAngles = new Vector3f();
    private final Matrix3f relativeRotation = new Matrix3f();
    private final Quaternion targetRotation = new Quaternion();
    /**
     * 本步写进锚点的线速度 / 角速度副本。
     * <p>
     * 运动学刚体的 {@code getLinearVelocity} 在 Minie 里带 {@code assert isDynamic()}，读不回来；
     * 这两个字段保存的是「求解器这一步看到的目标速度」，调试录制用它代替读取。
     */
    private final Vector3f anchorLinearVelocity = new Vector3f();
    private final Vector3f anchorAngularVelocity = new Vector3f();

    public MechaRootConstraint(PhysicsRigidBody controller, PhysicsRigidBody root) {
        this(controller, root, Locomotion.DEFAULT);
    }

    /**
     * 建立无接触锚点和自由平移的根关节。调用方先把运动参考根摆到初始目标位姿，锚点从该位姿起步，
     * 此后每步由 {@link #followControllerStep} 写入本步目标。
     */
    public MechaRootConstraint(PhysicsRigidBody controller, PhysicsRigidBody root, Locomotion locomotion) {
        this.controller = controller;
        this.locomotion = java.util.Objects.requireNonNull(locomotion, "locomotion");
        anchor = new PhysicsRigidBody(new BoxCollisionShape(0.01f), 0f);
        anchor.setKinematic(true);
        anchor.setCollisionGroup(CollisionGroups.TRIGGER);
        anchor.setCollideWithGroups(CollisionGroups.NONE);
        anchor.setContactResponse(false);
        // 位置取运动参考根的实际初始目标（控制器中心加本次站高偏移）；锚点自身保持固定朝向，
        // 与每步 followControllerStep 写回的朝向一致。
        root.getPhysicsLocation(targetPose.getTranslation());
        targetPose.getRotation().set(BODY_FACING);
        targetPose.setScale(Vector3f.UNIT_XYZ);
        anchor.setPhysicsTransform(targetPose);

        // 该顺序让偏航伺服在动画带有俯仰时仍沿独立轴工作，避免转向串入侧滚。
        rootJoint = new New6Dof(anchor, root, Vector3f.ZERO, Vector3f.ZERO,
                new Matrix3f(), new Matrix3f(), RotationOrder.ZXY);

        // Bullet 约定下限大于上限表示自由轴，锚点不能吸收平移冲量。
        for (int axis = 0; axis < 3; axis++) {
            rootJoint.set(MotorParam.LowerLimit, axis, 1f);
            rootJoint.set(MotorParam.UpperLimit, axis, 0f);
        }

        rootJoint.set(MotorParam.StopErp, 1, FLOOR_ERP);

        // 偏航由旋转伺服提供辅助力矩，锚点本身保持不旋转，外部轮组力矩可以直接改变根刚体的实际角速度。
        rootJoint.set(MotorParam.LowerLimit, 4, 1f);
        rootJoint.set(MotorParam.UpperLimit, 4, 0f);
        var yawMotor = rootJoint.getRotationMotor(1);
        yawMotor.setMotorEnabled(true);
        yawMotor.setServoEnabled(true);
        var walk = locomotion.walk();
        yawMotor.set(MotorParam.TargetVelocity, walk.steeringSpeed());
        yawMotor.set(MotorParam.MaxMotorForce, walk.steeringTorque());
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

    /** 本步写进锚点的角速度副本，当前锚点保持单位旋转，因此通常为零。 */
    public Vector3f anchorAngularVelocity(Vector3f store) {
        return (store == null ? new Vector3f() : store).set(anchorAngularVelocity);
    }

    /**
     * 是否用单向限位托住髋部。两种模式均在离地时放开三个平移轴。
     */
    @Getter
    private boolean supporting;

    /**
     * 根约束已被放开：六个自由度均为自由轴，偏航伺服不输出力矩。
     * 仍保留关节对象，恢复控制时在原关节上重新接回各轴。
     */
    @Getter
    private volatile boolean suspended;

    /** 仅在支撑许可变化时改限位，正常地形高度变化由锚点位置表达。 */
    private void support(boolean enabled) {
        if (supporting == enabled) return;
        rootJoint.set(MotorParam.LowerLimit, 1, enabled ? 0f : 1f);
        rootJoint.set(MotorParam.UpperLimit, 1, enabled ? FREE_HEIGHT : 0f);
        supporting = enabled;
    }

    /**
     * 放开根约束：六个自由度的下限均高于上限（Bullet 约定为自由轴），
     * 并关闭偏航伺服及其最大力矩。锚点保留在空间内，但不再对根刚体施加约束或力矩。
     */
    public void suspend() {
        if (suspended) return;
        suspended = true;
        for (int axis = 0; axis < 6; axis++) {
            rootJoint.set(MotorParam.LowerLimit, axis, 1f);
            rootJoint.set(MotorParam.UpperLimit, axis, 0f);
        }
        var yawMotor = rootJoint.getRotationMotor(1);
        yawMotor.setMotorEnabled(false);
        yawMotor.setServoEnabled(false);
        yawMotor.set(MotorParam.MaxMotorForce, 0f);
        supporting = false;
        anchorLinearVelocity.zero();
        anchor.setLinearVelocity(anchorLinearVelocity);
        anchorAngularVelocity.zero();
        anchor.setAngularVelocity(anchorAngularVelocity);
    }

    /** 恢复受限前重新启用偏航伺服；其余轴的限位由本步写入恢复。 */
    private void resume() {
        if (!suspended) return;
        suspended = false;
        var yawMotor = rootJoint.getRotationMotor(1);
        yawMotor.setMotorEnabled(true);
        yawMotor.setServoEnabled(true);
    }

    /**
     * 物理求解前写入世界位置和本步支撑面。锚点保持单位旋转，动画倾角通过关节角限位表达，
     * 偏航通过根部旋转伺服辅助。支撑仅阻止继续下沉，向上的冲量能直接带动身体脱离。
     *
     * @param localPose 混合后的根姿态，平移部分已在支撑几何中处理
     * @param minRootY 根质心的最低允许世界高度（m），无支撑时传 NaN
     * @param surfaceVy 支撑点的竖直速度（m/s），禁止由台阶高度差分取得
     */
    public void followControllerStep(Transform localPose, float minRootY, float surfaceVy, LocomotionMode mode) {
        followControllerStep(localPose, minRootY, surfaceVy, mode, 0f);
    }

    /** 按地面相对速率限制轮履转向伺服的角速度，步行仍使用素体的固定上限。 */
    public void followControllerStep(Transform localPose, float minRootY, float surfaceVy,
                                     LocomotionMode mode, float horizontalSpeed) {
        resume();
        var root = rootJoint.getBodyB();
        support(Float.isFinite(minRootY));
        controller.getTransform(targetPose);
        targetPose.getRotation().multLocal(BODY_FACING);
        root.getPhysicsLocation(targetPose.getTranslation());
        if (supporting) targetPose.getTranslation().y = minRootY;
        BODY_FACING.mult(targetPose.getRotation(), targetRotation);
        targetRotation.multLocal(localPose.getRotation()).normalizeLocal();
        targetPose.getRotation().set(BODY_FACING);
        anchor.setPhysicsTransform(targetPose);
        anchorLinearVelocity.set(0f, supporting ? surfaceVy : 0f, 0f);
        anchor.setLinearVelocity(anchorLinearVelocity);
        targetRotation.toRotationMatrix(relativeRotation);
        RotationOrder.ZXY.matrixToEuler(relativeRotation, targetAngles);
        for (int axis = 0; axis < 3; axis++) {
            if (axis == 1) continue;
            float angle = targetAngles.get(axis);
            rootJoint.set(MotorParam.LowerLimit, 3 + axis, angle);
            rootJoint.set(MotorParam.UpperLimit, 3 + axis, angle);
        }
        rootJoint.set(MotorParam.ServoTarget, 4, targetAngles.y);
        var yawMotor = rootJoint.getRotationMotor(1);
        float steeringTorque;
        float steeringSpeed;
        if (mode == LocomotionMode.DRIVE) {
            var profile = locomotion.drive();
            steeringTorque = profile.steeringTorque();
            steeringSpeed = profile.steeringSpeedAt(horizontalSpeed);
        } else {
            var profile = locomotion.walk();
            steeringTorque = profile.steeringTorque();
            steeringSpeed = profile.steeringSpeed();
        }
        yawMotor.set(MotorParam.TargetVelocity, steeringSpeed);
        yawMotor.set(MotorParam.MaxMotorForce, steeringTorque);
        anchor.setAngularVelocity(Vector3f.ZERO);
        anchorAngularVelocity.zero();
        root.activate();
    }

    /** 兼容只验证步行控制器行为的调用方。 */
    public void followControllerStep(Transform localPose, float minRootY, float surfaceVy) {
        followControllerStep(localPose, minRootY, surfaceVy, LocomotionMode.WALK);
    }

    /**
     * 就地把控制器中心位姿换算成运动参考根的目标位姿。高度偏移沿世界 Y，模型前轴与控制器相反。
     * 偏移由调用方按当次实际站高给出，本约束不保存固定值。
     */
    public static Transform bodyTarget(Transform pose, float offsetY) {
        pose.getRotation().multLocal(BODY_FACING);
        pose.getTranslation().y += offsetY;
        return pose;
    }

    /** 持有者同步平移控制器与装配体，这里只平移锚点。 */
    public void warp(Vector3f delta) {
        anchor.setPhysicsLocation(anchor.getPhysicsLocation(null).addLocal(delta));
        support(false);
        anchorLinearVelocity.zero();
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
