package io.github.sweetzonzi.arms_core.common.control.state.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class OperatorModeTest {
    @Test
    void molangNamesRoundTripAndToggleSwapsModes() {
        assertEquals(OperatorMode.EXPLORE, OperatorMode.fromMolangName("explore"));
        assertEquals(OperatorMode.COMBAT, OperatorMode.fromMolangName("combat"));
        assertNull(OperatorMode.fromMolangName("unknown"));
        assertNull(OperatorMode.fromMolangName(null));
        assertEquals(OperatorMode.COMBAT, OperatorMode.EXPLORE.toggle());
        assertEquals(OperatorMode.EXPLORE, OperatorMode.COMBAT.toggle());
    }
}
