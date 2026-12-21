package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HoverControllerTest {
    @Test
    void zeroInputCancelsActualGravityAtDifferentStepLengths() {
        for (float dt : new float[] {0.01f, 0.02f, 0.05f}) {
            for (float g : new float[] {0, 3.71f, 9.81f, 22f}) {
                var delta = HoverController.impulsePerMass(new Vector3f(), 0f, 0f, 0f, false, g, dt, new Vector3f());
                assertEquals(0f, delta.x);
                assertEquals(g * dt, delta.y, 1e-6f);
                assertEquals(0f, delta.z);
            }
        }
    }

    @Test
    void diagonalAndLiftHaveIndependentAccelerationLimits() {
        var dv = HoverController.impulsePerMass(new Vector3f(), .6f, .8f, 1f, true, 10f, .01f, new Vector3f());
        assertEquals(.4, Math.hypot(dv.x, dv.z), 1e-6);
        assertEquals(.32, dv.y - .1f, 1e-6);
        assertEquals(.75, dv.x / dv.z, 1e-6);
    }

    @Test
    void releaseBrakesAnExternalPushWithoutSnappingBackToItsOrigin() {
        var v = new Vector3f(20f, 7f, -10f);
        var delta = new Vector3f();
        float y = 0f;
        for (int i = 0; i < 350; i++) {
            HoverController.impulsePerMass(v, 0f, 0f, 0f, false, 10f, .01f, delta);
            v.addLocal(delta).subtractLocal(0f, .1f, 0f);
            y += v.y * .01f;
            assertTrue(v.y >= -1e-5f && v.x >= 0 && v.z <= 0);
        }
        assertEquals(0f, v.length(), 1e-5);
        assertTrue(y > .5f);
    }
}
