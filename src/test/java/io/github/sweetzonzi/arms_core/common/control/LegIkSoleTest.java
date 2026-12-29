package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LegIkSoleTest {
    @Test
    void neutralPoseLevelsTheActualBoxFaceEvenWithRotatedMount() {
        var corners = new Vector3f[8];
        // 该盒局部 Z 轴竖直，足底法线的符号与盒的正轴相反。
        for (int i = 0; i < 8; i++) {
            corners[i] = new Vector3f((i & 1) == 0 ? -0.3f : 0.3f, (i & 2) == 0 ? -0.6f : 0.6f,
                    (i & 4) == 0 ? -0.1f : 0.1f).addLocal(0.1f, -0.3f, 0.2f);
        }
        var shape = new LocomotionAssembly.SupportShape(corners, 0f);
        var rest = new Quaternionf().rotationY(0.4f).rotateX((float) (Math.PI / 2) - 0.2f);
        LegIk.levelSole(rest, shape);
        var expected = new Quaternionf().rotationY(0.4f).rotateX((float) (Math.PI / 2));
        assertEquals(1f, Math.abs(expected.dot(rest)), 1e-6f);
    }

    @Test
    void brakingKeepsTiltAtHandoffAndLevelsAtTheNewHeading() {
        var flat = new Quaternionf().rotationY(0.24f);
        var animated = new Quaternionf().rotationXYZ(-0.7f, 0.05f, 0.12f);
        var result = new Quaternionf();
        float yaw = -0.7f;
        LegIk.soleOrientation(result, flat, animated, yaw, 0.45f);
        var start = new Quaternionf(result);
        var tilt = new Quaternionf().rotationY(yaw - (float) Math.PI).mul(start);
        LegIk.finishSole(result, flat, tilt, yaw, 0);
        assertEquals(1f, Math.abs(start.dot(result)), 1e-6f);
        LegIk.finishSole(result, flat, tilt, yaw + 1, 1);
        var end = new Quaternionf().rotationY((float) Math.PI - yaw - 1).mul(flat);
        assertEquals(1f, Math.abs(end.dot(result)), 1e-6f);
    }

    @Test
    void supportHeadingAndMidSwingAnimationAreIndependent() {
        var flat = new Quaternionf().rotationY(0.24f);
        var animated = new Quaternionf().rotationXYZ(-0.7f, 0.05f, 0.12f);
        var result = new Quaternionf();
        float yaw = -0.7f;
        var planted = new Quaternionf().rotationY((float) Math.PI - yaw + 0.24f);
        LegIk.soleOrientation(result, flat, animated, yaw, 0f);
        assertEquals(1f, Math.abs(planted.dot(result)), 1e-6f);
        LegIk.soleOrientation(result, flat, animated, yaw, 0.5f);
        assertEquals(1f, Math.abs(animated.dot(result)), 1e-6f);
        LegIk.soleOrientation(result, flat, animated, yaw, 1f);
        assertEquals(1f, Math.abs(planted.dot(result)), 1e-6f);
    }
}
