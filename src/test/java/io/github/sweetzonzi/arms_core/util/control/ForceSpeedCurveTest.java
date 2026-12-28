package io.github.sweetzonzi.arms_core.util.control;

import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link ForceSpeedCurve} 的数值判据：单源平方力速曲线、反拖限幅、逆速不折叠与逐件合成。
 *
 * @author Sweetzonzi
 */
class ForceSpeedCurveTest {

    /** 单源基线：F = 600 N、B = 600 N、三档零载速度同为 6 m/s。 */
    private static final LegDriveAttr SIX = new LegDriveAttr(600f, 600f, 6f, 6f, 6f, 0f, 600f, 0f);

    @Test
    void signedForceFollowsQuadraticProfileClampsDragAndClampsReverseSpeed() {
        // 静止满力、半速给 0.75F、零载点归零
        assertEquals(600.0, ForceSpeedCurve.signedForce(0.0, SIX, Gait.JOG), 1e-9);
        assertEquals(450.0, ForceSpeedCurve.signedForce(3.0, SIX, Gait.JOG), 1e-9);
        assertEquals(0.0, ForceSpeedCurve.signedForce(6.0, SIX, Gait.JOG), 1e-9);

        // 超速段先平滑转负，再被反拖上限 B 截断
        assertEquals(-200.0, ForceSpeedCurve.signedForce(Math.sqrt(48.0), SIX, Gait.JOG), 1e-9);
        assertEquals(-600.0, ForceSpeedCurve.signedForce(12.0, SIX, Gait.JOG), 1e-9);
        LegDriveAttr tight = new LegDriveAttr(600f, 200f, 6f, 6f, 6f, 0f, 600f, 0f);
        assertEquals(-200.0, ForceSpeedCurve.signedForce(12.0, tight, Gait.JOG), 1e-9);

        // 逆向速度按 s_eff = 0 处理，保持满正向力而不沿抛物线折回
        assertEquals(600.0, ForceSpeedCurve.signedForce(-2.5, SIX, Gait.JOG), 1e-9);
        assertEquals(600.0, ForceSpeedCurve.signedForce(-6.0, SIX, Gait.JOG), 1e-9);
    }

    @Test
    void gearSelectsItsOwnNoLoadSpeedAndRejectsNonDrivingGaits() {
        LegDriveAttr threeSpeed = new LegDriveAttr(600f, 600f, 4f, 8f, 12f, 0f, 600f, 0f);
        assertEquals(0.0, ForceSpeedCurve.signedForce(8.0, threeSpeed, Gait.JOG), 1e-9);
        assertEquals(-600.0, ForceSpeedCurve.signedForce(8.0, threeSpeed, Gait.CREEP), 1e-9);
        assertEquals(0.0, ForceSpeedCurve.signedForce(12.0, threeSpeed, Gait.SPRINT), 1e-9);

        assertThrows(IllegalArgumentException.class, () -> SIX.noLoadSpeed(Gait.IDLE));
        assertThrows(IllegalArgumentException.class, () -> SIX.noLoadSpeed(Gait.STUN));
    }

    @Test
    void missingGearsNeitherDriveNorDrag() {
        var slow = new LegDriveAttr(600, 600, 4, 0, 0, 0, 600, 0, Gait.CREEP.bit());
        assertThrows(IllegalArgumentException.class, () -> slow.noLoadSpeed(Gait.JOG));
        assertThrows(IllegalArgumentException.class, () -> new LegDriveAttr(600, 600, 4, 0, 0, 0, 600, 0));
        assertEquals(0, ForceSpeedCurve.signedForce(0, slow, Gait.JOG));
        assertEquals(0, ForceSpeedCurve.signedForce(20, slow, Gait.SPRINT));
        assertEquals(450, ForceSpeedCurve.signedForce(2, slow, Gait.CREEP));
        assertEquals(450, ForceSpeedCurve.gearForce(List.of(slow, SIX), Gait.JOG, 3));
    }

    @Test
    void perSourceSumEqualsTheSumOfItsParts() {
        LegDriveAttr slow = new LegDriveAttr(600f, 600f, 6f, 6f, 6f, 0f, 600f, 0f);
        LegDriveAttr fast = new LegDriveAttr(300f, 300f, 12f, 12f, 12f, 0f, 300f, 0f);
        List<LegDriveAttr> specs = List.of(slow, fast);

        assertEquals(900.0, ForceSpeedCurve.gearForce(specs, Gait.JOG, 0.0), 1e-9);
        // 快慢源在 √48 处正负抵消：−200 + 200 = 0
        assertEquals(0.0, ForceSpeedCurve.gearForce(specs, Gait.JOG, Math.sqrt(48.0)), 1e-6);
        assertEquals(731.25, ForceSpeedCurve.gearForce(specs, Gait.JOG, 3.0), 1e-9);
    }
}
