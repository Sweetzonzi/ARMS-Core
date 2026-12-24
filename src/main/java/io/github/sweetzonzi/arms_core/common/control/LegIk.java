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
        private final com.jme3.math.Vector3f tmpAngular = new com.jme3.math.Vector3f();
        private final Vector3f tmpForward = new Vector3f();
        PhysicsSpace space;
        GroundProbe probe;
        LocomotionMode mode;
        @Nullable MechaAnimPresenter presenter;
        float ground, range, dt, yaw, rootYaw, yawRate, dx, dz, walkPathScale, walkClimbRate;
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
            this.rootYaw = yaw;
            this.yawRate = presenter != null ? presenter.yawSpeedRadians() : 0f;
            if (reference == null) return;
            reference.body.getPhysicsLocationDp(root);
            reference.body.getPhysicsRotation(physicsRotation);
            if (presenter == null) {
                reference.body.getAngularVelocity(tmpAngular);
                yawRate = Float.isFinite(tmpAngular.y) ? -tmpAngular.y : 0f;
            }
            rotation.set(SparkMathKt.toQuaternionf(physicsRotation));
            rotation.transform(tmpForward.set(0f, 0f, -1f));
            if (Math.hypot(tmpForward.x, tmpForward.z) > 1e-4f) {
                rootYaw = (float) Math.atan2(-tmpForward.x, tmpForward.z);
            }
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

        /** 部件动画推进后读取当前 WALK 摆动步幅缩放系数，常规匀速为 1。 */
        float walkStrideScale() {
            return walking && presenter != null ? presenter.walkStrideScale() : 1f;
        }
    }

    private static final float FADE = 0.2f;
    private static final float STRIDE_WARP_EPSILON = 0.02f;
    /** 触发弯道摆动水平弧线追踪的最小偏航角速度（rad/s，约 14°/s），直行保持零干预。 */
    private static final float CURVE_SWING_MIN_YAW_RATE = 0.25f;
    /** 弯道摆动水平弧线追踪达到满权重所需的偏航角速度（rad/s，约 43°/s）。 */
    private static final float CURVE_SWING_FULL_YAW_RATE = 0.75f;
    /** 弯道外侧腿摆动中段相对腿长的额外外摆净空，避免急转时擦过承重内侧腿。 */
    private static final float OUTER_ARC_CLEARANCE = 0.06f;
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
    private final FootGaitCoordinator.SurfaceSampler standingSurfaceSampler = this::sampleWalkSurface;
    private final FootGaitCoordinator.FloorSampler standingFloorSampler = this::sampleSwingFloor;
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
    private boolean hasRestOffset;
    private float restOffsetX, restOffsetZ;
    private float weight, anchorBlend, targetY, foldLimit, goalDx, goalDz, lastTipAboveSole;
    private boolean evaluate, standingPlanted, walkStandingRequested, strideWarping, hasSwingLiftoff;
    private double lastWarpX, lastWarpTipY, lastWarpZ;
    private float swingLiftoffDeltaX, swingLiftoffDeltaZ;
    private float jointWeight;
    private IKStatus result;

    void setRestOffset(float x, float z) {
        if (Float.isFinite(x) && Float.isFinite(z)) {
            restOffsetX = x;
            restOffsetZ = z;
            hasRestOffset = true;
        }
    }

    boolean isWalkStandingRequested() {
        return walkStandingRequested;
    }

    boolean isWalkLocked() {
        return walkLock.isLocked();
    }

    @Nullable Frame currentFrame() {
        return frame;
    }

    LocomotionAssembly.FootSample sample() {
        var pose = end.body.getTransform(null);
        var physical = MyQuaternion.rotate(pose.getRotation(),
                new com.jme3.math.Vector3f(tip.x, tip.y, tip.z), null)
                .addLocal(pose.getTranslation());
        boolean valid = result != null;
        return new LocomotionAssembly.FootSample(hip.attr.locatorName, weight, jointWeight, result,
                valid ? (float) frame.root.y + animated.y : Float.NaN,
                valid ? targetY : Float.NaN,
                valid ? (float) (frame.root.x + solved.x) : Float.NaN,
                valid ? (float) (frame.root.y + solved.y) : Float.NaN,
                valid ? (float) (frame.root.z + solved.z) : Float.NaN,
                physical.x, physical.y, physical.z, radius, walkLock.isLocked() || standingPlanted);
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
        standingPlanted = false;
        strideWarping = false;
        hasSwingLiftoff = false;
        contact.clear();
        walkLock.clear();
        swingPlanner.clear();
        if (chain != null) chain.clearHistory();
    }

    /** 权重已淡出回动画时释放求解历史与旧锚点，保留同支撑期的防重锁锁存。 */
    private void releaseFade() {
        weight = 0f;
        anchorBlend = 0f;
        strideWarping = false;
        hasSwingLiftoff = false;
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
        standingPlanted = false;
        walkStandingRequested = false;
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
        walkStandingRequested = mode == LocomotionMode.WALK && frame.plant;
        chain.requestPose();
    }

    /** 采集本条腿在 WALK 站立期间的几何与交接快照，供整机足端协调器统一决策。 */
    void prepareStandingInput(SkeletonInstance rig, FootGaitCoordinator.FootInput out) {
        out.available = false;
        var binding = chain == null ? null : chain.binding();
        if (!walkStandingRequested || binding == null || frame == null) return;
        var weights = rig.getIkWeights();
        jointWeight = Math.min(weights[binding.node(0)], weights[binding.node(1)]);
        var baseEnd = rig.getBasePose().global(binding.getEffector().getNode());
        baseEnd.transformPosition(tip, animated);
        frame.rotation.transform(animated);
        frame.rotation.transform(chain.origin(), pivot);
        endWorldRotation.rotation(frame.rotation).mul(baseEnd);
        float tipAboveSole = radius > 0f ? radius : Math.max(0f, animated.y - shape.lowestY(endWorldRotation));
        lastTipAboveSole = tipAboveSole;

        out.available = true;
        out.chainLength = chain.length();
        out.tipAboveSole = tipAboveSole;
        out.hipX = frame.root.x + pivot.x;
        out.hipY = frame.root.y + pivot.y;
        out.hipZ = frame.root.z + pivot.z;
        out.animX = frame.root.x + animated.x;
        out.animY = frame.root.y + animated.y;
        out.animZ = frame.root.z + animated.z;
        out.hasRestOffset = hasRestOffset;
        out.restOffsetX = restOffsetX;
        out.restOffsetZ = restOffsetZ;
        if (hasRestOffset) {
            float sin = (float) Math.sin(frame.rootYaw), cos = (float) Math.cos(frame.rootYaw);
            out.restX = frame.root.x - cos * restOffsetX + sin * restOffsetZ;
            out.restZ = frame.root.z - sin * restOffsetX - cos * restOffsetZ;
        } else {
            out.restX = out.animX;
            out.restZ = out.animZ;
        }
        out.hasWalkAnchor = walkLock.hasAnchor();
        out.walkAnchorX = walkLock.lockX();
        out.walkAnchorGroundY = walkLock.lockGroundY();
        out.walkAnchorZ = walkLock.lockZ();
        out.walkAnchorYaw = walkLock.hasAnchor() ? walkLock.lockYaw() : frame.rootYaw;
        out.hadWalkSwing = swingPlanner.hasTarget() || strideWarping;
        if (strideWarping) {
            out.animX = lastWarpX;
            out.animZ = lastWarpZ;
            out.walkSwingTipY = lastWarpTipY;
        } else {
            out.walkSwingTipY = swingPlanner.plannedTipY();
        }
        out.surfaceSampler = standingSurfaceSampler;
        out.floorSampler = standingFloorSampler;
    }

    /** 把整机足端协调器的本步结论提交到 Spark IK 骨架。 */
    void applyStandingState(SkeletonInstance rig, FootGaitCoordinator.FootState st) {
        var binding = chain == null ? null : chain.binding();
        if (!walkStandingRequested || binding == null || frame == null) return;
        walkLock.clear();
        swingPlanner.clear();
        strideWarping = false;
        anchorBlend = 0f;
        if (st.mode == FootGaitCoordinator.Mode.INACTIVE) {
            release();
            return;
        }
        boolean planted = st.mode == FootGaitCoordinator.Mode.PLANTED;
        standingPlanted = planted;
        targetY = (float) st.targetTipY;
        evaluate = planted && frame.acceptHeight && jointWeight == 1f;
        weight = blend(weight, true, frame.dt, planted ? FADE : WalkSwingPlanner.FADE_IN);
        if (weight == 0f) {
            release();
            return;
        }
        goalDx = (float) (st.targetX - frame.root.x);
        goalDz = (float) (st.targetZ - frame.root.z);
        target.set(goalDx, (float) (targetY - frame.root.y), goalDz);
        if (weight < 1f || !evaluate) contact.clear();
        frame.rotation.transformInverse(target);
        var goal = weight == 1f ? standingTarget : new IKTarget(target, null, weight, 0f, pole);
        rig.submit(binding, goal);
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
            goalDx = animated.x;
            goalDz = animated.z;
            lastTipAboveSole = radius;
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
            boolean handoffFromWarp = !walkLock.isLocked() && strideWarping
                    && Double.isFinite(lastWarpX) && Double.isFinite(lastWarpTipY) && Double.isFinite(lastWarpZ);
            double lockCandX = handoffFromWarp ? lastWarpX : animWorldX;
            double lockCandY = handoffFromWarp ? Math.min(animWorldY, lastWarpTipY) : animWorldY;
            double lockCandZ = handoffFromWarp ? lastWarpZ : animWorldZ;
            boolean locked = walkLock.update(cycle, foot, phase, frame.yaw,
                    lockCandX, lockCandY, lockCandZ,
                    hipWorldX, hipWorldY, hipWorldZ,
                    chain.length(), tipAboveSole, frame.ground, surfaceSampler);
            if (locked) {
                swingPlanner.onStance(cycle, (float) walkLock.lockGroundY());
                strideWarping = false;
                hasSwingLiftoff = false;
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
                float strideScale = frame.walkStrideScale();
                boolean warpStride = cycle != null && hasRestOffset
                        && Math.abs(strideScale - 1f) > STRIDE_WARP_EPSILON;
                float sinYaw = (float) Math.sin(frame.rootYaw), cosYaw = (float) Math.cos(frame.rootYaw);
                float restLocalX = animated.x;
                float restLocalZ = animated.z;
                if (hasRestOffset) {
                    restLocalX = -cosYaw * restOffsetX + sinYaw * restOffsetZ;
                    restLocalZ = -sinYaw * restOffsetX - cosYaw * restOffsetZ;
                }
                float warpedX = warpStride ? restLocalX + strideScale * (animated.x - restLocalX) : animated.x;
                float warpedZ = warpStride ? restLocalZ + strideScale * (animated.z - restLocalZ) : animated.z;
                if (warpStride && strideScale > 1f) {
                    float maxHoriz = 0.90f * chain.length();
                    float relX = warpedX - pivot.x, relZ = warpedZ - pivot.z;
                    float horiz = (float) Math.hypot(relX, relZ);
                    if (horiz > maxHoriz && horiz > 1e-5f) {
                        float clampScale = maxHoriz / horiz;
                        warpedX = pivot.x + relX * clampScale;
                        warpedZ = pivot.z + relZ * clampScale;
                    }
                }
                double swingWorldX = frame.root.x + warpedX;
                double swingWorldZ = frame.root.z + warpedZ;

                float liftScale = warpStride ? Math.min(1f, strideScale) : 1f;
                float swingFloorRef = sampleWalkSurface(swingWorldX, swingWorldZ);
                float baseFloorRef = Float.isFinite(swingFloorRef) ? swingFloorRef : frame.ground;
                float scaledAnimLift = Math.max(0f, (float) animWorldY - (baseFloorRef + tipAboveSole)) * liftScale;
                double warpedAnimY = warpStride ? baseFloorRef + tipAboveSole + scaledAnimLift : animWorldY;

                float predictedGroundY = Float.NaN;
                float midGroundY = Float.NaN;
                float currentFloorY = Float.NaN;
                double predWorldX = Double.NaN;
                double predWorldZ = Double.NaN;
                if (cycle != null && foot != null && Float.isFinite(swingProgress) && frame.hasWalkPrediction) {
                    float seconds = cycle.predictLanding(foot, phase, frame.walkRate(), frame.walkPathScale,
                            warpStride ? strideScale : 1f, hasRestOffset ? restOffsetX : 0f,
                            hasRestOffset ? restOffsetZ : 0f,
                            frame.rootYaw, frame.yawRate, frame.walkVelocity.x, frame.walkVelocity.z, landingOffset);
                    if (Float.isFinite(seconds)) {
                        predWorldX = frame.root.x + frame.walkVelocity.x * frame.dt + landingOffset.x;
                        predWorldZ = frame.root.z + frame.walkVelocity.z * frame.dt + landingOffset.y;
                        float predictedRef = frame.predictedGroundY(seconds, chain.length());
                        predictedGroundY = samplePredictedWalkSurface(predWorldX, predWorldZ, predictedRef);
                        midGroundY = frame.probe.footSurface(frame.space,
                                (float) (0.5 * (swingWorldX + predWorldX)), (float) (0.5 * (swingWorldZ + predWorldZ)),
                                0.5f * (frame.ground + predictedRef), chain.length(), frame.ground);
                        currentFloorY = sampleSwingFloor(swingWorldX, swingWorldZ);
                    }
                }
                // 弯道行走时在随体坐标系中释放离地偏移并随根偏航共转，外侧腿自动沿外圆弧绕过内侧支撑腿，
                // 避免世界坐标直线弦切入弯心穿过承重腿。
                float curveBlend = Float.isFinite(swingProgress)
                        ? Math.clamp((Math.abs(frame.yawRate) - CURVE_SWING_MIN_YAW_RATE)
                                / (CURVE_SWING_FULL_YAW_RATE - CURVE_SWING_MIN_YAW_RATE), 0f, 1f)
                        : 0f;
                float swingGoalX = warpedX;
                float swingGoalZ = warpedZ;
                if (Float.isFinite(swingProgress)) {
                    float warpedBodyX = -cosYaw * warpedX - sinYaw * warpedZ;
                    float warpedBodyZ = sinYaw * warpedX - cosYaw * warpedZ;
                    if (!hasSwingLiftoff) {
                        float liftWx = walkLock.hasAnchor() ? (float) (walkLock.lockX() - frame.root.x) : warpedX;
                        float liftWz = walkLock.hasAnchor() ? (float) (walkLock.lockZ() - frame.root.z) : warpedZ;
                        float liftBodyX = -cosYaw * liftWx - sinYaw * liftWz;
                        float liftBodyZ = sinYaw * liftWx - cosYaw * liftWz;
                        float dxBody = liftBodyX - warpedBodyX;
                        float dzBody = liftBodyZ - warpedBodyZ;
                        float maxDelta = 0.6f * chain.length();
                        float deltaMag = (float) Math.hypot(dxBody, dzBody);
                        if (deltaMag > maxDelta && deltaMag > 1e-5f) {
                            float s = maxDelta / deltaMag;
                            dxBody *= s;
                            dzBody *= s;
                        }
                        swingLiftoffDeltaX = dxBody;
                        swingLiftoffDeltaZ = dzBody;
                        hasSwingLiftoff = true;
                    }
                    if (curveBlend > 0f) {
                        float u = Math.clamp(swingProgress, 0f, 1f);
                        float h = u * u * (3f - 2f * u);
                        float arch = (float) Math.sin(Math.PI * u);
                        float bodyX = warpedBodyX + (1f - h) * swingLiftoffDeltaX;
                        float bodyZ = warpedBodyZ + (1f - h) * swingLiftoffDeltaZ;
                        if (hasRestOffset && Math.abs(restOffsetX) > 1e-3f) {
                            float side = Math.signum(restOffsetX);
                            // 急转离地偏移可能偏向中线内侧，摆动中段平滑推回至少不比原片更靠内。
                            float minSideLat = warpedBodyX * side;
                            float curSideLat = bodyX * side;
                            if (curSideLat < minSideLat) {
                                bodyX += side * (minSideLat - curSideLat) * arch;
                            }
                            // 外侧腿（左转时的右腿、右转时的左腿）中段适度外摆，绕过承重腿。
                            if (side * frame.yawRate < 0f) {
                                bodyX += side * arch * curveBlend * OUTER_ARC_CLEARANCE * chain.length();
                            }
                        }
                        float arcLocalX = -cosYaw * bodyX + sinYaw * bodyZ;
                        float arcLocalZ = -sinYaw * bodyX - cosYaw * bodyZ;
                        float blendedX = warpedX + curveBlend * (arcLocalX - warpedX);
                        float blendedZ = warpedZ + curveBlend * (arcLocalZ - warpedZ);
                        // 裁剪弯道水平伸展在链长安全半径内，保留竖直抬脚与贴地余量。
                        float maxHoriz = 0.90f * chain.length();
                        float relX = blendedX - pivot.x, relZ = blendedZ - pivot.z;
                        float horiz = (float) Math.hypot(relX, relZ);
                        if (horiz > maxHoriz && horiz > 1e-5f) {
                            float clampScale = maxHoriz / horiz;
                            blendedX = pivot.x + relX * clampScale;
                            blendedZ = pivot.z + relZ * clampScale;
                        }
                        swingGoalX = blendedX;
                        swingGoalZ = blendedZ;
                    }
                } else {
                    hasSwingLiftoff = false;
                }
                boolean horizontalTrack = warpStride || curveBlend > 0f;
                boolean swinging = swingPlanner.update(cycle, swingProgress, frame.dt, frame.ground,
                        predictedGroundY, midGroundY, currentFloorY, warpedAnimY, tipAboveSole,
                        swingGoalX - pivot.x, hipWorldY, swingGoalZ - pivot.z, chain.length());
                if (swinging) {
                    weight = blend(weight, true, frame.dt, WalkSwingPlanner.FADE_IN);
                    if (weight == 0f) {
                        releaseFade();
                        return;
                    }
                    float goalX = swingGoalX;
                    float goalZ = swingGoalZ;
                    if (walkLock.hasAnchor()) {
                        anchorBlend = blend(anchorBlend, false, frame.dt, WalkSwingPlanner.HORIZONTAL_RELEASE);
                        if (anchorBlend > 0f) {
                            goalX += anchorBlend * ((float) (walkLock.lockX() - frame.root.x) - swingGoalX);
                            goalZ += anchorBlend * ((float) (walkLock.lockZ() - frame.root.z) - swingGoalZ);
                        } else {
                            walkLock.clearAnchor();
                        }
                    }
                    targetY = swingPlanner.plannedTipY();
                    strideWarping = horizontalTrack;
                    if (horizontalTrack) {
                        lastWarpX = frame.root.x + goalX;
                        lastWarpTipY = targetY;
                        lastWarpZ = frame.root.z + goalZ;
                    }
                    target.set(goalX, (float) (targetY - frame.root.y), goalZ);
                } else if (horizontalTrack) {
                    weight = blend(weight, true, frame.dt, WalkSwingPlanner.FADE_IN);
                    if (weight == 0f) {
                        releaseFade();
                        return;
                    }
                    float goalX = swingGoalX;
                    float goalZ = swingGoalZ;
                    if (walkLock.hasAnchor()) {
                        anchorBlend = blend(anchorBlend, false, frame.dt, WalkSwingPlanner.HORIZONTAL_RELEASE);
                        if (anchorBlend > 0f) {
                            goalX += anchorBlend * ((float) (walkLock.lockX() - frame.root.x) - swingGoalX);
                            goalZ += anchorBlend * ((float) (walkLock.lockZ() - frame.root.z) - swingGoalZ);
                        } else {
                            walkLock.clearAnchor();
                        }
                    }
                    float floorY = sampleWalkSurface(frame.root.x + goalX, frame.root.z + goalZ);
                    float baseFloor = Float.isFinite(floorY) ? floorY : frame.ground;
                    float animLift = Math.max(0f, (float) animWorldY - (baseFloor + tipAboveSole));
                    // 步幅收缩时同步按比例收缩平地抬脚高度，避免 run/sprint 减速时在髋下原地高抬腿/缩腿。
                    float desiredTipY = baseFloor + tipAboveSole + animLift * liftScale;
                    float clampedTipY = WalkSwingPlanner.clampReach(desiredTipY,
                            goalX - pivot.x, hipWorldY, goalZ - pivot.z, chain.length());
                    targetY = Float.isFinite(clampedTipY) ? clampedTipY : desiredTipY;
                    strideWarping = true;
                    lastWarpX = frame.root.x + goalX;
                    lastWarpTipY = targetY;
                    lastWarpZ = frame.root.z + goalZ;
                    target.set(goalX, (float) (targetY - frame.root.y), goalZ);
                } else if (walkLock.hasAnchor()) {
                    strideWarping = false;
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
                    strideWarping = false;
                    weight = blend(weight, false, frame.dt, WalkSwingPlanner.FADE_OUT);
                    if (weight == 0f) {
                        releaseFade();
                        return;
                    }
                    targetY = swingPlanner.plannedTipY();
                    target.set(animated.x, (float) (targetY - frame.root.y), animated.z);
                } else {
                    strideWarping = false;
                    weight = blend(weight, false, frame.dt, FADE);
                    if (weight == 0f) {
                        releaseFade();
                        return;
                    }
                    // 站立退出且未进入行走锁脚、步幅缩放或摆动越障时，只淡出竖直修正，水平动画由作者控制。
                    target.set(animated.x, (float) (targetY - frame.root.y), animated.z);
                }
            }
        }
        if (weight < 1f || !evaluate) contact.clear();
        goalDx = target.x;
        goalDz = target.z;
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
        float dx = solved.x - goalDx, dz = solved.z - goalDz;
        if (!solved.isFinite() || dx * dx + dz * dz > 0.0004f * length * length) {
            contact.clear();
            return;
        }
        float knee = pose.coordinates(binding.node(1))[kneeSlot];
        boolean extended = solved.distance(pivot) >= 0.999f * length || Math.abs(knee) < STRAIGHT_TOLERANCE;
        boolean folded = Math.abs(knee - foldLimit) < FOLDED_TOLERANCE;
        float deltaY = (float) (targetY - frame.root.y - solved.y);
        contact.observe((float) frame.root.y, deltaY, extended, folded, length, targetY,
                pivot.y, goalDx - pivot.x, goalDz - pivot.z);
        boolean rolling = mode == LocomotionMode.DRIVE && radius > 0f;
        if (rolling) frame.height.add(contact, length);
        else frame.height.add(contact, length, targetY - lastTipAboveSole);
    }
}
