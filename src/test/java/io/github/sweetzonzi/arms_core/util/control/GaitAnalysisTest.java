package io.github.sweetzonzi.arms_core.util.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GaitAnalysisTest {
    private static final float[] ALONG = {0, -1, -2, -1, 0, 1, 2, 1};

    @Test
    void onlyUniformRetractionMatchesTheFullGroundTravel() {
        assertEquals(3, GaitAnalysis.matchedTravel(new float[]{1, 0, 3, 2}, new float[4], 2, 3));
        assertEquals(1, GaitAnalysis.matchedTravel(new float[]{3, 3, 0, 0}, new float[4], 0, 3));
        assertEquals(2, GaitAnalysis.matchedTravel(new float[]{3, 2, 4, 0}, new float[4], 0, 3));
        assertEquals(0, GaitAnalysis.matchedTravel(new float[]{1, 2}, new float[2], 0, 1));
    }

    @Test
    void equalHorizontalMotionRetainsLessLockWhenTheSoleIsAlreadyRising() {
        float[] along = {1, 0, 3, 2};
        assertEquals(2, GaitAnalysis.matchedTravel(along, new float[]{-1, 0, 0, -1}, 2, 3));
        assertEquals(3, GaitAnalysis.matchedTravel(along, new float[]{-1, -1, -1, -1}, 2, 3));
    }

    @Test
    void joinsAcrossZeroAndMeasuresElapsedIntervals() {
        var stance = GaitAnalysis.findStance(ALONG, new float[8], 2f);
        assertNotNull(stance);
        assertEquals(7f / 8, stance.landingPhase());
        assertEquals(1f / 8, stance.liftOffPhase());
        assertEquals(0.25f, stance.fraction());
        assertEquals(4f, stance.naturalSpeed());
    }

    @Test
    void longerLowRetractionWinsOverShorterOneAndForwardSwing() {
        float[] along = {0, -1, -2, -1, 0, 1, 2, 1, 0, -1, -2, -1, 0, 1, 2, 1};
        float[] height = new float[16];
        height[0] = 0.01f;
        height[1] = 0.011f;
        var stance = GaitAnalysis.findStance(along, height, 2f);
        assertNotNull(stance);
        assertEquals(7f / 16, stance.landingPhase());
        assertEquals(9f / 16, stance.liftOffPhase());
        assertEquals(8f, stance.naturalSpeed());
    }

    @Test
    void raisedFootIsExcludedEvenWhileRetracting() {
        float[] soleClearance = new float[8];
        soleClearance[7] = 0.011f;
        soleClearance[0] = 0.010f;
        var stance = GaitAnalysis.findStance(ALONG, soleClearance, 2f);
        assertNotNull(stance);
        assertEquals(0f, stance.landingPhase());
        assertEquals(1f / 8, stance.liftOffPhase());
    }

    @Test
    void speedFollowsScaleAndInversePeriod() {
        var smaller = ALONG.clone();
        for (int i = 0; i < smaller.length; i++) smaller[i] *= 0.7f;
        var stance = GaitAnalysis.findStance(smaller, new float[8], 4f);
        assertNotNull(stance);
        assertEquals(1.4f, stance.naturalSpeed(), 1e-6f);
    }

    @Test
    void stanceProgressHandlesNormalWrappedAndSwingPhases() {
        var wrapped = new GaitAnalysis.Stance(0.75f, 0.25f, 2f);
        assertEquals(0f, wrapped.progress(0.75f), 1e-6f);
        assertEquals(0.5f, wrapped.progress(0f), 1e-6f);
        assertEquals(1f, wrapped.progress(0.25f), 1e-6f);
        assertTrue(Float.isNaN(wrapped.progress(0.5f)));
        assertTrue(Float.isNaN(wrapped.progress(-0.1f)));
        assertTrue(Float.isNaN(wrapped.progress(1f)));

        var normal = new GaitAnalysis.Stance(0.2f, 0.6f, 3f);
        assertEquals(0.5f, normal.progress(0.4f), 1e-6f);
        assertTrue(Float.isNaN(normal.progress(0.1f)));
        assertTrue(Float.isNaN(normal.progress(0.8f)));

        assertEquals(0f, wrapped.swingProgress(0.25f), 1e-6f);
        assertEquals(0.5f, wrapped.swingProgress(0.50f), 1e-6f);
        assertEquals(1f, wrapped.swingProgress(0.75f), 1e-6f);
        assertTrue(Float.isNaN(wrapped.swingProgress(0f)));

        assertEquals(0f, normal.swingProgress(0.6f), 1e-6f);
        assertEquals(0.5f, normal.swingProgress(0.9f), 1e-6f);
        assertEquals(1f, normal.swingProgress(0.2f), 1e-6f);
        assertTrue(Float.isNaN(normal.swingProgress(0.4f)));
    }

    @Test
    void rejectsStillPoseIsolatedContactAndMalformedInputs() {
        assertNull(GaitAnalysis.findStance(new float[8], new float[8], 1f));
        assertNull(GaitAnalysis.findStance(ALONG, new float[]{0, 1, 0, 0, 0, 0, 0, 1}, 1f));
        assertNull(GaitAnalysis.findStance(ALONG, new float[7], 1f));
        assertNull(GaitAnalysis.findStance(ALONG, new float[8], 0f));
        var heights = new float[8];
        heights[4] = Float.NaN;
        assertNull(GaitAnalysis.findStance(ALONG, heights, 1f));
    }

    @Test
    void sameRetractionAcrossSmallClearanceGapIsOneStep() {
        float[] along = {5, 4, 3, 2, 1, 0, -1, -2, -3, 0, 3};
        float[] clearance = new float[along.length];
        clearance[4] = .017f;
        assertEquals(1, GaitAnalysis.findStances(along, clearance, 1f).size());
        clearance[4] = .05f;
        assertEquals(2, GaitAnalysis.findStances(along, clearance, 1f).size());
    }
}
