package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FootContactGeometryTest {
    @Test
    void neutralBoxAndBallHaveSameFloor() {
        for (int side : new int[]{-1, 1}) {
            var vertices = new Vector3f[8];
            for (int i = 0; i < 8; i++) vertices[i] = new Vector3f(
                    side * 2.215f + ((i & 1) == 0 ? -1.725f : 1.725f),
                    (i & 2) == 0 ? .02f : 4.04f,
                    -1.05f + ((i & 4) == 0 ? -3.31f : 3.31f));
            var box = new LocomotionAssembly.SupportShape(vertices, 0f);
            var rest = new Matrix4f();
            var ball = box.inscribedBall(rest);
            assertEquals(1.725f, ball.radius(), 1e-5f);
            assertEquals(2.215f * side, ball.points()[0].x, 1e-5f);
            assertEquals(1.745f, ball.points()[0].y, 1e-5f);
            assertEquals(-1.05f, ball.points()[0].z, 1e-5f);
            assertEquals(box.lowestY(rest), ball.lowestY(rest), 1e-5f);
            assertNull(ball.wheelAxis());
        }
    }

    @Test
    void groundFrameCarriesNormalAndProjectedHeading() {
        var up = new org.joml.Vector3f(1, 2, 3).normalize();
        var q = new Quaternionf();
        var tangent = new org.joml.Vector3f();
        LegIk.groundFrame(q, up, .8f, tangent);
        assertTrue(q.transform(new org.joml.Vector3f(0,1,0)).distance(up) < 1e-5f);
        assertTrue(q.transform(new org.joml.Vector3f(0,0,-1)).distance(tangent.normalize()) < 1e-5f);
    }

    @Test
    void sameTargetHasDifferentAnkleReachAfterTurning() {
        var leg = new FootGaitCoordinator.FootInput();
        leg.chainLength = 2;
        assertEquals(0, WalkStepPlan.extension(leg, 1, 1, 0, 0));
        leg.proximalReach = 1.1f;
        leg.ankleX = -1;
        assertEquals(0, WalkStepPlan.extension(leg, 1, 1, 0, 0));
        assertTrue(WalkStepPlan.extension(leg, 1, 1, 0, (float) Math.PI) > 1);
    }

    @Test
    void treadLimitsComeFromResolvableHeightDifferences() {
        for (float width : new float[]{.005f, .15f, 1.5f}) {
            for (float radius : new float[]{.1f, 1f, 2f}) {
                float tilt = LegIk.wheelTilt(width, radius);
                assertTrue(tilt > 0 && tilt < Math.PI / 2);
                double tread = width * Math.sin(tilt);
                double lift = radius * (1 - Math.cos(tilt));
                assertEquals(GroundProbe.EPSILON, Math.max(tread, lift), 1e-6);
            }
        }
        assertEquals(0, LegIk.wheelTilt(0, .2f));
    }
}
