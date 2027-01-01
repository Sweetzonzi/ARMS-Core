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
    void flatSwingGivesTheMiddleThirdToAnimationAndRecoversBeforeSupport() {
        var st = gait.state(0);
        st.mode = SWINGING;
        st.travel = true;
        st.contactBlend = 0.25f;
        st.obstacleGroundY = 0f;
        for (int steps : new int[]{12, 60}) {
            st.duration = steps * DT;
            float weight = 1f;
            for (int step = 0; step <= steps; step++) {
                st.progress = (float) step / steps;
                float previous = weight;
                weight = LegIk.walkWeight(st, previous, DT);
                if (step <= steps / 3) assertTrue(weight <= previous);
                if (step >= steps / 3 && step <= 2 * steps / 3) assertEquals(0f, weight);
                if (step >= 2 * steps / 3) assertTrue(weight >= previous);
                if (step == steps / 6 || step == 5 * steps / 6) assertEquals(0.5f, weight, 1e-6f);
                if (step == 0 || step == steps) assertEquals(1f, weight);
            }
        }
        st.mode = PLANTED;
        assertEquals(1f, LegIk.walkWeight(st, 1f, DT));
    }

    @Test
    void swingKeepsIkForTerrainAndProceduralStepsAndBlendsBackAfterReplanning() {
        var st = gait.state(0);
        st.mode = SWINGING;
        st.duration = 0.6f;
        st.progress = 0.5f;
        st.obstacleGroundY = 0f;
        assertEquals(1f, LegIk.walkWeight(st, 1f, DT));
        st.travel = true;
        assertEquals(1f, LegIk.walkWeight(st, 1f, DT));
        st.contactBlend = 0.25f;
        st.narrow = true;
        assertEquals(1f, LegIk.walkWeight(st, 1f, DT));
        st.narrow = false;
        for (float end : new float[]{0.5f, -0.5f}) {
            st.endGroundY = end;
            assertEquals(1f, LegIk.walkWeight(st, 1f, DT));
        }
        st.endGroundY = 0f;
        assertEquals(0f, LegIk.walkWeight(st, 0f, DT));
        st.obstacleGroundY = 0.2f;
        float weight = LegIk.walkWeight(st, 0f, DT);
        assertTrue(weight > 0f && weight < 1f);
        for (int i = 1; i * DT < WalkSwingPlanner.FADE_IN; i++) {
            weight = LegIk.walkWeight(st, weight, DT);
        }
        assertEquals(1f, weight);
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
    void releasingMovementKeepsTheSwingUntilLandingButInterruptingTheLegsClearsIt() {
        var clip = cycle(0.36f, 0.5f);
        assertFalse(gait.hasStepsToSettle());
        FootGaitCoordinator.FootState swinging = null;
        for (int step = 0; step < 100 && swinging == null; step++) {
            double z = step * DT;
            gait.plan.motion(0, z, 0, 0, 1, 0, 0, 2);
            gait.plan.rhythm(clip, clip, step * DT, 1, 1, true, false, DT);
            for (var in : feet) in.hipZ = in.animZ = in.restZ = z;
            gait.advance(feet, DT, 0);
            assertTrue(gait.hasStepsToSettle());
            for (int i = 0; i < feet.size(); i++) {
                if (gait.state(i).mode == SWINGING) swinging = gait.state(i);
            }
        }
        assertNotNull(swinging);
        long sequence = swinging.sequence;
        gait.plan.motion(0, feet.getFirst().hipZ, 0, 0, 0.8f, 0, 0, 2);
        gait.plan.rhythm(null, clip, Float.NaN, 1, 1, false, false, DT);
        gait.advance(feet, DT, 0);
        assertTrue(gait.hasStepsToSettle());
        assertEquals(SWINGING, swinging.mode);
        assertEquals(sequence, swinging.sequence);
        gait.clear();
        assertFalse(gait.hasStepsToSettle());
    }

    @Test
    void driftFollowsAnimatedFeetOverTerrainThenPlantsAtTheCurrentStance() {
        gait.advance(feet, DT, 0f);
        var left = gait.state(0);
        var right = gait.state(1);
        assertEquals(1f, left.support.weight);
        right.mode = SWINGING;
        right.progress = 0.5f;
        var foot = feet.getFirst();
        foot.tipAboveSole = 0.1f;
        foot.surfaceSampler = (x, z) -> z < 1 ? 0f : 0.25f;
        for (double z : new double[]{0.5, 1.5}) {
            foot.animZ = z;
            gait.plan.motion(0, z, 0.25f, 0, 4f, 1f, 0.25f, 2f);
            gait.prepare(feet, DT);
            gait.followTerrain(feet);
            assertFalse(gait.hasStepsToSettle());
            assertEquals(PLANTED, left.mode);
            assertEquals(PLANTED, right.mode);
            assertEquals(0f, left.support.weight);
            assertEquals(0f, right.support.weight);
            assertEquals(z, left.targetZ);
            assertEquals(z < 1 ? 0.1 : 0.35, left.targetTipY, 1e-6);
            assertEquals(0.25f, left.heading());
        }
        foot.surfaceSampler = (x, z) -> Float.NaN;
        gait.followTerrain(feet);
        assertEquals(INACTIVE, left.mode);
        assertEquals(PLANTED, right.mode);

        foot.surfaceSampler = (x, z) -> 0f;
        for (var in : feet) in.hipZ = in.restZ = in.animZ = 2;
        gait.plan.motion(0, 2, 0, 0, 0, 0, 0, 2f);
        gait.advance(feet, DT, 0f);
        assertEquals(2, right.targetZ);
        assertEquals(1f, right.support.weight);
        assertEquals(1f, left.support.weight);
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
    void shortReachReleasesOnlyThisLegAndNeverRetimesTheClock() {
        var stance = new Stance(0.85f, 0.35f, 1f);
        var track = new WalkCycle.Foot("a", stance, List.of(new WalkCycle.Sample(0, -1, 0)),
                List.of(stance), 1, 1, List.of(0.3f));
        var clip = new WalkCycle(1, 1, List.of(track));
        var plan = gait.plan;
        var foot = feet.getFirst();
        var st = gait.state(0);
        plan.motion(0, 0, 0, 0, 1, 0, 0, 0);
        plan.rhythm(clip, null, 0, 1, 1, true, false, DT);
        st.clip = clip;
        st.track = track;
        st.centerX = foot.restOffsetX;
        FootGaitCoordinator.plantAt(st, foot.restX, 0, 0.25, 0, 0);
        var contact = st.support;
        st.endX = st.targetX;
        st.endZ = st.targetZ;
        contact.begin(plan, st, 0.85);
        assertEquals(0.5, contact.lockWeight(0.90), 1e-5);
        assertEquals(1, contact.lockWeight(1.00));
        assertEquals(0.5, contact.lockWeight(1.30), 1e-5);
        assertEquals(0, contact.lockWeight(2.00));
        foot.animZ += 0.2;
        contact.apply(plan, foot, st, 1.0);
        assertEquals(0.25, st.targetZ, 1e-6);
        double reach = foot.chainLength * WalkSwingPlanner.MAX_REACH_RATIO;
        foot.hipY = Math.sqrt(reach * reach - 0.15 * 0.15);
        contact.apply(plan, foot, st, 1.10);
        assertTrue(contact.limited);
        assertEquals(0.15, st.targetZ, 1e-6);
        assertEquals(0.25, contact.anchorZ, 1e-6);
        assertEquals(1, plan.rate());
        assertEquals(1, plan.vz);
        plan.rhythm(null, clip, 0, 1, 1, false, false, DT);
        contact.apply(plan, foot, st, 1.20);
        assertEquals(0.15, st.targetZ, 1e-6);
    }

    @Test
    void eachWindowUsesItsOwnTravelAndInnerAndOuterArcsWithoutRetime() {
        var first = new Stance(0.1f, 0.3f, 1f);
        var second = new Stance(0.9f, 0.05f, 1f);
        var track = new WalkCycle.Foot("a", first, List.of(new WalkCycle.Sample(0, -1, 0)),
                List.of(first, second), 1, 1, List.of(0.1f, 0.05f));
        var clip = new WalkCycle(1, 1, List.of(track));
        var plan = gait.plan;
        var st = gait.state(0);
        st.track = track;
        plan.motion(0, 0, 0, 0, 1, 0, 0, 1);
        plan.rhythm(clip, null, 0, 1, 1, true, true, DT);
        assertEquals(0.1, plan.lockSpan(st, plan.support(track, 0)), 1e-6);
        st.window = 1;
        assertEquals(0.05, plan.lockSpan(st, plan.support(track, 1)), 1e-6);
        plan.motion(0, 0, 0, 0, 2, 0, 0, 1);
        plan.rhythm(clip, null, 0, 1, 1, true, true, DT);
        assertEquals(0.025, plan.lockSpan(st, plan.support(track, 1)), 1e-6);
        plan.motion(0, 0, 0, 0, 2, 1, 1, 1);
        st.centerX = 0.5f;
        float inside = plan.lockSpan(st, plan.support(track, 1));
        st.centerX = -0.5f;
        float outside = plan.lockSpan(st, plan.support(track, 1));
        assertTrue(outside < 0.025 && inside > 0.025);
        assertEquals(1, plan.rate());
        assertEquals(2, plan.vz);
    }

    @Test
    void turningAnOffsetPoseCannotDragTheContactAcrossTheFloor() {
        var stance = new Stance(0, 0.5f, 1f);
        var track = new WalkCycle.Foot("a", stance, List.of(new WalkCycle.Sample(0, -1, 0)),
                List.of(stance), 1, 1, List.of(0.2f));
        var clip = new WalkCycle(1, 1, List.of(track));
        var st = gait.state(0);
        var foot = feet.getFirst();
        st.track = track;
        st.clip = clip;
        st.strideScale = 1;
        foot.chainLength = 3;
        // 站位在根前方，实际踏面只允许在 1.1 m 处接触。原片匀速回撤，恰好抵消实速。
        FootGaitCoordinator.plantAt(st, foot.restX, 0, 1.1, 0, 0);
        st.endX = foot.restX;
        st.endZ = 1.3;
        var plan = gait.plan;
        for (int i = 0; i <= 50; i++) {
            float time = DT * i;
            double c = Math.cos(time), s = Math.sin(time);
            double x = c - 1, z = s;
            plan.motion(x, z, time, (float) -s, (float) c, 1, time, 1);
            plan.rhythm(clip, null, time, 1, 1, true, false, DT);
            foot.animX = x + c * foot.restX - s * (1.3 - time);
            foot.animZ = z + s * foot.restX + c * (1.3 - time);
            if (i == 0) st.support.begin(plan, st, 0);
            st.support.apply(plan, foot, st, time);
            if (i == 5 || i == 45) assertTrue(st.support.weight > 0 && st.support.weight < 1);
            if (i == 25) assertEquals(1, st.support.weight);
            assertEquals(foot.restX, st.targetX, 1e-6);
            assertEquals(1.1, st.targetZ, 1e-6);
        }
    }

    @Test
    void walkingHandsOffAnOverextendedFootOnItsOwnSideWithoutDraggingALockedContact() {
        var plan = gait.plan;
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            foot.halfWidth = 0.07f;
            var stance = new Stance(0, 0.5f, 1f);
            var track = new WalkCycle.Foot(foot.hip, stance, List.of(new WalkCycle.Sample(0, -1, 0)),
                    List.of(stance), 1, 1, List.of(0.2f));
            var clip = new WalkCycle(1, 1, List.of(track));
            var st = gait.state(i);
            st.travel = st.keepSide = true;
            st.clip = clip;
            st.track = track;
            st.centerX = foot.restOffsetX;
            double side = Math.signum(foot.restX);
            plan.motion(0, 0, 0, 0, 1, 0, 0, 0);
            plan.rhythm(clip, null, 0, 1, 1, true, false, DT);
            FootGaitCoordinator.plantAt(st, side * 0.01, 0, 0, 0, 0);
            st.support.begin(plan, st, 0);
            st.support.apply(plan, foot, st, 0.25);
            assertFalse(st.support.limited);
            assertEquals(side * 0.01, st.targetX);
            foot.hipZ = 0.7;
            plan.rhythm(clip, null, 0, 1, 1, true, true, DT);
            st.support.apply(plan, foot, st, 0.5);
            double radius = Math.sqrt(Math.pow(foot.chainLength * WalkSwingPlanner.MAX_REACH_RATIO, 2)
                    - foot.hipY * foot.hipY);
            double scale = radius / Math.hypot(st.support.anchorX - foot.hipX, foot.hipZ);
            assertEquals(foot.hipX + (st.support.anchorX - foot.hipX) * scale, st.targetX, 1e-6);
            plan.rhythm(clip, null, 0, 1, 1, true, false, DT);
            st.support.apply(plan, foot, st, 0.5);
            assertTrue(st.support.limited);
            assertTrue(st.targetX * side >= foot.halfWidth);
            assertEquals(side * 0.01, st.support.anchorX);
            assertTrue(Math.hypot(st.targetX - foot.hipX, st.targetZ - foot.hipZ) <= radius + 1e-6);
        }
    }

    @Test
    void inheritedSupportStaysReachableWhileWaitingForAnotherLeg() {
        var foot = feet.getFirst();
        var st = gait.state(0);
        var plan = gait.plan;
        var clip = cycle(0.5f, 0.5f);
        FootGaitCoordinator.plantAt(st, foot.restX, 0, 0, 0, 0);
        plan.motion(0, 0, 0, 0, 1, 0, 0, 0);
        plan.rhythm(clip, null, 0, 1, 1, true, false, DT);
        double reach = foot.chainLength * WalkSwingPlanner.MAX_REACH_RATIO;
        double horizontal = Math.sqrt(reach * reach - foot.hipY * foot.hipY);
        for (int i = 0; i <= 120; i++) {
            foot.hipZ = 0.01 * i;
            st.support.apply(plan, foot, st, foot.hipZ);
            assertEquals(Math.max(0, foot.hipZ - horizontal), st.targetZ, 1e-6);
            assertEquals(foot.hipZ > horizontal, st.support.limited);
        }
        assertEquals(0, st.targetGroundY);
    }

    @Test
    void releaseDoesNotDragFootOverMissingTreadOrAcrossAStairEdge() {
        var stance = new Stance(0, 0.5f, 1f);
        var track = new WalkCycle.Foot("a", stance, List.of(new WalkCycle.Sample(0, -1, 0)),
                List.of(stance), 1, 1, List.of(0.2f));
        var clip = new WalkCycle(1, 1, List.of(track));
        var plan = gait.plan;
        var st = gait.state(0);
        var foot = feet.getFirst();
        st.track = track;
        st.clip = clip;
        plan.motion(0, 0, 0, 0, 1, 0, 0, 0);
        plan.rhythm(clip, null, 0, 1, 1, true, false, DT);
        FootGaitCoordinator.plantAt(st, foot.restX, 0, 0, 0, 0);
        st.endX = st.targetX;
        st.support.begin(plan, st, 0);
        st.support.apply(plan, foot, st, 0.25);
        foot.animZ = 0.1;
        st.support.apply(plan, foot, st, 0.45);
        assertFalse(st.support.limited);
        assertEquals(0, st.targetZ);
        // 踏面未换时，只有真实伸展超限才需要移动支点。
        double reach = foot.chainLength * WalkSwingPlanner.MAX_REACH_RATIO;
        foot.hipZ = Math.sqrt(reach * reach - foot.hipY * foot.hipY) + 0.05;
        for (float surface : new float[]{Float.NaN, -0.5f, 0.5f}) {
            foot.surfaceSampler = (x, z) -> z > 0 ? surface : 0;
            st.support.apply(plan, foot, st, 0.45);
            assertTrue(st.support.limited);
            assertEquals(0, st.targetZ);
            assertEquals(0, st.targetGroundY);
        }
        foot.surfaceSampler = (x, z) -> 0;
        st.support.apply(plan, foot, st, 0.45);
        assertTrue(st.support.limited);
        assertEquals(0.05, st.targetZ, 1e-6);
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
