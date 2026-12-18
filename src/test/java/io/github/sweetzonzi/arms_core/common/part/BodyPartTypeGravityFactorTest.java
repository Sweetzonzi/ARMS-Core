package io.github.sweetzonzi.arms_core.common.part;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 身体 PartType 的 gravity_factor 缺省值与不钳制保留。 */
class BodyPartTypeGravityFactorTest {
    @Test
    void defaultAndCustomFactorsAreKeptWithoutRangeClamping() {
        assertEquals(1.0f, new BodyPartType(Map.of()).getGravityFactor());
        for (float value : new float[]{0f, 0.5f, 2f, 3.25f, 100f}) {
            assertEquals(value, new BodyPartType(value, Map.of()).getGravityFactor());
        }
    }
}
