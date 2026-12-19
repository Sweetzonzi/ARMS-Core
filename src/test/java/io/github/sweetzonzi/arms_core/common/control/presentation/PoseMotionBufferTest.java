package io.github.sweetzonzi.arms_core.common.control.presentation;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.MechaControl.LogicStateSnapshot;
import io.github.sweetzonzi.arms_core.common.control.ControllerState;
import io.github.sweetzonzi.arms_core.common.control.MotionChannel.Frame;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.*;
import io.github.sweetzonzi.machine_max.common.mech.PoseDelayBuffer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.MotionEvent.*;
import static org.junit.jupiter.api.Assertions.*;

class PoseMotionBufferTest {
    private static final LogicStateSnapshot GROUND = new LogicStateSnapshot(
            Posture.STAND, Gait.IDLE, Vertical.GROUND, 1f, LocomotionMode.DRIVE, 3);
    private static final LogicStateSnapshot AIR = new LogicStateSnapshot(
            Posture.AIR, Gait.IDLE, Vertical.FALL, 1f, LocomotionMode.DRIVE, 3);
    private final PoseDelayBuffer pose = new PoseDelayBuffer(1, 5f);
    private final PoseMotionBuffer motion = new PoseMotionBuffer();
    private final MechaControl control = new MechaControl(MechaControlAttr.DEFAULT, null);

    private void push(LogicStateSnapshot state, MotionEvent... events) {
        pose.push(new Vector3f(), new Quaternion());
        motion.push(pose, new Frame(state, List.of(events), false), control);
    }

    private void tick(LogicStateSnapshot state, MotionEvent... events) {
        pose.advance();
        motion.advance(pose, control);
        control.beginPhysicsStep(.01f, false, ControllerState.ACTIVE);
        assertEquals(state, control.snapshotLogicState());
        assertEquals(List.of(events), control.motionEvents());
    }

    @Test
    void presentationFollowsPoseEvenWhenLatestStateHasAlreadyChanged() {
        push(GROUND);
        push(AIR, JUMP);
        push(GROUND, LAND);
        assertEquals(GROUND, control.getSyncedLogicState());
        tick(AIR, JUMP);
        tick(GROUND, LAND);
        tick(GROUND);
        tick(GROUND);
    }

    @Test
    void repeatedPoseStillAdvancesTransitionsOncePerSample() {
        push(GROUND);
        assertTrue(pose.repeatLatest());
        motion.push(pose, new Frame(AIR, List.of(JUMP), false), control);
        assertTrue(pose.repeatLatest());
        motion.push(pose, new Frame(GROUND, List.of(LAND), false), control);
        tick(AIR, JUMP);
        tick(GROUND, LAND);
        tick(GROUND);
    }

    @Test
    void skippedSamplesAndTeleportsNeverReplayTransitions() {
        push(GROUND);
        push(GROUND);
        push(GROUND);
        tick(GROUND);
        push(AIR, JUMP);
        push(GROUND, LAND);
        for (int i = 0; i < 20; i++) push(GROUND);
        tick(GROUND);
        assertTrue(pose.skippedSamples() > 0);
        push(AIR, JUMP);
        pose.push(new Vector3f(25, 0, 0), new Quaternion());
        motion.push(pose, new Frame(GROUND, List.of(), true), control);
        tick(GROUND);
        tick(GROUND);
    }

    @Test
    void lateTrackingUsesCurrentStateAndStartupHoldDoesNotReplay() {
        pose.push(new Vector3f(), new Quaternion());
        motion.push(pose, new Frame(AIR, List.of(), true), control);
        tick(AIR);
        push(GROUND, LAND);
        tick(GROUND, LAND);
        push(GROUND);
        tick(GROUND);
        tick(GROUND);
    }
}
