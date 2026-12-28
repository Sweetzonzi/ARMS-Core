package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonPose;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKChain;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKStatus;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKTarget;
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
        LocomotionMode mode;
        @Nullable MechaAnimPresenter presenter;
        float ground, range, dt, yaw, rootYaw, yawRate, dx, dz, walkPathScale, walkClimbRate;
        boolean plant, walking, travelling, acceptHeight, running;
        float steeringSpeed;

        void begin(SubPart reference, PhysicsSpace space, GroundProbe probe, LocomotionMode mode,
                   float dt, float ground, float range, boolean plant, boolean walking,
                   @Nullable MechaAnimPresenter presenter, boolean travelling,
                   float walkPathScale, float walkClimbRate,
                   boolean acceptHeight, float yaw) {
            height.begin();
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
    private final float radius;
    private float footprintReach;
    private final LegHeight.Contact contact = new LegHeight.Contact();
    private final FootGaitCoordinator.LandingSampler landingSampler = this::samplePredictedWalkSurface;
    private final FootGaitCoordinator.SurfaceSampler surfaceSampler = this::sampleWalkSurface;
    private final FootGaitCoordinator.FloorSampler floorSampler = this::sampleSwingFloor;
    private final Matrix4f endWorldRotation = new Matrix4f();
    private final Vector3f animated = new Vector3f();
    private final Vector3f solved = new Vector3f();
    private final Vector3f pivot = new Vector3f();
    private final Vector3f target = new Vector3f();
    private final Vector3f pole = new Vector3f();
    private final Vector3f kneePoint = new Vector3f(), ray = new Vector3f(), bend = new Vector3f();
    private final Vector3f lower = new Vector3f(), axis = new Vector3f();
    private final Quaternionf basis = new Quaternionf(), orientation = new Quaternionf();
    private final Quaternionf flatSole = new Quaternionf(), animatedSole = new Quaternionf();
    private final IKTarget walkTarget = new IKTarget(target, orientation, 1f, 1f);
    private final IKTarget standingTarget = new IKTarget(target, null, 1f, 0f, pole);
    private final IKTarget positionTarget = new IKTarget(target, null, 1f, 0f);
    private int kneeSlot;
    private boolean twoLink, fixedBend, articulatedSole;
    private IKChain geometry;
    private AssemblyIK.Chain chain;
    private Frame frame;
    private LocomotionMode mode;
    private boolean hasRestOffset;
    private float restOffsetX, restOffsetZ;
    private float weight, targetY, foldLimit, goalDx, goalDz, lastTipAboveSole;
    private boolean evaluate, plantedContact, walkRequested;
    private float jointWeight;
    private IKStatus result;

    void setRestOffset(float x, float z) {
        hasRestOffset = Float.isFinite(x) && Float.isFinite(z);
        restOffsetX = hasRestOffset ? x : 0f;
        restOffsetZ = hasRestOffset ? z : 0f;
    }

    boolean isWalkRequested() {
        return walkRequested;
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
                physical.x, physical.y, physical.z, radius, plantedContact);
    }

    LegIk(AdvancedConnector hip, SubPart end, Vector3f tip, LocomotionAssembly.SupportShape shape) {
        this.hip = hip;
        this.end = end;
        this.tip = tip;
        this.shape = shape;
        this.radius = shape.radius();
        this.footprintReach = shape.footprintReach(false);
    }

    String hipName() { return hip.attr.locatorName; }

    @Nullable
    AssemblyIK.Chain bindChain(boolean live) {
        var ik = end.part.assembly.getSubsystemController().ik();
        var bound = !live ? ik.bindAnimation(hip, end, tip)
                : mode == LocomotionMode.WALK ? ik.bindPose(hip, end, tip, new Quaternionf())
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
        weight = 0f;
        plantedContact = false;
        contact.clear();
        if (chain != null) chain.clearHistory();
    }

    private float sampleWalkSurface(double x, double z) {
        float range = Math.min(frame.range, chain.length());
        return frame.probe.footPatchSurface(frame.space, (float) x, (float) z,
                frame.ground, range, footprintReach, frame.dx, frame.dz);
    }

    private float samplePredictedWalkSurface(double x, double z, float remaining, float yaw) {
        float referenceGround = frame.predictedGroundY(remaining, chain.length());
        return frame.probe.footPatchSurface(frame.space, (float) x, (float) z,
                referenceGround, chain.length(), frame.ground, footprintReach, -(float) Math.sin(yaw), (float) Math.cos(yaw));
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

    void requestPose(Frame frame, boolean enabled) {
        // 上步被拒绝的链不能继承接触历史。
        if (result == null && weight > 0f) release();
        result = null;
        jointWeight = 0f;
        plantedContact = false;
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
        twoLink = fixedBend = articulatedSole = false;
        footprintReach = shape.footprintReach(false);
        // 几何引导需要两段定长杆。带可写滑轨的链交给通用定位求解。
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
                // 仅在双段旋转腿使用膝部几何引导，后续被动轮轴不增加主动段数。
                twoLink = true;
                float lo = knee.getLower(), hi = knee.getUpper();
                fixedBend = lo >= -STRAIGHT_TOLERANCE || hi <= STRAIGHT_TOLERANCE;
                foldLimit = Math.abs(lo) > Math.abs(hi) ? lo : hi;
                pole.set(chain.origin()).add(0f, 0f, foldLimit > 0f ? -1f : 1f);
            }
        } else if (count >= 3 && shape.points().length == 8) {
            var endJoint = nodes.get(binding.getEffector().getNode()).getJoint();
            for (var dof : endJoint.getAxes()) {
                if (dof.getWritable() && dof.getRotation()) articulatedSole = true;
            }
            if (articulatedSole) {
                // 以装配中性位为足掌的安装朝向，保留末端刚体和根的坐标系差异。
                endWorldRotation.identity();
                chain.composeAnimation(endWorldRotation, (part, bone) -> null);
                endWorldRotation.getUnnormalizedRotation(flatSole).normalize();
                levelSole(flatSole, shape);
            }
        }
        if (articulatedSole) footprintReach = shape.footprintReach(true);
    }

    /** 采集本条腿在 WALK 期间的几何与地面采样入口，供整机足端协调器统一决策。 */
    void prepareStepInput(FootGaitCoordinator.FootInput out) {
        out.available = walkRequested && chain != null && frame != null;
        if (!out.available) return;
        frame.rotation.transform(chain.origin(), pivot);
        out.chainLength = chain.length();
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
        float gap = radius > 0f ? radius : Math.max(0f, animated.y - shape.lowestY(endWorldRotation));
        if (articulatedSole) endWorldRotation.getUnnormalizedRotation(animatedSole).normalize();
        // 独立脚掌以平放时的支撑面规划。摆动中脚尖/后跟低于挂点的部分在确定朝向后补回。
        float tipAboveSole = articulatedSole ? soleGap(flatSole) : gap;
        lastTipAboveSole = tipAboveSole;

        out.available = true;
        out.tipAboveSole = tipAboveSole;
        out.hipX = frame.root.x + pivot.x;
        out.hipY = frame.root.y + pivot.y;
        out.hipZ = frame.root.z + pivot.z;
        out.rootY = frame.root.y;
        out.animX = frame.root.x + animated.x;
        out.animY = frame.root.y + animated.y + (tipAboveSole - gap);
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

    /** 把整机足端协调器的本步结论提交到 Spark IK 骨架。 */
    void applyWalkState(SkeletonInstance rig, FootGaitCoordinator.FootState st) {
        var binding = chain == null ? null : chain.binding();
        if (!walkRequested || binding == null || frame == null) return;
        if (st.mode == FootGaitCoordinator.Mode.INACTIVE) {
            release();
            return;
        }
        boolean planted = st.mode == FootGaitCoordinator.Mode.PLANTED;
        plantedContact = planted;
        targetY = (float) st.targetTipY;
        if (articulatedSole) {
            soleOrientation(orientation, flatSole, animatedSole, st.heading(), planted ? 0f : st.progress);
            targetY += soleGap(orientation) - lastTipAboveSole;
            frame.rotation.conjugate(basis).mul(orientation, orientation);
        }
        evaluate = planted && !frame.travelling && frame.acceptHeight && jointWeight == 1f;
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
        if (articulatedSole) {
            rig.submit(binding, weight == 1f ? walkTarget : new IKTarget(target, orientation, weight, weight));
            return;
        }
        if (fixedBend) {
            // 单向铰链按落向转动弯曲平面，沿用限位给出的屈膝侧。
            float turn = FootGaitCoordinator.wrapAngle(frame.rootYaw - st.heading());
            pole.set(0f, 0f, foldLimit > 0f ? -1f : 1f).rotateY(turn).add(chain.origin());
        }
        // 跨阶时两脚可能相差一个踏面，腿已接近伸展或折叠极限，优先满足端点和站高约束。
        double supportY = planted ? st.targetGroundY : st.endGroundY;
        // 原片抬起的是哪条腿不一定与本步的支撑脚一致。按踏面判断，不因原片脚高跨阈值
        // 就在一次支撑中途撤销朝向约束。
        boolean guide = Math.abs(supportY - frame.ground) <= WalkSwingPlanner.FLAT_THRESHOLD;
        if (twoLink && weight == 1f && guide && guideBend(rig.getBasePose(), binding.node(1), binding.getEffector().getNode())) {
            rig.submit(binding, walkTarget);
        } else if (!fixedBend) {
            rig.submit(binding, weight == 1f ? positionTarget : new IKTarget(target, null, weight, 0f));
        } else {
            rig.submit(binding, weight == 1f ? standingTarget : new IKTarget(target, null, weight, 0f, pole));
        }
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

    private float soleGap(Quaternionf rotation) {
        endWorldRotation.rotation(rotation);
        return rotation.transform(tip, lower).y - shape.lowestY(endWorldRotation);
    }

    /**
     * 双段链只指定末端点时，可绕髋脚连线旋转。用余弦定理求出与目标位置相容的膝位，
     * 将原片小腿方向和铰轴一起映射到该平面，保留末端安装姿势与被动轮的自转。
     * 伸直时也保留平面朝向，避免弯曲分支在近直腿处翻转。
     */
    private boolean guideBend(SkeletonPose base, int knee, int effector) {
        var hipPoint = chain.origin();
        base.mount(knee).transformPosition(base.position(knee), kneePoint);
        base.global(effector).transformPosition(tip, lower).sub(kneePoint);
        float a = kneePoint.distance(hipPoint), b = lower.length();
        float distance = ray.set(target).sub(hipPoint).length();
        if (!(distance > 1e-5f && a > 1e-5f && b > 1e-5f)) return false;
        ray.div(distance);
        float d = Math.clamp(distance, Math.max(1e-5f, Math.abs(a - b)), a + b);
        float along = (a * a - b * b + d * d) / (2f * d);
        float height = (float) Math.sqrt(Math.max(0f, a * a - along * along));
        if (fixedBend) {
            // Bullet 膝关节限位描述下段的折转，膝点向相反一侧凸出。
            bend.set(hipPoint).sub(pole);
            bend.fma(-bend.dot(ray), ray);
            if (bend.lengthSquared() < 1e-6f) return false;
            bend.normalize();
            base.mount(knee).transformDirection(axis.set(1f, 0f, 0f));
            basis.identity().lookAlong(lower, axis);
            ray.cross(bend, kneePoint);
            if (kneePoint.dot(axis) < 0f) kneePoint.negate();
            lower.set(ray).mul(d - along).fma(-height, bend);
            orientation.identity().lookAlong(lower, kneePoint).conjugate().mul(basis);
        } else {
            // 双向膝的弯曲侧由基础姿态决定。将原片髋脚方向最短旋到目标，
            // 携带其弯曲平面，再用新腿长重建下段方向。原片已满足目标时旋转修正为单位阵。
            bend.set(kneePoint).sub(hipPoint);
            axis.set(bend).add(lower);
            if (axis.lengthSquared() < 1e-10f) return false;
            axis.normalize();
            bend.fma(-bend.dot(axis), axis);
            if (bend.lengthSquared() < 1e-6f * a * a) return false;
            basis.rotationTo(axis, ray).transform(bend.normalize());
            kneePoint.set(ray).mul(d - along).fma(-height, bend);
            orientation.rotationTo(lower, kneePoint);
        }
        orientation.mul(base.global(effector).getUnnormalizedRotation(basis)).normalize();
        return orientation.isFinite();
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
        // DRIVE 的屈膝动画提供了弯曲初值，允许求解器复用上一物理步的修正。
        boolean guide = !rolling && fixedBend;
        var goal = weight == 1f ? (guide ? standingTarget : positionTarget)
                : new IKTarget(target, null, weight, 0f, guide ? pole : null);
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
        // 多段链没有能单独代表整腿行程的膝角。横向已对准时，用连续两步未能消除的竖直差判断行程。
        boolean extended = result != IKStatus.CONVERGED;
        boolean folded = extended;
        if (twoLink) {
            float knee = pose.coordinates(binding.node(1))[kneeSlot];
            extended = solved.distance(pivot) >= 0.999f * length || Math.abs(knee) < STRAIGHT_TOLERANCE
                    || mode == LocomotionMode.WALK && target.distanceSquared(chain.origin()) >= length * length;
            folded = Math.abs(knee - foldLimit) < FOLDED_TOLERANCE;
        }
        float deltaY = (float) (targetY - frame.root.y - solved.y);
        contact.observe((float) frame.root.y, deltaY, extended, folded, length, targetY,
                pivot.y, goalDx - pivot.x, goalDz - pivot.z);
        boolean rolling = mode == LocomotionMode.DRIVE && radius > 0f;
        if (rolling) frame.height.add(contact, length);
        else frame.height.add(contact, length, targetY - lastTipAboveSole);
    }
}
