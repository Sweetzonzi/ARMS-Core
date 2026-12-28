package io.github.sweetzonzi.arms_core.common.control.presentation;

import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WalkPhasesTest {
    @Test
    void quantizationWrapsAndMissingLegTracksUseTheSharedSample() {
        var data = WalkPhases.pack(null, 12.999, new float[]{.5f, 1f, Float.NaN, 2f}, 2f);
        assertArrayEquals(new byte[]{0, 64, -128, 0, 0}, data);
        for (int i = 0; i <= 2048; i++) {
            double phase = i / 2048.0;
            assertSame(data, WalkPhases.pack(data, phase + 6, new float[]{(float) phase, 0, Float.NaN, 0}, 1f));
            assertEquals(data[0], data[1]);
            assertEquals(data[0], data[3]);
            assertTrue(Math.abs(Math.IEEEremainder(data[0] / 256d - phase, 1)) <= 1d / 512);
        }
    }

    @Test
    void eachTrackInterpolatesAcrossZeroAndStopsAtThePresentedPose() {
        var sampler = new WalkPhases();
        var a = ByteImmutableList.of((byte) 252, (byte) 248, (byte) 8);
        var b = ByteImmutableList.of((byte) 4, (byte) 8, (byte) 248);
        assertTrue(sampler.sample(a, 10, 2, .025f, false));
        assertFalse(sampler.sample(b, 11, 2, .025f, false));
        assertEquals(1, sampler.shared);
        assertArrayEquals(new float[]{0, 0}, sampler.seconds);
        for (int i = 0; i < 12; i++) {
            assertFalse(sampler.sample(b, 11, 2, .025f, false));
            assertEquals(1 + 4d / 256, sampler.shared);
            assertArrayEquals(new float[]{16f / 256, 496f / 256}, sampler.seconds);
        }
    }

    @Test
    void lateTrackingSkippedPosesAndClipChangesSeekWithoutReplayingHistory() {
        var sampler = new WalkPhases();
        var a = ByteImmutableList.of((byte) 42, (byte) 195, (byte) 81, (byte) 123);
        var b = ByteImmutableList.of((byte) 90, (byte) 128, (byte) 16, (byte) 12);
        assertTrue(sampler.sample(a, 100, 1, .01f, false));
        assertTrue(sampler.sample(b, 105, 1, .01f, false));
        assertEquals(90d / 256, sampler.shared);
        assertEquals(.5f, sampler.seconds[0]);
        assertTrue(sampler.sample(a, 106, 2, .01f, true));
        assertEquals(390f / 256, sampler.seconds[0]);
        assertTrue(sampler.sample(b, 0, 2, .01f, false));
        assertEquals(1, sampler.seconds[0]);
    }
}
