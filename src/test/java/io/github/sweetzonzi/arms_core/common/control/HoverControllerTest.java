package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.attr.HoverDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverHorizontalAttr;
import io.github.sweetzonzi.arms_core.util.control.HoverDrive;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 验证创造模式虚拟悬浮源与 {@link HoverDrive} 统一动力学的契约及部件叠加行为。 */
class HoverControllerTest {

    private static final double[] JOG = {0.0, 1.0, 0.0};
    private static final double[] SPRINT = {0.0, 0.0, 1.0};

    @Test
    void zeroInputCancelsActualGravityAtDifferentStepLengthsAndMasses() {
        for (double mass : new double[]{50.0, 70.0, 240.0}) {
            for (double dt : new double[]{0.01, 0.02, 0.05}) {
                for (double g : new double[]{0.0, 3.71, 9.81, 22.0}) {
                    var creative = HoverDrive.creativeSource(mass, g);
                    var res = HoverDrive.evaluateHover(List.of(creative), List.of(), JOG,
                            false, 0, 0, 0, 0, 0, 0, 64, Double.NaN, 0, 0, 1, mass, g, dt);
                    assertEquals(0.0, res.forceFwd(), 1e-6);
                    assertEquals(0.0, res.forceRight(), 1e-6);
                    assertEquals(mass * g, res.forceUp(), 1e-4);
                }
            }
        }
    }

    @Test
    void creativeClimbReachesSixMetersPerSecondUnderDifferentGravities() {
        for (double g : new double[]{0.0, 9.81, 22.0}) {
            double mass = 120.0;
            var creative = HoverDrive.creativeSource(mass, g);
            double vy = 0.0;
            for (int i = 0; i < 300; i++) {
                var res = HoverDrive.evaluateHover(List.of(creative), List.of(), JOG,
                        false, 0, 0, 1.0, 0, 0, vy, 64, Double.NaN, 0, 0, 1, mass, g, 0.01);
                vy += (res.forceUp() / mass - g) * 0.01;
            }
            assertEquals(6.0, vy, 0.05, "重力 g=" + g + " 下满油门稳态爬升率应为 6 m/s");
        }
    }

    @Test
    void releaseBrakesAnExternalPushWithoutSnappingBackToItsOrigin() {
        double mass = 70.0;
        double g = 10.0;
        var creative = HoverDrive.creativeSource(mass, g);
        double vx = 20.0, vy = 7.0, vz = -10.0;
        double y = 0.0;
        for (int i = 0; i < 350; i++) {
            var res = HoverDrive.evaluateHover(List.of(creative), List.of(), JOG,
                    false, 0, 0, 0, vz, -vx, vy, 64, Double.NaN, 0, 0, 1, mass, g, 0.01);
            // 机体朝 +Z 时 right = -X，故 forceX = -forceRight, forceZ = forceFwd。
            vx += (-res.forceRight() / mass) * 0.01;
            vz += (res.forceFwd() / mass) * 0.01;
            vy += (res.forceUp() / mass - g) * 0.01;
            y += vy * 0.01;
            assertTrue(vy >= -1e-4 && vx >= -1e-4 && vz <= 1e-4);
        }
        assertEquals(0.0, Math.hypot(Math.hypot(vx, vy), vz), 1e-3);
        assertTrue(y > 0.5);
    }

    @Test
    void creativeSourceStacksWithFasterHoverPartWithoutDraggingItBack() {
        double mass = 70.0;
        double g = 9.81;
        var creative = HoverDrive.creativeSource(mass, g);
        var fastJet = new HoverDriveAttr(800f, 0f, 10f, 10f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(600f, 0f, 6f, 16f, 30f, Float.NaN, 0.5f, 0f));

        // 速度 20 m/s 超过创造冲刺档 18 m/s，创造源 drag_limit=0 退出不反拖，高速喷射部件继续推向 30 m/s。
        var res = HoverDrive.evaluateHover(List.of(fastJet, creative), List.of(), SPRINT,
                true, 1, 0, 0, 20, 0, 0, 64, Double.NaN, 0, 0, 1, mass, g, 0.01);
        double expectedJet = 600.0 * (1.0 - (20.0 / 30.0) * (20.0 / 30.0));
        assertEquals(expectedJet, res.forceFwd(), 1e-4);
    }

    @Test
    void creativeSourceRemainsFullStrengthUnderwaterWhileAirOnlyPartTurnsOff() {
        double mass = 70.0;
        double g = 9.81;
        var creative = HoverDrive.creativeSource(mass, g);
        assertEquals(1.0f, creative.underwaterEfficiency());
        var airOnly = new HoverDriveAttr(900f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(500f, 0f, 4f, 12f, 24f, Float.NaN, 0.5f, 0f));

        var underwater = HoverDrive.evaluateHover(List.of(airOnly, creative), List.of(), JOG,
                true, 1, 0, 0, 0, 0, 0, 64, Double.NaN, false, true, 0, 0, 1, mass, g, 0.01);
        assertEquals(mass * g, underwater.forceUp(), 1e-4);
        assertEquals(mass * 40.0, underwater.forceFwd(), 1e-3, "水下应仅由创造虚拟源出力，空气件自动退出");
        assertEquals(0.0, underwater.parts().get(0).thrustRatio(), 1e-9);
    }
}
