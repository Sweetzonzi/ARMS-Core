package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;
import jme3utilities.math.MyQuaternion;
import jme3utilities.math.MyVector3f;
import net.minecraft.core.Rotations;

/** 权威物理线程的航迹制导与三轴姿态控制。所有向量以世界系表示，机体前轴为局部 -Z。 */
final class FlightControl {
    private final ArmsFrame.Flight settings;
    private final Quaternion rotation = new Quaternion(), target = new Quaternion(), error = new Quaternion();
    private final Vector3f velocity = new Vector3f(), angular = new Vector3f(), view = new Vector3f();
    private final Vector3f nose = new Vector3f(), right = new Vector3f(), up = new Vector3f();
    private final Vector3f desired = new Vector3f(), across = new Vector3f(), top = new Vector3f();
    private final Vector3f savedRight = new Vector3f(), temp = new Vector3f();
    final Vector3f track = new Vector3f(), side = new Vector3f(), normal = new Vector3f();
    final Vector3f force = new Vector3f(), torque = new Vector3f(), drive = new Vector3f();
    private final Vector3f rateChange = new Vector3f(), correction = new Vector3f();
    private boolean active;
    private static final float GRAVITY = 9.80665f;
    private static final float EPS = 1e-6f;
    private static final Rotations NEUTRAL = new Rotations(0, 0, 0);

    /**
     * 主线程创建机体控制器时分配工作向量，运行中由物理线程独占。
     * @param settings 素体飞行包线及姿态伺服参数
     */
    FlightControl(ArmsFrame.Flight settings) {
        this.settings = settings;
    }

    /** 物理线程离开飞行或丢失控制权时丢弃航向记忆和当步指令。 */
    void reset() {
        savedRight.zero();
        force.zero();
        torque.zero();
        drive.zero();
        rateChange.zero();
        active = false;
    }

    /**
     * 物理线程在动画混合前生成舵量。推进器位置和方向在混合后统一采样。
     * @param root 实际运动根
     * @param motion 本步连通装配体
     * @param input 与本步模式同时采样的驾驶输入
     * @return 归一化俯仰、偏航、滚转指令
     */
    Rotations plan(PhysicsRigidBody root, AssemblyMotion motion, MechaConditionSnapshot input) {
        return guide(root.getPhysicsRotation(rotation), root.getAngularVelocity(angular), motion.velocity(velocity),
                input, motion.mass(), motion.verticalGravity());
    }

    /**
     * 物理线程根据航迹误差计算法向加速度。机头在航迹切平面内分别受攻角和侧滑角限制。
     * @param attitude 机体到世界的单位四元数
     * @param omega 世界角速度（rad/s）
     * @param speed 质心速度（m/s）
     * @param input 飞行输入，左右及前后键按相机水平轴解读
     * @param mass 整机质量（kg）
     * @param gravity 实际向下加速度（m/s²）
     * @return 归一化机体系指令，正值为抬头、右转和右滚
     */
    Rotations guide(Quaternion attitude, Vector3f omega, Vector3f speed, MechaConditionSnapshot input,
                    float mass, float gravity) {
        active = true;
        MyQuaternion.rotate(attitude, Vector3f.UNIT_Z, nose).negateLocal();
        MyQuaternion.rotate(attitude, Vector3f.UNIT_X, right);
        MyQuaternion.rotate(attitude, Vector3f.UNIT_Y, up);
        var aim = input.flightView();
        view.set((float) aim.x, (float) aim.y, (float) aim.z);
        if (view.lengthSquared() < EPS) view.set(nose);
        float throttle = input.flightThrottle();
        boolean reverse = throttle < -.001f;
        float strafe = input.flightStrafe();
        int climb = (input.jumpPressed() ? 1 : 0) - (input.tryCrouch() ? 1 : 0);
        drive.set(nose).multLocal(throttle);
        drive.addLocal(temp.set(right).multLocal(strafe)).addLocal(temp.set(up).multLocal(climb));
        MyVector3f.normalizeLocal(drive);
        boolean powered = drive.lengthSquared() > EPS;
        float v = speed.length();
        if (v > .1f) {
            track.set(speed).divideLocal(v);
            // 反推越过零速后，机头沿反航迹配平，避免反推指令引发掉头。
            if (reverse && track.dot(nose) < 0) track.negateLocal();
        } else track.set(view);
        // 近竖直航迹沿用上一有效横轴，避免俯仰接近直角时由微小侧滑决定滚转。
        horizontal(track, side);
        savedRight.set(side);
        side.cross(track, normal);
        float x = view.dot(side), y = view.dot(normal), z = view.dot(track);
        float angle = (float) Math.atan2(Math.hypot(x, y), z);
        force.zero();
        if (powered) {
            float limit = settings.maxLoadG() * GRAVITY;
            force.set(side).multLocal(x).addLocal(temp.set(normal).multLocal(y));
            if (force.lengthSquared() < EPS && z < 0) force.set(side);
            MyVector3f.normalizeLocal(force);
            force.multLocal(Math.min(limit, v * angle / .5f));
            // 只请求垂直航迹的重力补偿，俯冲沿程分量和松油后的自由落体交给刚体。
            force.y += gravity;
            // 手动轴优先，航迹修正只能在输入方向上助推或让出出力。
            float opposed = force.dot(drive);
            if (opposed < 0) force.addLocal(temp.set(drive).multLocal(-opposed));
            force.addLocal(temp.set(right).multLocal(strafe * limit)).addLocal(temp.set(up).multLocal(climb * limit));
            force.addLocal(temp.set(track).multLocal(-force.dot(track)));
            if (force.lengthSquared() > limit * limit) force.multLocal(limit / force.length());
        }
        float bank = (float) Math.atan2(force.dot(side), Math.max(.1f, Math.max(gravity * .5f, force.dot(normal))));
        bank = Math.clamp(bank, -1.22f, 1.22f);
        force.multLocal(mass);

        // 低速淡出包线，倒飞或静止也能重新取得航向。
        float blend = Math.clamp((v - 5f) / 15f, 0f, 1f);
        double slipLimit = Math.toRadians(settings.maxSideslip()) * blend + Math.PI * (1 - blend);
        double pitchLimit = Math.toRadians(settings.maxAoa()) * blend + Math.PI * .5 * (1 - blend);
        double slip = Math.clamp(x == 0 && z < 0 ? Math.PI : Math.atan2(x, z), -slipLimit, slipLimit);
        double pitch = Math.clamp(Math.atan2(y, Math.hypot(x, z)), -pitchLimit, pitchLimit);
        desired.set(track).multLocal((float) (Math.cos(pitch) * Math.cos(slip)))
                .addLocal(temp.set(side).multLocal((float) (Math.cos(pitch) * Math.sin(slip))))
                .addLocal(temp.set(normal).multLocal((float) Math.sin(pitch)));
        MyVector3f.normalizeLocal(desired);
        horizontal(desired, across);
        across.cross(desired, top);
        across.multLocal((float) Math.cos(bank)).addLocal(temp.set(top).multLocal((float) -Math.sin(bank)));
        across.cross(desired, top);
        target.fromAxes(across, top, temp.set(desired).negateLocal()).normalizeLocal();

        // 世界系最短旋转。目标角速度受素体限幅，真实转速误差也负责反向刹转。
        MyQuaternion.conjugate(attitude, error);
        target.mult(error, error);
        rateChange.set(error.getX(), error.getY(), error.getZ());
        float sin = rateChange.length();
        float maxRate = settings.steeringSpeed();
        if (maxRate <= 0f) {
            rateChange.zero();
            return NEUTRAL;
        }
        float rate = Math.min(maxRate, 10f * (float) Math.atan2(sin, Math.abs(error.getW())));
        rateChange.multLocal(sin > EPS ? Math.copySign(rate, error.getW()) / sin : 0f).subtractLocal(omega);
        float scale = 1f / Math.max(rateChange.length(), maxRate);
        return new Rotations(rateChange.dot(right) * scale, -rateChange.dot(up) * scale, rateChange.dot(nose) * scale);
    }

    /**
     * 物理线程构造无滚转的右轴。竖直方向投影历史横轴，首次采样取机身右轴。
     * @param forward 世界系单位前轴
     * @param out 输出单位右轴
     */
    private void horizontal(Vector3f forward, Vector3f out) {
        forward.cross(Vector3f.UNIT_Y, out);
        if (out.lengthSquared() < .0025f) {
            out.set(savedRight.lengthSquared() > EPS ? savedRight : right);
            out.addLocal(temp.set(forward).multLocal(-out.dot(forward)));
            if (out.lengthSquared() < EPS) forward.cross(Vector3f.UNIT_X, out);
        }
        MyVector3f.normalizeLocal(out);
    }

    /**
     * 物理线程保留侧向配平能力，排除朝向驾驶请求反向锥内的喷口。
     * @param axis 设备推力的世界系单位方向
     * @return 允许本步给油时为真，已点火的固定段独立结算
     */
    boolean permits(Vector3f axis) {
        return axis.dot(drive) >= -.5f;
    }

    /** 物理线程按旋转误差轴上的整机有效惯量生成角速度环力矩。
     * @param step 当前物理步的装配体动力学
     * @return 力矩行的等效力缩放系数，惯量不可用时为零
     */
    double torqueDemand(AssemblyDynamics step) {
        torque.zero();
        if (!active) return 0;
        double inertia = step.effectiveInertia(rateChange.lengthSquared() > EPS ? rateChange : right);
        if (inertia <= 0) return 0;
        torque.set(rateChange).multLocal((float) (inertia / Math.max(.07, step.seconds())));
        return .3 / Math.sqrt(inertia / step.mass());
    }

    /** 物理线程按已交付的角冲量计算素体伺服残差，受基础力矩限制。
     * @param step 本步装配体动力学
     * @param delivered 喷口实际角冲量（N·m·s）
     */
    void assist(AssemblyDynamics step, Vector3f delivered) {
        if (!active) return;
        float dt = (float) step.seconds();
        correction.set(torque).multLocal(dt).subtractLocal(delivered);
        float cap = settings.steeringTorque() * dt;
        if (correction.lengthSquared() > cap * cap) correction.multLocal(cap / correction.length());
        step.applyImpulse(Vector3f.ZERO, correction);
    }
}
