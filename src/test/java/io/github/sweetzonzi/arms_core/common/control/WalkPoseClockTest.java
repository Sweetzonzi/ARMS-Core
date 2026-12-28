package io.github.sweetzonzi.arms_core.common.control;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalkPoseClockTest {
    private final WalkPoseClock pose = new WalkPoseClock();
    private final WalkCycle.EventGroup a = new WalkCycle.EventGroup(false, 0f, List.of());
    private final WalkCycle.EventGroup b = new WalkCycle.EventGroup(false, 0.5f, List.of());

    private void start(double clock) {
        pose.begin(clock, 4, true);
        pose.finish(clock, 1f, 0.01f, 1f);
    }

    @Test
    void voteOncePerSynchronousGroupEvenAcrossTheSeam() {
        start(0.99);
        pose.begin(1, 4, false);
        for (int i = 0; i < 3; i++) pose.vote(a, 0.99f, 0f);
        pose.vote(b, 0.01f, 0f);
        pose.finish(1, 1, 0.01f, 1);
        assertEquals(2, pose.count());
        assertEquals(Math.cos(Math.TAU * 0.01), pose.coherence(), 1e-6);
        assertEquals(1, pose.phase(), 1e-6);
    }

    @Test
    void dueGroupCannotSpendTheCorrectionTimeOfOtherGroups() {
        start(0);
        pose.begin(0.01, 4, false);
        for (int i = 0; i < 3; i++) pose.vote(a, 0.06f, 0f);
        pose.vote(b, 0.06f, 0.18f);
        pose.finish(0.01, 1f, 0.01f, 1f);
        assertEquals(0.015, pose.phase(), 1e-6);
    }

    @Test
    void opposingOrAbsentGroupsPreserveUnwrappedPrediction() {
        start(4.98);
        for (int i = 1; i < 250; i++) {
            double clock = 4.98 + 0.01 * i;
            pose.begin(clock, 4, false);
            pose.vote(a, Float.NaN, 0f);
            pose.vote(null, 0.4f, 0f);
            pose.vote(b, 0.3f, Float.POSITIVE_INFINITY);
            if (i % 2 == 0) {
                pose.vote(a, 0.125f, 0f);
                pose.vote(b, 0.625f, 0f);
            }
            pose.finish(clock, 1f, 0.01f, 1f);
            assertEquals(clock, pose.phase(), 1e-6);
            assertEquals(1f, pose.rate(), 1e-5);
            assertEquals(0, pose.coherence(), 1e-6);
        }
    }

    @Test
    void confidentContactCorrectsUntilTheEventAndCannotRewindOrSkipACycle() {
        start(0);
        pose.begin(0.01, 1, false);
        pose.vote(a, 0.06f, 0.09f);
        pose.finish(0.01, 1f, 0.01f, 1f);
        assertEquals(0.015, pose.phase(), 1e-6);
        pose.begin(0.02, 1, false);
        pose.vote(a, 0.9f, 0f);
        pose.finish(0.02, 1f, 0.01f, 1f);
        assertEquals(0.015, pose.phase(), 1e-6);
        pose.begin(0.03, 1, false);
        pose.vote(a, 0.34f, 0f);
        pose.finish(0.03, 1f, 0.01f, 1f);
        assertEquals(0.015 + 0.01 * WalkCycle.MAX_RATE, pose.phase(), 1e-6);
        start(0.67);
        assertEquals(0.67, pose.phase());
        assertEquals(0, pose.count());
    }
}
