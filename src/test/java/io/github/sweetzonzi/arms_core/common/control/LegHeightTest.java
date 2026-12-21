package io.github.sweetzonzi.arms_core.common.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegHeightTest {
    private static final float EPS = 1e-5f;
    private final LegHeight height = new LegHeight();
    private final LegHeight.Contact low = new LegHeight.Contact();
    private final LegHeight.Contact high = new LegHeight.Contact();

    @Test
    void blendReversesAndReachesExactEndpoints() {
        float weight = 0f;
        for (int i = 0; i < 8; i++) weight = LegIk.blend(weight, true, 0.01f);
        for (int i = 0; i < 4; i++) weight = LegIk.blend(weight, false, 0.01f);
        assertEquals(0.2f, weight, EPS);
        for (int i = 0; i < 16; i++) weight = LegIk.blend(weight, true, 0.01f);
        assertEquals(1f, weight);
        for (int i = 0; i < 20; i++) weight = LegIk.blend(weight, false, 0.01f);
        assertEquals(0f, weight);
    }

    private float measureLow(float root, float delta, float surface, boolean extended) {
        height.begin();
        low.observe(root, delta, extended, false, 1f, surface, 0, 0, 0);
        height.add(low, 1f);
        return height.offset(1.2f);
    }

    @Test
    void lagDoesNotAccumulateAndZeroResidualKeepsTheLimit() {
        assertEquals(0f, measureLow(1.2f, -0.2f, 0f, true));
        for (int i = 0; i < 10; i++) assertEquals(-0.2f, measureLow(1.2f, -0.2f, 0, true), EPS);
        assertEquals(-0.2f, measureLow(1.17f, -0.17f, 0, true), EPS);
        assertEquals(-0.2f, measureLow(1f, 0, 0, true), EPS);
        assertEquals(0f, measureLow(1f, 0, 0.125f, false), EPS);
    }

    @Test
    void uncertainTravelDoesNotMoveRoot() {
        for (int i = 0; i < 10; i++) assertEquals(0f, measureLow(1.2f, -0.2f, 0f, false));
        assertEquals(0f, measureLow(1.2f, -0.2f, 0f, true));
        assertEquals(0f, measureLow(1.2f, 0.2f, 0f, false));
    }

    @Test
    void preferHighFootInConflictButRespectShortLegAndReleaseIndividually() {
        for (int step = 0; step < 2; step++) {
            measureLow(1.2f, -0.1f, 0f, true);
            high.observe(1.2f, 0.16f, false, true, 0.6f, 0.5f, 0, 0, 0);
            height.add(high, 0.6f);
        }
        assertEquals(0.12f, height.offset(1.2f), EPS);
        height.begin();
        high.clear();
        height.add(low, 1f);
        assertEquals(-0.1f, height.offset(1.2f), EPS);
        height.begin();
        assertEquals(0f, height.offset(1.2f));
    }
}
