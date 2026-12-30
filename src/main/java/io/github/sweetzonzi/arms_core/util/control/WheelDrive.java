package io.github.sweetzonzi.arms_core.util.control;

import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;

import java.util.List;

/** 轮履的纵向合力与偏航分配。水平方向使用机体前轴，正偏航遵循 Minecraft 向右为正。 */
public final class WheelDrive {
    /** 方向键的预瞄时长（s），同时决定方向误差换算为期望角速度的比例。 */
    public static final float TURN_TIME = 0.18f;

    private WheelDrive() {}

    /** 整机承重时，每条有效动力轮腿只提交一次。力臂为轮心相对整机质心向左的有符号距离（m）。 */
    public record Leg(LegDriveAttr attr, double arm) {}

    /** 轮组与承载面的纵向、侧向组合摩擦及等效滚阻系数，均为非负数。 */
    public record Grip(double front, double side, double rolling) {
        /** 物理线程按纵向附着使用比例求椭圆剩余侧向力（N），纯侧向轮可独立承力。 */
        double lateralCapacity(double load, double used) {
            double limit = front * load;
            double ratio = limit > 0 ? used / limit : 0;
            return side * load * Math.sqrt(Math.max(0, 1 - ratio * ratio));
        }

        /** 物理线程对主动出力后的相对速度施加滚阻（N），制动至静止即止。 */
        double resist(double speed, double force, double load, double mass, double dt) {
            if (rolling == 0) return force;
            double next = speed + force * dt / mass;
            return force - Math.copySign(ContactBudget.brakeForce(next, rolling * load, mass, dt), next);
        }
    }

    /** 纵向力（N）、向右的偏航力矩（N·m）和侧向力（N）。施加给 Bullet 时偏航取世界负 Y。 */
    public record Plan(double force, double yawTorque, double sideForce) {
        public Plan(double force, double yawTorque) { this(force, yawTorque, 0); }
        public static final Plan ZERO = new Plan(0, 0);
    }

    /** 近目标按剩余角度收速。用角速度反馈退掉差速，避免在目标附近反复满力换向。单位为 rad 和 rad/s。 */
    public static double steering(double error, double rate, double limit) {
        if (limit <= 0) return 0;
        double wanted = targetRate(error, limit);
        return Math.clamp((wanted - rate) / limit, -1.0, 1.0);
    }

    /** 将朝向误差换算为有最大角速度限制的期望偏航速率，单位为 rad/s。 */
    public static double targetRate(double error, double limit) {
        if (limit <= 0) return 0;
        return Math.clamp(error / TURN_TIME, -limit, limit);
    }

    /** 所需向心力的指定比例（N），正偏航沿负 Y 轴旋转。 */
    public static double lateralAssistForce(double mass, double speed, double targetRate, double coefficient) {
        if (!(mass > 0) || !(speed > 0) || !(coefficient > 0)) return 0;
        return mass * speed * targetRate * Math.clamp(coefficient, 0, 1);
    }

    public static Plan evaluate(List<Leg> legs, double[] weights, double throttle, double turn,
                                double speed, double rate, double scale, double mass, double dt,
                                double friction, double load) {
        return evaluate(legs, weights, throttle, turn, speed, rate, scale, mass, dt, friction, load, 0);
    }

    /** 物理线程使用各向同性接触，纵横两轴共享同一组合摩擦系数。 */
    public static Plan evaluate(List<Leg> legs, double[] weights, double throttle, double turn,
                                double speed, double rate, double scale, double mass, double dt,
                                double friction, double load, double sideSpeed) {
        return evaluate(legs, weights, throttle, turn, speed, rate, scale, mass, dt,
                new Grip(friction, friction, 0), load, sideSpeed);
    }

    /**
     * 推进与差速按比例分配每条腿的可用力。差速围绕按最大力加权的轮组中心分配，
     * 因而原地转向不产生净推力，单腿也不能靠差速凭空获得转向。实际力矩始终相对整机质心计算。
     * 同向、反向的轮力都占用附着预算，不能靠相互抵消绕过限制。
     *
     * @param sideSpeed 沿机体右轴的地面相对速度（m/s）
     * @param legs 承重时可用的轮足，每个部件一项
     * @param weights 当前三档响应权重
     * @param throttle 有符号油门 [-1,1]，零请求制动
     * @param turn 有符号差速请求 [-1,1]，向右为正
     * @param speed 相对地面的纵向速度（m/s）
     * @param rate 向右的实际偏航角速度（rad/s）
     * @param scale 主动控制力倍率
     * @param mass 物理连通装配的总质量（kg）
     * @param dt 物理步长（s）
     * @param grip 与承载面的双轴附着和滚阻
     * @param load 参与附着计算的整机法向载荷（N）
     */
    public static Plan evaluate(List<Leg> legs, double[] weights, double throttle, double turn,
                                double speed, double rate, double scale, double mass, double dt,
                                Grip grip, double load, double sideSpeed) {
        if (legs.isEmpty()) return Plan.ZERO;
        double capacity = 0, moment = 0, brakes = 0, assist = 0;
        double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        for (var leg : legs) {
            var attr = leg.attr();
            if (attr.maxForce() > 0) {
                capacity += attr.maxForce();
                moment += leg.arm() * attr.maxForce();
                min = Math.min(min, leg.arm());
                max = Math.max(max, leg.arm());
            }
            brakes += attr.brakeForce();
            if (throttle == 0) {
                assist += attr.brakeForce() * GroundDrive.assistWeight(attr, speed);
            }
        }
        double center = capacity > 0 ? moment / capacity : 0;
        double span = Math.max(max - center, center - min);
        double differential = span > 1e-4 ? turn / span : 0;
        double brake = throttle == 0 ? ContactBudget.brakeForce(speed, brakes, mass, dt) : 0;
        double brakeRatio = brakes > 0 ? -Math.signum(speed) * brake / brakes : 0;
        double force = 0, yaw = 0, used = 0;
        for (var leg : legs) {
            var attr = leg.attr();
            double split = attr.maxForce() > 0 ? (leg.arm() - center) * differential : 0;
            double base = brakeRatio * attr.brakeForce();
            if (throttle != 0) {
                // 偏航时外轮比质心快，反向行驶时曲线的速度轴也随之反向。
                double along = (speed + rate * leg.arm()) * Math.signum(throttle);
                double drive = 0;
                for (int i = 0; i < GearResponse.GEARS.size(); i++) {
                    if (weights[i] == 0.0) continue;
                    drive += weights[i] * ForceSpeedCurve.signedForce(along, attr, GearResponse.GEARS.get(i));
                }
                base = throttle * drive * scale;
            }
            double longitudinal = base * (1 - Math.abs(split) * (throttle == 0 ? scale : 1))
                    + attr.maxForce() * split * scale;
            force += longitudinal;
            yaw += longitudinal * leg.arm();
            used += Math.abs(longitudinal);
        }
        double adhesion = ContactBudget.adhesionImpulse(grip.front, load, dt) / dt;
        double factor = used > adhesion ? adhesion / used : 1;
        force *= factor;
        yaw *= factor;
        // 低速停车辅助只作用于质心，不给单侧制动重复计入偏航力矩。
        if (brake > 0 && assist > 0) {
            force = -Math.copySign(GroundDrive.assistBrake(Math.abs(force), Math.abs(speed),
                    assist / brakes, mass, grip.front, dt), speed);
        }
        // 轮腿由控制器承重。用附着椭圆的剩余容量抑制侧滑，差速两侧反向用力也占预算。
        double longitudinal = Math.max(used * factor, Math.abs(force));
        double available = grip.lateralCapacity(load, longitudinal);
        double side = ContactBudget.brakeForce(sideSpeed, available, mass, dt);
        return new Plan(grip.resist(speed, force, load, mass, dt), yaw, side == 0 ? 0 : -Math.copySign(side, sideSpeed));
    }
}
