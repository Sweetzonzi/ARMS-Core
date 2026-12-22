package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.joml.Vector2f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalkCycleTest {
    private static final WalkCycle.Sample ZERO = new WalkCycle.Sample(0, 0, 0);
    private static final WalkCycle.Sample TIP = new WalkCycle.Sample(0.1f, -1, -0.2f);
    private static final WalkCycle.Foot FOOT = new WalkCycle.Foot("hip", new Stance(0.75f, 0.25f, 2f),
            List.of(ZERO, ZERO, ZERO, TIP));
    private static final WalkCycle CYCLE = new WalkCycle(1f, 2f, List.of(FOOT));

    @Test
    void predictsFromPhaseEvenWhenSpeedChanges() {
        var out = new Vector2f();
        assertEquals(0.5f, CYCLE.predictLanding(FOOT, 0.5f, 0.5f, 0f, 0, 1.1f, out));
        assertEquals(-0.1f, out.x, 1e-6f);
        assertEquals(0.7f, out.y, 1e-6f);
        assertEquals(0.25f, CYCLE.predictLanding(FOOT, 0.5f, 1f, (float) Math.PI / 2, -2, 0, out));
        assertEquals(-0.7f, out.x, 1e-6f);
        assertEquals(-0.1f, out.y, 1e-6f);
    }

    @Test
    void handlesWrappedSwingAndRateLimits() {
        var foot = new WalkCycle.Foot("hip", new Stance(0.25f, 0.75f, 2f), List.of(ZERO, TIP, ZERO, ZERO));
        var cycle = new WalkCycle(1f, 2f, List.of(foot));
        var out = new Vector2f();
        assertEquals(0.25f, cycle.predictLanding(foot, 0.75f, 2f, 0f, 0, 8, out));
        assertEquals(2.2f, out.y, 1e-6f);
        assertEquals(0.25f, cycle.predictLanding(foot, 0f, 1f, 0f, 0, 2, out));
        assertEquals(0.7f, out.y, 1e-6f);
        cycle.predictLanding(foot, 0f, 0.35f, 0f, 0, 0.14f, out);
        assertEquals(0.3f, out.y, 1e-6f);
    }

    @Test
    void predictsShorterHorizontalStepOnSlopesAndStairs() {
        var out = new Vector2f();
        float pathScale = (float) Math.hypot(1.0, 1.0); // 45° 坡度，cos θ = 1 / √2
        float vz = 2f / pathScale; // 3D 沿坡速度恰等于自然速度 2 m/s，倍率保持 1.0
        assertEquals(0.25f, CYCLE.predictLanding(FOOT, 0.5f, 1f, pathScale, 0f, 0, vz, out), 1e-6f);
        assertEquals(-0.1f, out.x, 1e-6f);
        assertEquals(0.5f / pathScale + 0.2f, out.y, 1e-5f);
    }

    @Test
    void ignoresStanceAndStationaryOrInvalidSamples() {
        var out = new Vector2f(4, 5);
        for (float phase : new float[]{0, 0.125f, 0.75f, 0.875f, Float.NaN, 1f}) {
            assertTrue(Float.isNaN(CYCLE.predictLanding(FOOT, phase, 1, 0, 0, 1, out)));
        }
        assertTrue(Float.isNaN(CYCLE.predictLanding(FOOT, 0.5f, 1, 0, 0, 0, out)));
        assertEquals(new Vector2f(4, 5), out);
    }
}
