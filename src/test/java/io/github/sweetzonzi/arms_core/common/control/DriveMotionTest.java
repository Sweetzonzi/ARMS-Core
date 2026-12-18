package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.*;
import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.DRIVE_MOTION;
import static org.junit.jupiter.api.Assertions.*;

class DriveMotionTest {
    private final DriveMotion motion = new DriveMotion();

    private void advance(int steps, boolean grounded) {
        for (int i = 0; i < steps; i++) motion.advance(.01f, true, grounded, 0f, false);
    }

    @Test
    void repeatedShortLossesNeverStartAirOrRecovery() {
        for (int i = 0; i < 40; i++) {
            advance(5, false);
            assertEquals(DriveMotion.Sample.GROUND, motion.sample());
            motion.advance(.01f, true, true, .4f, false);
            assertEquals(DriveMotion.Sample.GROUND, motion.sample());
            advance(27, true);
        }
    }

    @Test
    void jumpCanLandEarlyAndRelaunchDuringRecovery() {
        motion.advance(.01f, true, false, 0f, true);
        assertEquals(DriveMotion.Phase.TAKEOFF, motion.sample().phase());
        advance(1, true);
        assertEquals(DriveMotion.Phase.RECOVERY, motion.sample().phase());
        advance(5, false);
        motion.advance(.01f, true, true, 2f, false);
        assertEquals(.06f, motion.sample().elapsed(), .001f);
        motion.advance(.01f, true, false, 0f, true);
        assertEquals(DriveMotion.Phase.TAKEOFF, motion.sample().phase());
        advance(60, false);
        assertEquals(DriveMotion.Sample.AIR, motion.sample());
        advance(1, true);
        assertEquals(DriveMotion.Phase.RECOVERY, motion.sample().phase());
        advance(91, true);
        assertEquals(DriveMotion.Sample.GROUND, motion.sample());
    }

    @Test
    void naturalFallsQualifyByDurationOrImpactAndModeChangeClearsHistory() {
        advance(12, false);
        assertEquals(DriveMotion.Sample.AIR, motion.sample());
        advance(1, true);
        assertEquals(DriveMotion.Phase.RECOVERY, motion.sample().phase());
        motion.advance(.01f, false, false, 0f, false);
        motion.advance(.01f, true, true, 2f, false);
        assertEquals(DriveMotion.Sample.GROUND, motion.sample());
        advance(1, false);
        motion.advance(.01f, true, true, 2f, false);
        assertEquals(DriveMotion.Phase.RECOVERY, motion.sample().phase());
    }

    @Test
    void clientCanJoinInRecoveryWithoutObservingAnAirSample() {
        var control = new MechaControl(MechaControlAttr.DEFAULT, null);
        var sample = new DriveMotion.Sample(DriveMotion.Phase.RECOVERY, .45f);
        control.applySyncedLogicState(new MechaControl.LogicStateSnapshot(Posture.STAND, Gait.IDLE,
                Vertical.GROUND, 0f, LocomotionMode.DRIVE, 3, sample));
        for (int i = 0; i < 5; i++) {
            control.beginPhysicsStep(.01f);
            assertEquals(sample, control.getVariables().get(DRIVE_MOTION));
        }
    }
}
