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
import lombok.Getter;

/**
 * 用运动学锚点约束一个动态根刚体。所有操作在物理线程执行，维度关闭后的本地引用清理除外。
 * 控制器和根刚体均由调用方持有；本类只登记和移除锚点及根关节。
 */
public final class MechaRootConstraint {

    /** 在常用活动范围内近似无上界，避免无限值进入求解器的误差计算。 */
    private static final float FREE_HEIGHT = 1024f;
    private static final float ROOT_ANGULAR_GAIN = 30f;
    private static final float ROOT_MAX_ANGULAR_SPEED = 40f;
    private static final Quaternion BODY_FACING = new Quaternion(0f, 1f, 0f, 0f);
    private final PhysicsRigidBody controller;
    private final PhysicsRigidBody anchor;
    private final New6Dof rootJoint;
    private final float coreHeightOffset;
    private final Transform targetPose = new Transform();
    private final Vector3f targetVelocity = new Vector3f();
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

    /** 建立无接触锚点和自由平移的根关节，入世前先按宿主朝向初始化锚点。 */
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

        // Bullet 约定下限大于上限表示自由轴，锚点不能吸收平移冲量。
        for (int axis = 0; axis < 3; axis++) {
            rootJoint.set(MotorParam.LowerLimit, axis, 1f);
            rootJoint.set(MotorParam.UpperLimit, axis, 0f);
        }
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

    /**
     * 是否用单向限位托住髋部。离地和轮履行驶均允许三个轴自由平移。
     */
    @Getter
    private boolean supporting;

    /** 仅在支撑许可变化时改限位，正常地形高度变化由锚点位置表达。 */
    private void support(boolean enabled) {
        if (supporting == enabled) return;
        rootJoint.set(MotorParam.LowerLimit, 1, enabled ? 0f : 1f);
        rootJoint.set(MotorParam.UpperLimit, 1, enabled ? FREE_HEIGHT : 0f);
        supporting = enabled;
    }

    /**
     * 物理求解前写入世界朝向和本步支撑面。锚点只绕竖直轴旋转，动画倾角通过关节角限位表达，
     * 使线性 Y 始终指向世界上方。支撑仅阻止继续下沉，向上的冲量能直接带动身体脱离。
     *
     * @param localPose 混合后的根姿态，平移部分已在支撑几何中处理
     * @param floorY 根质心的最低允许世界高度（m），无支撑时传 NaN
     * @param surfaceVy 支撑点的竖直速度（m/s），禁止由台阶高度差分取得
     */
    public void followControllerStep(Transform localPose, float floorY, float surfaceVy) {
        var root = rootJoint.getBodyB();
        support(Float.isFinite(floorY));
        bodyTarget(controller.getTransform(targetPose), coreHeightOffset);
        root.getPhysicsLocation(targetPose.getTranslation());
        if (supporting) targetPose.getTranslation().y = floorY;
        anchor.setPhysicsTransform(targetPose);
        anchorLinearVelocity.set(0f, supporting ? surfaceVy : 0f, 0f);
        anchor.setLinearVelocity(anchorLinearVelocity);
        localPose.getRotation().toRotationMatrix(relativeRotation);
        RotationOrder.YXZ.matrixToEuler(relativeRotation, targetVelocity);
        for (int i = 0; i < 3; i++) {
            rootJoint.set(MotorParam.LowerLimit, 3 + i, targetVelocity.get(i));
            rootJoint.set(MotorParam.UpperLimit, 3 + i, targetVelocity.get(i));
        }
        targetPose.getRotation().multLocal(localPose.getRotation()).normalizeLocal();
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
        targetVelocity.set(x * gain, y * gain, z * gain);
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
