package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonPose;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKChain;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKStatus;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKConstraints;
import static cn.solarmoon.spark_core.animation.skeleton.ik.IKConstraints.Axis.Y;
import static cn.solarmoon.spark_core.animation.skeleton.ik.IKConstraints.Plane.XZ;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.PhysicsSpace;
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
        WalkSupport support;
        LocomotionMode mode;
        @Nullable MechaAnimPresenter presenter;
        float ground, range, dt, yaw, rootYaw, yawRate, dx, dz, walkPathScale, walkClimbRate;
        boolean plant, walking, travelling, acceptHeight, running, driftWithoutSteps;
        float steeringSpeed;
        float terrainDelta;
        float poseRootHeight;

        void begin(SubPart reference, PhysicsSpace space, GroundProbe probe, LocomotionMode mode,
                   float dt, float ground, float range, boolean plant, boolean walking,
                   @Nullable MechaAnimPresenter presenter, boolean travelling,
                   float walkPathScale, float walkClimbRate,
                   boolean acceptHeight, float yaw) {
            height.begin();
            support = null;
            terrainDelta = 0;
            this.mode = mode;
            this.plant = plant;
            this.walking = walking;
            this.presenter = presenter;
            this.travelling = travelling;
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

        /** 目标片段混入时即参与选腿。 */
        @Nullable WalkCycle walkCycle() {
            return walking && presenter != null ? presenter.activeWalkCycle() : null;
        }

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
    final WalkSole sole;
    private final float radius;
    private final Vector3f ankle = new Vector3f();
    private final LegHeight.Contact contact = new LegHeight.Contact();
    private final FootGaitCoordinator.LandingSampler landingSampler = this::samplePredictedWalkSurface;
    private final FootGaitCoordinator.SurfaceSampler surfaceSampler = this::sampleWalkSurface;
    private final FootGaitCoordinator.SurfaceSampler floorSampler = this::sampleSwingFloor;
    private final Matrix4f endWorldRotation = new Matrix4f();
    private final Vector3f animated = new Vector3f();
    private final Vector3f solved = new Vector3f();
    private final Vector3f pivot = new Vector3f();
    private final Vector3f target = new Vector3f();
    private final Vector3f lower = new Vector3f();
    private final GroundProbe.Surface surface = new GroundProbe.Surface();
    private final Vector3f forward = new Vector3f();
    private final Quaternionf basis = new Quaternionf(), orientation = new Quaternionf();
    private final Quaternionf flatSole = new Quaternionf(), animatedSole = new Quaternionf();
    private final Quaternionf swingSole = new Quaternionf();
    private long animatedStep = -1;
    private final IKConstraints wheelRules;
    private static final Vector3f UP = new Vector3f(0, 1, 0);
    private IKConstraints soleRules;
    private final Quaternionf soleFrame = new Quaternionf();
    private int prefix, groups;
    private float linearError, angularError, tangentError, solvedBottom;
    private int kneeSlot;
    private boolean twoLink, articulatedSole;
    private IKChain geometry;
    private AssemblyIK.Chain chain;
    private Frame frame;
    private LocomotionMode mode;
    private boolean hasRestOffset;
    private float restOffsetX, restOffsetZ;
    private float weight, targetY, foldLimit, goalDx, goalDz, lastTipAboveSole;
    private boolean evaluate, plantedContact, locked, walkRequested;
    private float jointWeight;
    private IKStatus result;

    void setRestOffset(float x, float z) {
        setRestOffset(x, Float.NaN, z);
    }

    void setRestOffset(float x, float y, float z) {
        hasRestOffset = Float.isFinite(x) && Float.isFinite(z);
        restOffsetX = hasRestOffset ? x : 0f;
        restOffsetZ = hasRestOffset ? z : 0f;
        sole.restX = restOffsetX;
        sole.restZ = restOffsetZ;
        sole.restY = y;
        sole.clear();
    }

    boolean isWalkRequested() {
        return walkRequested;
    }

    private final com.jme3.math.Transform actual = new com.jme3.math.Transform();
    private final com.jme3.math.Vector3f actualTip = new com.jme3.math.Vector3f();
    private float supportYaw;

    void probe(WalkSupport support, boolean powered, float idleHeight) {
        if (!hasRestOffset || !Float.isFinite(sole.restY)) return;
        if (!(sole.length > 0)) {
            var candidate = bindChain(false);
            if (candidate == null) return;
            sole.length = candidate.length();
        }
        end.body.getTransform(actual);
        MyQuaternion.rotate(actual.getRotation(), actualTip.set(tip.x, tip.y, tip.z), actualTip);
        actualTip.addLocal(actual.getTranslation());
        var rot = actual.getRotation();
        endWorldRotation.translationRotate(0, 0, 0, rot.getX(), rot.getY(), rot.getZ(), rot.getW());
        float bottom = actual.getTranslation().y + shape.lowestY(endWorldRotation);
        support.probe(sole, powered, actualTip.x, bottom, actualTip.z,
                plantedContact || !powered, supportYaw, idleHeight + sole.restY);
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
        var rot = pose.getRotation();
        var pos = pose.getTranslation();
        var actual = new Matrix4f().translationRotate(pos.x, pos.y, pos.z, rot.getX(), rot.getY(), rot.getZ(), rot.getW());
        return new LocomotionAssembly.FootSample(hip.attr.locatorName, weight, jointWeight, result,
                valid ? (float) frame.root.y + animated.y : Float.NaN,
                valid ? targetY : Float.NaN,
                valid ? (float) (frame.root.x + solved.x) : Float.NaN,
                valid ? (float) (frame.root.y + solved.y) : Float.NaN,
                valid ? (float) (frame.root.z + solved.z) : Float.NaN,
                physical.x, physical.y, physical.z, shape.wheelAxis() != null,
                prefix, groups, linearError, angularError, tangentError, collisionShape.lowestY(actual), solvedBottom, radius, plantedContact, locked);
    }

    private final LocomotionAssembly.SupportShape collisionShape;

    LocomotionAssembly.SupportShape supportShape() { return shape; }

    LegIk(AdvancedConnector hip, SubPart end, Vector3f tip, LocomotionAssembly.SupportShape shape,
          LocomotionAssembly.SupportShape collisionShape) {
        this.collisionShape = collisionShape;
        float perpendicular = (float) (Math.PI / 2);
        float tilt = wheelTilt(shape.treadWidth(), shape.radius());
        this.wheelRules = shape.wheelAxis() == null ? null : IKConstraints.builder().position().then()
                .angle(shape.wheelAxis(), UP, perpendicular - tilt, perpendicular + tilt).build();
        this.hip = hip;
        this.end = end;
        this.tip = tip;
        this.shape = shape;
        this.radius = shape.radius();
        if (shape.points().length == 8) {
            var neutral = bindChain(false);
            if (neutral != null) {
                neutral.composeAnimation(endWorldRotation.identity(), (part, bone) -> null);
                endWorldRotation.getUnnormalizedRotation(flatSole).normalize();
                levelSole(flatSole, shape);
                flatSole.conjugate(soleFrame);
                var vertices = new Vector3f[shape.points().length];
                for (int i = 0; i < vertices.length; i++) {
                    var p = shape.points()[i];
                    vertices[i] = flatSole.transform(new Vector3f(p.x, p.y, p.z).sub(tip));
                }
                soleRules = IKConstraints.builder().minProjection(Y, vertices, 0, 0)
                        .then().distance(XZ, 0, 0).then().align(Y, Y).then().twist(Y, 0, 0).build();
            }
        }
        sole = new WalkSole(shape, flatSole);
        sole.hip = hipName();
    }

    /**
     * 地形可分辨的侧倾。两侧轮缘高差 w·sin(α) 和有效半径损失 r·(1−cos(α))
     * 都落在探地精度内时放开该角，避免轮心过髋下时为消除微小倾角翻转髋关节。
     */
    static float wheelTilt(float width, float radius) {
        if (!(width > 0 && radius > 0)) return 0;
        return (float) Math.min(Math.asin(Math.min(1, GroundProbe.EPSILON / width)),
                Math.acos(Math.max(0, 1.0 - GroundProbe.EPSILON / radius)));
    }

    String hipName() { return hip.attr.locatorName; }

    @Nullable
    AssemblyIK.Chain bindChain(boolean live) {
        var ik = end.part.assembly.getSubsystemController().ik();
        var bound = !live ? ik.bindAnimation(hip, end, tip)
                : mode == LocomotionMode.WALK ? ik.bindPose(hip, end, tip, soleFrame)
                : ik.bindPosition(hip, end, tip);
        return bound != null && bound.length() > 0f ? bound : null;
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
        if (!sole.passive) sole.fixed = false;
        animatedStep = -1;
        weight = 0f;
        plantedContact = locked = false;
        contact.clear();
        if (chain != null) chain.clearHistory();
    }

    private float sampleWalkSurface(double x, double z) {
        return sampleWalkSurface(x, z, frame.rootYaw);
    }

    private float sampleWalkSurface(double x, double z, float yaw) {
        float base = Float.isFinite(sole.tread) ? sole.tread : frame.ground;
        float y = frame.probe.sole(frame.space, sole, (float) x, (float) z, yaw,
                base, chain.length(), chain.length(), surface);
        surface.x = x;
        surface.z = z;
        if (!sole.reachable(frame, (float) x, y, (float) z, yaw)) surface.y = Float.NaN;
        return surface.y;
    }

    private float samplePredictedWalkSurface(double x, double z, float remaining, float yaw) {
        float referenceGround = frame.predictedGroundY(remaining, chain.length());
        float y = frame.probe.sole(frame.space, sole, (float) x, (float) z, yaw,
                referenceGround, chain.length(), chain.length(), null);
        return sole.reachable(frame, (float) x, y, (float) z, yaw) ? y : Float.NaN;
    }

    private float sampleSwingFloor(double x, double z) {
        return frame.probe.footSurface(frame.space, (float) x, (float) z, frame.ground, chain.length());
    }

    void requestPose(Frame frame, boolean enabled) {
        // 上步被拒绝的链不能继承接触历史。
        if (result == null && weight > 0f) release();
        result = null;
        prefix = groups = 0;
        solvedBottom = linearError = angularError = tangentError = Float.NaN;
        jointWeight = 0f;
        plantedContact = locked = false;
        walkRequested = false;
        if (mode != frame.mode || (chain != null && !chain.isValid())) {
            release();
            chain = null;
            geometry = null;
        }
        mode = frame.mode;
        if (!enabled) {
            if (weight > 0f) release();
            return;
        }
        if (!frame.plant && !frame.walking && weight == 0f) return;
        if (chain == null) {
            chain = bindChain(true);
            if (chain == null) return;
        }
        this.frame = frame;
        walkRequested = mode == LocomotionMode.WALK && (frame.plant || frame.walking);
        chain.requestPose();
    }

    /** 物理步按实际绑定识别自由度。被动轮轴和只播放动画的关节不限制整条链的 IK 权重。 */
    private void readChain(SkeletonInstance rig, IKChain binding) {
        var nodes = rig.getSkeleton().getNodes();
        var weights = rig.getIkWeights();
        int count = 0;
        jointWeight = 1f;
        for (int i = 0; i < binding.getSize(); i++) {
            int index = binding.node(i);
            if (!nodes.get(index).getJoint().getWritable()) continue;
            jointWeight = Math.min(jointWeight, weights[index]);
            count++;
        }
        if (count == 0) jointWeight = 0f;
        if (geometry == binding) return;
        geometry = binding;
        // 锁脚的点目标也可能从伸直位跨越关节限位，允许多初值共享完整预算。
        if (mode == LocomotionMode.WALK) binding.setIterationBudget(rig.getSettings().getMaxIterations());
        twoLink = articulatedSole = false;
        // 伸展与折叠检测需要两段定长杆。带可写滑轨的链交给通用定位求解。
        if (count == 2 && nodes.get(binding.node(0)).getJoint().getWritable()
                && nodes.get(binding.node(1)).getJoint().getWritable()) {
            for (int i = 0; i < 2; i++) {
                for (var dof : nodes.get(binding.node(i)).getJoint().getAxes()) {
                    if (dof.getWritable() && !dof.getRotation()) return;
                }
            }
            var second = nodes.get(binding.node(1)).getJoint();
            kneeSlot = chain.coordinateSlot(1, 3);
            var knee = second.getAxes().get(kneeSlot);
            if (knee.getWritable()) {
                // 双段旋转腿可直接读取屈膝行程，后续被动轮轴不增加主动段数。
                twoLink = true;
                float lo = knee.getLower(), hi = knee.getUpper();
                foldLimit = Math.abs(lo) > Math.abs(hi) ? lo : hi;
            }
        } else if (soleRules != null && mode == LocomotionMode.WALK) {
            articulatedSole = true;
            binding.reserve(soleRules);
        }
        if (mode == LocomotionMode.WALK && wheelRules != null) binding.reserve(wheelRules);
    }

    /** 采集本条腿在 WALK 期间的几何与地面采样入口，供整机足端协调器统一决策。 */
    void prepareStepInput(FootGaitCoordinator.FootInput out) {
        out.available = walkRequested && chain != null && frame != null;
        if (!out.available) return;
        frame.rotation.transform(chain.origin(), pivot);
        out.chainLength = chain.length();
        out.missingTread = frame.support != null && frame.support.enabled() && !Float.isFinite(sole.tread);
        out.halfWidth = sole.halfWidth;
        out.proximalReach = 0;
        out.ankleX = out.ankleY = out.ankleZ = 0;
        if (soleRules != null && ankle.lengthSquared() != 0) {
            out.ankleX = ankle.x;
            out.ankleY = ankle.y;
            out.ankleZ = ankle.z;
            out.proximalReach = chain.length() - ankle.length();
        }
        out.hip = hipName();
        out.hipX = frame.root.x + pivot.x;
        out.hipY = frame.root.y + pivot.y;
        out.hipZ = frame.root.z + pivot.z;
        out.hasRestOffset = hasRestOffset;
        out.restOffsetX = restOffsetX;
        out.restOffsetZ = restOffsetZ;
    }

    void prepareWalkInput(SkeletonInstance rig, FootGaitCoordinator.FootInput out) {
        out.available = false;
        var binding = chain == null ? null : chain.binding();
        if (!walkRequested || binding == null || frame == null) return;
        readChain(rig, binding);
        var baseEnd = rig.getBasePose().global(binding.getEffector().getNode());
        baseEnd.transformPosition(tip, animated);
        frame.rotation.transform(animated);
        frame.rotation.transform(chain.origin(), pivot);
        endWorldRotation.rotation(frame.rotation).mul(baseEnd);
        if (articulatedSole) {
            endWorldRotation.getUnnormalizedRotation(animatedSole).normalize();
            int last = binding.getEffector().getNode();
            var base = rig.getBasePose();
            base.mount(last).transformPosition(base.position(last), ankle);
            frame.rotation.transform(ankle).sub(animated);
            animatedSole.transformInverse(ankle);
            flatSole.transform(ankle);
            out.ankleX = ankle.x;
            out.ankleY = ankle.y;
            out.ankleZ = ankle.z;
            out.proximalReach = chain.length() - ankle.length();
        }
        // 独立脚掌以平放时的支撑面规划。摆动中脚尖/后跟低于挂点的部分在确定朝向后补回。
        float tipAboveSole = articulatedSole ? soleGap(flatSole)
                : radius > 0 ? radius : Math.max(0f, animated.y - shape.lowestY(endWorldRotation));
        lastTipAboveSole = tipAboveSole;

        out.available = true;
        out.tipAboveSole = tipAboveSole;
        out.hipX = frame.root.x + pivot.x;
        out.hipY = frame.root.y + pivot.y;
        out.hipZ = frame.root.z + pivot.z;
        out.rootY = frame.root.y;
        out.animGroundY = frame.root.y - frame.poseRootHeight;
        out.animX = frame.root.x + animated.x;
        // 摆动时只追踪原片足端。脚尖转动由姿态表达，不额外移动整条腿。
        out.animY = frame.root.y + animated.y;
        out.animZ = frame.root.z + animated.z;
        if (hasRestOffset) {
            float sin = (float) Math.sin(frame.rootYaw), cos = (float) Math.cos(frame.rootYaw);
            out.restX = frame.root.x - cos * restOffsetX + sin * restOffsetZ;
            out.restZ = frame.root.z - sin * restOffsetX - cos * restOffsetZ;
        } else {
            out.restX = out.animX;
            out.restZ = out.animZ;
        }
        out.landingSampler = landingSampler;
        out.surfaceSampler = surfaceSampler;
        out.floorSampler = floorSampler;
    }

    /**
     * 物理线程按单脚摆动进度交接动画和 IK。平地行进时前后各用三分之一摆程交接，
     * 中段完全跟随动画。换层、越障和收步时按摆动淡入速度接回规划目标。
     * @param st 本步的支撑或摆动状态
     * @param current 上一步的足端 IK 权重，范围 [0, 1]
     * @param dt 物理步长（s）
     * @return 本步的目标影响力，零表示跳过 IK 求解
     */
    static float walkWeight(FootGaitCoordinator.FootState st, float current, float dt) {
        if (st.mode == FootGaitCoordinator.Mode.PLANTED) return blend(current, true, dt, FADE);
        // 只有与当前行进片同步且有足端采样的摆动才有接触过渡窗。
        if (!st.travel || st.contactBlend <= 0f || st.narrow
                || !WalkSwingPlanner.isFlat((float) st.startGroundY, (float) st.endGroundY, st.obstacleGroundY)) {
            return blend(current, true, dt, WalkSwingPlanner.FADE_IN);
        }
        float edge = Math.min(st.progress, 1f - st.progress);
        float desired = 1f - FootGaitCoordinator.smoothstep(3f * edge);
        // 地形变化时限制权重跳变。短步也要跟得上三分之一摆程内的 smoothstep，最大斜率为 1.5。
        float limit = Math.max(dt / WalkSwingPlanner.FADE_IN, 1.5f * 3f * dt / st.duration);
        return Math.clamp(desired, current - limit, current + limit);
    }

    /**
     * 物理线程将足端协调器的本步结论提交到 Spark IK 骨架。
     * @param rig 本步已采样基础动画的骨架
     * @param st 本腿的接触状态、摆动进度和足端目标
     */
    void applyWalkState(SkeletonInstance rig, FootGaitCoordinator.FootState st) {
        var binding = chain == null ? null : chain.binding();
        if (!walkRequested || binding == null || frame == null) return;
        if (st.mode == FootGaitCoordinator.Mode.INACTIVE) {
            targetY = Float.NaN;
            release();
            return;
        }
        boolean planted = st.mode == FootGaitCoordinator.Mode.PLANTED;
        if (planted && (surface.x != st.targetX || surface.z != st.targetZ || surface.y != st.targetGroundY
                || st.heading() != frame.rootYaw)) sampleWalkSurface(st.targetX, st.targetZ, st.heading());
        boolean grounded = planted && st.support.lift == 0f && surface.valid()
                && Math.abs(surface.y - st.targetGroundY) <= GroundProbe.EPSILON;
        plantedContact = grounded;
        if (!grounded) sole.fixed = false;
        supportYaw = st.heading();
        locked = grounded && st.support.weight == 1f && !st.support.limited;
        float previousWeight = weight;
        weight = walkWeight(st, weight, frame.dt);
        targetY = (float) st.targetTipY;
        if (planted) animatedStep = -1;
        if (articulatedSole && !grounded) {
            float heading = st.heading();
            if (!planted && st.travel && st.track != null) {
                soleOrientation(orientation, flatSole, animatedSole, heading, st.progress);
                // 只保存相对于本脚落向的滚转。收步重新从零计进度，不能在交接时立刻压平脚掌。
                swingSole.rotationY(heading - (float) Math.PI).mul(orientation);
                animatedStep = st.sequence;
            } else if (!planted && animatedStep == st.sequence) {
                finishSole(orientation, flatSole, swingSole, heading, st.progress);
            } else {
                // 原地转步没有行进片提供足尖滚转。
                orientation.rotationY((float) Math.PI - heading).mul(flatSole);
            }
            orientation.mul(soleFrame);
        } else if (grounded) {
            groundFrame(orientation, surface.normal, st.heading(), forward);
            targetY = (float) st.targetGroundY + radius;
        }
        evaluate = grounded && !frame.travelling && frame.acceptHeight && jointWeight == 1f;
        if (weight == 0f) {
            // 动画接管期间保留收步所需的脚掌姿态，清掉失效的求解初值。
            if (previousWeight > 0f) {
                contact.clear();
                chain.clearHistory();
            }
            return;
        }
        goalDx = (float) (st.targetX - frame.root.x);
        goalDz = (float) (st.targetZ - frame.root.z);
        target.set(goalDx, (float) (targetY - frame.root.y) - (grounded ? frame.terrainDelta : 0f), goalDz);
        if (weight < 1f || !evaluate) contact.clear();
        frame.rotation.transformInverse(target);
        if (weight < 1f || !(articulatedSole || grounded && wheelRules != null)) {
            rig.submitPosition(binding, target, weight);
            return;
        }
        frame.rotation.conjugate(basis).mul(orientation, orientation);
        // 独立脚掌的挂点在底面中心。摆动时目标平面随原片倾斜，落地时与踏面重合。
        // 全程先守住该平面的最低投影，避免踝角受限时中心到位、脚尖却穿过目标面。
        rig.submit(binding, articulatedSole ? soleRules : wheelRules, target, orientation);
    }

    /** 取锁脚前向在踏面上的投影，B 的 +Y 沿外法线。 */
    static void groundFrame(Quaternionf dest, Vector3f normal, float heading, Vector3f tangent) {
        tangent.set(-(float) Math.sin(heading), 0, (float) Math.cos(heading));
        tangent.fma(-tangent.dot(normal), normal);
        if (tangent.lengthSquared() < 1e-10f) tangent.orthogonalize(normal);
        dest.identity().lookAlong(tangent, normal).conjugate().normalize();
    }

    /** 绑定时在盒的三个轴中找最接近竖直的面法线，消除安装倾角，保留脚掌朝向。 */
    static void levelSole(Quaternionf rest, LocomotionAssembly.SupportShape shape) {
        var points = shape.points();
        var normal = new Vector3f();
        var edge = new Vector3f();
        for (int i = 1; i < points.length; i <<= 1) {
            edge.set(points[i].x - points[0].x, points[i].y - points[0].y, points[i].z - points[0].z);
            if (!(edge.lengthSquared() > 0f)) continue;
            rest.transform(edge.normalize());
            if (Math.abs(edge.y) > Math.abs(normal.y)) normal.set(edge);
        }
        if (normal.y < 0f) normal.negate();
        if (normal.y > 0f && normal.x * normal.x + normal.z * normal.z > 1e-12f) {
            rest.premul(new Quaternionf().rotationTo(normal.x, normal.y, normal.z, 0f, 1f, 0f)).normalize();
        }
    }

    /** 支撑时锁定脚掌落地方向，摆动中段恢复原片的足尖和足跟姿态。 */
    static void soleOrientation(Quaternionf dest, Quaternionf flat, Quaternionf animated, float heading, float progress) {
        float swing = (float) Math.sin(Math.PI * progress);
        dest.rotationY((float) Math.PI - heading).mul(flat).slerp(animated, swing * swing);
    }

    /** 退出片段后沿本步余程放平脚掌。偏航仍由本腿轨迹决定。 */
    static void finishSole(Quaternionf dest, Quaternionf flat, Quaternionf from, float heading, float progress) {
        dest.set(from).slerp(flat, FootGaitCoordinator.smoothstep(progress)).rotateLocalY((float) Math.PI - heading);
    }

    private float soleGap(Quaternionf rotation) {
        endWorldRotation.rotation(rotation);
        return rotation.transform(tip, lower).y - shape.lowestY(endWorldRotation);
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
        readChain(rig, binding);
        var baseEnd = rig.getBasePose().global(binding.getEffector().getNode());
        baseEnd.transformPosition(tip, animated);
        frame.rotation.transform(animated);
        frame.rotation.transform(chain.origin(), pivot);
        boolean rolling = mode == LocomotionMode.DRIVE && radius > 0f;
        if (frame.plant) {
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
            weight = blend(weight, false, frame.dt, FADE);
            if (weight == 0f) {
                release();
                return;
            }
            target.set(animated);
        }
        if (weight < 1f || !evaluate) contact.clear();
        goalDx = target.x;
        goalDz = target.z;
        frame.rotation.transformInverse(target);
        // 滚动时轮心随基础动画移动，转向与自转由轮组驱动，不把轮轴当作锁脚约束。
        rig.submitPosition(binding, target, weight);
    }

    /**
     * 物理线程采样求解后的足端姿态。WALK 在零权重时仍有有效的基础动画和绑定，
     * 读取骨架本步的 INACTIVE 状态和实际位姿，仅完整承重的脚参与站高评估。
     * @param rig 本步已完成求解的装配骨架
     */
    void evaluate(SkeletonInstance rig) {
        if (weight == 0f && !walkRequested) return;
        var binding = chain.binding();
        if (binding == null) {
            release();
            return;
        }
        var pose = rig.getPose();
        var measurement = rig.result(binding);
        result = measurement.getStatus();
        groups = measurement.groupCount();
        prefix = measurement.satisfiedPrefix();
        if (groups > 0) {
            linearError = measurement.requestedLinearViolation(0);
            tangentError = articulatedSole && plantedContact && groups > 1
                    ? measurement.requestedLinearViolation(1) : 0;
            angularError = 0;
            for (int i = 0; i < groups; i++)
                angularError = Math.max(angularError, measurement.requestedAngularViolation(i));
        }
        endWorldRotation.rotation(frame.rotation).mul(pose.global(binding.getEffector().getNode()));
        float rootY = (float) frame.root.y + (plantedContact ? frame.terrainDelta : 0);
        solvedBottom = rootY + collisionShape.lowestY(endWorldRotation);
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
        // 多段链没有能单独代表整腿行程的膝角。横向已对准时，用连续两步未能消除的竖直差判断行程。
        boolean extended = prefix == 0;
        boolean folded = extended;
        if (twoLink) {
            float knee = pose.coordinates(binding.node(1))[kneeSlot];
            extended = solved.distance(pivot) >= 0.999f * length || Math.abs(knee) < STRAIGHT_TOLERANCE
                    || mode == LocomotionMode.WALK && target.distanceSquared(chain.origin()) >= length * length;
            folded = Math.abs(knee - foldLimit) < FOLDED_TOLERANCE;
        }
        float deltaY = targetY - rootY - solved.y;
        if (articulatedSole && groups > 1) deltaY = targetY - solvedBottom;
        contact.observe(rootY, deltaY, extended, folded, length, targetY,
                pivot.y, goalDx - pivot.x, goalDz - pivot.z);
        boolean rolling = mode == LocomotionMode.DRIVE && radius > 0f;
        if (rolling) frame.height.add(contact, length);
        else frame.height.add(contact, length, targetY - lastTipAboveSole);
    }
}
