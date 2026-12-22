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

    @Test
    void alignsStandingBaselineWhenAllFeetRestAboveOrBelowTransitionSurface() {
        // 楼梯上沿站定：过渡参考面停在 1.86，但双脚都在 2.00 上踏面，应抬升骨盆 +0.14 使双腿站直。
        height.begin();
        low.clear();
        high.clear();
        low.observe(3.128f, 0f, false, false, 0.65f, 2.075f, 0, 0, 0);
        high.observe(3.128f, 0f, false, false, 0.65f, 2.075f, 0, 0, 0);
        height.add(low, 0.65f, 2.00f);
        height.add(high, 0.65f, 2.00f);
        assertEquals(0.14f, height.offset(1.86f, 1.268f), EPS);

        // 即使停得更靠近棱边（差 0.22 m > 0.2 * 0.65），回归双脚共同踏面基准也不受 20% 蹲伏限幅截断。
        assertEquals(0.22f, height.offset(1.78f, 1.268f), EPS);

        // 楼梯下沿站定：过渡参考面在 1.64，双脚都在 1.50 下踏面，应降低骨盆 -0.14 避免双脚悬空。
        height.begin();
        height.add(low, 0.65f, 1.50f);
        height.add(high, 0.65f, 1.50f);
        assertEquals(-0.14f, height.offset(1.64f, 1.268f), EPS);

        // 跨阶高低脚站定：一脚 2.00、一脚 1.50，过渡面 1.75 位于两脚区间内，不强行平移基准。
        height.begin();
        height.add(low, 0.65f, 1.50f);
        height.add(high, 0.65f, 2.00f);
        assertEquals(0f, height.offset(1.75f, 1.268f), EPS);
    }
}
