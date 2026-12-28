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
        assertEquals(0.05f, CYCLE.playbackRate(0.1, false), 1e-6f);
        assertEquals(0.0f, CYCLE.playbackRate(0.0, false), 1e-6f);
        assertEquals(2.0f, CYCLE.playbackRate(10.0, false), 1e-6f);
    }

    @Test
    void strideScalePreservesCruisingShrinksOnLowSpeedAndDriftAndSharesOverspeedWithCadence() {
        // 主动常规速度段 [0.35, 1.25] * 2.0 m/s 保持 1.0 原片步幅
        assertEquals(1.0f, CYCLE.strideScale(0.7, true), 1e-6f);
        assertEquals(1.0f, CYCLE.strideScale(2.0, true), 1e-6f);
        assertEquals(1.0f, CYCLE.strideScale(2.5, true), 1e-6f);
        // 主动低速/顶墙：walkRate(0.35) * strideScale == speed / naturalSpeed
        assertEquals(0.5f, CYCLE.strideScale(0.35, true), 1e-6f);
        assertEquals(0.0f, CYCLE.strideScale(0.0, true), 1e-6f);
        // 超速区间（> 1.25x）：步频与步幅按 √excess 共同分担，且乘积保持等于 speed / naturalSpeed 直到 3.0x
        for (double speed : new double[]{3.0, 4.0, 5.0, 6.0}) {
            float rate = CYCLE.playbackRate(speed, true);
            float stride = CYCLE.strideScale(speed, true);
            assertEquals((float) (speed / 2.0), rate * stride, 1e-4f, "rate*stride 应匹配真实速度比 speed=" + speed);
        }
        assertTrue(CYCLE.playbackRate(4.0, true) < 1.65f, "2x 自然速度时步频应由步幅分担而显著低于 2.0x");
        assertEquals(WalkCycle.MAX_RATE, CYCLE.playbackRate(6.0, true), 1e-6f);
        assertEquals(WalkCycle.MAX_STRIDE_SCALE, CYCLE.strideScale(6.0, true), 1e-6f);
        assertEquals(WalkCycle.MAX_STRIDE_SCALE, CYCLE.strideScale(10.0, true), 1e-6f);
        // DRIFT 减速：低于 0.75 * naturalSpeed 平滑收缩向 0
        assertEquals(1.0f, CYCLE.strideScale(1.5, false), 1e-6f);
        assertEquals(0.5f, CYCLE.strideScale(0.75, false), 1e-6f);
        assertEquals(0.0f, CYCLE.strideScale(0.0, false), 1e-6f);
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
