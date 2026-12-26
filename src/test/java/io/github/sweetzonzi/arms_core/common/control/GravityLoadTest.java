package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GravityLoadTest {
    @Test
    void shoulderCarriesForearmAndPayloadAtLargeWorldCoordinates() {
        double x = 10_000_000;
        var upper = load(x + .25, 0, -20);
        var lower = load(x + .75, 0, -10);
        var payload = load(x + 1, 0, -4);
        lower.include(payload);
        upper.include(lower);
        lower.atPivotB(lower.center, new Vector3f(-.25f, 0, 0), true);
        upper.atPivotB(upper.center, new Vector3f(-.25f, 0, 0), true);

        assertVector(0, 14, 0, lower.force);
        assertVector(0, 0, 4.5f, lower.torque);
        assertVector(0, 34, 0, upper.force);
        assertVector(0, 0, 16.5f, upper.torque);
    }

    @Test
    void reversedJointDeliversReactionAtActualBPivot() {
        var a = load(1, 0, -8);
        a.atPivotB(new Vec3d(), new Vector3f(.25f, 0, 0), false);
        assertVector(0, -8, 0, a.force);
        assertVector(0, 0, -6, a.torque);
    }

    @Test
    void branchesUseIndividualGravityAndForgetDetachedMassOnNextStep() {
        var parent = load(0, 0, 0);
        var left = load(-1, 0, -5);
        var right = load(1, 2, 0);
        right.weight.set(0, 0, -3);
        right.reset();
        parent.include(left);
        parent.include(right);
        assertVector(0, 5, 3, parent.force);
        assertVector(6, -3, -5, parent.torque);

        parent.reset();
        parent.include(left);
        assertVector(0, 5, 0, parent.force);
        assertVector(0, 0, -5, parent.torque);
    }

    private static GravityLoad load(double x, double y, float weightY) {
        var load = new GravityLoad();
        load.center.set(x, y, 0);
        load.weight.set(0, weightY, 0);
        load.reset();
        return load;
    }

    private static void assertVector(float x, float y, float z, Vector3f actual) {
        assertEquals(0f, new Vector3f(x, y, z).distance(actual), 1e-6f);
    }
}
