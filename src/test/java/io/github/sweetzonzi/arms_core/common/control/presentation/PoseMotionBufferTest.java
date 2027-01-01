package io.github.sweetzonzi.arms_core.common.control.presentation;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.MechaControl.LogicStateSnapshot;
import io.github.sweetzonzi.arms_core.common.control.ControllerState;
import io.github.sweetzonzi.arms_core.common.control.MotionChannel;
import io.github.sweetzonzi.arms_core.common.control.MotionChannel.Frame;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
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
    private static final MechaMotionInputs.Sample REST = new MechaMotionInputs.Sample(0, 0, 0, 0, 0);
    private final PoseDelayBuffer pose = new PoseDelayBuffer(1, 5f);
    private final PoseMotionBuffer motion = new PoseMotionBuffer();
    private final MechaControl control = new MechaControl(MechaControlAttr.DEFAULT, null);

    private void push(LogicStateSnapshot state, MotionEvent... events) {
        pose.push(new Vector3f(), new Quaternion());
        motion.push(pose, new Frame(state, List.of(events), false), control, REST);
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
    void dodgeDirectionFollowsThePresentedPoseAndClearsWithTheGait() {
        var left = new LogicStateSnapshot(Posture.STAND, Gait.DODGE, Vertical.GROUND, 1f,
                LocomotionMode.DRIVE, 3, false, DodgeDirection.LEFT);
        var right = new LogicStateSnapshot(Posture.STAND, Gait.DODGE, Vertical.GROUND, 1f,
                LocomotionMode.DRIVE, 3, false, DodgeDirection.RIGHT);
        push(GROUND);
        push(left);
        push(right);
        tick(left);
        assertSame(left, control.snapshotLogicStateIfChanged(left));
        push(GROUND);
        tick(right);
        assertEquals(right, control.snapshotLogicStateIfChanged(left));
        tick(GROUND);
    }

    @Test
    void velocityAndYawFollowThePresentedSampleEvenWhenTheGaitStaysTheSame() {
        push(GROUND);
        var first = new MechaMotionInputs.Sample(2, 0, 0, 0, (float) Math.toRadians(-60));
        var second = new MechaMotionInputs.Sample(2, 0, 0, 90, 0);
        for (var sample : List.of(first, second)) {
            pose.repeatLatest();
            motion.push(pose, new Frame(GROUND, List.of(), false), control, sample);
        }
        var context = new MechaMolangContext();
        var inputs = new MechaMotionInputs(context);
        tick(GROUND);
        inputs.updateClientInputs(motion.presentedMotion());
        assertEquals(2, context.queryLocalSpeedX(), 1e-6);
        assertTrue(context.queryYawSpeed() > 0 && context.queryYawSpeed() < 60);
        tick(GROUND);
        inputs.updateClientInputs(motion.presentedMotion());
        assertEquals(-2, context.queryLocalSpeedZ(), 1e-6);
        assertEquals(90, context.queryBodyYRotation(), 1e-6);
        assertTrue(context.queryYawSpeed() > 0 && context.queryYawSpeed() < 60, "只保留根刚体转速的滤波余量");
        tick(GROUND);
        assertEquals(second, motion.presentedMotion());
    }

    @Test
    void sameGaitReversalKeepsTheIntentOfThePresentedPose() {
        var walk = new LogicStateSnapshot(Posture.STAND, Gait.JOG, Vertical.GROUND, 1f, LocomotionMode.WALK, 1);
        var left = new MechaMotionInputs.Sample(3, 0, 0, 0, 0, 0, new WorldDirection(1, 0));
        var right = new MechaMotionInputs.Sample(3, 0, 0, 0, 0, 0, new WorldDirection(-1, 0));
        pose.push(new Vector3f(), new Quaternion());
        motion.push(pose, new Frame(walk, List.of(), true), control, left);
        assertSame(left, motion.presentedMotion());
        for (var sample : List.of(right, REST)) {
            assertTrue(pose.repeatLatest());
            motion.push(pose, new Frame(walk, List.of(), false), control, sample);
        }
        assertSame(left, motion.presentedMotion());
        tick(walk);
        assertSame(right, control.presentedMotion());
        assertEquals(-1, motion.presentedMotion().moveIntent().x());
        assertEquals(3, motion.presentedMotion().x());
        tick(walk);
        assertSame(WorldDirection.NONE, motion.presentedMotion().moveIntent());
        tick(walk);
        assertSame(REST, motion.presentedMotion());
        assertSame(REST, control.presentedMotion());
        motion.push(pose, new Frame(walk, List.of(), true), control, right);
        tick(walk);
        assertSame(right, motion.presentedMotion());
    }

    @Test
    void latestRateKeepsPendingEventsAndReset() {
        var channel = new MotionChannel();
        channel.publish(GROUND, List.of(LAND), true, 0.7f);
        channel.publish(GROUND, List.of(), false, 0.8f);
        assertEquals(new Frame(GROUND, List.of(LAND), true, 0.8f), channel.drain());
        assertEquals(new Frame(GROUND, List.of(), false, 0.8f), channel.drain());
    }

    @Test
    void rateChangesFollowPresentedPoseAndSurviveDrainWithoutGaitChanges() {
        var walk = new LogicStateSnapshot(Posture.STAND, Gait.JOG, Vertical.GROUND, 1f, LocomotionMode.WALK, 1);
        push(walk);
        for (float rate : new float[]{0.75f, 1.25f}) {
            pose.repeatLatest();
            motion.push(pose, new Frame(walk, List.of(), false, rate), control, REST);
        }
        tick(walk);
        assertEquals(0.75f, control.getPresentation().getWalkRate());
        tick(walk);
        assertEquals(1.25f, control.getPresentation().getWalkRate());
        tick(walk);
        assertEquals(1.25f, control.getPresentation().getWalkRate());
        motion.push(pose, new Frame(walk, List.of(), true, 0.5f), control, REST);
        tick(walk);
        assertEquals(0.5f, control.getPresentation().getWalkRate());
    }

    @Test
    void clientAveragesSubstepsAcrossYawWrapAndResetsOnWarp() {
        var context = new MechaMolangContext();
        var inputs = new MechaMotionInputs(context);
        for (int tick = 0; tick < 40; tick++) {
            float root = (float) Math.IEEEremainder(170f + tick * 1.5f, 360);
            inputs.updateClientInputs(new MechaMotionInputs.Sample(0, 0, 0, 90, root, -1.2f));
        }
        assertEquals(30, context.queryYawSpeed(), 1e-4);
        inputs.resetMotionFilters();
        inputs.updateClientInputs(new MechaMotionInputs.Sample(0, 0, 0, 90, 0, 0));
        assertEquals(0, context.queryYawSpeed(), 1e-6);
    }

    @Test
    void fixedHeadingCommandDoesNotHideTheRootsTurn() {
        var context = new MechaMolangContext();
        var inputs = new MechaMotionInputs(context);
        for (float degrees : new float[] {0, 90, 45, 0, -45, -90, 0}) {
            var sample = new MechaMotionInputs.Sample(0, 0, 4, 90, (float) Math.toRadians(-degrees));
            for (int tick = 0; tick < 30; tick++) inputs.updateClientInputs(sample);
            assertEquals(90, context.queryBodyYRotation(), 1e-6);
            assertEquals(degrees, context.queryYawSpeed(), 1e-5);
        }
    }

    @Test
    void repeatedPoseStillAdvancesTransitionsOncePerSample() {
        push(GROUND);
        assertTrue(pose.repeatLatest());
        motion.push(pose, new Frame(AIR, List.of(JUMP), false), control, REST);
        assertTrue(pose.repeatLatest());
        motion.push(pose, new Frame(GROUND, List.of(LAND), false), control, REST);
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
        motion.push(pose, new Frame(GROUND, List.of(), true), control, REST);
        tick(GROUND);
        tick(GROUND);
    }

    @Test
    void lateTrackingUsesCurrentStateAndStartupHoldDoesNotReplay() {
        pose.push(new Vector3f(), new Quaternion());
        motion.push(pose, new Frame(AIR, List.of(), true), control, REST);
        tick(AIR);
        push(GROUND, LAND);
        tick(GROUND, LAND);
        push(GROUND);
        tick(GROUND);
        tick(GROUND);
    }

    /** 单测线程模拟客户端首次跟踪、停帧、追帧和传送，足音仅在对应样本呈现时交付一次。 */
    @Test
    void footSoundsFollowPresentationWithoutReplay() {
        var step = new MotionEvent(Kind.STEP, 0);
        var landing = new MotionEvent(Kind.HEAVY_LAND, 1);
        push(GROUND, step);
        pose.advance();
        assertTrue(motion.advance(pose, control).isEmpty());
        push(GROUND, step);
        pose.advance();
        assertEquals(List.of(step), motion.advance(pose, control));
        pose.advance();
        assertTrue(motion.advance(pose, control).isEmpty());
        push(GROUND, landing);
        for (int i = 0; i < 20; i++) push(GROUND);
        pose.advance();
        assertTrue(motion.advance(pose, control).isEmpty());
        push(GROUND, step);
        pose.push(new Vector3f(25, 0, 0), new Quaternion());
        motion.push(pose, new Frame(GROUND, List.of(landing), true), control, REST);
        pose.advance();
        assertTrue(motion.advance(pose, control).isEmpty());
    }
}
