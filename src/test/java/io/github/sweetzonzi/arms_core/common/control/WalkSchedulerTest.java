package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;
import static org.junit.jupiter.api.Assertions.*;

class WalkSchedulerTest {
    private static final float DT = 0.01f;
    private final FootGaitCoordinator gait = new FootGaitCoordinator();
    private final ArrayList<FootInput> legs = new ArrayList<>();

    private WalkCycle clip(float stance, float... landings) {
        var tracks = new ArrayList<WalkCycle.Foot>();
        legs.clear();
        for (int i = 0; i < landings.length; i++) {
            var in = new FootInput();
            in.available = in.hasRestOffset = true;
            in.hip = "socket" + i;
            in.chainLength = 2f;
            in.hipY = 1.25f;
            in.restOffsetX = (i - (landings.length - 1) * 0.5f) * 0.15f;
            in.surfaceSampler = (x, z) -> 0f;
            legs.add(in);
            tracks.add(new WalkCycle.Foot(in.hip,
                    new Stance(landings[i], WalkCycle.wrap(landings[i] + stance), 1f), List.of()));
        }
        return new WalkCycle(1f, 1f, tracks);
    }

    private void move(WalkCycle clip, float t, float vx) {
        for (var leg : legs) {
            leg.hipX = leg.animX = leg.restX = vx * t - leg.restOffsetX;
            leg.hipZ = leg.animZ = leg.restZ = t;
        }
        gait.plan.motion(vx * t, t, 0, vx, 1, 0, 0, 0);
        gait.plan.rhythm(clip, null, Float.NaN, 1, 1, true, false, DT);
        gait.prepare(legs, DT);
        gait.advance(legs, DT, 0f);
    }

    @Test
    void absentTreadDoesNotBlockTheOnlyWalkingLegAndRecoveryWaitsForGround() {
        for (int missing : new int[]{0, 1}) {
            gait.clear();
            var clip = clip(.55f, .2f, .7f);
            var free = legs.get(missing);
            var planted = gait.state(1 - missing);
            var suspended = gait.state(missing);
            free.surfaceSampler = (x, z) -> z <= .2 ? 0f : Float.NaN;
            long first = 0;
            for (int i = 0; i <= 600; i++) {
                free.missingTread = i > 20;
                move(clip, i * DT, 0);
                if (i == 300) first = planted.sequence;
                if (i >= 300) {
                    assertEquals(Mode.INACTIVE, suspended.mode, "旧落点已在腿长之外");
                    assertNotEquals(WalkScheduler.Reason.SUPPORT, gait.scheduler.slot(1 - missing).reason);
                }
            }
            assertTrue(planted.sequence > first, "有踏面的腿必须能继续换步");
            free.surfaceSampler = (x, z) -> 0f;
            free.missingTread = false;
            move(clip, 6.01f, 0);
            assertEquals(Mode.SWINGING, suspended.mode);
            assertEquals(WalkScheduler.Reason.RECOVER, gait.scheduler.slot(missing).reason);
            for (int i = 602; i <= 750 && suspended.mode == Mode.SWINGING; i++) move(clip, i * DT, 0);
            assertEquals(Mode.PLANTED, suspended.mode);
            assertTrue(suspended.targetZ > 6);
        }
    }

    @Test
    void mirrorOpeningFollowsIntentEvenWhenBindingsArePermuted() {
        for (float vx : new float[]{-1f, 1f}) {
            for (boolean reverse : new boolean[]{true, false}) {
                gait.clear();
                var clip = clip(0.55f, 0.20f, 0.70f);
                if (reverse) Collections.reverse(legs);
                move(clip, 0f, vx);
                for (int i = 0; i < legs.size(); i++) {
                    boolean opens = legs.get(i).restOffsetX * vx < 0;
                    assertEquals(opens ? Mode.SWINGING : Mode.PLANTED, gait.state(i).mode);
                    assertEquals(opens ? 1 : 0, gait.state(i).sequence);
                }
            }
        }
    }

    @Test
    void lateralStartShortensTheFirstStepBeforeGivingUpTheLeadingSide() {
        for (int sign : new int[]{-1, 1}) {
            for (boolean reverse : new boolean[]{true, false}) {
                for (boolean exhausted : new boolean[]{false, true}) {
                    gait.clear();
                    var clip = clip(.55f, .2f, .7f);
                    if (reverse) Collections.reverse(legs);
                    int leading = legs.getFirst().restOffsetX * sign < 0 ? 0 : 1;
                    for (int i = 0; i < legs.size(); i++) {
                        var foot = legs.get(i);
                        foot.hipY = foot.chainLength;
                        foot.hipX = foot.restX = -foot.restOffsetX;
                        var st = gait.state(i);
                        st.mode = Mode.PLANTED;
                        st.plantedYaw = 0;
                        st.targetX = foot.hipX - sign * (i == leading ? 0 : exhausted ? .30 : .08);
                        st.targetZ = st.targetTipY = 0;
                    }
                    gait.plan.motion(0, 0, 0, sign, 0, 0, 0, 0);
                    gait.plan.rhythm(clip, null, Float.NaN, 1, 1, true, false, DT);
                    gait.prepare(legs, DT);
                    var candidate = gait.scheduler.slot(leading);
                    var other = gait.scheduler.slot(1 - leading);
                    assertTrue(candidate.openingHold < other.openingHold);
                    assertTrue(other.openingHold < other.openingTime);
                    assertEquals(exhausted, candidate.openingHold < candidate.openingMinimum);
                    assertEquals(!exhausted, candidate.selected);
                    assertEquals(exhausted, other.selected);
                    var selected = exhausted ? other : candidate;
                    assertEquals(selected.openingHold, gait.plan.seconds(selected.gap), 1e-5);
                }
            }
        }
    }

    @Test
    void authoredGroupsLaunchTogetherAndRemainDistinctAcrossCycles() {
        for (float[] landings : List.of(new float[]{0, 0.5f, 0.5f, 0},
                new float[]{0.5f, 0, 0.5f, 0, 0.5f, 0})) {
            gait.clear();
            var clip = clip(0.6f, landings);
            for (int i = 0; i < 260; i++) {
                move(clip, i * DT, 0f);
                int swinging = 0;
                for (int j = 0; j < legs.size(); j++) {
                    int leader = landings[j] == landings[0] ? 0 : 1;
                    assertEquals(gait.state(leader).mode, gait.state(j).mode);
                    assertEquals(gait.state(leader).sequence, gait.state(j).sequence);
                    if (gait.state(j).mode == Mode.SWINGING) swinging++;
                }
                assertTrue(swinging == 0 || swinging == landings.length / 2);
                if (i == 0) {
                    var marks = WalkFootprint.capture(gait, legs);
                    assertEquals(2 * legs.size(), marks.stream().filter(m -> m.kind() == WalkFootprint.Kind.FORECAST).count());
                    assertEquals(marks, WalkFootprint.capture(gait, legs));
                }
            }
            assertTrue(gait.state(0).sequence >= 5);
            assertTrue(gait.state(1).sequence >= 5);
        }
    }

    @Test
    void changingOneFootsLockTravelPreservesBothTripodsAndSharedSampling() {
        var original = clip(0.6f, 0, 0.5f, 0, 0.5f, 0, 0.5f);
        var tracks = new ArrayList<WalkCycle.Foot>();
        for (int i = 0; i < legs.size(); i++) {
            var src = original.feet().get(i);
            var sample = new WalkCycle.Sample(legs.get(i).restOffsetX, -1.25f, 0f);
            tracks.add(new WalkCycle.Foot(src.hip(), src.stance(), List.of(sample, sample, sample, sample),
                    src.contacts(), 1, 2, List.of(i == 0 ? 0.2f : 0.5f)));
        }
        var clip = new WalkCycle(1, 1, tracks);
        int shortLocks = 0, longLocks = 0;
        for (int tick = 0; tick < 300; tick++) {
            move(clip, tick * DT, 0);
            var a = gait.state(0);
            var b = gait.state(2);
            assertEquals(a.mode, b.mode);
            assertEquals(a.sequence, b.sequence);
            assertEquals(gait.scheduler.samples()[0], gait.scheduler.samples()[2]);
            assertEquals(1, gait.plan.rate());
            assertTrue(a.mode == Mode.PLANTED || gait.state(1).mode == Mode.PLANTED);
            if (tick < 100 || a.mode != Mode.PLANTED) continue;
            if (a.support.weight == 1) shortLocks++;
            if (b.support.weight == 1) longLocks++;
        }
        assertTrue(shortLocks > 0);
        assertTrue(shortLocks < longLocks);
    }

    @Test
    void threeAndFourBeatWalkRetainsOverlappingSwingsAndSupport() {
        for (float[] phases : List.of(new float[]{0f, 0.34f, 0.68f}, new float[]{0f, 0.25f, 0.5f, 0.75f})) {
            gait.clear();
            var clip = clip(0.60f, phases);
            int peak = 0;
            for (int step = 0; step < 300; step++) {
                move(clip, step * DT, 0f);
                int swinging = 0;
                for (int i = 0; i < phases.length; i++) {
                    if (gait.state(i).mode == Mode.SWINGING) swinging++;
                }
                assertTrue(swinging < phases.length);
                peak = Math.max(peak, swinging);
            }
            assertEquals(2, peak);
            for (int i = 0; i < phases.length; i++) assertTrue(gait.state(i).sequence >= 6);
        }
    }

    @Test
    void missingAndRejectedMembersDoNotBlockTheirGroupOrConsumeTheirWindow() {
        var clip = clip(0.6f, 0f, 0.5f, 0f, 0.5f, 0f, 0.5f);
        legs.get(2).available = false;
        legs.get(4).landingSampler = (x, z, dt, yaw) -> Float.NaN;
        move(clip, 0f, 0f);
        assertEquals(Mode.SWINGING, gait.state(0).mode);
        assertEquals(Mode.INACTIVE, gait.state(2).mode);
        assertEquals(Mode.PLANTED, gait.state(4).mode);
        assertEquals(WalkScheduler.Reason.NO_SURFACE, gait.scheduler.slot(4).reason);
        assertEquals(0, gait.state(4).sequence);
        legs.get(4).landingSampler = null;
        move(clip, DT, 0f);
        assertEquals(Mode.SWINGING, gait.state(4).mode);
        assertEquals(1, gait.state(0).sequence);
        assertEquals(2, gait.state(4).sequence);
    }

    @Test
    void asymmetricWindowsAreVisitedTwicePerCycleAndPreviewMatchesOrder() {
        clip(0.5f, 0, 0.5f);
        var a = new Stance(0.1f, 0.33f, 1f);
        var b = new Stance(0.52f, 0.79f, 1f);
        var c = new Stance(0.32f, 0.54f, 1f);
        var d = new Stance(0.77f, 0.12f, 1f);
        var clip = new WalkCycle(1f, 1f, List.of(
                new WalkCycle.Foot("socket0", b, List.of(), List.of(a, b)),
                new WalkCycle.Foot("socket1", d, List.of(), List.of(c, d))));
        var actual = new ArrayList<Integer>();
        var windows = new ArrayList<Integer>();
        var expected = new ArrayList<Integer>();
        long last = 0;
        for (int step = 0; step < 230; step++) {
            move(clip, step * DT, 0);
            if (step == 0) {
                for (var mark : WalkFootprint.capture(gait, legs)) {
                    if (mark.kind() != WalkFootprint.Kind.SUPPORT) expected.add(mark.leg());
                }
            }
            for (int i = 0; i < legs.size(); i++) {
                var st = gait.state(i);
                if (st.sequence > last) {
                    actual.add(i);
                    if (i == 0) windows.add(st.window);
                    last = st.sequence;
                }
            }
        }
        assertEquals(5, expected.size());
        assertEquals(expected, actual.subList(0, expected.size()));
        assertTrue(windows.size() >= 4);
        assertEquals(List.of(0, 1, 0, 1), windows.subList(0, 4));
    }

    @Test
    void anEarlyReleaseRetimesJustThatLegAndReturnsToTheSupportClock() {
        var cycle = clip(0.7f, 0.2f, 0.7f);
        move(cycle, 0f, 0f);
        for (int i = 1; i < 35; i++) move(cycle, i * DT, 0);
        assertEquals(Mode.PLANTED, gait.state(1).mode);
        gait.state(1).targetZ = -1.3;
        move(cycle, 0.35f, 0);
        assertEquals(WalkScheduler.Reason.LIMIT, gait.scheduler.slot(1).reason);
        assertEquals(Mode.SWINGING, gait.state(1).mode);
        float previous = gait.scheduler.samples()[1];
        boolean independent = false;
        for (int tick = 36; tick <= 90; tick++) {
            move(cycle, tick * DT, 0);
            float local = gait.scheduler.samples()[1];
            double diff = Math.IEEEremainder(local - previous, 1.0);
            assertTrue(diff >= -1e-5 && diff < 0.04, "tick " + tick + " jump " + diff);
            independent |= Math.abs(Math.IEEEremainder(local - gait.plan.phase(), 1.0)) > 0.04;
            previous = local;
        }
        assertTrue(independent);
    }

    @Test
    void earlyReleaseInFlightKeepsDistinctTouchdownsAndSynchronousPartners() {
        // 两组在一圈中各落地一次。每次第一组刚锁定就触发扭转限位，放开支点时另一组仍在摆动。
        for (float[] landings : List.of(new float[]{0f, 0.5f}, new float[]{0f, 0.5f, 0.5f, 0f})) {
            gait.clear();
            var tracks = new ArrayList<WalkCycle.Foot>();
            var high = new WalkCycle.Sample(0, 0.1f, 0);
            var low = new WalkCycle.Sample(0, 0, 0);
            for (var foot : clip(0.2f, landings).feet()) {
                tracks.add(new WalkCycle.Foot(foot.hip(), foot.stance(), foot.stance().landingPhase() == 0f
                        ? List.of(low, high, high, high) : List.of(high, high, low, high)));
            }
            var run = new WalkCycle(1f, 1f, tracks);
            int last = -1, landingsSeen = 0, releases = 0;
            for (int i = 0; i < 450; i++) {
                for (int j = 0; j < legs.size(); j++) {
                    var leg = legs.get(j);
                    leg.hipX = leg.animX = leg.restX = -leg.restOffsetX;
                    leg.hipZ = leg.animZ = leg.restZ = i * DT;
                    var st = gait.state(j);
                    if (landings[j] == 0f && st.sequence > 0 && st.mode == Mode.PLANTED) {
                        st.plantedYaw = 2f * STEP_TRIGGER_YAW;
                    }
                }
                gait.plan.motion(0, i * DT, 0, 0, 1, 0, 0, 0);
                gait.plan.rhythm(run, null, Float.NaN, 1, 1, true, true, DT);
                boolean a = gait.state(0).mode == Mode.SWINGING, b = gait.state(1).mode == Mode.SWINGING;
                gait.prepare(legs, DT);
                gait.advance(legs, DT, 0f);
                if (gait.scheduler.slot(0).reason == WalkScheduler.Reason.LIMIT) {
                    assertEquals(Mode.SWINGING, gait.state(0).mode);
                    releases++;
                }
                for (int j = 2; j < legs.size(); j++) {
                    var leader = gait.state(landings[j] == 0f ? 0 : 1);
                    assertEquals(leader.mode, gait.state(j).mode);
                    assertEquals(leader.sequence, gait.state(j).sequence);
                }
                if (a && gait.state(0).mode == Mode.PLANTED || b && gait.state(1).mode == Mode.PLANTED) {
                    if (last >= 0) assertEquals(0.5f, (i - last) * DT, 2f * DT, "touchdown at " + i);
                    last = i;
                    landingsSeen++;
                }
            }
            assertTrue(landingsSeen >= 8);
            assertTrue(releases >= 3);
        }
    }

    @Test
    void gapInContactWindowsNeedsSoleHeightEvidence() {
        var low = new WalkCycle.Sample(0, 0, 0);
        var high = new WalkCycle.Sample(0, 0.1f, 0);
        var a = new WalkCycle.Foot("a", new Stance(0, 0.2f, 1), List.of(low, high, high, high));
        var b = new WalkCycle.Foot("b", new Stance(0.5f, 0.7f, 1), List.of(high, low, low, low));
        var c = new WalkCycle.Foot("b", b.stance(), List.of(high, high, low, high));
        assertFalse(new WalkCycle(1, 1, List.of(a, b)).hasFlightWindow());
        assertTrue(new WalkCycle(1, 1, List.of(a, c)).hasFlightWindow());
    }

    @Test
    void waitingForSupportDoesNotAllowUnprovenFlight() {
        var cycle = clip(0.45f, 0, 0, 0);
        for (int tick = 0; tick < 200; tick++) {
            move(cycle, tick * DT, 0f);
            assertTrue(gait.state(0).mode == Mode.PLANTED || gait.state(1).mode == Mode.PLANTED
                    || gait.state(2).mode == Mode.PLANTED);
        }
    }

    @Test
    void transferMapsSameSwingToEachNewLandingWithoutTriggeringAnotherStep() {
        var walk = clip(0.60f, 0f, 0.50f);
        var run = clip(0.72f, 0.28f, 0.78f);
        var sprint = clip(0.55f, 0.45f, 0.95f);
        for (int i = 0; i <= 12; i++) move(walk, i * DT, 0);
        int first = gait.state(0).mode == Mode.SWINGING ? 0 : 1;
        var st = gait.state(first);
        long sequence = st.sequence;
        assertTrue(sequence > 0 && st.progress > 0f && st.progress < 1f);
        for (int i = 13; i <= 14; i++) {
            var target = i == 13 ? run : sprint;
            var track = target.feet().get(first);
            move(target, i * DT, 0);
            assertEquals(Mode.SWINGING, st.mode);
            assertEquals(sequence, st.sequence);
            var in = legs.get(first);
            float end = track.contacts().getFirst().landingPhase();
            float span = gait.plan.swingSpan(track, 0);
            assertEquals(WalkCycle.wrap(end - span * (1f - st.progress)), gait.scheduler.samples()[first], 1e-5);
            assertEquals(1, gait.scheduler.pose.count());
        }
        int contacts = 0;
        for (int i = 15; i < 75; i++) {
            move(sprint, i * DT, 0);
            if (st.contact == sequence) {
                contacts++;
                assertEquals(Mode.PLANTED, st.mode);
                assertEquals(sprint.feet().get(first).stance().landingPhase(), gait.scheduler.samples()[first], 1e-5);
            }
        }
        assertEquals(1, contacts);
    }

    @Test
    void runPoseHandoffCarriesTheOriginalProgressThroughAnotherSwitch() {
        var run = clip(0.60f, 0f, 0.5f);
        var a = clip(0.65f, 0.28f, 0.78f);
        var b = clip(0.72f, 0.76f, 0.26f);
        for (int i = 0; i <= 14; i++) move(run, i * DT, 0);
        int first = gait.state(0).mode == Mode.SWINGING ? 0 : 1;
        var st = gait.state(first);
        float fraction = 1f - st.progress;
        assertTrue(fraction > 0f && fraction < 1f);
        st.contactBlend = 0.25f;
        for (int i = 15; i <= 16; i++) {
            var target = i == 15 ? a : b;
            move(target, i * DT, 0);
            assertNull(st.track);
            assertTrue(st.progress > 0f && st.progress < 0.1f);
            var foot = target.feet().get(first);
            float span = gait.plan.swingSpan(foot, 0);
            float end = foot.contacts().getFirst().landingPhase();
            assertEquals(WalkCycle.wrap(end - fraction * (1f - st.progress) * span),
                    gait.scheduler.samples()[first], 1e-5);
        }
    }

    @Test
    void absentFootReleasesLocalTimeAndCannotVoteForTheBody() {
        var walk = clip(0.6f, 0, 0.5f);
        for (int i = 0; i < 5; i++) move(walk, i * DT, 0);
        assertEquals(1, gait.scheduler.pose.count());
        int first = gait.state(0).mode == Mode.SWINGING ? 0 : 1;
        legs.get(first).available = false;
        move(walk, 0.05f, 0);
        assertEquals(0, gait.scheduler.pose.count());
        assertTrue(Float.isNaN(gait.scheduler.samples()[first]));
        assertEquals(0, gait.state(first).contact);
    }
}
