package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

/** 用同一组世界锚点覆盖接触、换片、地形失效和收步。 */
class WalkFootLockTest {
    private static final float DT = 0.01f;
    private final FootGaitCoordinator gait = new FootGaitCoordinator();
    private final List<FootGaitCoordinator.FootInput> feet = List.of(foot(-0.14f, "a"), foot(0.14f, "b"));

    private static FootGaitCoordinator.FootInput foot(float offset, String hip) {
        var in = new FootGaitCoordinator.FootInput();
        in.hip = hip;
        in.available = in.hasRestOffset = true;
        in.restOffsetX = offset;
        in.hipX = in.animX = in.restX = -offset;
        in.hipY = 0.85;
        in.chainLength = 1f;
        in.surfaceSampler = (x, z) -> 0f;
        return in;
    }

    private static WalkCycle cycle(float fraction, float second) {
        return new WalkCycle(1f, 1f, List.of(
                new WalkCycle.Foot("a", new Stance(0f, fraction, 1f), List.of()),
                new WalkCycle.Foot("b", new Stance(second, (second + fraction) % 1f, 1f), List.of())));
    }

    @Test
    void keepsWorldSupportAcrossBlendAndStopEvenWhenClipHasContactGaps() {
        var cycle = cycle(0.36f, 0.5f);
        int landings = 0;
        for (int step = 0; step < 320; step++) {
            float z = 0.01f * Math.min(step, 240);
            boolean travel = step < 240;
            var clip = step > 60 && step < 69 ? null : cycle;
            gait.plan.motion(0, z, 0, 0, travel ? 1 : 0, 0, 0, 2);
            gait.plan.rhythm(clip, cycle, step % 100 * DT, 1, 1, travel, false, DT);
            for (var in : feet) in.hipZ = in.animZ = in.restZ = z;
            var a = gait.state(0);
            var b = gait.state(1);
            var prev = a.mode;
            double oldZ = a.targetZ;
            gait.advance(feet, DT, 0);
            assertTrue(a.mode == PLANTED || b.mode == PLANTED);
            if (prev == PLANTED && a.mode == PLANTED) assertEquals(oldZ, a.targetZ, 1e-9);
            if (prev == SWINGING && a.mode == PLANTED) landings++;
        }
        assertTrue(landings >= 2);
        assertEquals(PLANTED, gait.state(0).mode);
        assertEquals(PLANTED, gait.state(1).mode);
    }

    @Test
    void contactPreservesWorldPrecisionSoleThicknessAndIndependentTreads() {
        double base = 16_000_000.1234;
        for (var in : feet) {
            in.hipX += base;
            in.restX += base;
            in.tipAboveSole = 0.02f;
            in.surfaceSampler = (x, z) -> x > base ? 0.12f : -0.12f;
        }
        gait.advance(feet, DT, 0f);
        assertEquals(0.14, gait.state(0).targetX - base, 1e-6);
        assertEquals(0.14, gait.state(0).targetTipY, 1e-6);
        assertEquals(-0.10, gait.state(1).targetTipY, 1e-6);
        feet.getFirst().surfaceSampler = (x, z) -> Float.NaN;
        gait.advance(feet, DT, 0f);
        assertEquals(INACTIVE, gait.state(0).mode);
        assertEquals(PLANTED, gait.state(1).mode);
    }

    @Test
    void smallLookKeepsSupportAndSnapOpensInsideFootBeforeRootCatchesUp() {
        gait.advance(feet, DT, 0f);
        gait.plan.motion(0, 0, 0, 0, 0, 0, 0.21f, 2.1f);
        gait.advance(feet, DT, 0f);
        assertEquals(PLANTED, gait.state(0).mode);
        assertEquals(PLANTED, gait.state(1).mode);
        gait.plan.motion(0, 0, 0, 0, 0, 0, 1.57f, 2.1f);
        gait.advance(feet, DT, 0f);
        assertEquals(PLANTED, gait.state(0).mode);
        assertEquals(SWINGING, gait.state(1).mode);
        assertTrue(gait.state(1).targetYaw > 0.7f);
    }

    @Test
    void changingLegLengthAloneDoesNotRetimeTheAuthoredCycle() {
        var clip = cycle(0.36f, 0.5f);
        var plan = gait.plan;
        var drive = new LegDriveAttr(900, 900, 1, 4, 8, 1, 500, 0);
        for (float length : new float[]{0.7f, 1.5f}) {
            for (var foot : feet) foot.chainLength = length;
            plan.trajectory().drive(List.of(drive), new double[]{1, 0, 0}, 0, true, 0, 1, 1, 1, DT,
                    100, 1, 981, 9.81f, 0, 0, 0, 0);
            plan.motion(0, 0, 0, 0, 1, 0, 0, 0);
            plan.rhythm(clip, null, 0.1f, 1, 1, true, false, DT);
            plan.measureStride(feet);
            plan.prepareTiming();
            assertEquals(1f, plan.rate(), 1e-5f);
            assertEquals(0.5f, plan.seconds(0.5f), 1e-5f);
            assertEquals(0.36f, clip.foot("a").stance().fraction(), 1e-5f);
        }
    }

    @Test
    void supportUsesBothEndsOfTheReachableChordAndCommitsOnlyAtRelease() {
        var clip = cycle(0.5f, 0.5f);
        var plan = gait.plan;
        var foot = feet.getFirst();
        var st = gait.state(0);
        plan.motion(0, 0, 0, 0, 1, 0, 0, 0);
        plan.rhythm(clip, null, 0, 1, 1, true, false, DT);
        st.clip = clip;
        st.track = clip.foot(foot.hip);
        st.centerX = foot.restOffsetX;
        st.contact = 1;
        st.plantedPhase = 0;
        double reach = foot.chainLength * WalkSwingPlanner.MAX_REACH_RATIO;
        foot.hipY = Math.sqrt(reach * reach - 0.30 * 0.30);
        plan.observeSupport(foot, st, 0);
        assertEquals(0.3, st.frontReach, 1e-6);
        assertEquals(1.2, st.measuredScale, 1e-6);
        st.contact = 0;
        foot.hipY = Math.sqrt(reach * reach - 0.15 * 0.15);
        plan.observeSupport(foot, st, 0.49);
        assertEquals(1.2, st.measuredScale, 1e-6);
        assertEquals(1, plan.rate());
        plan.finishSupport(foot, st, 0);
        assertEquals(0.9, st.measuredScale, 1e-6);
        assertEquals(0.15, st.rearReach, 1e-6);
        assertTrue(Double.isNaN(st.plantedPhase));
        plan.rhythm(null, clip, 0, 1, 1, false, false, DT);
        gait.prepare(feet, DT);
        assertTrue(Float.isInfinite(st.measuredScale));
        assertTrue(Double.isInfinite(st.rearReach));
    }

    @Test
    void snapStopsAtRequestedYawWhileContinuousInputLeadsAcrossWrap() {
        var p = gait.plan;
        p.motion(0, 0, 0f, 0, 0, 0f, 1.57f, 2f);
        p.motion(0, 0, 1.52f, 0, 0, 1.8f, 1.57f, 2f);
        assertEquals(0.05f, p.turnAhead(0.4f), 1e-5f);
        p.motion(0, 0, 3.02f, 0, 0, 1.5f, 3.10f, 2f);
        p.motion(0, 0, 3.1f, 0, 0, 1.5f, -3.11f, 2f);
        assertEquals(0.6f, p.turnAhead(0.4f), 1e-5f);
        p.rhythm(null, null, Float.NaN, 1f, 1f, false, false, 0.13f);
        assertEquals(0.0f, p.turnAhead(0.4f) - p.turnError(), 1e-5f);
    }

    @Test
    void turningPastAnUnreachableLandingContinuesFromCurrentFootPosition() {
        gait.advance(feet, DT, 0);
        var leg = gait.state(0);
        leg.mode = SWINGING;
        leg.travel = true;
        leg.targetYaw = 0f;
        leg.targetZ = -0.68;
        leg.targetTipY = 0.24;
        leg.endZ = -0.8;
        leg.duration = 0.3f;
        leg.progress = 0.99f;
        gait.plan.motion(0, 0, 0, 0, 1, 0, 0, 2);
        gait.plan.rhythm(null, null, Float.NaN, 1, 1, true, false, DT);
        gait.advance(feet, DT, 0);
        assertEquals(SWINGING, leg.mode);
        assertEquals(-0.68, leg.targetZ, 1e-6);
        assertEquals(0.24f, leg.targetTipY, 1e-6);
        assertTrue(leg.endZ > 0f);
        for (int i = 0; i < 30 && leg.mode == SWINGING; i++) gait.advance(feet, DT, 0);
        assertEquals(PLANTED, leg.mode);
    }

    @Test
    void brakingMidTurnKeepsTheMovingFootOnItsSideUntilContact() {
        gait.advance(feet, DT, 0);
        var leg = gait.state(0);
        leg.mode = SWINGING;
        leg.travel = true;
        leg.startX = leg.targetX = 0.14;
        leg.endX = -0.25;
        leg.targetYaw = 0;
        leg.duration = 0.2f;
        leg.progress = 0.81f;
        gait.plan.motion(0, 0, 0, 0, 0, 0, 0, 2);
        gait.plan.rhythm(null, null, Float.NaN, 1, 1, false, false, DT);
        for (int i = 0; i < 8; i++) {
            gait.advance(feet, DT, 0);
            assertTrue(leg.targetX >= 0.13);
        }
        assertEquals(PLANTED, leg.mode);
    }

    @Test
    void asymmetricEventsAndClearanceAreReadFromClip() {
        var clip = cycle(0.3f, 0.42f);
        var a = clip.foot("a");
        var b = clip.foot("b");
        gait.plan.rhythm(clip, null, 0, 1.5f, 1, true, false, DT);
        assertEquals(0.58, gait.plan.swingSpan(a), 1e-6);
        assertEquals(0.42, gait.plan.swingSpan(b), 1e-6);
        assertEquals(0.28, gait.plan.seconds(gait.plan.swingSpan(b)), 1e-6);
        gait.plan.rhythm(clip, null, 0, 1f, 1, true, true, DT);
        assertEquals(0.7, gait.plan.swingSpan(a), 1e-6);
        var low = new WalkCycle.Sample(0f, 0f, 0f, 0.01f);
        var high = new WalkCycle.Sample(0f, 0f, 0f, 0.13f);
        var foot = new WalkCycle.Foot("c", new Stance(0.25f, 0.75f, 1f), List.of(high, low, low, low));
        assertEquals(0.12, foot.lift(0.5f), 1e-6);
        assertEquals(0f, foot.lift(1f));
    }
}
