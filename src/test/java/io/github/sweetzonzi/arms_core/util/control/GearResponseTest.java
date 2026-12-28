package io.github.sweetzonzi.arms_core.util.control;

import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link GearResponse} 的数值判据：一阶响应系数、权重递推与混合合力。
 *
 * @author Sweetzonzi
 */
class GearResponseTest {

    /** F = 600 N、三档零载速度 6 / 10 / 12 m/s。 */
    private static final LegDriveAttr SPEC = new LegDriveAttr(600f, 600f, 6f, 10f, 12f, 0f, 600f, 0f);

    @Test
    void alphaIsTheExactDiscreteCoefficient() {
        assertEquals(0.09516258196404048, GearResponse.alpha(0.01, 0.1), 1e-12);
        assertEquals(1.0, GearResponse.alpha(0.01, 0.0), 1e-12);
        assertEquals(1.0, GearResponse.alpha(0.01, -1.0), 1e-12);
    }

    @Test
    void weightsRampTowardTheTargetGear() {
        double[] start = GearResponse.zeroWeights();
        assertArrayEquals(new double[]{0.0, 0.0, 0.0}, start, 1e-12);

        double[] first = GearResponse.step(start, 0.5, 1);
        assertArrayEquals(new double[]{0.0, 0.5, 0.0}, first, 1e-12);

        double[] second = GearResponse.step(first, 0.5, 1);
        assertArrayEquals(new double[]{0.0, 0.75, 0.0}, second, 1e-12);
    }

    @Test
    void switchingGearRedistributesWithoutExceedingOne() {
        double[] weights = GearResponse.step(new double[]{0.5, 0.5, 0.0}, 0.5, 2);
        assertArrayEquals(new double[]{0.25, 0.25, 0.5}, weights, 1e-12);
        assertEquals(1.0, weights[0] + weights[1] + weights[2], 1e-12);
    }

    @Test
    void unavailableGearsStopContributingWithoutBoostingOtherWeights() {
        var leg = new LegDriveAttr(600, 600, 0, 10, 0, 0, 600, 0, Gait.JOG.bit());
        double[] weights = {0.2, 0.5, 0.3};
        assertEquals(192, GearResponse.blendedForce(List.of(leg), weights, 6), 1e-9);
        GearResponse.retainGears(weights, Gait.JOG.bit());
        assertArrayEquals(new double[]{0, 0.5, 0}, weights);
        GearResponse.retainGears(weights, Gait.ALL_GEARS);
        assertArrayEquals(new double[]{0, 0.5, 0}, weights);
        GearResponse.retainGears(weights, 0);
        assertArrayEquals(GearResponse.zeroWeights(), weights);
    }

    @Test
    void blendedForceWeighsEachGearCurve() {
        // v = 6：慢走档零出力，常速档 600·(1 − 36/100) = 384 N
        assertEquals(192.0, GearResponse.blendedForce(List.of(SPEC), new double[]{0.5, 0.5, 0.0}, 6.0), 1e-9);
        assertEquals(0.0, GearResponse.blendedForce(List.of(SPEC), new double[]{1.0, 0.0, 0.0}, 6.0), 1e-9);
        assertEquals(384.0, GearResponse.blendedForce(List.of(SPEC), new double[]{0.0, 1.0, 0.0}, 6.0), 1e-9);
    }
}
