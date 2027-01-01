package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalkCycleTest {
    private static final WalkCycle.Sample ZERO = new WalkCycle.Sample(0, 0, 0);
    private static final WalkCycle.Foot FOOT = new WalkCycle.Foot("hip", new Stance(0.75f, 0.25f, 2f),
            List.of(ZERO, ZERO, ZERO, ZERO));
    private static final WalkCycle CYCLE = new WalkCycle(1f, 2f, List.of(FOOT));

    @Test
    void playbackRateRetainsMinFloorWhileDrivingAndCoastsToZeroWhileDrifting() {
        assertEquals(0.35f, CYCLE.playbackRate(0.1, true), 1e-6f);
        assertEquals(0.35f, CYCLE.playbackRate(0.0, true), 1e-6f);
        assertEquals(Math.sqrt(0.05), CYCLE.playbackRate(0.1, false), 1e-6f);
        assertEquals(0.0f, CYCLE.playbackRate(0.0, false), 1e-6f);
        assertEquals(2.0f, CYCLE.playbackRate(10.0, false), 1e-6f);
    }

    @Test
    void sharesSpeedChangesUntilACadenceOrStrideLimitBinds() {
        for (boolean active : new boolean[]{true, false}) {
            for (double ratio : new double[]{0.01, 0.25, 0.64, 1, 1.21, 1.44, 2.25, 2.56, 3}) {
                double speed = ratio * CYCLE.naturalSpeed();
                float rate = CYCLE.playbackRate(speed, active);
                float stride = CYCLE.strideScale(speed, active);
                assertEquals(ratio, rate * stride, 1e-6);
                if (ratio >= 0.25 && ratio <= 2.25) assertEquals(Math.sqrt(ratio), rate, 1e-6);
            }
            assertEquals(0f, CYCLE.strideScale(0, active));
            assertEquals(WalkCycle.MAX_RATE, CYCLE.playbackRate(10.0, active));
            assertEquals(WalkCycle.MAX_STRIDE_SCALE, CYCLE.strideScale(10.0, active));
        }
    }

    @Test
    void matchingSpeedIsLimitedByTheShortestAvailableStrideAndFastestPlayback() {
        var shortLeg = new WalkCycle.Foot("other", FOOT.stance(), FOOT.samples(), FOOT.contacts(), 1.1f, 1f);
        var clip = new WalkCycle(1f, 2f, List.of(FOOT, shortLeg));
        assertEquals(clip.naturalSpeed() * WalkCycle.MAX_RATE * shortLeg.maxStrideScale(), clip.speedLimit());
        assertEquals(CYCLE.naturalSpeed() * WalkCycle.MAX_RATE * WalkCycle.MAX_STRIDE_SCALE, CYCLE.speedLimit());
        assertEquals(0f, new WalkCycle(1f, 2f, List.of()).speedLimit());
        assertEquals(0f, new WalkCycle(1f, Float.NaN, List.of(FOOT)).speedLimit());
    }

    @Test
    void stepTimeCountsContactGroupsEvenForPairedFeet() {
        var other = new WalkCycle.Foot("paired", FOOT.stance(), FOOT.samples());
        var third = new WalkCycle.Foot("third", new Stance(0.15f, 0.5f, 2f), FOOT.samples());
        var clip = new WalkCycle(1.2f, 2, List.of(FOOT, other, third));
        assertEquals(0.6f, clip.stepPeriod(), 1e-6);
        assertEquals(1f, CYCLE.stepPeriod(), 1e-6);
    }

    @Test
    void contactTimingAndClearanceWrapAtClipBoundary() {
        assertSame(FOOT, CYCLE.foot("hip"));
        assertNull(CYCLE.foot("absent"));
        assertEquals(1f, CYCLE.landingInterval(FOOT));
        var foot = new WalkCycle.Foot("hip", new Stance(0.25f, 0.75f, 2f), List.of(
                new WalkCycle.Sample(0, 0, 0, 0.2f), ZERO, ZERO, ZERO));
        assertEquals(0f, foot.lift(0f));
        assertEquals(0.2f, foot.lift(0.5f), 1e-6);
        assertEquals(0f, foot.lift(1f));
    }
}
