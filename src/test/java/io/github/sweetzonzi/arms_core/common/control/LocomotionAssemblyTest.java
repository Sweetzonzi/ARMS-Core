package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class LocomotionAssemblyTest {
    @Test
    void onlyPropulsiveLegsConstrainTheSharedGears() {
        var full = new LegDriveAttr(350, 350, 1, 2, 3, 0, 350, 0);
        var low = new LegDriveAttr(350, 350, 1, 2, 0, 0, 350, 0, Gait.CREEP.bit() | Gait.JOG.bit());
        var high = new LegDriveAttr(350, 350, 0, 2, 3, 0, 350, 0, Gait.JOG.bit() | Gait.SPRINT.bit());
        var slow = new LegDriveAttr(350, 350, 1, 0, 0, 0, 350, 0, Gait.CREEP.bit());
        var brake = new LegDriveAttr(0, 0, 1, 0, 0, 0, 350, 0, Gait.CREEP.bit());
        assertEquals(Gait.ALL_GEARS, LocomotionAssembly.commonGaits(List.of(full, full)));
        assertEquals(Gait.JOG.bit(), LocomotionAssembly.commonGaits(List.of(low, high, brake)));
        assertEquals(Gait.CREEP.bit(), LocomotionAssembly.commonGaits(List.of(slow, full)));
        assertEquals(0, LocomotionAssembly.commonGaits(List.of(slow, high, full)));
        assertEquals(0, LocomotionAssembly.commonGaits(List.of(brake)));
        assertEquals(0, LocomotionAssembly.commonGaits(List.of()));
    }

    @Test
    void groundCycleAndFallbackSkipReservedCapabilityBit() {
        assertEquals(List.of(LocomotionMode.WALK, LocomotionMode.DRIVE, LocomotionMode.SLIDE), LocomotionMode.GROUND_MODES);
        for (var mode : LocomotionMode.values()) assertFalse(mode.availableIn(8));
        assertEquals(4, LocomotionMode.HOVER.bit());
        assertEquals(16, LocomotionMode.SLIDE.bit());
        assertEquals(32, LocomotionMode.FLIGHT.bit());
        assertNull(LocomotionMode.WALK.nextGroundMode(8 | LocomotionMode.HOVER.bit()));
        assertEquals(LocomotionMode.SLIDE, LocomotionMode.HOVER.groundFallback(8 | LocomotionMode.SLIDE.bit()));
    }

    @Test
    void unboundAssemblyHasNoGroundDriveAndLeavesHoverGearsIndependent() {
        var assembly = new LocomotionAssembly();
        assertEquals(0, assembly.refresh());
        assertEquals(0, assembly.gaitMask(LocomotionMode.WALK));
        assertEquals(0, assembly.gaitMask(LocomotionMode.DRIVE));
        assertEquals(Gait.ALL_GEARS, assembly.gaitMask(LocomotionMode.SLIDE));
        assertEquals(Gait.ALL_GEARS, assembly.gaitMask(LocomotionMode.HOVER));
    }

    @Test
    void activeSoleProbesTheFullLengthButFixedBoxesAndWheelsKeepTheirOwnReach() {
        var sole = new LocomotionAssembly.SupportShape(
                new Vector3f[]{new Vector3f(0, 0, -0.6f), new Vector3f(0, 0, 0.4f)}, 0f);
        assertEquals(0.4f, sole.footprintReach(true), 1e-6f);
        assertEquals(0.1f, sole.footprintReach(false), 1e-6f);
        var wheel = new LocomotionAssembly.SupportShape(new Vector3f[]{new Vector3f()}, 0.25f);
        assertEquals(0.2f, wheel.footprintReach(true), 1e-6f);
        assertEquals(0.2f, wheel.footprintReach(false), 1e-6f);
    }

    @Test
    void footMaterialUsesTheLocalDirectionWithoutAmplifyingDiagonalMotion() {
        assertEquals(2, LocomotionAssembly.directionalFriction(Vector3f.UNIT_X, 2, 1, 0));
        assertEquals(0, LocomotionAssembly.directionalFriction(Vector3f.UNIT_Z, 2, 1, 0));
        assertEquals(1, LocomotionAssembly.directionalFriction(new Vector3f(-4, 0, 4), 2, 1, 0));
        assertEquals(0.5, LocomotionAssembly.directionalFriction(Vector3f.UNIT_Y, 2, .5, 0));
        assertEquals(0, LocomotionAssembly.directionalFriction(Vector3f.UNIT_X, -2, 1, 0));
    }
}
