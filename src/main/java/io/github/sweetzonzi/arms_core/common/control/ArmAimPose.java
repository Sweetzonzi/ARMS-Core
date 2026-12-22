package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKChain;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKTarget;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AssemblyIK;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * 物理线程的双段瞄准臂。挂点取肘的枢轴和炮口的旋转，局部 −Z 为炮轴。
 * 肘绕安装帧 XR 屈曲。先定屈肘角，再让整臂绕肩转到炮口射线通过观察点的姿态。
 * 肩控制肘点，前臂可独立对准炮轴。肩俯仰余量不足时先让出屈肘角。
 */
final class ArmAimPose {
    /** 屈肘时留给肩关节调整的后摆余量上限（弧度），接近伸直时按屈角缩减。 */
    private static final float BACKSWING_MARGIN = .12f;
    private final AssemblyIK.Chain chain;
    private final float reach;
    private final Vector3fc hand;
    private final Vector3fc muzzle;
    private IKChain bound;
    private final Quaternionf neutral = new Quaternionf();
    private final Quaternionf jointToMuzzle = new Quaternionf();
    private final Quaternionf shoulderInverse = new Quaternionf();
    private final Quaternionf upperFrame = new Quaternionf();
    private final Vector3f upper = new Vector3f();
    private final Vector3f barrel = new Vector3f();
    private float minPitch;
    private float maxPitch;
    private float bend;
    private final Quaternionf orientation = new Quaternionf();
    private final Vector3f elbowPoint = new Vector3f();
    private final IKTarget pose = new IKTarget(elbowPoint, orientation);
    private final IKTarget rotation = new IKTarget(null, orientation);
    private final Vector3f ray = new Vector3f();
    private final Vector3f offset = new Vector3f();
    private final Vector3f angles = new Vector3f();
    private final Quaternionf scratch = new Quaternionf();

    ArmAimPose(AssemblyIK.Chain chain, float reach, Vector3fc hand, Vector3fc muzzle) {
        this.chain = chain;
        this.reach = reach;
        this.hand = hand;
        this.muzzle = muzzle;
    }

    /** 余弦定理给出从伸直到屈曲的转角（弧度）。 */
    static float preferredBend(float a, float b, float reach) {
        float d = (a + b) * reach;
        return (float) Math.acos(Math.clamp((d * d - a * a - b * b) / (2 * a * b), -1f, 1f));
    }

    /** 骨架重建时从实际安装帧取臂长和轴限位，所有长度均为米。 */
    private boolean prepare(SkeletonInstance rig, IKChain binding) {
        if (binding.getSize() != 2) return false;
        var nodes = rig.getSkeleton().getNodes();
        var shoulder = nodes.get(binding.node(0));
        var elbow = nodes.get(binding.node(1));
        var anchor = binding.getEffector().getLocal();
        var shoulderOnArm = shoulder.getChildFrame();
        var elbowOnArm = elbow.getParentFrame();
        var elbowOnForearm = elbow.getChildFrame();
        shoulder.getParentFrame().getNormalizedRotation(shoulderInverse).conjugate();
        elbowOnArm.getNormalizedRotation(upperFrame).conjugate().mul(shoulderOnArm.getNormalizedRotation(scratch));
        elbowOnForearm.getNormalizedRotation(jointToMuzzle).conjugate().mul(anchor.getNormalizedRotation(scratch));
        neutral.set(shoulderInverse).conjugate().mul(scratch.set(upperFrame).conjugate()).mul(jointToMuzzle).normalize();
        // 肩到肘保存在肘的父安装帧中，肘到炮口保存在炮口方向系中。
        elbowOnArm.getTranslation(upper).sub(shoulderOnArm.getTranslation(offset));
        elbowOnArm.getNormalizedRotation(scratch).transformInverse(upper);
        elbowOnForearm.getTranslation(offset);
        float lowerLength = hand.distance(offset);
        barrel.set(muzzle).sub(offset).rotate(anchor.getNormalizedRotation(scratch).conjugate());
        if (!upper.isFinite() || upper.lengthSquared() < 1e-10f || !Float.isFinite(lowerLength)
                || lowerLength < 1e-5f || !barrel.isFinite()) return false;
        var flex = elbow.getJoint().getAxes().get(chain.coordinateSlot(1, 3));
        float preferred = preferredBend(upper.length(), lowerLength, reach);
        bend = Math.clamp(preferred, flex.getLower(), flex.getUpper());
        var pitch = shoulder.getJoint().getAxes().get(chain.coordinateSlot(0, 3));
        minPitch = pitch.getLower();
        maxPitch = pitch.getUpper();
        // 允许受限的多轴链在首轮迭代卡住时尝试另一组初值。
        binding.setIterationBudget(18);
        bound = binding;
        return true;
    }

    @Nullable
    IKTarget aim(SkeletonInstance rig, IKChain binding, Vector3fc point, float weight) {
        if (binding != bound && !prepare(rig, binding)) return null;
        ray.set(point).sub(chain.origin());
        if (!Float.isFinite(ray.lengthSquared()) || ray.lengthSquared() < 1e-12f) return null;
        // 肩俯仰触限时在伸直与偏好角之间找可用的最大屈曲量。
        boolean paired = place(bend);
        if (!paired && place(0f)) {
            float min = 0f, max = bend;
            for (int i = 0; i < 6; i++) {
                float mid = (min + max) * .5f;
                if (place(mid)) min = mid;
                else max = mid;
            }
            paired = place(min);
        }
        if (!paired) {
            // 近点落在臂内或姿态受限时，只给朝向。枪口随当前基础姿态移动。
            rig.getBasePose().global(binding.getEffector().getNode()).transformPosition(muzzle, offset);
            ray.set(point).sub(offset);
            if (ray.lengthSquared() < 1e-12f) return null;
            orientation.rotationTo(neutral.transform(offset.set(0, 0, -1)), ray).mul(neutral).normalize();
        }
        if (!orientation.isFinite()) return null;
        if (weight == 1f) return paired ? pose : rotation;
        return new IKTarget(paired ? elbowPoint : null, orientation, weight, weight);
    }

    /** 给定肘的 XR 坐标，在炮口系解射线与以肩为心、目标距离为半径的球的交点。 */
    private boolean place(float flex) {
        // Spark 按负轴合成 Bullet 坐标，从子帧反推父帧时取正角。
        scratch.set(jointToMuzzle).conjugate().rotateX(flex);
        scratch.transform(upper, elbowPoint);
        offset.set(elbowPoint).add(barrel);
        float depth2 = ray.lengthSquared() - offset.x * offset.x - offset.y * offset.y;
        if (depth2 <= 0f) return false;
        float depth = (float) Math.sqrt(depth2);
        if (depth + offset.z <= 0f) return false;
        offset.z = -depth;
        orientation.rotationTo(neutral.transform(offset), ray).mul(neutral).normalize();
        // XYZ 驱动按 −Z、−Y、−X 复原。肩肘都能分担偏航和侧倾，只用俯仰估算后摆余量。
        scratch.premul(orientation).premul(shoulderInverse).mul(upperFrame).getEulerAnglesZYX(angles);
        float margin = Math.min(flex * .25f, BACKSWING_MARGIN);
        if (-angles.x < minPitch + margin || -angles.x > maxPitch) return false;
        elbowPoint.rotate(orientation).add(chain.origin());
        return elbowPoint.isFinite();
    }
}
