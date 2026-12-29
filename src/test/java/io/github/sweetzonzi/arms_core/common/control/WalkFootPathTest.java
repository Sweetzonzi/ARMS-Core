package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WalkFootPathTest {
    // 0.75 起摆，跨零触地，0.25 锁定。每周期走 2 m，触地时比匀速落后 1/8 m，横摆 1/8 m。
    private static FootGaitCoordinator.FootState step(float dx, float dz) {
        var st = new FootGaitCoordinator.FootState();
        var rest = new WalkCycle.Sample(3, -1, -2);
        var mid = new WalkCycle.Sample(3 - (dx + dz) / 8, -1, -2 + (dx - dz) / 8);
        st.track = new WalkCycle.Foot("leg", new Stance(0, 0.75f, 2), List.of(mid, rest, rest, rest));
        st.clip = new WalkCycle(1, 2, List.of(st.track), 2 * dx, 2 * dz);
        st.travel = true;
        st.plantedYaw = st.targetYaw = 0;
        st.span = st.sampleSpan = st.entrySpan = 0.25f;
        st.contactBlend = 0.5f;
        st.startX = st.startZ = 10;
        st.endX = 10 - dx;
        st.endZ = 10 - dz;
        st.path.begin(st);
        return st;
    }

    private static void point(WalkFootPath path, double x, double z) {
        assertEquals(x, path.x, 1e-6);
        assertEquals(z, path.z, 1e-6);
    }

    @Test
    void unwrapsRootTravelAndCompletesTheSameCurveAfterTouch() {
        var st = step(0, -1);
        st.endZ = 11;
        st.path.swing(st, 0);
        point(st.path, 10, 10);
        st.path.swing(st, 1);
        point(st.path, 9.875, 10.375);
        st.path.arrive(0, st.span);
        point(st.path, 9.875, 10.375);
        st.path.arrive(0.125f, st.span);
        point(st.path, 9.953125, 10.765625);
        st.path.arrive(st.entrySpan, st.span);
        point(st.path, 10, 11);
    }

    @Test
    void respectsSourceSpeedsAtTouchAndStopsAtLockEvenIfTheSourceStillMoves() {
        var st = step(0, -1);
        float dt = 0.0001f;
        st.path.swing(st, 1 - dt / st.span);
        double before = st.path.z;
        st.path.swing(st, 1);
        double touch = st.path.z;
        st.path.arrive(dt, st.span);
        // 原片在触地处改变了速度，入窗后的首段应以原片该侧速度 2.5 m/相位接续。
        assertEquals(1.5, (touch - before) / dt, 0.005);
        assertEquals(2.5, (st.path.z - touch) / dt, 0.005);
        st.path.arrive(st.entrySpan - dt, st.span);
        assertEquals(0, (st.endX - st.path.x) / dt, 0.005);
        assertEquals(0, (st.endZ - st.path.z) / dt, 0.005);
    }

    @Test
    void scalesSmallStepsWithoutMagnifyingTheExcursionOnLongSteps() {
        var st = step(0, -1);
        st.endZ = 10.5;
        st.path.swing(st, 1);
        point(st.path, 9.9375, 10.1875);
        st.endZ = 12;
        st.path.swing(st, 1);
        point(st.path, 9.875, 10.875);
        st.endZ = 10;
        st.path.swing(st, 1);
        point(st.path, 10, 10);
    }

    @Test
    void forwardOnlyClipStepsSidewaysAndBackWithoutFirstKickingForward() {
        var st = step(0, -1);
        st.endX = 11;
        st.endZ = 10;
        st.path.swing(st, 1);
        point(st.path, 10.5, 10);
        st.endX = 10;
        st.endZ = 9;
        st.path.swing(st, 1);
        point(st.path, 10, 9.5);
    }

    @Test
    void usesDedicatedLateralAndBackwardClipsInTheirOwnFrame() {
        var left = step(-1, 0);
        left.endX = 11;
        left.path.swing(left, 1);
        point(left.path, 10.375, 10.125);
        var back = step(0, 1);
        back.endZ = 9;
        back.path.swing(back, 1);
        point(back.path, 10.125, 9.625);
    }

    @Test
    void releasesOnlyUncoveredMotionAndCarriesItsVelocityIntoTheSwing() {
        var st = step(0, -1);
        var in = new FootGaitCoordinator.FootInput();
        in.surfaceSampler = (x, z) -> 0;
        in.hipX = 10;
        in.hipZ = 11;
        in.hipY = 1;
        in.chainLength = 2;
        st.peakLift = 0.1f;
        st.targetX = 9.875;
        st.targetZ = 10.375;
        var plan = new WalkStepPlan();
        plan.motion(10, 10, 0, 1, 1, 0, 0, 0);
        plan.rhythm(st.clip, null, 0, 1, 1, true, true, 0.01f);
        st.support.begin(plan, st, 0);
        st.support.apply(plan, in, st, 0.5);
        assertEquals(10, st.targetX);
        assertEquals(11, st.targetZ);
        plan.motion(10.25, 10.25, 0, 1, 1, 0, 0, 0);
        st.support.apply(plan, in, st, 0.75);
        assertEquals(10.125, st.targetX, 1e-6);
        assertEquals(11, st.targetZ, 1e-6);

        st.startX = st.targetX;
        st.startZ = st.targetZ;
        st.endX = st.startX + 1;
        st.endZ = st.startZ;
        st.path.begin(st);
        st.support.clear();
        st.path.swing(st, 0.001f);
        // 起摆速度为每相位 1 m。相位过了 0.25 × 0.001。
        assertEquals(1, (st.path.x - st.startX) / 0.00025, 0.01);
        assertEquals(st.startZ, st.path.z, 1e-6);
        st.path.swing(st, 1);
        point(st.path, 10.6875, 11);
    }

    @Test
    void rotatesTheOriginalTravelAxisAcrossTheYawSeamAndReleasesInTheCurrentHeading() {
        var st = step(0, -1);
        st.plantedYaw = (float) Math.toRadians(170);
        st.targetYaw = (float) Math.toRadians(-170);
        st.endZ = 9;
        st.path.begin(st);
        st.path.swing(st, 1);
        point(st.path, 10.125, 9.625);
        st.path.arrive(st.entrySpan, st.span);
        st.path.release(1, 0.25, (float) -Math.PI / 2);
        point(st.path, 0, 0.25);
    }

    @Test
    void redirectStartsExactlyAtCurrentFootAndKeepsTheRemainingContactWindow() {
        var st = step(0, -1);
        st.endZ = 11;
        st.path.swing(st, 0.5f);
        st.startX = st.path.x;
        st.startZ = st.path.z;
        st.redirectProgress = 0.5f;
        st.endX = 9;
        st.path.begin(st);
        st.path.swing(st, 0.5f);
        point(st.path, st.startX, st.startZ);
        st.path.swing(st, 1);
        double x = st.path.x, z = st.path.z;
        st.path.arrive(0, st.span);
        point(st.path, x, z);
        st.path.arrive(st.entrySpan, st.span);
        point(st.path, 9, 11);
    }
}
