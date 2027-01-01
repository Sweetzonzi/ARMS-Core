package io.github.sweetzonzi.arms_core.common.control.presentation;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyQuaternion;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.MechaCharacter;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.arms_core.util.control.GearResponse;
import io.github.sweetzonzi.arms_core.util.control.HoverDrive;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** 每台机体采样一次运动量。中央模型和模块化素体都由首个动画目标向各部件分发。 */
public final class MechaMotionInputs {
    private static final float TICKS_PER_SECOND = 20f;
    /** 水平速率跟手，根刚体转速多滤一级，抑制关节反冲。时间常数单位为秒。 */
    private static final double SPEED_FILTER_SECONDS = 0.05;
    private static final double YAW_FILTER_SECONDS = 0.075;
    /** 2g 对应 45°，左右满倾切换至少需要 0.6 秒。只限制动画，不干预转向。 */
    private static final double FULL_LEAN_ACCELERATION = 2 * 9.80665;
    private static final double MAX_LEAN_DEGREES_PER_SECOND = 150;
    /** 悬浮表现加速度低通时间常数（s），双端共用以抑制碰撞尖峰并保持一致。 */
    private static final double HOVER_ACCEL_FILTER_SECONDS = 0.10;
    private static final double MAX_RAW_ACCEL = 60.0;
    private static final double CREATIVE_MAX_TILT_DEGREES = 20.0;

    /** 世界移动意图、线速度（m/s）、控制偏航（度）、运动参考根实际偏航（度）和根绕世界 Y 轴的角速度（rad/s）随同一份呈现位姿入队。 */
    public record Sample(float x, float y, float z, float yaw, float rootYaw, float rootAngularY,
                         WorldDirection moveIntent, long index, float centerX, float centerY, float centerZ) {
        public Sample(float x, float y, float z, float yaw, float rootYaw, float rootAngularY,
                      WorldDirection moveIntent) {
            this(x, y, z, yaw, rootYaw, rootAngularY, moveIntent, -1, 0, 0, 0);
        }

        public Sample(float x, float y, float z, float yaw, float rootYaw, float rootAngularY) {
            this(x, y, z, yaw, rootYaw, rootAngularY, WorldDirection.NONE);
        }

        public Sample(float x, float y, float z, float yaw, float rootAngularY) {
            this(x, y, z, yaw, Float.NaN, rootAngularY);
        }

        public static Sample read(ArmsCore core) {
            return read(core, -1);
        }

        /** 收包时复制同批原始同步值，位置与偏航经同一个缓冲后才用于动画。 */
        public static Sample read(ArmsCore core, long index) {
            var data = core.getSyncedData();
            var v = data.get(ArmsCore.DATA_VEL);
            float yaw = data.get(ArmsCore.DATA_YAW).getY();
            var root = core.getRootSubPart();
            var center = data.get(ArmsCore.DATA_POS);
            return new Sample(v.x, v.y, v.z, yaw, rootYawDegrees(root.getRotation(), yaw),
                    root.getAngularVelocity().y, core.getSyncedMoveIntent(), index,
                    center.x, center.y, center.z);
        }
    }

    private final MechaMolangContext molangContext;
    private final Vector3f velocity = new Vector3f();
    private final Quaternion rootRotation = new Quaternion();
    private final Vector3f rootForward = new Vector3f();
    private float lifeTime;
    private double groundSpeed;
    private float previousRootYaw = Float.NaN;
    private double yawStage;
    private double yawSpeed;
    private double driveLean;

    private boolean hasPrevVelocity;
    private float prevVx;
    private float prevVy;
    private float prevVz;
    private double smoothAx;
    private double smoothAy;
    private double smoothAz;
    private final IdentityHashMap<BodyPart, HoverDrive.PartState> hoverTiltStates = new IdentityHashMap<>();
    private final List<HoverDrive.PresentationSpec> hoverSpecScratch = new ArrayList<>();
    private final List<HoverDrive.PartState> hoverPrevScratch = new ArrayList<>();
    private final List<BodyPart> hoverPartScratch = new ArrayList<>();
    private final BlockPos.MutableBlockPos probePos = new BlockPos.MutableBlockPos();

    public MechaMotionInputs(MechaMolangContext context) {
        molangContext = context;
    }

    /** 传送或重新跟踪后，下一份运动样本从静止开始滤波。 */
    public void resetMotionFilters() {
        groundSpeed = yawStage = yawSpeed = driveLean = 0;
        previousRootYaw = Float.NaN;
        hasPrevVelocity = false;
        smoothAx = smoothAy = smoothAz = 0;
        hoverTiltStates.clear();
    }

    /**
     * 服务端物理线程为步态和持枪采样同一份根刚体朝向。
     * @param body 整机控制器
     * @param root 根刚体
     * @param dt 本步秒数
     * @param warped 本步是否发生传送
     * @return 实际世界偏航（度，向右为正），水平投影退化时使用控制器目标
     */
    public float updateServerInputs(MechaCharacter body, PhysicsRigidBody root, float dt, boolean warped) {
        float yaw = (float) Math.toDegrees(body.getCurrentYaw());
        float rootYaw = rootYawDegrees(root.getPhysicsRotation(rootRotation), rootForward, yaw);
        if (warped) resetMotionFilters();
        float angularY = warped ? 0f : root.getAngularVelocity(velocity).y;
        body.getLinearVelocity(velocity);
        molangContext.setWorldVelocity(velocity.x, velocity.y, velocity.z, rootYaw, body.getMoveIntent());
        body.getHorizontalVelocity(velocity);
        publishMotion(velocity.x, velocity.y, velocity.z, yaw, angularY, dt);
        return rootYaw;
    }

    /** 客户端主线程每 tick 取一次呈现样本。 */
    public void updateClientInputs(Sample sample) {
        float rootYaw = sample.rootYaw();
        molangContext.setWorldVelocity(sample.x(), sample.y(), sample.z(),
                Float.isFinite(rootYaw) ? rootYaw : sample.yaw(), sample.moveIntent());
        // 同步包里的瞬时角速度只覆盖一个物理子步。相邻实际位姿的短弧差给出整个游戏刻的平均转速。
        float angularY = sample.rootAngularY();
        if (Float.isFinite(rootYaw) && Float.isFinite(previousRootYaw)) {
            double delta = Math.IEEEremainder(rootYaw - previousRootYaw, 360.0);
            angularY = (float) -Math.toRadians(delta * TICKS_PER_SECOND);
        }
        previousRootYaw = rootYaw;
        publishMotion(sample.x(), sample.y(), sample.z(), sample.yaw(), angularY, 1f / TICKS_PER_SECOND);
    }

    /** 从根刚体物理旋转提取模型前轴（-Z）的水平偏航（度，右转为正），退化时回退控制器目标偏航。 */
    static float rootYawDegrees(Quaternion rotation, float fallbackDegrees) {
        return rootYawDegrees(rotation, new Vector3f(), fallbackDegrees);
    }

    private static float rootYawDegrees(Quaternion rotation, Vector3f scratch, float fallbackDegrees) {
        if (rotation == null) return fallbackDegrees;
        MyQuaternion.rotate(rotation, scratch.set(0f, 0f, -1f), scratch);
        if (Math.hypot(scratch.x, scratch.z) <= 1e-4) return fallbackDegrees;
        return (float) Math.toDegrees(Math.atan2(-scratch.x, scratch.z));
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

    /**
     * 双端同源的悬浮表现推算（零新增网络同步带宽）：由世界速度差分滤波后的净加速度、
     * 当前运动模式／步态、本地离地高度及各完好部件属性推算整机 {@code arms.hover_*} 与逐件 {@code local.hover_*}。
     */
    public void updateHoverPresentation(ArmsCore core, float vx, float vy, float vz, float yawDegrees,
                                        float worldY, double clearance, boolean onWater, float dt) {
        var control = core.getMechaControl();
        updateHoverPresentation(core, vx, vy, vz, yawDegrees, worldY, clearance, onWater, dt,
                control != null ? control.getCurrentLocomotionMode() : LocomotionMode.WALK,
                control != null && control.getCurrentPosture() == Posture.WATER,
                control != null ? control.getCurrentGait() : Gait.JOG);
    }

    private void updateHoverPresentation(ArmsCore core, float vx, float vy, float vz, float yawDegrees,
                                         float worldY, double clearance, boolean onWater, float dt,
                                         LocomotionMode mode, boolean inWater, Gait gait) {
        if (!(dt > 0f) || !Float.isFinite(dt)) return;
        updateSmoothedAcceleration(vx, vy, vz, dt);
        boolean skim = mode == LocomotionMode.SKIM;
        boolean hover = mode == LocomotionMode.HOVER;
        if (!skim && !hover) {
            hoverTiltStates.clear();
            molangContext.setHoverTelemetry(0f, 0f, 0f, 0f, Float.NaN);
            clearPartHover(core);
            return;
        }

        double yaw = Math.toRadians(yawDegrees);
        double fwdX = -Math.sin(yaw);
        double fwdZ = Math.cos(yaw);
        double rightX = -Math.cos(yaw);
        double rightZ = -Math.sin(yaw);
        double accelFwd = smoothAx * fwdX + smoothAz * fwdZ;
        double accelRight = smoothAx * rightX + smoothAz * rightZ;
        double velFwd = vx * fwdX + vz * fwdZ;
        double velRight = vx * rightX + vz * rightZ;

        hoverSpecScratch.clear();
        hoverPrevScratch.clear();
        hoverPartScratch.clear();
        double totalMass = 0.0;
        boolean anyActivePart = false;
        for (var abstractPart : core.getPartMap().values()) {
            for (var sub : abstractPart.subParts.values()) {
                if (sub.attr != null && sub.attr.mass > 0f) totalMass += sub.attr.mass;
            }
            if (!(abstractPart instanceof BodyPart body)) continue;
            if (body.isDisposed() || body.rootSubPart.isDestroyed()) continue;
            var loc = body.type.locomotion(body.variantName);
            if (skim && loc.skim().isPresent()) {
                var spec = HoverDrive.PresentationSpec.fromSkim(loc.skim().get().skim());
                if (!inWater || spec.underwaterEfficiency() > 0.0) anyActivePart = true;
                hoverSpecScratch.add(spec);
                hoverPrevScratch.add(hoverTiltStates.getOrDefault(body, HoverDrive.PartState.ZERO));
                hoverPartScratch.add(body);
            } else if (hover && loc.hover().isPresent()) {
                var spec = HoverDrive.PresentationSpec.fromHover(loc.hover().get().hover());
                if (!inWater || spec.underwaterEfficiency() > 0.0) anyActivePart = true;
                hoverSpecScratch.add(spec);
                hoverPrevScratch.add(hoverTiltStates.getOrDefault(body, HoverDrive.PartState.ZERO));
                hoverPartScratch.add(body);
            }
        }
        if (totalMass <= 0.0) totalMass = MechaWalkingAttr.MASS;
        double gravity = MechaWalkingAttr.GRAVITY;

        clearPartHover(core);
        if (!anyActivePart) {
            hoverTiltStates.clear();
            if (hover) {
                // 创造悬浮且当前介质无有效部件悬浮源：按合加速度给出平滑整机倾角与出力，无部件局部读数。
                double upAccel = Math.max(0.5, smoothAy + gravity);
                double pitch = Math.clamp(-Math.toDegrees(Math.atan2(accelFwd, upAccel)),
                        -CREATIVE_MAX_TILT_DEGREES, CREATIVE_MAX_TILT_DEGREES);
                double roll = Math.clamp(Math.toDegrees(Math.atan2(accelRight, upAccel)),
                        -CREATIVE_MAX_TILT_DEGREES, CREATIVE_MAX_TILT_DEGREES);
                double thrust = Math.clamp(Math.hypot(Math.hypot(accelFwd, accelRight), upAccel) / (2.0 * gravity), 0.0, 1.0);
                molangContext.setHoverTelemetry((float) thrust, (float) pitch, (float) roll, 0f,
                        Double.isFinite(clearance) ? (float) clearance : Float.NaN);
            } else {
                molangContext.setHoverTelemetry(0f, 0f, 0f, 0f,
                        Double.isFinite(clearance) ? (float) clearance : Float.NaN);
            }
            return;
        }

        var est = HoverDrive.estimatePresentation(
                hoverSpecScratch, hoverPrevScratch,
                accelFwd, accelRight, smoothAy,
                velFwd, velRight, gait,
                worldY, clearance, onWater, inWater,
                totalMass, gravity, dt
        );

        var t = est.telemetry();
        molangContext.setHoverTelemetry(
                (float) t.thrustRatio(),
                (float) t.tiltPitchDeg(),
                (float) t.tiltRollDeg(),
                (float) t.groundEffectRatio(),
                Double.isFinite(t.groundClearance()) ? (float) t.groundClearance() : Float.NaN
        );

        var outs = est.parts();
        for (int i = 0; i < hoverPartScratch.size() && i < outs.size(); i++) {
            var body = hoverPartScratch.get(i);
            var out = outs.get(i);
            hoverTiltStates.put(body, new HoverDrive.PartState(out.nextTiltPitchDeg(), out.nextTiltRollDeg()));
            body.getMechaMolangContext().setLocalHover(
                    (float) out.thrustRatio(),
                    (float) out.nextTiltPitchDeg(),
                    (float) out.nextTiltRollDeg(),
                    (float) out.groundEffectRatio()
            );
        }
    }

    /** 客户端按主线程 tick 采样脚下离地高度与水面，再运行与服务端同源的悬浮表现推算。 */
    public void updateClientHoverPresentation(ArmsCore core, Sample sample) {
        var control = core.getMechaControl();
        // 主线程只读同一份同步快照，避免在物理步切换状态时读取可变状态容器。
        var state = control != null ? control.getSyncedLogicState() : null;
        var mode = state != null ? state.locomotionMode() : LocomotionMode.WALK;
        var pos = core.getSyncedData().get(ArmsCore.DATA_POS);
        double clearance = Double.NaN;
        boolean onWater = false;
        boolean inWater = state != null && state.posture() == Posture.WATER;
        if (mode == LocomotionMode.SKIM || mode == LocomotionMode.HOVER) {
            float probeRange = clientHoverProbeRange(core, mode);
            if (probeRange > 0f && core.getLevel() != null) {
                float soleY = pos.y - core.getControlAttr().height() * 0.5f;
                var probed = probeClientSurface(core.getLevel(), pos.x, soleY, pos.z, probeRange,
                        !inWater && (mode == LocomotionMode.HOVER || hasClientSkimOverWater(core)));
                clearance = probed.clearance();
                onWater = probed.water();
            }
        }
        updateHoverPresentation(core, sample.x(), sample.y(), sample.z(), sample.yaw(),
                pos.y, clearance, onWater, 1f / TICKS_PER_SECOND,
                mode, inWater, state != null ? state.gait() : Gait.JOG);
    }

    private void updateSmoothedAcceleration(float vx, float vy, float vz, float dt) {
        if (!hasPrevVelocity) {
            prevVx = vx;
            prevVy = vy;
            prevVz = vz;
            hasPrevVelocity = true;
            smoothAx = smoothAy = smoothAz = 0;
            return;
        }
        double ax = Math.clamp((vx - prevVx) / dt, -MAX_RAW_ACCEL, MAX_RAW_ACCEL);
        double ay = Math.clamp((vy - prevVy) / dt, -MAX_RAW_ACCEL, MAX_RAW_ACCEL);
        double az = Math.clamp((vz - prevVz) / dt, -MAX_RAW_ACCEL, MAX_RAW_ACCEL);
        prevVx = vx;
        prevVy = vy;
        prevVz = vz;
        double alpha = GearResponse.alpha(dt, HOVER_ACCEL_FILTER_SECONDS);
        smoothAx += alpha * (ax - smoothAx);
        smoothAy += alpha * (ay - smoothAy);
        smoothAz += alpha * (az - smoothAz);
    }

    private static void clearPartHover(ArmsCore core) {
        for (var abstractPart : core.getPartMap().values()) {
            if (abstractPart instanceof BodyPart body) {
                body.getMechaMolangContext().setLocalHover(0f, 0f, 0f, 0f);
            }
        }
    }

    private static float clientHoverProbeRange(ArmsCore core, LocomotionMode mode) {
        float max = 0f;
        for (var abstractPart : core.getPartMap().values()) {
            if (!(abstractPart instanceof BodyPart body) || body.isDisposed() || body.rootSubPart.isDestroyed()) continue;
            var loc = body.type.locomotion(body.variantName);
            if (mode == LocomotionMode.SKIM && loc.skim().isPresent()) {
                var s = loc.skim().get().skim();
                if (s.providesLift()) max = Math.max(max, s.maxHeight());
            } else if (mode == LocomotionMode.HOVER && loc.hover().isPresent()) {
                var h = loc.hover().get().hover();
                if (h.groundEffectForce() > 0f) max = Math.max(max, h.groundEffectHeight());
                if (h.ceilingMode() == HoverDriveAttr.CeilingMode.AGL && h.hasCeiling()) {
                    max = Math.max(max, h.ceiling());
                }
            }
        }
        return max;
    }

    private static boolean hasClientSkimOverWater(ArmsCore core) {
        for (var abstractPart : core.getPartMap().values()) {
            if (!(abstractPart instanceof BodyPart body) || body.isDisposed() || body.rootSubPart.isDestroyed()) continue;
            var loc = body.type.locomotion(body.variantName);
            if (loc.skim().isPresent() && loc.skim().get().skim().providesLift() && loc.skim().get().skim().overWater()) {
                return true;
            }
        }
        return false;
    }

    private record ClientSurface(double clearance, boolean water) {}

    /** 客户端轻量方块柱探测：自脚底向下查首个碰撞方块或流体液面，仅在悬浮活跃时调用。 */
    private ClientSurface probeClientSurface(Level level, double x, double soleY, double z,
                                             float maxRange, boolean includeWater) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        int topY = (int) Math.floor(soleY + 0.05);
        int bottomY = Math.max(level.getMinBuildHeight(), (int) Math.floor(soleY - maxRange));
        for (int y = topY; y >= bottomY; y--) {
            probePos.set(bx, y, bz);
            var fluid = includeWater ? level.getFluidState(probePos) : null;
            if (fluid != null && !fluid.isEmpty()) {
                double surfaceY = y + fluid.getHeight(level, probePos);
                if (surfaceY <= soleY + 0.05 && soleY - surfaceY <= maxRange) {
                    return new ClientSurface(Math.max(0.0, soleY - surfaceY), true);
                }
            }
            var state = level.getBlockState(probePos);
            var shape = state.getCollisionShape(level, probePos);
            if (!shape.isEmpty()) {
                double maxLocalY = shape.max(net.minecraft.core.Direction.Axis.Y);
                double surfaceY = y + maxLocalY;
                if (surfaceY <= soleY + 0.05 && soleY - surfaceY <= maxRange) {
                    return new ClientSurface(Math.max(0.0, soleY - surfaceY), false);
                }
            }
        }
        return new ClientSurface(Double.NaN, false);
    }
}
