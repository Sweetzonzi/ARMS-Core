package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.molang.MolangContextRegistry;
import cn.solarmoon.spark_core.molang.runtime.MolangExpression;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.datafixers.util.Either;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import io.github.sweetzonzi.arms_core.common.control.state.LogicMolangContext;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.control.state.preset.GaitSubGraphs;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.arms_core.util.control.GearResponse;
import io.github.sweetzonzi.arms_core.util.control.HoverDrive;
import io.github.sweetzonzi.machine_max.common.control.WrenchAllocator;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyDynamics;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterSubsystem;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/** 服务端按安装序绑定本件授权。所有方向、冲量与连续分配工作区由同一权威物理线程持有。 */
final class ThrusterDrive {
    /** 相对平移误差的行缩放。主动转向和刹转优先于配平，配平时尽量保留推进参考油门。 */
    private static final double YAW_PRIORITY = .3, TRIM_PRIORITY = .002;
    /** 按极限侧推消除剩余侧滑需要达到该时长时，允许动用全部侧推能力，单位为秒。 */
    private static final double FULL_CORRECTION_SECONDS = 0.3;
    /** 平衡辅助在弱侧可动用两侧可用出力差的一半。 */
    private static final double ASSIST = .5;
    private final SubsystemController controller;
    private final LocomotionAssembly assembly;
    private final StateVariableContainer variables;
    private final LogicMolangContext context;
    private final Jet[] jets;
    private final WrenchAllocator.Workspace allocator;
    private final DodgeImpulse solver;
    private WorldDirection heading = WorldDirection.NONE;
    private float cooldown;
    private boolean enabled;
    private boolean rejected;
    private double ux, uz;
    private final Vector3f linearAssist = new Vector3f(), angularAssist = new Vector3f(), moment = new Vector3f();
    private double yawTarget, positiveYaw, negativeYaw;
    private double forwardX, forwardZ, sideTarget, brakeTarget;
    private double sideBias, brakeBias;

    ThrusterDrive(SubsystemController controller, LocomotionAssembly assembly, StateVariableContainer variables) {
        this.controller = controller;
        this.assembly = assembly;
        this.variables = variables;
        context = new LogicMolangContext(variables);
        var installed = controller.getThrusters();
        jets = new Jet[installed.size()];
        var bound = new HashMap<Either<Double, String>, Gate>();
        for (int i = 0; i < jets.length; i++) jets[i] = new Jet(installed.get(i), bound);
        allocator = new WrenchAllocator.Workspace(jets.length);
        // 俯仰与侧滚由根关节限位，实发偏矩交给整机辅助抵消。
        allocator.activeRow(3, false).activeRow(5, false);
        solver = new DodgeImpulse(jets.length);
    }

    /** 常数直接读取。动态表达式只在绑定时编译，失败项关闭并在本次绑定期间只记录一次。 */
    private final class Gate {
        private final double constant;
        private MolangExpression expression;

        Gate(Either<Double, String> source) {
            constant = source.left().orElse(0d);
            source.right().ifPresent(code -> {
                try {
                    expression = MolangContextRegistry.compile(code, context);
                } catch (Exception ex) {
                    ARMS.LOGGER.warn("喷口表达式 {} 编译失败，关闭该项", code, ex);
                }
            });
        }

        double read() {
            if (expression == null) return constant;
            try {
                double v = expression.evaluate(context);
                return Double.isFinite(v) ? v : 0;
            } catch (Exception ex) {
                expression = null;
                ARMS.LOGGER.warn("喷口表达式求值失败，关闭该项", ex);
                return 0;
            }
        }
    }

    private final class Jet {
        final ThrusterSubsystem device;
        final Vector3f axis = new Vector3f(), arm = new Vector3f();
        final EnumMap<LocomotionMode, Map<String, Gate>> modes = new EnumMap<>(LocomotionMode.class);
        Map<String, Gate> gates = Map.of();
        double start, fixed;
        boolean powered, controlled, canDodge, liftBurn, lifting;
        int airBoostModes, descentModes;

        Jet(ThrusterSubsystem device, Map<Either<Double, String>, Gate> bound) {
            this.device = device;
            if (!(device.getSubPart().part instanceof BodyPart part)) return;
            LocomotionAttr attr = part.type.locomotion(part.variantName);
            for (var mode : LocomotionMode.values()) {
                var table = new HashMap<>(attr.thrusters().actions());
                table.putAll(attr.rules(mode).actions());
                // 按整个动作表继承。显式空表可以关闭本件的缓降资格。
                if (mode.isGroundMode() && table.containsKey(Vertical.AIR_BOOST.molangName())) {
                    table.putIfAbsent(Vertical.DESCENT_ASSIST.molangName(), table.get(Vertical.AIR_BOOST.molangName()));
                }
                var selected = new HashMap<String, Gate>();
                table.forEach((action, entries) -> {
                    var source = entries.get(device.name);
                    if (source != null) selected.put(action, bound.computeIfAbsent(source, Gate::new));
                });
                controlled |= !selected.isEmpty();
                canDodge |= selected.containsKey("dodge");
                if (mode.isGroundMode()) {
                    var boost = selected.get(Vertical.AIR_BOOST.molangName());
                    var descent = selected.get(Vertical.DESCENT_ASSIST.molangName());
                    if (boost != null && (boost.expression != null || boost.constant > 0)) airBoostModes |= mode.bit();
                    if (descent != null && (descent.expression != null || descent.constant > 0)) descentModes |= mode.bit();
                }
                modes.put(mode, Map.copyOf(selected));
            }
        }

        void sample(LocomotionMode mode) {
            start = 0;
            gates = modes.getOrDefault(mode, Map.of());
            powered = controlled && enabled && assembly.powered(device.getSubPart());
        }

        double budget(String action) {
            var gate = gates.get(action);
            if (!powered || gate == null || gate.read() <= 0) return 0;
            var preview = device.previewIgnition();
            if (preview == null || preview.impulse() <= 0) return 0;
            device.worldAxis(axis);
            return preview.impulse();
        }

        Gate limit(String gait, String vertical) {
            Gate gate = gates.get(vertical);
            if (gate == null && !gait.equals("dodge")) gate = gates.get(gait);
            return gate != null ? gate : gates.get("default");
        }
    }

    /** 帧首清除一次性结果。机体冷却跨姿态持续，单机多台只占用一次。 */
    void begin(float dt, boolean active) {
        enabled = active;
        rejected = false;
        cooldown = Math.max(0, cooldown - dt);
        if (!active) heading = WorldDirection.NONE;
    }

    /** 事件广播前检查承重腿或具备闪避授权的设备。实际点火在模式转移与动画混合完成后判断。 */
    boolean canRequest(boolean legs) {
        if (!enabled || cooldown > 0) return false;
        if (legs) return true;
        for (var jet : jets) {
            if (jet.canDodge && jet.device.isActive() && assembly.powered(jet.device.getSubPart())) return true;
        }
        return false;
    }

    /** 确定本步生效的动作表。需要出力时再向设备请求物理轴。 */
    void sample(boolean mobile) {
        enabled &= mobile && variables.get(GAIT) != Gait.STUN && variables.get(GAIT) != Gait.HARD_LAND;
        var mode = variables.get(LOCOMOTION_MODE);
        for (var jet : jets) jet.sample(mode);
        if (!enabled || variables.get(GAIT) != Gait.DODGE) heading = WorldDirection.NONE;
    }

    /**
     * 物理线程在状态转移前查询可用喷口的持续推进授权。动态油门随本步选定的垂直状态求值。
     * @param action 空中推进或缓降
     * @return 可请求该动作的地面模式位集，无有效装置时为零
     */
    int liftModes(Vertical action) {
        if (!enabled) return 0;
        int modes = 0;
        for (var jet : jets) {
            int candidates = action == Vertical.AIR_BOOST ? jet.airBoostModes : jet.descentModes;
            if ((candidates & ~modes) != 0 && jet.device.isActive() && assembly.powered(jet.device.getSubPart())) {
                modes |= candidates;
            }
        }
        return modes;
    }

    /** 物理线程在起跳时检查当前模式能否提供按住跳跃的持续授权。 */
    boolean hasJumpBoost() {
        for (var jet : jets) if (jet.powered && jet.gates.containsKey("jump_boost")) return true;
        return false;
    }

    /**
     * 物理线程使用当前可调列的双向偏航能力确定转向需求，固定燃烧已计入工作区。
     * @param joint 控制根关节
     * @param pose 动画混合后的根局部位姿
     * @param speed 相对地面水平速率，m/s
     * @param dt 正物理步长，s
     */
    private void steer(MechaRootConstraint joint, Transform pose, float speed, double dt) {
        allocator.activeRow(4, false);
        if (!enabled) return;
        var step = controller.dynamics();
        if (step == null) return;
        double inertia = step.effectiveInertia(Vector3f.UNIT_Y);
        if (!(inertia > 0)) return;
        yawTarget = joint.yawDemand(pose, variables.get(LOCOMOTION_MODE), speed, inertia, dt, positiveYaw, negativeYaw);
        double priority = yawTarget == 0 ? TRIM_PRIORITY : YAW_PRIORITY;
        // 用回转半径把 N·m 换算成等效 N，转向和配平分别指定相对平移任务的误差权重。
        allocator.activeRow(4, true).rowScale(4, priority / Math.sqrt(inertia / step.mass()));
    }

    /** 地面蹬地已执行，输入动量包含腿部贡献，单位 N·s。 */
    private void igniteDodge(WorldDirection direction, double px, double pz) {
        solver.begin(direction, px, pz);
        for (var jet : jets) {
            jet.start = jet.budget("dodge");
            if (jet.start > 0) solver.add(jet.axis.x, jet.axis.z, jet.start);
        }
        boolean found = solver.solve();
        ux = solver.ux;
        uz = solver.uz;
        for (var jet : jets) {
            if (jet.start <= 0) continue;
            if (found && solver.selected(jet.axis.x, jet.axis.z) && jet.device.tryIgnite()) jet.liftBurn = false;
            else jet.start = 0;
        }
    }

    /** 实际起跳才点火。升力喷口与竖直轴夹角最多 60 度。 */
    private void igniteJump() {
        for (var jet : jets) {
            double impulse = jet.budget("jump");
            if (impulse > 0 && jet.axis.y >= .5 && jet.device.tryIgnite()) {
                jet.start = impulse;
                jet.liftBurn = true;
            }
        }
    }

    /**
     * 物理线程在支撑求解后、腿部牵引前执行。先扣除已知燃烧，再由 MM 统一交付。
     * @param motion 整机连通动态成员
     * @param velocity 当前世界质心速度，m/s，交付后写回
     * @param deck 当前支撑面的世界速度，m/s
     * @param move 当前模式下的移动意图
     * @param dodge 本步进入闪避的冻结方向
     * @param legs 本步已由腿蹬地闪避
     * @param launched 本步主动起跳成功
     * @param boosting 按住跳跃的持续助推窗口
     * @param descentSpeed 缓降目标落速，m/s，支撑已接住时传零
     * @param dt 物理步长，s
     * @param joint 控制根关节
     * @param pose 动画混合后的根局部位姿
     * @param speed 相对地面水平速率，m/s
     * @return 实际闪避成功时为真
     */
    boolean deliver(AssemblyMotion motion, Vector3f velocity, Vector3f deck, WorldDirection move, WorldDirection dodge,
                    boolean legs, boolean launched, boolean boosting, float descentSpeed, float dt,
                    MechaRootConstraint joint, Transform pose, float speed) {
        double mass = motion.mass();
        double vx = velocity.x - deck.x, vz = velocity.z - deck.z;
        if (enabled && dodge.present()) {
            boosting = false;
            igniteDodge(dodge, vx * mass, vz * mass);
            double projected = 0;
            for (var j : jets) projected += j.start * (j.axis.x * ux + j.axis.z * uz);
            if (legs || projected > 0) heading = dodge;
            vx += ux * projected / mass;
            vz += uz * projected / mass;
        } else if (enabled && launched) igniteJump();
        var direction = heading.present() ? heading : move;
        yawTarget = 0;
        if (prepareAllocation(direction, vx, vz, velocity.y, motion, dt, boosting, descentSpeed)) {
            steer(joint, pose, speed, dt);
            allocator.subtractKnown(0, 0, 0, 0, -yawTarget, 0);
            allocate();
        }
        controller.settlePhysicsPower();

        boolean fired = balance(launched, dt);
        motion.velocity(velocity);
        if (!dodge.present()) return false;
        if (legs || fired) {
            cooldown = GaitSubGraphs.DODGE_DURATION;
            return true;
        }
        heading = WorldDirection.NONE;
        rejected = true;
        return false;
    }

    boolean rejected() { return rejected; }

    /**
     * 物理线程限制辅助后的轴向交付量。消除背离目标或超过目标的出力，缺额只在弱侧按预算补齐。
     * @param actual 实际交付的轴向分量
     * @param target 轴向目标
     * @param bias 各台正向满开与负向满开能力的有符号和，与目标同单位
     * @return 保留目标方向的有效出力，目标为零时返回零
     */
    static double balanced(double actual, double target, double bias) {
        double budget = -bias * ASSIST;
        double assist = Math.clamp(target - actual, Math.min(0, budget), Math.max(0, budget));
        return Math.clamp(actual + assist, Math.min(0, target), Math.max(0, target));
    }

    /**
     * 物理线程按实际交付的冲量分离起步、续燃和油门。起步只保留预定方向，偏心点火的角冲量全量抵消。
     * 连续推进按意图基补偿平移和偏航，辅助通过整机动力学单独交付。
     * @param launched 本步是否主动起跳
     * @param dt 正物理步长，s
     * @return 至少一台设备交付了请求的起步冲量
     */
    private boolean balance(boolean launched, float dt) {
        double x = 0, y = 0, z = 0, side = 0, forward = 0;
        double pitch = 0, yaw = 0, roll = 0, continuousYaw = 0;
        boolean fired = false, deliveredAny = false;
        for (var j : jets) {
            if (!j.controlled) continue;
            double delivered = j.device.deliveredImpulse();
            if (!(delivered > 0)) continue;
            deliveredAny = true;
            var a = j.axis;
            var r = j.arm;
            double start = Math.min(j.start, delivered);
            if (start > 0) {
                x += start * a.x;
                z += start * a.z;
                fired = true;
            }
            double continuous = delivered - start;
            double burn = Math.min(j.fixed, continuous);
            side += continuous * (a.x * forwardZ - a.z * forwardX);
            forward += continuous * (a.x * forwardX + a.z * forwardZ);
            if (!launched) y += start * a.y;
            if (!j.liftBurn) y += burn * a.y;
            if (!j.lifting) y += (continuous - burn) * a.y;
            float armY = r.z * a.x - r.x * a.z;
            pitch += (r.y * a.z - r.z * a.y) * delivered;
            yaw += armY * delivered;
            roll += (r.x * a.y - r.y * a.x) * delivered;
            continuousYaw += armY * continuous;
        }
        if (!deliveredAny) return false;
        double along = launched ? 0 : x * ux + z * uz;
        double lateral = balanced(side, sideTarget * dt, sideBias * dt) - side;
        double brake = brakeTarget >= 0 ? balanced(forward, brakeTarget * dt, brakeBias * dt) - forward : 0;
        double turn = balanced(continuousYaw, yawTarget * dt, (positiveYaw - negativeYaw) * dt);
        linearAssist.set((float) (along * ux - x + lateral * forwardZ + brake * forwardX), (float) -y,
                (float) (along * uz - z - lateral * forwardX + brake * forwardZ));
        angularAssist.set((float) -pitch, (float) (turn - yaw), (float) -roll);
        var step = controller.dynamics();
        if (step != null) step.applyImpulse(linearAssist, angularAssist);
        return fired;
    }

    /**
     * 物理线程限制可调喷口的侧向需求。常规纠偏保持反向分量所在喷口的参考油门，
     * 按极限侧推消除剩余侧滑所需的时间，逐步允许这些喷口收油。
     *
     * @param problem 本步扣除固定燃烧后的分配输入，原地更新横向目标，油门区间从零起
     * @param netTarget 抵消侧滑所需的整机净力，沿横向轴有符号，单位 N
     * @param dt 正物理步长，单位 s
     * @return 供辅助力使用的净目标，单位 N，限于零与本步消除侧滑所需的力之间
     */
    static double limitSideDemand(WrenchAllocator.Problem problem, double netTarget, double dt) {
        double demand = problem.target()[0];
        if (demand == 0) return netTarget;

        double sign = Math.signum(demand);
        double maximum = 0, opposing = 0;
        for (int i = 0; i < problem.columns().length; i++) {
            double upper = problem.upperBounds()[i];
            if (upper == 0) continue;
            double projected = sign * problem.columns()[i][0];
            if (projected > 0) maximum += projected * upper;
            else opposing += projected * problem.preferredControls()[i];
        }

        double limit = maximum;
        if (maximum > 0) {
            double normal = Math.max(0, maximum + opposing);
            double seconds = Math.abs(demand) * dt / maximum;
            limit = normal + (maximum - normal) * Math.min(1, seconds / FULL_CORRECTION_SECONDS);
        }
        if (Math.abs(demand) <= limit) return netTarget;

        double fixed = netTarget - demand;
        problem.target()[0] = sign * limit;
        // 固定燃烧可能已经超过净需求，辅助仍须消除多余或反向的侧推。
        return Math.clamp(fixed + problem.target()[0], Math.min(0, netTarget), Math.max(0, netTarget));
    }

    /**
     * 物理线程按世界竖直速度求缓降所需的向上推力，与悬浮共用垂速响应时间。
     * @param vy 质心竖直速度，向上为正，m/s
     * @param speed 目标落速，正数，m/s
     * @param mass 连通整机质量，kg
     * @param gravity 有效重力加速度大小，m/s²
     * @param dt 正物理步长，s
     * @return 所需总升力，N，不向下加速，实际出力由可用喷口限制
     */
    static double descentLift(double vy, double speed, double mass, double gravity, double dt) {
        double alpha = GearResponse.alpha(dt, HoverDrive.VERTICAL_RESPONSE_SECONDS);
        return Math.max(0, mass * (gravity + (-speed - vy) * alpha / dt));
    }

    /**
     * 物理线程按喷口与意图的夹角给出参考油门。移动时放开纵向，松键时沿相对速度反向制动。
     * 侧向、升力和力矩可以使用各台完整的动作授权，参考为零的喷口同样能参与纠偏。
     *
     * @param direction 世界水平意图，静止时使用零向量
     * @param vx 起步后的相对速度 X，m/s
     * @param vz 起步后的相对速度 Z，m/s
     * @param vy 世界竖直速度，m/s
     * @param motion 本步整机运动与有效重力
     * @param dt 正物理步长，s
     * @param boosting 是否处于按住跳跃的持续助推窗口
     * @param descentSpeed 目标落速，m/s，已接地时为零
     * @return 本步有可调喷口时为真
     */
    private boolean prepareAllocation(WorldDirection direction, double vx, double vz, double vy, AssemblyMotion motion,
                                      double dt, boolean boosting, double descentSpeed) {
        double dx = direction.x(), dz = direction.z(), mass = motion.mass();
        boolean braking = dx == 0 && dz == 0;
        double speed = braking ? Math.hypot(vx, vz) : 0;
        if (braking) {
            if (speed < MechaWalkingAttr.EPSILON) speed = 0;
            dx = speed > 0 ? -vx / speed : 0;
            dz = speed > 0 ? -vz / speed : 1;
        }
        double scale = mass / dt;
        double preferredBrake = 0, fixedBrake = 0, lift = 0;
        boolean adjustable = false;
        String gait = GaitSubGraphs.driveGear(variables).molangName();
        Vertical state = variables.get(VERTICAL);
        boolean airborne = variables.get(IS_AIRBORNE) && !variables.get(IS_DODGING);
        boolean airBoost = state == Vertical.AIR_BOOST && airborne;
        boolean descent = state == Vertical.DESCENT_ASSIST && airborne && !boosting && descentSpeed > 0 && vy < 0;
        if (boosting) state = Vertical.JUMP_BOOST;
        else if (state == Vertical.JUMP_BOOST || state == Vertical.AIR_BOOST && !airBoost
                || state == Vertical.DESCENT_ASSIST && !descent) state = Vertical.FALL;
        String vertical = state.molangName();
        boolean lifting = boosting || airBoost || descent;
        double demand = descent ? descentLift(vy, descentSpeed, mass, motion.verticalGravity(), dt) : 0;

        // 以意图为局部 +Z，竖直为 +Y。力与力臂一起旋转，屏蔽纵向误差时仍保留完整力矩。
        double side = braking ? 0 : vx * dz - vz * dx;
        forwardX = dx;
        forwardZ = dz;
        sideTarget = -side * scale;
        brakeTarget = -1;
        sideBias = brakeBias = positiveYaw = negativeYaw = 0;
        allocator.target(sideTarget, 0, 0, 0, 0, 0).activeRow(1, lifting).activeRow(2, braking);
        for (int i = 0; i < jets.length; i++) {
            Jet j = jets[i];
            if (!j.controlled) { allocator.disable(i); continue; }
            Gate gate = j.powered ? j.limit(gait, vertical) : null;
            double max = gate == null ? 0 : Math.clamp(gate.read(), 0, 1);
            double thrust = max > 0 ? j.device.availableThrust() : 0;
            j.lifting = lifting && j.gates.containsKey(vertical);
            j.fixed = Math.max(0, j.device.knownImpulse() - j.start);
            var a = j.axis;
            var r = j.arm;
            if (j.start > 0 || j.fixed > 0 || thrust > 0 || j.device.deliveredImpulse() > 0) {
                j.device.worldAxis(a);
                j.device.leverArm(r);
            }
            double ax = a.x * dz - a.z * dx, az = a.x * dx + a.z * dz;
            double rx = r.x * dz - r.z * dx, rz = r.x * dx + r.z * dz;
            if (j.fixed > 0) {
                double fixed = j.fixed / dt;
                // 起跳续燃保留竖直分量，其余固定燃烧的竖直分量由配平抵消。
                if (descent && j.liftBurn) demand -= fixed * a.y;
                allocator.subtractKnown(ax * fixed, 0, az * fixed,
                        (r.y * az - rz * a.y) * fixed, (rz * ax - rx * az) * fixed,
                        (rx * a.y - r.y * ax) * fixed);
                fixedBrake += az * fixed;
            }
            if (thrust <= 0) {
                allocator.disable(i).preferred(i, 0);
                if (max <= 0) j.device.cutThrottleForStep();
                else j.device.setThrottleForStep(0);
                continue;
            }
            adjustable = true;
            // 夹角达到 60° 时参考量衰减到零。保留三维轴的水平投影长度。
            double preferred = braking && speed == 0 ? 0 : max * Math.clamp(2 * az - 1, 0, 1);
            // 只有垂直动作直接授权的喷口保留升力，步态喷口的竖直分量由整机辅助抵消。
            allocator.forceAtOffset(i, ax * thrust, j.lifting ? a.y * thrust : 0, az * thrust, rx, r.y, rz)
                    .limits(i, 0, max).preferred(i, preferred);
            double capacity = thrust * max;
            sideBias += ax * capacity;
            brakeBias += az * capacity;
            double yaw = (rz * ax - rx * az) * capacity;
            if (yaw > 0) positiveYaw += yaw;
            else negativeYaw -= yaw;
            if (braking) preferredBrake += thrust * preferred * az;
            if (j.lifting) lift += thrust * max * Math.max(0, a.y);
        }
        double brake = 0;
        if (braking) {
            // 接近静止时同比收小反推参考量，避免过量制动引起对向喷口同时工作。
            brake = Math.min(speed * scale, preferredBrake + Math.max(0, fixedBrake));
            brakeTarget = brake;
            if (preferredBrake > 0 && brake - fixedBrake < preferredBrake) {
                double fraction = Math.max(0, (brake - fixedBrake) / preferredBrake);
                double[] preferred = allocator.problem().preferredControls();
                for (int i = 0; i < jets.length; i++) preferred[i] *= fraction;
            }
        }
        if (!adjustable) return false;
        if (descent) lift = Math.clamp(demand, 0, lift);
        allocator.subtractKnown(0, -lift, -brake, 0, 0, 0);
        if (!braking) sideTarget = limitSideDemand(allocator.problem(), sideTarget, dt);
        return true;
    }

    /**
     * 物理线程联合求解航迹系三轴力和世界系三轴力矩。参考油门先投影到实际机头轴，再合成航迹系需求。
     * 固定燃烧按实际作用点计入，按实发冲量补偿航迹法平面偏载和姿态误差。
     * @param flight 素体飞控，缺失时收油
     * @param step 当前整机动力学，未就绪时只完成设备结算
     */
    void deliverFlight(@Nullable FlightControl flight, @Nullable AssemblyDynamics step) {
        if (flight == null || step == null || !enabled) {
            for (Jet jet : jets) if (jet.controlled) jet.device.cutThrottleForStep();
            controller.settlePhysicsPower();
            return;
        }
        double scale = flight.torqueDemand(step);
        var torque = flight.torque;
        var side = flight.side;
        var normal = flight.normal;
        allocator.target(0, 0, 0, torque.x, torque.y, torque.z)
                .activeRow(1, true).activeRow(2, true)
                .rowScale(2, 1 + Math.abs(flight.drive.dot(flight.track)));
        for (int row = 3; row < 6; row++) {
            allocator.activeRow(row, scale > 0);
            if (scale > 0) allocator.rowScale(row, scale);
        }
        // 按本步驾驶请求在航迹上的投影提高沿程任务权重，配平不能调用反向主推。
        double axial = 0;
        boolean thrusting = flight.drive.lengthSquared() > 0;
        boolean adjustable = false;
        String gait = variables.get(GAIT).molangName();
        for (int i = 0; i < jets.length; i++) {
            Jet jet = jets[i];
            allocator.disable(i).preferred(i, 0);
            if (!jet.controlled) continue;
            Gate gate = jet.powered ? jet.limit(gait, Vertical.FLY.molangName()) : null;
            double max = gate == null ? 0 : Math.clamp(gate.read(), 0, 1);
            jet.device.worldAxis(jet.axis);
            jet.device.leverArm(jet.arm);
            jet.arm.cross(jet.axis, angularAssist);
            double x = jet.axis.dot(side), y = jet.axis.dot(normal), z = jet.axis.dot(flight.track);
            double known = jet.device.knownImpulse() / step.seconds();
            allocator.subtractKnown(known * x, known * y, known * z, known * angularAssist.x,
                    known * angularAssist.y, known * angularAssist.z);
            if (max <= 0 || !thrusting) {
                jet.device.cutThrottleForStep();
                continue;
            }
            double thrust = jet.device.availableThrust();
            if (thrust <= 0 || !flight.permits(jet.axis)) {
                jet.device.setThrottleForStep(0);
                continue;
            }
            double preferred = max * Math.clamp(2 * jet.axis.dot(flight.drive) - 1, 0, 1);
            axial += preferred * thrust * jet.axis.dot(flight.nose);
            allocator.wrench(i, x * thrust, y * thrust, z * thrust, angularAssist.x * thrust,
                    angularAssist.y * thrust, angularAssist.z * thrust).limits(i, 0, max).preferred(i, preferred);
            adjustable = true;
        }
        float along = flight.demand((float) axial);
        if (adjustable) {
            var target = allocator.problem().target();
            target[0] += flight.force.dot(side);
            target[1] += flight.force.dot(normal);
            target[2] += along;
            allocate();
        }
        allocator.rowScale(2, 1).activeRow(3, false).activeRow(5, false);
        controller.settlePhysicsPower();
        angularAssist.zero();
        linearAssist.zero();
        for (Jet jet : jets) {
            if (!jet.controlled) continue;
            float impulse = (float) jet.device.deliveredImpulse();
            if (impulse <= 0) continue;
            linearAssist.addLocal(moment.set(jet.axis).multLocal(impulse));
            angularAssist.addLocal(jet.arm.cross(jet.axis, moment).multLocal(impulse));
        }
        flight.assist(step, linearAssist, angularAssist);
    }

    /** 物理线程联合求解当前启用的力与力矩行，向设备写入本步油门。 */
    private void allocate() {
        var solution = allocator.solve();
        for (int i = 0; i < jets.length; i++) {
            if (!jets[i].controlled || allocator.problem().upperBounds()[i] == 0) continue;
            // 满量程下一个 float 精度以内的求解残差按零交付，避免静默喷口误报启动。
            float throttle = (float) solution.control(i);
            jets[i].device.setThrottleForStep(throttle < Math.ulp(1f) ? 0f : throttle);
        }
    }
}
