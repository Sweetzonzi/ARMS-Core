package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.MotionEvent.*;
import static org.junit.jupiter.api.Assertions.*;

class AirborneTrackerTest {
    private final AirborneTracker motion = new AirborneTracker();

    private void unsupported(int steps) {
        for (int i = 0; i < steps; i++) motion.advance(.01f, false, 0f, false);
    }

    /** 单测线程在冲击门槛与自定义重落地速度两侧检查音效分档。 */
    @Test
    void impactUsesRelativeSpeedAndAnInclusiveHeavyThreshold() {
        float heavy = 6f;
        assertNull(AirborneTracker.impactKind(0f, heavy));
        assertNull(AirborneTracker.impactKind(Math.nextDown(1.5f), heavy));
        assertEquals(Kind.LAND, AirborneTracker.impactKind(1.5f, heavy));
        assertEquals(Kind.LAND, AirborneTracker.impactKind(Math.nextDown(heavy), heavy));
        assertEquals(Kind.HEAVY_LAND, AirborneTracker.impactKind(heavy, heavy));
    }

    /** 单测线程验证触地覆盖脚步、回弹静音与落地后即刻起跳的动作顺序。 */
    @Test
    void footContactsOnlyPlayOnGroundAndYieldToLanding() {
        var steps = List.of(new MotionEvent(Kind.STEP, 1));
        var heavy = new MotionEvent(Kind.HEAVY_LAND, 0);
        motion.advance(.01f, true, 0f, false, LAND, steps);
        assertEquals(steps, motion.takeEvents());
        motion.advance(.01f, false, 0f, false, LAND, steps);
        assertTrue(motion.takeEvents().isEmpty());
        motion.advance(.01f, true, 10f, false, heavy, steps);
        assertEquals(List.of(heavy), motion.takeEvents());
        unsupported(1);
        motion.advance(.01f, true, 10f, false, heavy, List.of());
        assertTrue(motion.takeEvents().isEmpty());
        unsupported(15);
        var landing = new MotionEvent(Kind.LAND, 1);
        motion.advance(.01f, true, 3f, true, landing, steps);
        assertEquals(List.of(landing, JUMP), motion.takeEvents());
    }

    @Test
    void repeatedShortLossesNeverStartAirOrRecovery() {
        for (int i = 0; i < 40; i++) {
            unsupported(5);
            assertFalse(motion.airborne());
            motion.advance(.01f, true, .4f, false);
            assertTrue(motion.events().isEmpty());
            for (int j = 0; j < 27; j++) motion.advance(.01f, true, 0f, false);
        }
    }

    @Test
    void onlyAppliedImpulsesLaunchAndAnImmediateLandingCanRelaunch() {
        motion.advance(.01f, true, 0f, false);
        assertTrue(motion.events().isEmpty());
        motion.advance(.01f, true, 0f, true);
        assertTrue(motion.airborne());
        assertEquals(List.of(JUMP), motion.takeEvents());
        assertTrue(motion.takeEvents().isEmpty());
        motion.advance(.01f, true, .1f, true);
        assertEquals(List.of(LAND, JUMP), motion.events());
        assertTrue(motion.airborne());
        motion.advance(.01f, true, .1f, false);
        assertEquals(List.of(LAND), motion.events());
        assertFalse(motion.airborne());
        unsupported(5);
        motion.advance(.01f, true, 2f, false);
        assertTrue(motion.events().isEmpty(), "快速回弹不可重复落地");
    }

    @Test
    void naturalFallsQualifyByDurationOrImpactAndWarpClearsHistory() {
        unsupported(11);
        assertFalse(motion.airborne());
        unsupported(1);
        assertTrue(motion.airborne());
        assertTrue(motion.events().isEmpty());
        motion.advance(.01f, true, 0f, false);
        assertEquals(List.of(LAND), motion.events());
        for (int i = 0; i < 12; i++) motion.advance(.01f, true, 0f, false);
        unsupported(1);
        motion.advance(.01f, true, 1.5f, false);
        assertEquals(List.of(LAND), motion.events());
        unsupported(12);
        motion.reset();
        motion.advance(.01f, true, 2f, false);
        assertTrue(motion.events().isEmpty());
    }

    @Test
    void clearedEventsAreNotReplayedButAirborneStateIsKept() {
        motion.advance(.01f, true, 0f, false);
        motion.advance(.01f, true, 0f, true);
        assertTrue(motion.airborne());
        assertEquals(List.of(JUMP), motion.events());

        motion.clearEvents();

        assertTrue(motion.events().isEmpty());
        assertTrue(motion.airborne());
    }

    @Test
    void subTickActionsSurviveSnapshotReplacementAndDrainOnceAtBothEnds() {
        var ground = new MechaControl.LogicStateSnapshot(Posture.STAND, Gait.IDLE, Vertical.GROUND,
                0f, LocomotionMode.DRIVE, 3);
        var air = new MechaControl.LogicStateSnapshot(Posture.AIR, Gait.IDLE, Vertical.FALL,
                0f, LocomotionMode.DRIVE, 3);
        var channel = new MotionChannel();
        channel.publish(air, List.of(JUMP), false);
        channel.publish(air, List.of(), false);
        channel.publish(ground, List.of(LAND), false);
        var frame = channel.drain();
        assertEquals(List.of(JUMP, LAND), frame.events());
        assertEquals(ground, frame.state());
        assertTrue(channel.drain().events().isEmpty());

        var control = new MechaControl(MechaControlAttr.DEFAULT, null);
        control.presentLogicState(frame.state(), frame.events(), false);
        control.presentLogicState(ground, List.of(), false);
        control.beginPhysicsStep(.01f, false, ControllerState.ACTIVE);
        assertEquals(frame.events(), control.motionEvents());
        control.beginPhysicsStep(.01f, false, ControllerState.ACTIVE);
        assertTrue(control.motionEvents().isEmpty());
        assertEquals(ground, control.snapshotLogicState());
        channel.publish(air, List.of(JUMP), false);
        channel.publish(ground, List.of(), true);
        assertTrue(channel.drain().events().isEmpty());
    }
}
