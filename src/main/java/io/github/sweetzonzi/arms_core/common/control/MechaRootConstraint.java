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
import jme3utilities.math.MyQuaternion;
import lombok.Getter;

/**
 * 用运动学锚点约束一个动态根刚体。所有操作在物理线程执行，维度关闭后的本地引用清理除外。
 * 调用方持有控制器和根刚体，本类管理锚点及根关节的生命周期。
 */
public final class MechaRootConstraint {
    /** 单向限位每步修正的高度误差比例，供承重指令限制最大纠偏速度。 */
    static final float FLOOR_ERP = 0.2f;

    /** 在常用活动范围内近似无上界，避免无限值进入求解器的误差计算。 */
    private static final float FREE_HEIGHT = 1024f;
    /** 偏航速率误差低于此值时只用伺服微调，单位 rad/s，防止静止时的浮点噪声触发喷口。 */
    private static final double YAW_RATE_EPSILON = .01;
    private static final Quaternion BODY_FACING = new Quaternion(0f, 1f, 0f, 0f);
    private final PhysicsRigidBody controller;
    private final PhysicsRigidBody anchor;
    private final New6Dof rootJoint;
    /** 当步喷口请求的有符号偏航速率，rad/s，伺服更新时消费。 */
    private double assistedYawRate;
    private final Locomotion locomotion;
    private final Transform targetPose = new Transform();
    private final Vector3f targetAngles = new Vector3f();
    private final Matrix3f relativeRotation = new Matrix3f();
    private final Quaternion targetRotation = new Quaternion();
    private final Quaternion exitRotation = new Quaternion();
    private float recovery;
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
     * 锚点留在空间内，全部约束轴自由，偏航伺服关闭且最大力矩为零。
     */
    public void suspend() {
        assistedYawRate = 0;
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

    /** 物理线程把三轴控制交给飞控，记录离开飞行时需要逐步接回直立限位。 */
    void freeFlight() {
        suspend();
        recovery = 1;
    }

    /** 物理线程接回偏航伺服，其余各轴由本步写入限位。 */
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

    /**
     * 物理线程取当前模式的偏航力矩上限。
     * @param mode 本步运动模式
     * @return 素体偏航伺服的非负力矩上限，N·m
     */
    private float steeringTorque(LocomotionMode mode) {
        return switch (mode) {
            case DRIVE -> locomotion.drive().steeringTorque();
            case SLIDE -> locomotion.slide().steeringTorque();
            default -> locomotion.walk().steeringTorque();
        };
    }

    /**
     * 物理线程按双向可用力矩的较小值提高转速上限，轮履最后受侧向过载约束。
     * @param mode 本步运动模式
     * @param speed 相对地面的水平速率，m/s
     * @param extraTorque 双向均可提供的额外力矩，非负，N·m
     * @return 角速度上限，rad/s，基础力矩为零时按配置转速限制喷口
     */
    private double steeringSpeed(LocomotionMode mode, float speed, double extraTorque) {
        double rate = switch (mode) {
            case DRIVE -> locomotion.drive().steeringSpeed();
            case SLIDE -> locomotion.slide().steeringSpeed();
            default -> locomotion.walk().steeringSpeed();
        };
        double base = steeringTorque(mode);
        if (extraTorque > 0 && base > 0) rate *= Math.sqrt(1 + extraTorque / base);
        return mode == LocomotionMode.DRIVE ? Math.min(rate, locomotion.drive().lateralRateLimit(speed)) : rate;
    }

    /**
     * 物理线程将目标根与实际根之间绕世界 Y 轴的扭转分量换算为本步喷口偏航力矩。
     * 目标旋转含模型前轴修正和动画局部旋转，纯俯仰或侧滚误差由关节限位承担。
     * @param localPose 本步动画局部位姿
     * @param mode 本步运动模式
     * @param speed 相对地面水平速率，m/s
     * @param inertia 整机绕世界 Y 轴的有效惯量，kg·m²
     * @param dt 正物理步长，s
     * @param positive 正向可调力矩幅值，非负，N·m
     * @param negative 负向可调力矩幅值，非负，N·m
     * @return 世界 Y 轴有符号力矩，N·m。无转动能力或相对姿态奇异时返回零
     */
    double yawDemand(Transform localPose, LocomotionMode mode, float speed, double inertia, double dt,
                     double positive, double negative) {
        assistedYawRate = 0;
        if (!(inertia > 0) || (positive == 0 && negative == 0)) return 0;
        double limit = steeringSpeed(mode, speed, Math.min(positive, negative));
        if (limit <= 0) return 0;
        var root = rootJoint.getBodyB();
        var actual = root.getPhysicsRotation(targetPose.getRotation());
        controller.getPhysicsRotation(targetRotation).multLocal(BODY_FACING)
                .multLocal(localPose.getRotation())
                .multLocal(-actual.getX(), -actual.getY(), -actual.getZ(), actual.getW());
        double y = targetRotation.getY(), w = targetRotation.getW();
        if (!(y * y + w * w > 1e-10)) return 0;
        double error = Math.IEEEremainder(2 * Math.atan2(y, w), Math.TAU);
        double rate = root.getAngularVelocity(targetAngles).y;
        assistedYawRate = Math.clamp(error * rootJoint.get(MotorParam.MotorErp, 4) / dt, -limit, limit);
        double delta = assistedYawRate - rate;
        if (Math.abs(delta) < YAW_RATE_EPSILON) return 0;
        return Math.clamp(delta * inertia / dt, -negative, positive);
    }

    /**
     * 物理线程更新支撑和根部伺服。素体保有完整力矩，超过基础转速时仅放行已达到的同向速率。
     * @param localPose 混合后的根姿态
     * @param minRootY 支撑根最低高度，m。无支撑时为 NaN
     * @param surfaceVy 支撑面竖直速度，m/s
     * @param mode 本步运动模式
     * @param horizontalSpeed 相对地面水平速率，m/s
     */
    public void followControllerStep(Transform localPose, float minRootY, float surfaceVy,
                                     LocomotionMode mode, float horizontalSpeed) {
        followControllerStep(localPose, minRootY, surfaceVy, mode, horizontalSpeed, 0);
    }

    /**
     * 物理线程按模拟时间从退出飞行的实际根姿态逐步收回直立约束。
     * @param localPose 当前动画根姿态
     * @param minRootY 根最低支撑高度（m），无支撑用 NaN
     * @param surfaceVy 承载面竖直速度（m/s）
     * @param mode 当前地面或悬浮驱动
     * @param horizontalSpeed 相对水平速率（m/s）
     * @param dt 当前物理步长（秒），零表示直接就位
     */
    void followControllerStep(Transform localPose, float minRootY, float surfaceVy,
                              LocomotionMode mode, float horizontalSpeed, float dt) {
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
        if (recovery > 0f) {
            if (recovery == 1f) {
                root.getPhysicsRotation(exitRotation);
                BODY_FACING.mult(exitRotation, exitRotation).normalizeLocal();
            }
            recovery = dt > 0 ? Math.max(0f, recovery - dt / .35f) : 0f;
            if (MyQuaternion.dot(targetRotation, exitRotation) < 0) exitRotation.multLocal(-1);
            MyQuaternion.slerp(recovery, targetRotation, exitRotation, targetRotation);
        }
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
        double limit = steeringSpeed(mode, horizontalSpeed, 0);
        if (Math.abs(assistedYawRate) > limit) {
            double reached = Math.signum(assistedYawRate) * root.getAngularVelocity(targetAngles).y;
            limit = Math.max(limit, Math.min(Math.abs(assistedYawRate), reached));
            if (mode == LocomotionMode.DRIVE) limit = Math.min(limit, locomotion.drive().lateralRateLimit(horizontalSpeed));
        }
        assistedYawRate = 0;
        yawMotor.set(MotorParam.TargetVelocity, (float) limit);
        yawMotor.set(MotorParam.MaxMotorForce, steeringTorque(mode));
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

    /** 关节先于锚点离世，也可回滚只有锚点入场的情况。 */
    public void leave(PhysicsSpace space) {
        if (rootJoint.getPhysicsSpace() == space) space.removeJoint(rootJoint);
        if (anchor.getCollisionSpace() == space) space.removeCollisionObject(anchor);
    }

    /** 离世或物理空间关闭后调用一次，解除两端刚体对关节的引用。 */
    public void release() {
        rootJoint.destroy();
    }
}
