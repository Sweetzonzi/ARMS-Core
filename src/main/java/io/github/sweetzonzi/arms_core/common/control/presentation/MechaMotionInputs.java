package io.github.sweetzonzi.arms_core.common.control.presentation;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.MechaCharacter;

/** 每台机体采样一次运动量。中央模型和模块化素体都由首个动画目标向各部件分发。 */
public final class MechaMotionInputs {
    private static final float TICKS_PER_SECOND = 20f;
    /** 水平速率跟手，根刚体转速多滤一级，抑制关节反冲。时间常数单位为秒。 */
    private static final double SPEED_FILTER_SECONDS = 0.05;
    private static final double YAW_FILTER_SECONDS = 0.075;
    /** 2g 对应 45°，左右满倾切换至少需要 0.6 秒。只限制动画，不干预转向。 */
    private static final double FULL_LEAN_ACCELERATION = 2 * 9.80665;
    private static final double MAX_LEAN_DEGREES_PER_SECOND = 150;

    /** 线速度（m/s）、控制偏航（度）和运动参考根绕世界 Y 轴的角速度（rad/s）随同一份呈现位姿入队。 */
    public record Sample(float x, float y, float z, float yaw, float rootAngularY) {
        public static Sample read(ArmsCore core) {
            var data = core.getSyncedData();
            var v = data.get(ArmsCore.DATA_VEL);
            // 客户端读取子件同步值。运动学镜像刚体只承载呈现位姿。
            return new Sample(v.x, v.y, v.z, data.get(ArmsCore.DATA_YAW).getY(),
                    core.getRootSubPart().getAngularVelocity().y);
        }
    }

    private final MechaMolangContext molangContext;
    private final Vector3f velocity = new Vector3f();
    private float lifeTime;
    private double groundSpeed;
    private double yawStage;
    private double yawSpeed;
    private double driveLean;

    public MechaMotionInputs(MechaMolangContext context) {
        molangContext = context;
    }

    /** 传送或重新跟踪后，下一份运动样本从静止开始滤波。 */
    public void resetMotionFilters() {
        groundSpeed = yawStage = yawSpeed = driveLean = 0;
    }

    /** 服务端物理线程。局部轴与客户端同用世界速度，步态速率和位移取支撑面相对速度。 */
    public void updateServerInputs(MechaCharacter body, PhysicsRigidBody root, float dt, boolean warped) {
        float yaw = (float) Math.toDegrees(body.getCurrentYaw());
        if (warped) resetMotionFilters();
        float angularY = warped ? 0f : root.getAngularVelocity(velocity).y;
        body.getLinearVelocity(velocity);
        molangContext.setWorldVelocity(velocity.x, velocity.y, velocity.z, yaw);
        body.getHorizontalVelocity(velocity);
        publishMotion(velocity.x, velocity.y, velocity.z, yaw, angularY, dt);
    }

    /** 客户端主线程每 tick 取一次呈现样本。 */
    public void updateClientInputs(Sample sample) {
        molangContext.setWorldVelocity(sample.x(), sample.y(), sample.z(), sample.yaw());
        publishMotion(sample.x(), sample.y(), sample.z(), sample.yaw(), sample.rootAngularY(), 1f / TICKS_PER_SECOND);
    }

    private void publishMotion(float x, float y, float z, float yaw, float angularY, float dt) {
        lifeTime += dt;
        // Bullet 绕世界 +Y 左转为正，YSM 的 yaw_speed 按 Minecraft 偏航增量计，右转为正。
        smoothMotion(Math.hypot(x, z), -Math.toDegrees(angularY), dt);
        molangContext.setFacing(yaw, (float) yawSpeed);
        molangContext.setMotion((float) groundSpeed, y);
        molangContext.setDriveLean((float) driveLean);
        molangContext.setPositionDelta(x / TICKS_PER_SECOND, y / TICKS_PER_SECOND, z / TICKS_PER_SECOND);
        molangContext.setLifeTime(lifeTime);
    }

    /** 每份样本只推进一次。所有部件和骨骼共用结果，MoLang 重复求值不影响响应。 */
    private void smoothMotion(double speed, double turnRate, float dt) {
        if (!Float.isFinite(dt) || dt <= 0) return;
        if (Double.isFinite(speed)) {
            groundSpeed = speed + (groundSpeed - speed) * Math.exp(-dt / SPEED_FILTER_SECONDS);
            // 消除停下后的指数尾项，允许动画直接判断 ground_speed == 0。
            if (speed == 0 && groundSpeed < 0.001) groundSpeed = 0;
        }
        if (!Double.isFinite(turnRate)) return;
        // 两级低通的解析解。服务端物理步和客户端 tick 采用相同的时间响应。
        double t = dt / YAW_FILTER_SECONDS;
        double decay = Math.exp(-t);
        double offset = yawStage - turnRate;
        yawSpeed = turnRate + (yawSpeed - turnRate + t * offset) * decay;
        yawStage = turnRate + offset * decay;
        if (turnRate == 0 && Math.abs(yawSpeed) < 0.01 && Math.abs(yawStage) < 0.01) {
            yawStage = yawSpeed = 0;
        }

        // vω 随速度放大。限制最终压弯角的变化量，保持通用转速查询的响应。
        double lateral = groundSpeed * Math.toRadians(yawSpeed);
        double target = Math.clamp(Math.toDegrees(Math.atan(lateral / FULL_LEAN_ACCELERATION)), -45, 45);
        double maxStep = MAX_LEAN_DEGREES_PER_SECOND * dt;
        driveLean += Math.clamp(target - driveLean, -maxStep, maxStep);
    }
}
