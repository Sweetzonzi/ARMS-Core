package io.github.sweetzonzi.arms_core.common.control.state;

import cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class MechaLogicStateMachineTest extends LogicStateMachineTestSupport {

    private void configureModes(String json) {
        machine.stop();
        var config = ArmsFrame.Locomotion.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
        machine = new MechaLogicStateMachine(variables, tags, config);
        machine.start();
    }

    @Test
    void automaticEdgesReadCurrentPhysicsStepAndCannotChainOrGrantCapabilities() {
        configureModes("""
                {"walk":{"transitions":[{"drive":"event.test"},{"hover":"q.is_in_water"},
                                        {"slide":"q.is_posture('water') && q.ground_speed > 1"}]},
                 "slide":{"transitions":[{"drive":"event.test"},{"walk":"!q.is_in_water"}]}}
                """);
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit() | LocomotionMode.SLIDE.bit() | LocomotionMode.DRIVE.bit());
        setEnvironment(true, true, false);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        setMovement(false, false, false, 2);
        machine.broadcastEvent("test");
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        setEnvironment(true, false, false);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
    }

    @Test
    void manualChoiceAndForcedFallbackWinAndIgnoredDodgeCannotSwitch() {
        configureModes("""
                {"walk":{"transitions":[{"slide":"event.sprint"}]},
                 "drive":{"transitions":[{"slide":"event.dodge"}]}}
                """);
        int both = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit();
        variables.set(LOCOMOTION_MODES, both | LocomotionMode.SLIDE.bit());
        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.broadcastEvent("sprint");
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        variables.set(EVENT_TOGGLE_DRIVE, false);
        machine.broadcastEvent("stun");
        machine.broadcastEvent("dodge");
        machine.progress(TEST_DT);
        assertEquals(Gait.STUN, variables.get(GAIT));
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        progress(20);
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit() | LocomotionMode.SLIDE.bit());
        machine.broadcastEvent("dodge");
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
    }

    @Test
    void airborneSwitchUsesOnlyTheTargetModeGearSetAndPreservesJumpState() {
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit()
                | LocomotionMode.SLIDE.bit() | LocomotionMode.HOVER.bit());
        variables.set(WALK_GEARS, Gait.CREEP.bit());
        variables.set(DRIVE_GEARS, Gait.JOG.bit());
        enterPosture(Posture.AIR);
        variables.set(KCC_JUMP_BOOSTING, true);
        setMovement(true, false, true, 2f);
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.CREEP, Vertical.JUMP_BOOST);

        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        assertState(Posture.AIR, Gait.JOG, Vertical.JUMP_BOOST);
        machine.progress(TEST_DT);
        variables.set(EVENT_TOGGLE_DRIVE, false);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        assertState(Posture.AIR, Gait.SPRINT, Vertical.JUMP_BOOST);

        variables.set(EVENT_TOGGLE_FLY, true);
        machine.progress(TEST_DT);
        variables.set(EVENT_TOGGLE_FLY, false);
        assertState(Posture.AIR, Gait.SPRINT, Vertical.HOVER);
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit());
        variables.set(KCC_JUMP_BOOSTING, false);
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.CREEP, Vertical.FALL);
        assertOneHotConsistency();
    }

    @Test
    void returningToStandConsumesOneToggleAfterPostureTransition() {
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit());
        enterPosture(Posture.CROUCH);
        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        variables.set(TRY_CROUCH, false);
        machine.progress(TEST_DT);
        assertEquals(Posture.STAND, variables.get(POSTURE));
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        variables.set(EVENT_TOGGLE_DRIVE, false);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
    }

    @Test
    void hoverWinsOverCycleAndSurvivesPostureChangesUntilActualLanding() {
        variables.set(LOCOMOTION_MODES, 7);
        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        variables.set(EVENT_TOGGLE_FLY, true);
        machine.progress(TEST_DT);
        variables.set(EVENT_TOGGLE_FLY, false);
        assertEquals(LocomotionMode.HOVER, variables.get(LOCOMOTION_MODE));
        assertEquals(LocomotionMode.DRIVE, variables.get(RETURN_MODE));
        assertFinalPermissions(true, false);

        setEnvironment(false, false, false);
        variables.set(COYOTE_JUMP_AVAILABLE, true);
        machine.progress(TEST_DT);
        assertEquals(Vertical.HOVER, variables.get(VERTICAL));
        assertFinalPermissions(true, false);
        assertEquals("hover", machine.snapshotStates().get("logic.locomotion"));
        setEnvironment(true, false, false);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.HOVER, variables.get(LOCOMOTION_MODE));
        variables.set(HOVER_LANDED, true);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        machine.reset();
        assertEquals(LocomotionMode.WALK, variables.get(RETURN_MODE));
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
    }

    @Test
    void airborneSwitchAndPowerLossUseTheRemainingGroundModeEvenDuringStun() {
        setEnvironment(false, false, false);
        variables.set(LOCOMOTION_MODES, 7);
        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.progress(TEST_DT);
        variables.set(EVENT_TOGGLE_DRIVE, false);
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        variables.set(KCC_JUMP_BOOSTING, true);
        variables.set(EVENT_TOGGLE_FLY, true);
        machine.progress(TEST_DT);
        variables.set(EVENT_TOGGLE_FLY, false);
        assertEquals(Vertical.HOVER, variables.get(VERTICAL));
        variables.set(KCC_JUMP_BOOSTING, false);
        machine.broadcastEvent("stun");
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit());
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.STUN, Vertical.FALL);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        assertFinalPermissions(false, false);
    }

    @Test
    void hoverNeedsAnExplicitRequestEvenWithoutPoweredLegs() {
        variables.set(LOCOMOTION_MODES, LocomotionMode.HOVER.bit());
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        assertFinalPermissions(false, false);
        variables.set(EVENT_TOGGLE_FLY, true);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.HOVER, variables.get(LOCOMOTION_MODE));
        assertFinalPermissions(true, false);
        variables.set(EVENT_TOGGLE_FLY, false);
        variables.set(LOCOMOTION_MODES, 0);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        assertFinalPermissions(false, false);
    }

    @Test
    void groundToggleCyclesWalkDriveAndSlideAndHoverReturnsToSlide() {
        int all = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit()
                | LocomotionMode.SLIDE.bit() | LocomotionMode.HOVER.bit();
        variables.set(LOCOMOTION_MODES, all);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));

        // WALK -> DRIVE -> SLIDE -> WALK 循环
        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.DRIVE, variables.get(LOCOMOTION_MODE));
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        variables.set(EVENT_TOGGLE_DRIVE, false);

        // 从 SLIDE 起飞进入 HOVER，降落后回到 SLIDE
        variables.set(EVENT_TOGGLE_FLY, true);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.HOVER, variables.get(LOCOMOTION_MODE));
        assertEquals(LocomotionMode.SLIDE, variables.get(RETURN_MODE));
        variables.set(EVENT_TOGGLE_FLY, false);
        variables.set(HOVER_LANDED, true);
        machine.progress(TEST_DT);
        variables.set(HOVER_LANDED, false);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));

        // SLIDE -> WALK
        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        variables.set(EVENT_TOGGLE_DRIVE, false);

        // 仅剩 SLIDE 时自动降级回 SLIDE
        variables.set(LOCOMOTION_MODES, LocomotionMode.SLIDE.bit());
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
    }

    @Test
    void parallelChildrenKeepIndependentPermissionSources() {
        // jump_boost 只在 air 图存在：先离地进入 air，再置助推标志
        setMovement(true, false, false, 1f);
        setEnvironment(false, false, false);
        variables.set(KCC_JUMP_BOOSTING, true);

        machine.progress(TEST_DT);   // STAND → AIR，air 子机启动
        machine.progress(TEST_DT);   // fall → jump_boost

        assertState(Posture.AIR, Gait.JOG, Vertical.JUMP_BOOST);
        assertSourcePermissions(true, true, true, false);
        assertFinalPermissions(true, false);
    }

    @Test
    void coyoteWindowAllowsAirJumpOnlyWhileAvailable() {
        setEnvironment(false, false, false);
        variables.set(COYOTE_JUMP_AVAILABLE, true);

        machine.progress(TEST_DT);

        assertState(Posture.AIR, Gait.IDLE, Vertical.FALL);
        assertFinalPermissions(true, true);

        variables.set(COYOTE_JUMP_AVAILABLE, false);
        machine.progress(TEST_DT);

        assertFinalPermissions(true, false);
    }

    @Test
    void coyoteWindowDoesNotOverrideStun() {
        setEnvironment(false, false, false);
        variables.set(COYOTE_JUMP_AVAILABLE, true);
        machine.progress(TEST_DT);
        machine.broadcastEvent("stun");
        machine.progress(TEST_DT);

        assertState(Posture.AIR, Gait.STUN, Vertical.FALL);
        assertFinalPermissions(false, false);
    }

    @Test
    void dodgeBroadcastChangesGaitButNotVertical() {
        machine.broadcastEvent("dodge");

        assertState(Posture.STAND, Gait.DODGE, Vertical.GROUND);
        assertSourcePermissions(true, true, true, true);
    }

    @Test
    void unknownBroadcastDoesNotChangeState() {
        machine.broadcastEvent("unknown");
        machine.progress(TEST_DT);

        assertState(Posture.STAND, Gait.IDLE, Vertical.GROUND);
        assertFinalPermissions(true, true);
    }

    @Test
    void resetRefreshesPermissionsAfterRagdoll() {
        enterPosture(Posture.RAGDOLL);
        assertFinalPermissions(false, false);

        setEnvironment(true, false, false);
        machine.reset();

        assertState(Posture.STAND, Gait.IDLE, Vertical.GROUND);
        assertFinalPermissions(true, true);
    }

    @Test
    void stopThenStartRefreshesPermissions() {
        enterPosture(Posture.RAGDOLL);
        assertFinalPermissions(false, false);

        setEnvironment(true, false, false);
        machine.stop();
        machine.start();

        assertState(Posture.STAND, Gait.IDLE, Vertical.GROUND);
        assertFinalPermissions(true, true);
    }

    @Test
    void stateEnumsAndOneHotFlagsStayConsistentAcrossTransitions() {
        assertOneHotConsistency();

        setMovement(true, false, false, 1f);
        machine.progress(TEST_DT);
        assertOneHotConsistency();

        setEnvironment(false, false, false);
        machine.progress(TEST_DT);
        assertOneHotConsistency();

        setEnvironment(false, true, false);
        machine.progress(TEST_DT);
        assertOneHotConsistency();

        variables.set(StateVariableKeys.IS_DEAD, true);
        machine.progress(TEST_DT);
        assertOneHotConsistency();
    }

    @Test
    void dodgeCarriesItsElapsedTimeAcrossTakeoffAndLandingWithoutRetriggeringModeEdges() {
        configureModes("""
                {"walk":{"transitions":[{"slide":"event.dodge"}]},
                 "slide":{"transitions":[{"walk":"event.dodge"}]}}
                """);
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit() | LocomotionMode.SLIDE.bit());
        setMovement(true, false, false, 2);
        machine.progress(TEST_DT);
        float modifier = variables.get(MOVE_SPEED_MODIFIER);
        machine.broadcastEvent("dodge");
        machine.progress(.08f);
        setEnvironment(false, false, false);
        machine.progress(.07f);
        assertState(Posture.AIR, Gait.DODGE, Vertical.FALL);
        assertEquals(modifier, variables.get(MOVE_SPEED_MODIFIER));
        setEnvironment(true, false, false);
        machine.progress(.12f);
        assertState(Posture.STAND, Gait.DODGE, Vertical.GROUND);
        assertEquals(modifier, variables.get(MOVE_SPEED_MODIFIER));
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        machine.progress(.12f);
        assertEquals(Gait.DODGE, variables.get(GAIT));
        machine.progress(.02f);
        assertState(Posture.STAND, Gait.JOG, Vertical.GROUND);
    }

    @Test
    void sustainedBoostFollowsPushOffAndCanResumeWithoutAnotherJump() {
        variables.set(AIR_BOOST_REQUEST, LocomotionMode.WALK.bit());
        variables.set(KCC_JUMP_BOOSTING, true);
        enterPosture(Posture.AIR);
        assertState(Posture.AIR, Gait.IDLE, Vertical.JUMP_BOOST);
        variables.set(KCC_JUMP_BOOSTING, false);
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.IDLE, Vertical.AIR_BOOST);
        assertOneHotConsistency();
        assertFalse(variables.get(CAN_JUMP));
        variables.set(AIR_BOOST_REQUEST, 0);
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.IDLE, Vertical.FALL);
        variables.set(AIR_BOOST_REQUEST, LocomotionMode.WALK.bit());
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.IDLE, Vertical.AIR_BOOST);
        setEnvironment(true, false, false);
        machine.progress(TEST_DT);
        assertState(Posture.STAND, Gait.IDLE, Vertical.GROUND);
        assertOneHotConsistency();
    }

    @Test
    void descentRequiresFallingAndYieldsToBoostAndTouchdown() {
        variables.set(DESCENT_ASSIST_REQUEST, LocomotionMode.WALK.bit());
        enterPosture(Posture.AIR);
        variables.set(StateVariableKeys.VERTICAL_SPEED, 1f);
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.IDLE, Vertical.FALL);
        variables.set(StateVariableKeys.VERTICAL_SPEED, -6f);
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.IDLE, Vertical.DESCENT_ASSIST);
        assertOneHotConsistency();
        variables.set(AIR_BOOST_REQUEST, LocomotionMode.WALK.bit());
        progress(2);
        assertState(Posture.AIR, Gait.IDLE, Vertical.AIR_BOOST);
        variables.set(AIR_BOOST_REQUEST, 0);
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.IDLE, Vertical.DESCENT_ASSIST);
        setEnvironment(true, false, false);
        machine.progress(TEST_DT);
        assertState(Posture.STAND, Gait.IDLE, Vertical.GROUND);
        assertOneHotConsistency();
    }

    @Test
    void descentResumesAfterDodgeAndHonorsTheActiveModeAndHover() {
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit()
                | LocomotionMode.HOVER.bit());
        variables.set(DESCENT_ASSIST_REQUEST, LocomotionMode.DRIVE.bit());
        enterPosture(Posture.AIR);
        variables.set(StateVariableKeys.VERTICAL_SPEED, -8f);
        machine.progress(TEST_DT);
        assertEquals(Vertical.FALL, variables.get(VERTICAL));
        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.progress(TEST_DT);
        variables.set(EVENT_TOGGLE_DRIVE, false);
        assertEquals(Vertical.DESCENT_ASSIST, variables.get(VERTICAL));
        machine.broadcastEvent("dodge");
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.DODGE, Vertical.FALL);
        progress(20);
        assertEquals(Vertical.DESCENT_ASSIST, variables.get(VERTICAL));
        variables.set(DESCENT_ASSIST_REQUEST, 0);
        machine.progress(TEST_DT);
        assertEquals(Vertical.FALL, variables.get(VERTICAL));
        variables.set(DESCENT_ASSIST_REQUEST, LocomotionMode.DRIVE.bit());
        machine.progress(TEST_DT);
        variables.set(EVENT_TOGGLE_FLY, true);
        machine.progress(TEST_DT);
        assertEquals(Vertical.HOVER, variables.get(VERTICAL));
        assertOneHotConsistency();
    }

    @Test
    void airBoostHonorsTargetModeAuthorityHoverAndStun() {
        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit()
                | LocomotionMode.HOVER.bit());
        variables.set(AIR_BOOST_REQUEST, LocomotionMode.DRIVE.bit());
        enterPosture(Posture.AIR);
        assertEquals(Vertical.FALL, variables.get(VERTICAL));
        variables.set(EVENT_TOGGLE_DRIVE, true);
        machine.progress(TEST_DT);
        assertEquals(Vertical.AIR_BOOST, variables.get(VERTICAL));
        machine.progress(TEST_DT);
        variables.set(EVENT_TOGGLE_DRIVE, false);
        assertEquals(Vertical.FALL, variables.get(VERTICAL));
        variables.set(AIR_BOOST_REQUEST, LocomotionMode.WALK.bit());
        machine.broadcastEvent("stun");
        machine.progress(TEST_DT);
        assertState(Posture.AIR, Gait.STUN, Vertical.FALL);
        progress(20);
        assertEquals(Vertical.AIR_BOOST, variables.get(VERTICAL));
        variables.set(EVENT_TOGGLE_FLY, true);
        machine.progress(TEST_DT);
        assertEquals(Vertical.HOVER, variables.get(VERTICAL));
        assertOneHotConsistency();
    }

    @Test
    void flightNeedsAirAndAuthorityAndSharesTheGroundReturnWithHover() {
        int ground = LocomotionMode.WALK.bit() | LocomotionMode.SLIDE.bit();
        int all = ground | LocomotionMode.HOVER.bit() | LocomotionMode.FLIGHT.bit();
        variables.set(LOCOMOTION_MODES, all);
        variables.set(EVENT_TOGGLE_DRIVE, true);
        progress(1);
        variables.set(EVENT_TOGGLE_DRIVE, false);
        variables.set(EVENT_TOGGLE_FLIGHT, true);
        progress(1);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        setEnvironment(false, false, false);
        variables.set(LOCOMOTION_MODES, ground);
        progress(1);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        variables.set(LOCOMOTION_MODES, all);
        progress(1);
        variables.set(EVENT_TOGGLE_FLIGHT, false);
        assertEquals(LocomotionMode.FLIGHT, variables.get(LOCOMOTION_MODE));
        assertEquals(Vertical.FLY, variables.get(VERTICAL));
        assertEquals("flight", machine.snapshotStates().get("logic.locomotion"));
        assertFinalPermissions(true, false);
        variables.set(EVENT_TOGGLE_FLY, true);
        progress(1);
        variables.set(EVENT_TOGGLE_FLY, false);
        assertEquals(LocomotionMode.HOVER, variables.get(LOCOMOTION_MODE));
        assertEquals(Vertical.HOVER, variables.get(VERTICAL));
        variables.set(EVENT_TOGGLE_FLIGHT, true);
        progress(1);
        assertEquals(LocomotionMode.FLIGHT, variables.get(LOCOMOTION_MODE));
        assertEquals(LocomotionMode.SLIDE, variables.get(RETURN_MODE));
        progress(1);
        variables.set(EVENT_TOGGLE_FLIGHT, false);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        assertEquals(Vertical.FALL, variables.get(VERTICAL));
    }

    @Test
    void configuredFlightEdgesRespectLandingAndLossOfPower() {
        configureModes("""
                {"walk":{"transitions":[{"flight":"event.launch"}]},
                 "flight":{"transitions":[{"hover":"event.hold"}]}}
                """);
        int modes = LocomotionMode.WALK.bit() | LocomotionMode.HOVER.bit() | LocomotionMode.FLIGHT.bit();
        variables.set(LOCOMOTION_MODES, modes);
        machine.broadcastEvent("launch");
        progress(1);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        setEnvironment(false, false, false);
        progress(1);
        machine.broadcastEvent("launch");
        progress(1);
        assertEquals(LocomotionMode.FLIGHT, variables.get(LOCOMOTION_MODE));
        machine.broadcastEvent("hold");
        progress(1);
        assertEquals(LocomotionMode.HOVER, variables.get(LOCOMOTION_MODE));
        variables.set(EVENT_TOGGLE_FLIGHT, true);
        progress(1);
        variables.set(EVENT_TOGGLE_FLIGHT, false);
        variables.set(LOCOMOTION_MODES, modes & ~LocomotionMode.FLIGHT.bit());
        progress(1);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        assertEquals(Vertical.FALL, variables.get(VERTICAL));
        variables.set(LOCOMOTION_MODES, modes);
        machine.broadcastEvent("launch");
        progress(1);
        assertEquals(Vertical.FLY, variables.get(VERTICAL));
        setEnvironment(true, false, false);
        progress(1);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        assertFalse(variables.get(IS_FLYING));
    }

    @Test void speedExitReadsCurrentReverseInputAndGivesManualModeRequestsPriority() {
        configureModes("""
                {"flight":{"transitions":[{"slide":"q.input_forward() < -0.2 && q.air_speed() < 10"}]}}
                """);
        int modes = LocomotionMode.WALK.bit() | LocomotionMode.SLIDE.bit()
                | LocomotionMode.FLIGHT.bit() | LocomotionMode.HOVER.bit();
        variables.set(LOCOMOTION_MODES, modes);
        setEnvironment(false, false, false);
        variables.set(EVENT_TOGGLE_FLIGHT, true);
        progress(1);
        variables.set(EVENT_TOGGLE_FLIGHT, false);
        setMovement(true, false, false, 6);
        progress(1);
        assertEquals(LocomotionMode.FLIGHT, variables.get(LOCOMOTION_MODE));
        variables.set(StateVariableKeys.VERTICAL_SPEED, -8f);
        variables.set(StateVariableKeys.INPUT_FORWARD, -1f);
        progress(1);
        assertEquals(LocomotionMode.FLIGHT, variables.get(LOCOMOTION_MODE));
        variables.set(StateVariableKeys.VERTICAL_SPEED, 0f);
        variables.set(EVENT_TOGGLE_FLY, true);
        progress(1);
        assertEquals(LocomotionMode.HOVER, variables.get(LOCOMOTION_MODE));
        variables.set(EVENT_TOGGLE_FLY, false);
        variables.set(EVENT_TOGGLE_FLIGHT, true);
        progress(1);
        assertEquals(LocomotionMode.FLIGHT, variables.get(LOCOMOTION_MODE));
        variables.set(EVENT_TOGGLE_FLIGHT, false);
        variables.set(LOCOMOTION_MODES, modes & ~LocomotionMode.SLIDE.bit());
        progress(1);
        assertEquals(LocomotionMode.FLIGHT, variables.get(LOCOMOTION_MODE));
        variables.set(LOCOMOTION_MODES, modes);
        progress(1);
        assertEquals(LocomotionMode.SLIDE, variables.get(LOCOMOTION_MODE));
        assertEquals(Vertical.FALL, variables.get(VERTICAL));
        assertEquals(LocomotionMode.SLIDE, variables.get(RETURN_MODE));
    }
}
