package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonPose;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKStatus;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKTarget;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Quaternion;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPresenter;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AssemblyIK;
import jme3utilities.math.MyQuaternion;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector2f;
import org.joml.Vector3f;

/** 每条独立腿一项末端定位。物理线程只向关节驱动提交动画目标。 */
final class LegIk {
    /** 同一步、同一根下的腿共享世界变换及中央接地许可。 */
    static final class Frame {
        final LegHeight height = new LegHeight();
        final Vec3d root = new Vec3d();
        final Quaternionf rotation = new Quaternionf();
        final com.jme3.math.Vector3f walkVelocity = new com.jme3.math.Vector3f();
        private final Quaternion physicsRotation = new Quaternion();
        PhysicsSpace space;
        GroundProbe probe;
        LocomotionMode mode;
        @Nullable MechaAnimPresenter presenter;
        float ground, range, dt, yaw, dx, dz, walkPathScale, walkClimbRate;
        boolean plant, walking, hasWalkPrediction, acceptHeight;

        void begin(SubPart reference, PhysicsSpace space, GroundProbe probe, LocomotionMode mode,
                   float dt, float ground, float range, boolean plant, boolean walking,
                   @Nullable MechaAnimPresenter presenter, boolean hasWalkPrediction,
                   float walkPathScale, float walkClimbRate,
                   boolean acceptHeight, float yaw) {
            height.begin();
            this.mode = mode;
            this.plant = plant;
            this.walking = walking;
            this.presenter = presenter;
            this.hasWalkPrediction = hasWalkPrediction;
            this.walkPathScale = Float.isFinite(walkPathScale) && walkPathScale >= 1f ? walkPathScale : 1f;
            this.walkClimbRate = Float.isFinite(walkClimbRate) ? walkClimbRate : 0f;
            this.acceptHeight = acceptHeight;
            this.space = space;
            this.probe = probe;
            this.dt = dt;
            this.ground = ground;
            this.range = range;
            this.yaw = yaw;
            if (reference == null) return;
            reference.body.getPhysicsLocationDp(root);
            reference.body.getPhysicsRotation(physicsRotation);
            rotation.set(SparkMathKt.toQuaternionf(physicsRotation));
            dx = -(float) Math.sin(yaw);
            dz = (float) Math.cos(yaw);
        }

        /** 按当前楼梯/斜坡爬升速率估算落地时刻的参考面高程，避免跨多级快跑时起摆探针够不到高踏面。 */
        float predictedGroundY(float seconds, float chainLength) {
            if (!(seconds > 0f) || !(chainLength > 0f)) return ground;
            return ground + Math.clamp(walkClimbRate * seconds, -chainLength, chainLength);
        }

        /** 部件动画推进后读取与本步基础姿态对齐的 WALK 片段，混入或非行走时返回空。 */
        @Nullable WalkCycle walkCycle() {
            return walking && presenter != null ? presenter.activeWalkCycle() : null;
        }

        /** 部件动画推进后读取与本步基础姿态对齐的归一化步相。 */
        float walkPhase() {
            return walking && presenter != null ? presenter.walkPhase() : Float.NaN;
        }

        /** 部件动画推进后读取当前 WALK 播放倍率。 */
        float walkRate() {
            return walking && presenter != null ? presenter.getWalkRate() : 1f;
        }
    }

    private static final float FADE = 0.2f;
    private static final float STRAIGHT_TOLERANCE = (float) Math.toRadians(3);
    private static final float FOLDED_TOLERANCE = (float) Math.toRadians(2);
    private final AdvancedConnector hip;
    private final SubPart end;
    private final Vector3f tip;
    private final LocomotionAssembly.SupportShape shape;
    private final float radius;
    private final float footprintReach;
    private final LegHeight.Contact contact = new LegHeight.Contact();
    private final WalkFootLock walkLock = new WalkFootLock();
    private final WalkSwingPlanner swingPlanner = new WalkSwingPlanner();
    private final WalkFootLock.SurfaceSampler surfaceSampler = this::sampleWalkSurface;
    private final Matrix4f endWorldRotation = new Matrix4f();
    private final Vector2f landingOffset = new Vector2f();
    private final Vector3f animated = new Vector3f();
    private final Vector3f solved = new Vector3f();
    private final Vector3f pivot = new Vector3f();
    private final Vector3f target = new Vector3f();
    private final Vector3f pole = new Vector3f();
    private final IKTarget standingTarget = new IKTarget(target, null, 1f, 0f, pole);
    private final IKTarget rollingTarget = new IKTarget(target, null, 1f, 0f);
    private int kneeSlot;
    private AssemblyIK.Chain chain;
    private Frame frame;
    private LocomotionMode mode;
    private float weight, anchorBlend, targetY, foldLimit;
    private boolean evaluate;
    private float jointWeight;
    private IKStatus result;

    LocomotionAssembly.FootSample sample() {
        var pose = end.body.getTransform(null);
        var physical = MyQuaternion.rotate(pose.getRotation(),
                new com.jme3.math.Vector3f(tip.x, tip.y, tip.z), null)
                .addLocal(pose.getTranslation());
        boolean valid = result != null;
        return new LocomotionAssembly.FootSample(hip.attr.locatorName, weight, jointWeight, result,
                valid ? (float) frame.root.y + animated.y : Float.NaN,
                valid ? targetY : Float.NaN, valid ? (float) frame.root.y + solved.y : Float.NaN,
                physical.x, physical.y, physical.z, radius, walkLock.isLocked());
    }

    LegIk(AdvancedConnector hip, SubPart end, Vector3f tip, LocomotionAssembly.SupportShape shape) {
        this.hip = hip;
        this.end = end;
        this.tip = tip;
        this.shape = shape;
        this.radius = shape.radius();
        this.footprintReach = shape.footprintReach();
    }

    String hipName() { return hip.attr.locatorName; }

    @Nullable
    AssemblyIK.Chain bindChain(boolean live) {
        var ik = end.part.assembly.getSubsystemController().ik();
        var bound = live ? ik.bindPosition(hip, end, tip) : ik.bindAnimation(hip, end, tip);
        return bound != null && bound.driven(1) && !bound.driven(2) && bound.length() > 0f ? bound : null;
    }

    void transformTip(Matrix4fc pose, Vector3f dest) {
        pose.transformPosition(tip, dest);
    }

    /** 支撑高度必须采基础动画，否则膝关节的贴地修正会反馈成下一次站高变化。 */
    @Nullable
    Matrix4fc basePose(SkeletonPose base) {
        var binding = chain == null ? null : chain.binding();
        return binding == null ? null : base.global(binding.getEffector().getNode());
    }

    private void release() {
        weight = 0f;
        anchorBlend = 0f;
        contact.clear();
        walkLock.clear();
        swingPlanner.clear();
        if (chain != null) chain.clearHistory();
    }

    /** 权重已淡出回动画时释放求解历史与旧锚点，保留同支撑期的防重锁锁存。 */
    private void releaseFade() {
        weight = 0f;
        anchorBlend = 0f;
        contact.clear();
        walkLock.clearAnchor();
        swingPlanner.clearTarget();
        if (chain != null) chain.clearHistory();
    }

    private float sampleWalkSurface(double x, double z) {
        float range = Math.min(frame.range, chain.length());
        return frame.probe.footPatchSurface(frame.space, (float) x, (float) z,
                frame.ground, range, footprintReach, frame.dx, frame.dz);
    }

    private float samplePredictedWalkSurface(double x, double z, float referenceGround) {
        return frame.probe.footPatchSurface(frame.space, (float) x, (float) z,
                referenceGround, chain.length(), frame.ground, footprintReach, frame.dx, frame.dz);
    }

    private float sampleSwingFloor(double footX, double footZ) {
        float length = chain.length();
        float under = frame.probe.footSurface(frame.space, (float) footX, (float) footZ,
                frame.ground, length, frame.ground);
        float vx = frame.walkVelocity.x, vz = frame.walkVelocity.z;
        float hSpeed = (float) Math.hypot(vx, vz);
        float dirX = hSpeed > 1e-4f ? vx / hSpeed : frame.dx;
        float dirZ = hSpeed > 1e-4f ? vz / hSpeed : frame.dz;
        float toeLead = Math.max(footprintReach, 0.12f * WalkSwingPlanner.scaleForLeg(length));
        float ahead = frame.probe.footSurface(frame.space, (float) (footX + dirX * toeLead),
                (float) (footZ + dirZ * toeLead), frame.ground, length, frame.ground);
        if (!Float.isFinite(under)) return ahead;
        if (!Float.isFinite(ahead)) return under;
        return Math.max(under, ahead);
    }

    void requestPose(Frame frame, New6Dof knee, boolean enabled) {
        // 上步被拒绝的链不能继承接触历史。
        if (result == null && weight > 0f) release();
        result = null;
        jointWeight = 0f;
        if (mode != frame.mode || (chain != null && !chain.isValid())) {
            release();
            chain = null;
        }
        mode = frame.mode;
        if (!enabled || knee == null) {
            if (weight > 0f || walkLock.hasAnchor() || walkLock.isLocked() || swingPlanner.hasTarget()) release();
            return;
        }
        if (!frame.plant && !frame.walking && weight == 0f) return;
        if (chain == null) {
            chain = bindChain(true);
            if (chain == null) return;
            // 双段腿绕膝关节局部 X 轴屈曲，取远离伸直姿势的那端。
            kneeSlot = chain.coordinateSlot(1, 3);
            float lo = knee.get(MotorParam.LowerLimit, 3);
            float hi = knee.get(MotorParam.UpperLimit, 3);
            foldLimit = lo < hi ? (Math.abs(lo) > Math.abs(hi) ? lo : hi) : Float.NaN;
            // 直腿沿自身方向缩短时，一阶导数为零。用膝盖弯曲侧引导双段解析初值。
            pole.set(chain.origin()).add(0f, 0f, foldLimit > 0f ? -1f : 1f);
        }
        this.frame = frame;
        chain.requestPose();
    }

    static float blend(float weight, boolean planting, float dt) {
        return blend(weight, planting, dt, FADE);
    }

    static float blend(float weight, boolean active, float dt, float duration) {
        float next = weight + (active ? dt : -dt) / duration;
        return next >= 1f - 1e-6f ? 1f : next <= 1e-6f ? 0f : next;
    }

    void submitTarget(SkeletonInstance rig) {
        var binding = chain == null ? null : chain.binding();
        if (binding == null) return;
        // 只检查髋和膝，末端自由轮轴不参与站高判定。
        var weights = rig.getIkWeights();
        jointWeight = Math.min(weights[binding.node(0)], weights[binding.node(1)]);
        var baseEnd = rig.getBasePose().global(binding.getEffector().getNode());
        baseEnd.transformPosition(tip, animated);
        frame.rotation.transform(animated);
        frame.rotation.transform(chain.origin(), pivot);
        boolean rolling = mode == LocomotionMode.DRIVE && radius > 0f;
        if (frame.plant) {
            walkLock.clear();
            swingPlanner.clear();
            anchorBlend = 0f;
            float x = (float) (frame.root.x + animated.x);
            float z = (float) (frame.root.z + animated.z);
            float range = Math.min(frame.range, chain.length());
            float y = rolling
                    ? frame.probe.wheelSurface(frame.space, x, z, frame.ground, range, radius, frame.dx, frame.dz)
                    : frame.probe.footSurface(frame.space, x, z, frame.ground, range) + radius;
            if (!Float.isFinite(y)) {
                release();
                return;
            }
            if (rolling && weight > 0f) {
                float step = SupportHeight.MAX_SPEED * frame.dt;
                targetY = Math.clamp(y, targetY - step, targetY + step);
            } else targetY = y;
            evaluate = frame.acceptHeight && jointWeight == 1f && targetY == y;
            weight = blend(weight, true, frame.dt, FADE);
            if (weight == 0f) {
                release();
                return;
            }
            target.set(animated.x, (float) (targetY - frame.root.y), animated.z);
        } else {
            evaluate = false;
            endWorldRotation.rotation(frame.rotation).mul(baseEnd);
            float tipAboveSole = Math.max(radius, animated.y - shape.lowestY(endWorldRotation));
            var cycle = frame.walkCycle();
            float phase = frame.walkPhase();
            var foot = cycle == null ? null : cycle.foot(hip.attr.locatorName);
            double animWorldX = frame.root.x + animated.x;
            double animWorldY = frame.root.y + animated.y;
            double animWorldZ = frame.root.z + animated.z;
            double hipWorldX = frame.root.x + pivot.x;
            double hipWorldY = frame.root.y + pivot.y;
            double hipWorldZ = frame.root.z + pivot.z;
            boolean locked = walkLock.update(cycle, foot, phase, frame.yaw,
                    animWorldX, animWorldY, animWorldZ,
                    hipWorldX, hipWorldY, hipWorldZ,
                    chain.length(), tipAboveSole, frame.ground, surfaceSampler);
            if (locked) {
                swingPlanner.onStance(cycle, (float) walkLock.lockGroundY());
                anchorBlend = 1f;
                weight = blend(weight, true, frame.dt, WalkFootLock.FADE_IN);
                if (weight == 0f) {
                    releaseFade();
                    return;
                }
                double goalY = walkLock.lockGroundY() + tipAboveSole;
                targetY = (float) goalY;
                target.set((float) (walkLock.lockX() - frame.root.x),
                        (float) (goalY - frame.root.y),
                        (float) (walkLock.lockZ() - frame.root.z));
            } else {
                float swingProgress = foot == null ? Float.NaN : foot.stance().swingProgress(phase);
                float predictedGroundY = Float.NaN;
                float midGroundY = Float.NaN;
                float currentFloorY = Float.NaN;
                if (cycle != null && foot != null && Float.isFinite(swingProgress) && frame.hasWalkPrediction) {
                    float seconds = cycle.predictLanding(foot, phase, frame.walkRate(), frame.walkPathScale,
                            frame.yaw, frame.walkVelocity.x, frame.walkVelocity.z, landingOffset);
                    if (Float.isFinite(seconds)) {
                        double predX = frame.root.x + frame.walkVelocity.x * frame.dt + landingOffset.x;
                        double predZ = frame.root.z + frame.walkVelocity.z * frame.dt + landingOffset.y;
                        float predictedRef = frame.predictedGroundY(seconds, chain.length());
                        predictedGroundY = samplePredictedWalkSurface(predX, predZ, predictedRef);
                        midGroundY = frame.probe.footSurface(frame.space,
                                (float) (0.5 * (animWorldX + predX)), (float) (0.5 * (animWorldZ + predZ)),
                                0.5f * (frame.ground + predictedRef), chain.length(), frame.ground);
                        currentFloorY = sampleSwingFloor(animWorldX, animWorldZ);
                    }
                }
                boolean swinging = swingPlanner.update(cycle, swingProgress, frame.dt, frame.ground,
                        predictedGroundY, midGroundY, currentFloorY, animWorldY, tipAboveSole,
                        animated.x - pivot.x, hipWorldY, animated.z - pivot.z, chain.length());
                if (swinging) {
                    weight = blend(weight, true, frame.dt, WalkSwingPlanner.FADE_IN);
                    if (weight == 0f) {
                        releaseFade();
                        return;
                    }
                    float goalX = animated.x;
                    float goalZ = animated.z;
                    if (walkLock.hasAnchor()) {
                        anchorBlend = blend(anchorBlend, false, frame.dt, WalkSwingPlanner.HORIZONTAL_RELEASE);
                        if (anchorBlend > 0f) {
                            goalX += anchorBlend * ((float) (walkLock.lockX() - frame.root.x) - animated.x);
                            goalZ += anchorBlend * ((float) (walkLock.lockZ() - frame.root.z) - animated.z);
                        } else {
                            walkLock.clearAnchor();
                        }
                    }
                    targetY = swingPlanner.plannedTipY();
                    target.set(goalX, (float) (targetY - frame.root.y), goalZ);
                } else if (walkLock.hasAnchor()) {
                    weight = blend(weight, false, frame.dt, WalkFootLock.FADE_OUT);
                    if (weight == 0f) {
                        releaseFade();
                        return;
                    }
                    double goalY = walkLock.lockGroundY() + tipAboveSole;
                    targetY = (float) goalY;
                    target.set((float) (walkLock.lockX() - frame.root.x),
                            (float) (goalY - frame.root.y),
                            (float) (walkLock.lockZ() - frame.root.z));
                } else if (swingPlanner.hasTarget()) {
                    weight = blend(weight, false, frame.dt, WalkSwingPlanner.FADE_OUT);
                    if (weight == 0f) {
                        releaseFade();
                        return;
                    }
                    targetY = swingPlanner.plannedTipY();
                    target.set(animated.x, (float) (targetY - frame.root.y), animated.z);
                } else {
                    weight = blend(weight, false, frame.dt, FADE);
                    if (weight == 0f) {
                        releaseFade();
                        return;
                    }
                    // 站立退出且未进入行走锁脚或摆动越障时，只淡出竖直修正，水平动画由作者控制。
                    target.set(animated.x, (float) (targetY - frame.root.y), animated.z);
                }
            }
        }
        if (weight < 1f || !evaluate) contact.clear();
        frame.rotation.transformInverse(target);
        // DRIVE 的屈膝动画提供了弯曲初值，允许求解器复用上一物理步的修正。
        var goal = weight == 1f ? (rolling ? rollingTarget : standingTarget)
                : new IKTarget(target, null, weight, 0f, rolling ? null : pole);
        rig.submit(binding, goal);
    }

    void evaluate(SkeletonInstance rig) {
        if (weight == 0f) return;
        var binding = chain.binding();
        if (binding == null) {
            release();
            return;
        }
        var pose = rig.getPose();
        result = rig.result(binding).getStatus();
        pose.global(binding.getEffector().getNode()).transformPosition(tip, solved);
        frame.rotation.transform(solved);
        if (!evaluate || weight != 1f) return;
        if (result != IKStatus.CONVERGED && result != IKStatus.ITERATION_LIMIT && result != IKStatus.STALLED) {
            contact.clear();
            return;
        }
        float length = chain.length();
        float dx = solved.x - animated.x, dz = solved.z - animated.z;
        if (!solved.isFinite() || dx * dx + dz * dz > 0.0004f * length * length) {
            contact.clear();
            return;
        }
        float knee = pose.coordinates(binding.node(1))[kneeSlot];
        boolean extended = solved.distance(pivot) >= 0.999f * length || Math.abs(knee) < STRAIGHT_TOLERANCE;
        boolean folded = Math.abs(knee - foldLimit) < FOLDED_TOLERANCE;
        float deltaY = (float) (targetY - frame.root.y - solved.y);
        contact.observe((float) frame.root.y, deltaY, extended, folded, length, targetY,
                pivot.y, animated.x - pivot.x, animated.z - pivot.z);
        boolean rolling = mode == LocomotionMode.DRIVE && radius > 0f;
        if (rolling) frame.height.add(contact, length);
        else frame.height.add(contact, length, targetY - radius);
    }
}
