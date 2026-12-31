package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;
import jme3utilities.math.MyQuaternion;
import jme3utilities.math.MyVector3f;
import net.minecraft.core.Rotations;

/** 权威物理线程的机头指向、侧滑纠正与三轴姿态控制。所有向量以世界系表示，机体前轴为局部 -Z。 */
final class FlightControl {
    private final ArmsFrame.Flight settings;
    private final Quaternion rotation = new Quaternion(), target = new Quaternion(), error = new Quaternion();
    private final Vector3f velocity = new Vector3f(), angular = new Vector3f(), view = new Vector3f();
    final Vector3f nose = new Vector3f();
    private final Vector3f right = new Vector3f(), up = new Vector3f();
    private final Vector3f desired = new Vector3f(), across = new Vector3f(), top = new Vector3f();
    private final Vector3f savedRight = new Vector3f(), temp = new Vector3f();
    final Vector3f track = new Vector3f(), side = new Vector3f(), normal = new Vector3f();
    final Vector3f force = new Vector3f(), torque = new Vector3f(), drive = new Vector3f();
    /** 机体系横向纠偏、驾驶员平移与重力及偏载配平，单位 N。 */
    private final Vector3f align = new Vector3f(), manual = new Vector3f(), trim = new Vector3f();
    private float loadLimit, throttle;
    private final Vector3f rateChange = new Vector3f(), correction = new Vector3f();
    /** 当前步由素体承担的竖直支撑力（N），飞行滑翔时同样生效。 */
    private float weightSupport;
    /** 仅在上一推进步成功交付时保留一步预测，步长为零表示没有可用样本。 */
    private final Vector3f predictedVelocity = new Vector3f();
    private float predictionSeconds, effectiveGravity;
    private boolean active;
    /** 沿航迹的实发冲量可额外支持的法向冲量比例。 */
    private static final float NORMAL_ASSIST = .5f;
    /** 姿态角误差到目标角速度的比例增益（1/s）。 */
    private static final float ATTITUDE_GAIN = 5f;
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
        align.zero();
        manual.zero();
        trim.zero();
        loadLimit = throttle = 0;
        force.zero();
        torque.zero();
        drive.zero();
        rateChange.zero();
        weightSupport = 0;
        predictionSeconds = 0;
        active = false;
    }

    /**
     * 物理线程在动画混合前生成舵量。推进器位置和方向在混合后统一采样。
     * @param root 实际运动根
     * @param motion 本步连通装配体
     * @param input 与本步模式同时采样的驾驶输入
     * @param dt 正物理步长（s）
     * @return 归一化俯仰、偏航、滚转指令
     */
    Rotations plan(PhysicsRigidBody root, AssemblyMotion motion, MechaConditionSnapshot input, float dt) {
        return guide(root.getPhysicsRotation(rotation), root.getAngularVelocity(angular), motion.velocity(velocity),
                input, motion.mass(), motion.verticalGravity(), dt);
    }

    /**
     * 物理线程用视线生成受包线约束的姿态目标，按实际机体系速度计算平移请求。
     * @param attitude 机体到世界的单位四元数
     * @param omega 世界角速度（rad/s）
     * @param speed 质心速度（m/s）
     * @param input 飞行输入，左右及前后键按相机水平轴解读
     * @param mass 整机质量（kg）
     * @param gravity 各部件重力按质量加权的向下加速度（m/s²），含部件自身倍率
     * @param dt 正物理步长（s），用于限制单步横向速度改变量
     * @return 归一化机体系指令，正值为抬头、右转和右滚
     */
    Rotations guide(Quaternion attitude, Vector3f omega, Vector3f speed, MechaConditionSnapshot input,
                    float mass, float gravity, float dt) {
        active = true;
        MyQuaternion.rotate(attitude, Vector3f.UNIT_Z, nose).negateLocal();
        MyQuaternion.rotate(attitude, Vector3f.UNIT_X, right);
        MyQuaternion.rotate(attitude, Vector3f.UNIT_Y, up);
        var aim = input.flightView();
        view.set((float) aim.x, (float) aim.y, (float) aim.z);
        if (view.lengthSquared() < EPS) view.set(nose);
        throttle = input.flightThrottle();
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
        } else track.set(nose);
        // 近竖直航迹沿用上一有效横轴，避免俯仰接近直角时由微小侧滑决定滚转。
        horizontal(track, side);
        savedRight.set(side);
        side.cross(track, normal);
        float x = view.dot(side), y = view.dot(normal), z = view.dot(track);
        // 低速淡出包线，倒飞或静止也能重新取得航向。
        float blend = Math.clamp((v - 5f) / 15f, 0f, 1f);
        double slipLimit = Math.toRadians(settings.maxSideslip()) * blend + Math.PI * (1 - blend);
        double pitchLimit = Math.toRadians(settings.maxAoa()) * blend + Math.PI * .5 * (1 - blend);
        double yawError = x == 0 && z < 0 ? Math.PI : Math.atan2(x, z);
        double pitchError = Math.atan2(y, Math.hypot(x, z));
        double slip = Math.clamp(yawError, -slipLimit, slipLimit);
        double pitch = Math.clamp(pitchError, -pitchLimit, pitchLimit);

        effectiveGravity = gravity * settings.gravityScale();
        weightSupport = mass * (gravity - effectiveGravity);
        float limit = settings.maxLoadG() * GRAVITY;
        loadLimit = mass * limit;
        force.zero();
        align.zero();
        manual.zero();
        trim.zero();
        float bank = 0;
        if (powered) {
            // 滚转预见驾驶员的转向请求。机头尚未偏转时，压坡度本身不产生侧向力。
            float lateral = strafe;
            if (throttle > 0 && v > .1f) {
                // 包线与纠偏共用无滚转基准。压坡度不会把横向偏角变成爬升输入。
                horizontal(nose, across);
                across.cross(nose, top);
                float forward = Math.abs(speed.dot(nose));
                float sx = slipLimit > 0 ? crossflow(speed.dot(across), forward, slipLimit, limit * dt)
                        : coordinated(yawError, v, limit);
                float sy = pitchLimit > 0 ? crossflow(speed.dot(top), forward, pitchLimit, limit * dt)
                        : coordinated(pitchError, v, limit);
                align.set(slipLimit > 0 ? across : side).multLocal(sx)
                        .addLocal(temp.set(pitchLimit > 0 ? top : normal).multLocal(sy));
                if (strafe != 0) align.subtractLocal(temp.set(right).multLocal(align.dot(right)));
                if (climb != 0) align.subtractLocal(temp.set(up).multLocal(align.dot(up)));
                align.multLocal(loadLimit / Math.max(1, align.length()));
                if (strafe == 0) lateral = slipLimit > 0 ? (float) (slip / slipLimit) : sx;
            }
            bank = (float) Math.atan2(lateral * limit, GRAVITY);
            manual.set(right).multLocal(strafe).addLocal(temp.set(up).multLocal(climb));
            manual.multLocal(loadLimit / Math.max(1, manual.length()));
            // 只修正航迹法平面的偏载。预测包括实发推进与辅助，保留沿程阻力和纠偏损失。
            if (predictionSeconds > 0) trim.set(predictedVelocity).subtractLocal(speed).divideLocal(predictionSeconds);
            trim.y += effectiveGravity;
            trim.addLocal(temp.set(track).multLocal(-trim.dot(track))).multLocal(mass);
        }
        predictionSeconds = 0;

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
        float rate = Math.min(maxRate, 2 * ATTITUDE_GAIN * (float) Math.atan2(sin, Math.abs(error.getW())));
        rateChange.multLocal(sin > EPS ? Math.copySign(rate, error.getW()) / sin : 0f).subtractLocal(omega);
        float scale = 1f / Math.max(rateChange.length(), maxRate);
        return new Rotations(rateChange.dot(right) * scale, -rateChange.dot(up) * scale, rateChange.dot(nose) * scale);
    }

    /**
     * 物理线程按实际气流偏角占包线的比例纠偏，单步最多刹停该轴侧滑。
     * @param drift 机头无滚转基准横轴或上轴的速度（m/s）
     * @param forward 纵向速率（m/s）
     * @param envelope 该轴允许的正偏角（rad）
     * @param delta 满过载下的单步速度改变量（m/s）
     * @return 该轴带符号的过载使用比例，范围 [-1, 1]
     */
    private static float crossflow(float drift, float forward, double envelope, float delta) {
        double ratio = Math.atan2(Math.abs(drift), forward) / envelope;
        return -Math.copySign((float) Math.min(1, Math.min(ratio, Math.abs(drift) / delta)), drift);
    }

    /**
     * 物理线程对禁止机头领先的轴按姿态环的角速度协调转弯，避免依赖该轴的偏角启动转向。
     * @param angle 驾驶方向与航迹的夹角（rad）
     * @param speed 当前速率（m/s）
     * @param limit 最大法向加速度（m/s²）
     * @return 所需向心加速度占过载额度的比例，范围 [-1, 1]
     */
    private float coordinated(double angle, float speed, float limit) {
        float rate = settings.steeringSpeed();
        return (float) Math.clamp(Math.clamp(angle * ATTITUDE_GAIN, -rate, rate) * speed / limit, -1, 1);
    }

    /**
     * 物理线程在喷口采样后合成一次分配目标。实际机头偏转带来的转向力抵扣同向纠偏，
     * 纠偏沿机体横轴和上轴作用，保留它沿航迹的减速分量。手动平移优先占用法向额度。
     * @param axial 参考油门在机头轴上的合力（N），正值前推
     * @return 沿航迹的目标力（N），法平面目标同时写入 {@link #force}
     */
    float demand(float axial) {
        if (throttle == 0 || axial * throttle < 0) axial = 0;
        float along = axial * nose.dot(track);
        force.set(nose).multLocal(axial).subtractLocal(temp.set(track).multLocal(along));
        float loss = align.dot(track);
        temp.set(track).multLocal(-loss).addLocal(align);
        float squared = temp.lengthSquared();
        float remaining = squared > EPS ? 1 - Math.clamp(force.dot(temp) / squared, 0f, 1f) : 1;
        force.addLocal(temp.multLocal(remaining)).addLocal(trim);
        along += remaining * loss;

        float pilotAlong = manual.dot(track);
        temp.set(track).multLocal(-pilotAlong).addLocal(manual);
        float requested = temp.lengthSquared();
        if (requested > EPS) {
            force.subtractLocal(correction.set(temp).multLocal(force.dot(temp) / requested));
        }
        float room = Math.max(0, loadLimit * loadLimit - requested);
        if (force.lengthSquared() > room) force.multLocal((float) Math.sqrt(room) / force.length());
        force.addLocal(temp);
        return along + pilotAlong;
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

    /**
     * 物理线程保留喷口沿航迹的实发冲量，消除法平面内的偏载，按推进能力补足所需的转向分量。
     * 实际冲量投影提供目标方向上的可用量，额外辅助上限由沿程冲量决定。
     * @param impulse 喷口实发合冲量（N·s）
     * @param dt 物理步长（s）
     * @param out 输出本步辅助线冲量（N·s），收油或无推力时为零
     */
    void balance(Vector3f impulse, float dt, Vector3f out) {
        if (drive.lengthSquared() == 0 || impulse.lengthSquared() == 0) {
            out.zero();
            return;
        }
        float along = impulse.dot(track);
        out.set(track).multLocal(along).subtractLocal(impulse);
        float demand = force.length();
        if (demand > 0) {
            float available = Math.max(0, impulse.dot(force) / demand) + NORMAL_ASSIST * Math.abs(along);
            float factor = Math.min(dt, available / demand);
            out.addLocal(force.x * factor, force.y * factor, force.z * factor);
        }
    }

    /**
     * 物理线程按质量分摊整机重力补偿，与平移辅助和受限的姿态伺服角冲量一次交付。
     * @param step 本步装配体动力学
     * @param impulse 喷口实发合冲量（N·s）
     * @param delivered 喷口实际角冲量（N·m·s）
     */
    void assist(AssemblyDynamics step, Vector3f impulse, Vector3f delivered) {
        if (!active) return;
        float dt = (float) step.seconds();
        correction.set(torque).multLocal(dt).subtractLocal(delivered);
        float cap = settings.steeringTorque() * dt;
        if (correction.lengthSquared() > cap * cap) correction.multLocal(cap / correction.length());
        balance(impulse, dt, temp);
        boolean powered = drive.lengthSquared() > 0 && impulse.lengthSquared() > 0;
        if (powered) {
            predictedVelocity.set(impulse).addLocal(temp).divideLocal((float) step.mass()).addLocal(velocity);
            predictedVelocity.y -= effectiveGravity * dt;
        }
        temp.y += weightSupport * dt;
        if (step.applyImpulse(temp, correction) && powered) predictionSeconds = dt;
    }
}
