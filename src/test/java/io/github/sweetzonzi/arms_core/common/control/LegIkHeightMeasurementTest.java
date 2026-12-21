package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.JointAxis;
import cn.solarmoon.spark_core.animation.skeleton.JointDefinition;
import cn.solarmoon.spark_core.animation.skeleton.Skeleton;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonAnchor;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonNode;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKChain;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKStatus;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKTarget;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 隔离静态竖直任务，测量 Spark 的目标权重、关节行程和站高指令。髋位于根原点。 */
@Tag("measurement")
class LegIkHeightMeasurementTest {
    private static final float DT = 0.01f;
    private static final float REST = (float) Math.cos(Math.toRadians(30));
    private static final float FOLDED = (float) Math.cos(Math.toRadians(70));
    private static final float TOLERANCE = 0.001f;

    private static JointAxis rotation(int index, float lower, float upper) {
        return new JointAxis(new Vector3f().setComponent(index, -1f), true,
                (float) Math.toRadians(lower), (float) Math.toRadians(upper));
    }

    private final SkeletonInstance rig = new SkeletonInstance(new Skeleton(List.of(
            new SkeletonNode("base", -1, JointDefinition.FIXED),
            new SkeletonNode("thigh", 0, JointDefinition.of(
                    rotation(0, -40, 130), rotation(1, -45, 45), rotation(2, -10, 25))),
            new SkeletonNode("shin", 1, JointDefinition.of(rotation(0, -140, 2), rotation(1, -8, 12)),
                    new Matrix4f().translation(0, -0.5f, 0))
    )));
    private final SkeletonAnchor foot = new SkeletonAnchor(2, new Matrix4f().translation(0, -0.5f, 0));
    private final IKChain chain = rig.bind(foot, 1, true);

    private record Sample(float signedY, float goalError, float requestedError, IKStatus status) {}

    private Sample solve(float localY, float weight) {
        rig.beginStep();
        var base = rig.getBasePose();
        base.coordinates(1)[0] = (float) Math.toRadians(30);
        base.compose(1);
        base.coordinates(2)[0] = (float) Math.toRadians(-60);
        base.compose(2);
        rig.submit(chain, new IKTarget(new Vector3f(0, localY, 0), null, weight, 0));
        rig.solve();
        var result = rig.result(chain);
        assertEquals(-REST, base.anchor(foot, new Matrix4f()).m31(), 1e-6f);
        var tip = rig.getPose().anchor(foot, new Matrix4f());
        assertEquals(0f, tip.m30(), TOLERANCE);
        assertEquals(0f, tip.m32(), TOLERANCE);
        return new Sample(localY - tip.m31(), result.getPositionError(),
                result.getRequestedPositionError(), result.getStatus());
    }

    @Test
    void partialWeightCanConvergeFarFromRequestedFoot() {
        var half = solve(-REST + 0.2f, 0.5f);
        var full = solve(-REST + 0.2f, 1f);
        System.out.println("half=" + half + " full=" + full);
        assertEquals(IKStatus.CONVERGED, half.status());
        assertTrue(half.goalError() <= TOLERANCE);
        assertEquals(0.1f, half.requestedError(), TOLERANCE);
        assertEquals(0.1f, half.signedY(), TOLERANCE);
        assertTrue(full.requestedError() <= TOLERANCE);
    }

    @Test
    void equalErrorNormsCanRequireOppositeHipCorrections() {
        var extend = solve(-1.2f, 1f);
        var fold = solve(-FOLDED + 0.2f, 1f);
        System.out.println("extend=" + extend + " fold=" + fold);
        assertEquals(0.2f, extend.goalError(), TOLERANCE);
        assertEquals(0.2f, fold.goalError(), TOLERANCE);
        assertEquals(-0.2f, extend.signedY(), TOLERANCE);
        assertEquals(0.2f, fold.signedY(), TOLERANCE);
    }

    /** 静止落脚点和理想跟踪的根，用来隔离满权重门槛与指令限速。 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keepObservedReachLimitWhilePlanted(boolean raise) {
        float ground = REST + (raise ? -FOLDED + 0.2f : -1.2f);
        float root = REST;
        var foot = new LegHeight.Contact();
        var height = new LegHeight();
        float weight = 0f;
        float maxStep = 0f;
        int returnSteps = 0;
        for (int tick = 0; tick < 200; tick++) {
            weight = LegIk.blend(weight, tick <= 140, DT);
            height.begin();
            var sample = weight > 0f ? solve(ground - root, weight) : null;
            if (sample == null || weight < 1f) {
                foot.clear();
            } else {
                float knee = rig.getPose().coordinates(2)[0];
                foot.observe(root, sample.signedY(), Math.abs(knee) < 0.05236f,
                        Math.abs(knee + (float) Math.toRadians(140)) < 0.03491f, 1f, ground, 0f, 0f, 0f);
                height.add(foot, 1f);
            }
            float target = REST + height.offset(REST);
            float next = SupportHeight.advance(root, target, root, 9.81f, DT);
            maxStep = Math.max(maxStep, Math.abs(next - root));
            root = next;
            if (tick < 19) assertEquals(REST, root, 1e-6f);
            if (tick > 140 && returnSteps == 0 && Math.abs(root - REST) < TOLERANCE) returnSteps = tick - 140;
            if (tick >= 60 && tick <= 140) assertEquals(REST + (raise ? 0.2f : -0.2f), root, TOLERANCE);
        }
        System.out.println("raise=" + raise + " maxStep=" + maxStep + " returnSteps=" + returnSteps);
        assertTrue(returnSteps > 0);
        assertTrue(maxStep <= SupportHeight.MAX_SPEED * DT + 1e-6f);
        assertEquals(REST, root, TOLERANCE);
    }
}
