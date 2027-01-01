package io.github.sweetzonzi.arms_core.common.control.state;

import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.preset.GaitSubGraphs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.DRIVE_GEARS;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.ENERGY;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.GAIT;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.GAIT_CAN_JUMP;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.GAIT_CAN_MOVE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.LOCOMOTION_MODE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.LOCOMOTION_MODES;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.MOVE_SPEED_MODIFIER;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.WALK_GEARS;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.WALK_OVERSPEED;
import static io.github.sweetzonzi.arms_core.common.control.state.domain.Gait.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GaitSubGraphsTest extends LogicStateMachineTestSupport {

    static Stream<Arguments> groundGears() {
        return Stream.of(LocomotionMode.WALK, LocomotionMode.DRIVE).flatMap(mode -> Stream.of(
                Arguments.of(mode, 0, IDLE,  IDLE,  IDLE),
                Arguments.of(mode, 1, CREEP, CREEP, CREEP),
                Arguments.of(mode, 2, JOG,   JOG,   JOG),
                Arguments.of(mode, 3, JOG,   CREEP, JOG),
                Arguments.of(mode, 4, IDLE,  IDLE,  SPRINT),
                Arguments.of(mode, 5, CREEP, CREEP, SPRINT),
                Arguments.of(mode, 6, JOG,   JOG,   SPRINT),
                Arguments.of(mode, 7, JOG,   CREEP, SPRINT)));
    }

    @ParameterizedTest
    @MethodSource("groundGears")
    void everyCombinationSelectsOnlyAvailableGears(LocomotionMode mode, int mask, Gait normal, Gait slow, Gait fast) {
        variables.set(LOCOMOTION_MODES, mode.bit());
        variables.set(mode == LocomotionMode.WALK ? WALK_GEARS : DRIVE_GEARS, mask);
        setMovement(true, false, false, 0f);
        machine.progress(TEST_DT);
        assertEquals(mode, variables.get(LOCOMOTION_MODE));
        assertEquals(normal, variables.get(GAIT));
        assertFinalPermissions(normal != Gait.IDLE, true);

        setMovement(true, true, false, 0f);
        machine.progress(TEST_DT);
        assertEquals(slow, variables.get(GAIT));

        setMovement(true, false, true, 0f);
        machine.progress(TEST_DT);
        boolean entersJog = fast == SPRINT && slow != JOG && (JOG.bit() & mask) != 0;
        assertEquals(entersJog ? JOG : fast, variables.get(GAIT));
        machine.progress(TEST_DT);
        assertEquals(fast, variables.get(GAIT));
        assertEquals(fast.molangName(), machine.snapshotStates().get("logic.stand_gait"));
        assertOneHotConsistency();

        variables.set(ENERGY, 0f);
        machine.progress(TEST_DT);
        assertEquals(normal, variables.get(GAIT));
        assertFinalPermissions(normal != Gait.IDLE, true);
    }

    @Test
    void overspeedUsesSeparateEntryAndRecoveryThresholdsAndRequiresCalibration() {
        float limit = 4f;
        float middle = limit + (GaitSubGraphs.DRIFT_ENTRY_SPEED_THRESHOLD + GaitSubGraphs.STOP_SPEED_THRESHOLD) / 2;
        assertFalse(GaitSubGraphs.walkOverspeed(middle, limit, false));
        assertTrue(GaitSubGraphs.walkOverspeed(middle, limit, true));
        assertTrue(GaitSubGraphs.walkOverspeed(limit + 1f, limit, false));
        assertFalse(GaitSubGraphs.walkOverspeed(limit, limit, true));
        assertFalse(GaitSubGraphs.walkOverspeed(middle, 0f, true));
    }

    @Test
    void switchingToWalkAtSpeedDriftsImmediatelyAndKeepsRespondingToInput() {
        variables.set(LOCOMOTION_MODES, LocomotionMode.DRIVE.bit());
        variables.set(WALK_OVERSPEED, true);
        setMovement(true, false, false, 6f);
        machine.progress(TEST_DT);
        assertEquals(JOG, variables.get(GAIT));

        variables.set(LOCOMOTION_MODES, LocomotionMode.WALK.bit());
        machine.progress(TEST_DT);
        assertEquals(LocomotionMode.WALK, variables.get(LOCOMOTION_MODE));
        assertEquals(DRIFT, variables.get(GAIT));
        assertEquals(JOG, GaitSubGraphs.driveGear(variables));
        assertEquals(Posture.STAND.speedModifier(), variables.get(MOVE_SPEED_MODIFIER));
        assertFinalPermissions(true, true);
        assertOneHotConsistency();

        setMovement(false, false, false, 6f);
        machine.progress(TEST_DT);
        assertEquals(DRIFT, variables.get(GAIT));
        assertEquals(DRIFT, GaitSubGraphs.driveGear(variables));
        assertEquals(0f, variables.get(MOVE_SPEED_MODIFIER));

        setMovement(true, true, false, 6f);
        machine.progress(TEST_DT);
        assertEquals(DRIFT, variables.get(GAIT));
        assertEquals(CREEP, GaitSubGraphs.driveGear(variables));
        assertEquals(Posture.STAND.speedModifier(), variables.get(MOVE_SPEED_MODIFIER));
        variables.set(WALK_OVERSPEED, false);
        setMovement(true, true, false, 1f);
        machine.progress(TEST_DT);
        assertEquals(CREEP, variables.get(GAIT));
        assertOneHotConsistency();
    }

    @Test
    void highSpeedInTheAirDoesNotForceWalkDrift() {
        variables.set(WALK_OVERSPEED, true);
        enterPosture(Posture.AIR);
        setMovement(true, false, false, 6f);
        progress(2);
        assertEquals(JOG, variables.get(GAIT));
    }

    @Test
    void sprintOnlyDriveNeedsPermissionAndCoastsOnRelease() {
        variables.set(WALK_GEARS, Gait.SPRINT.bit());
        setMovement(true, false, true, 0f);
        machine.progress(TEST_DT);
        assertEquals(Gait.SPRINT, variables.get(GAIT));
        setMovement(true, false, false, 1f);
        machine.progress(TEST_DT);
        assertEquals(Gait.DRIFT, variables.get(GAIT));
        assertEquals(0f, variables.get(MOVE_SPEED_MODIFIER));
        assertFinalPermissions(false, true);
        setMovement(true, false, true, 1f);
        machine.progress(TEST_DT);
        assertEquals(Gait.SPRINT, variables.get(GAIT));

        enterPosture(Posture.PRONE);
        progress(2);
        assertEquals(Gait.DRIFT, variables.get(GAIT));
        assertFinalPermissions(false, false);
    }

    @Test
    void changingLegsRechecksGaitWithoutInterruptingTimedActions() {
        enterSprint();
        variables.set(WALK_GEARS, Gait.CREEP.bit());
        machine.progress(TEST_DT);
        assertEquals(Gait.CREEP, variables.get(GAIT));

        machine.broadcastEvent("dodge");
        variables.set(WALK_GEARS, Gait.SPRINT.bit());
        progress(7);
        assertEquals(Gait.DODGE, variables.get(GAIT));
        machine.progress(TEST_DT);
        assertEquals(Gait.SPRINT, variables.get(GAIT));

        machine.broadcastEvent("stun");
        variables.set(WALK_GEARS, Gait.CREEP.bit());
        progress(15);
        assertEquals(Gait.STUN, variables.get(GAIT));
        machine.progress(TEST_DT);
        assertEquals(Gait.CREEP, variables.get(GAIT));
        assertFinalPermissions(true, true);
        assertOneHotConsistency();
    }

    @Test
    void airborneMoveWithoutJogUsesSlowGearEvenWhenSprintIsHeld() {
        variables.set(WALK_GEARS, Gait.CREEP.bit());
        enterPosture(Posture.AIR);
        setMovement(true, false, true, 1f);
        progress(2);
        assertEquals(Gait.CREEP, variables.get(GAIT));
        assertFinalPermissions(true, false);
    }

    @ParameterizedTest
    @EnumSource(value = Posture.class, names = {"RIDING", "RAGDOLL"})
    void posturesWithoutAnActiveGaitEndSprint(Posture posture) {
        enterSprint();
        enterPosture(posture);
        assertEquals(Gait.IDLE, variables.get(GAIT));
        assertEquals(0f, variables.get(MOVE_SPEED_MODIFIER));
        assertFinalPermissions(false, false);
        assertOneHotConsistency();
    }

    @Test
    void idleDoesNotOscillateAtRest() {
        setMovement(false, false, false, 0f);

        progress(20);

        assertEquals(Gait.IDLE, variables.get(GAIT));
    }

    @ParameterizedTest
    @CsvSource({
            "0.05, IDLE",
            "0.15, IDLE",
            "0.151, DRIFT"
    })
    void idleUsesHigherDriftEntryThreshold(float speed, Gait expected) {
        setMovement(false, false, false, speed);

        machine.progress(TEST_DT);

        assertEquals(expected, variables.get(GAIT));
    }

    @Test
    void driftUsesLowerStopThreshold() {
        setMovement(false, false, false, 0.151f);
        machine.progress(TEST_DT);
        assertEquals(Gait.DRIFT, variables.get(GAIT));

        setMovement(false, false, false, 0.051f);
        progress(5);
        assertEquals(Gait.DRIFT, variables.get(GAIT));

        setMovement(false, false, false, 0.05f);
        machine.progress(TEST_DT);
        assertEquals(Gait.IDLE, variables.get(GAIT));
    }

    @ParameterizedTest
    @CsvSource({
            "0.05, IDLE",
            "0.051, DRIFT"
    })
    void jogBranchesToIdleOrDriftWhenInputStops(float speed, Gait expected) {
        setMovement(true, false, false, 1f);
        machine.progress(TEST_DT);
        assertEquals(Gait.JOG, variables.get(GAIT));

        setMovement(false, false, false, speed);
        machine.progress(TEST_DT);

        assertEquals(expected, variables.get(GAIT));
    }

    @Test
    void walkKeySwitchesBetweenJogAndCreep() {
        setMovement(true, false, false, 1f);
        machine.progress(TEST_DT);
        assertEquals(Gait.JOG, variables.get(GAIT));

        setMovement(true, true, false, 1f);
        machine.progress(TEST_DT);
        assertEquals(Gait.CREEP, variables.get(GAIT));

        setMovement(true, false, false, 1f);
        machine.progress(TEST_DT);
        assertEquals(Gait.JOG, variables.get(GAIT));
    }

    @Test
    void walkRequestInAirDoesNotCreep() {
        enterPosture(Posture.AIR);

        setMovement(true, true, false, 1f);
        machine.progress(TEST_DT);

        assertEquals(Gait.JOG, variables.get(GAIT),
                "慢走是地面步态：空中撤回该请求只保留常速");
    }

    @Test
    void sprintRequiresInputSprintKeyAndEnergy() {
        enterSprint();

        assertEquals(Gait.SPRINT, variables.get(GAIT));
    }

    @Test
    void sprintSwitchesDirectlyToCreepWhenWalkKeyIsPressed() {
        enterSprint();

        setMovement(true, true, true, 1f);
        machine.progress(TEST_DT);

        assertEquals(Gait.CREEP, variables.get(GAIT));
    }

    @ParameterizedTest
    @CsvSource({
            "0.05, IDLE",
            "0.051, DRIFT"
    })
    void sprintBranchesByResidualSpeedWhenInputStops(float speed, Gait expected) {
        enterSprint();

        setMovement(false, false, false, speed);
        machine.progress(TEST_DT);

        assertEquals(expected, variables.get(GAIT));
    }

    @Test
    void sprintExitsWhenEnergyIsDepleted() {
        enterSprint();

        variables.set(ENERGY, 0f);
        machine.progress(TEST_DT);

        assertEquals(Gait.JOG, variables.get(GAIT));
    }

    @Test
    void zeroEnergyPreventsSprintEntry() {
        variables.set(ENERGY, 0f);
        setMovement(true, false, true, 1f);

        progress(3);

        assertEquals(Gait.JOG, variables.get(GAIT));
    }

    // ═══════════════════════════════════════════════
    // 时长型状态（item 5：dodge / stun 驻留时长退出）
    // ═══════════════════════════════════════════════

    @Test
    void dodgeLastsForDurationThenExitsBySpeed() {
        setMovement(true, false, false, 1f);
        machine.progress(TEST_DT);
        assertEquals(Gait.JOG, variables.get(GAIT));

        machine.broadcastEvent("dodge");
        assertEquals(Gait.DODGE, variables.get(GAIT));

        // 时长内保持 dodge：0.4s @ 20tps，7 帧后 stateTime=0.35 < 0.4
        setMovement(false, false, false, 0f);
        progress(7);
        assertEquals(Gait.DODGE, variables.get(GAIT));

        // 第 8 帧 stateTime=0.4 → 无输入且速度归零 → idle
        machine.progress(TEST_DT);
        assertEquals(Gait.IDLE, variables.get(GAIT));
    }

    @Test
    void dodgeExitsToDriftWhenResidualSpeedRemains() {
        setMovement(true, false, false, 1f);
        machine.progress(TEST_DT);
        machine.broadcastEvent("dodge");

        // 时长结束后无输入但有残余速度 → drift
        setMovement(false, false, false, 1f);
        progress(8);

        assertEquals(Gait.DRIFT, variables.get(GAIT));
    }

    @Test
    void stunEnteredByEventBlocksInputAndLastsForDuration() {
        setMovement(true, false, false, 1f);
        machine.progress(TEST_DT);
        assertEquals(Gait.JOG, variables.get(GAIT));

        machine.broadcastEvent("stun");
        assertEquals(Gait.STUN, variables.get(GAIT));
        assertFalse(variables.get(GAIT_CAN_MOVE));
        assertFalse(variables.get(GAIT_CAN_JUMP));

        // 时长内保持硬直：0.8s @ 20tps，15 帧后 stateTime=0.75 < 0.8
        setMovement(false, false, false, 0f);
        progress(15);
        assertEquals(Gait.STUN, variables.get(GAIT));

        // 第 16 帧 stateTime=0.8 → 解除 → idle
        machine.progress(TEST_DT);
        assertEquals(Gait.IDLE, variables.get(GAIT));
    }

    @Test
    void stunCanBeEnteredFromSprint() {
        enterSprint();

        machine.broadcastEvent("stun");

        assertEquals(Gait.STUN, variables.get(GAIT));
        assertFalse(variables.get(GAIT_CAN_MOVE));
    }

    // ═══════════════════════════════════════════════
    // 各档共用姿态修正，闪避保留进入前的值
    // ═══════════════════════════════════════════════

    @ParameterizedTest
    @CsvSource({
            "STAND, CREEP", "STAND, JOG", "STAND, SPRINT",
            "CROUCH, CREEP", "CROUCH, JOG", "PRONE, CREEP", "PRONE, JOG"
    })
    void activeGaitsUseOnlyPostureScale(Posture posture, Gait gait) {
        enterPosture(posture);
        variables.set(ENERGY, 100f);
        setMovement(true, gait == Gait.CREEP, gait == Gait.SPRINT, 1f);
        progress(2);

        assertEquals(gait, variables.get(GAIT));
        assertEquals(posture.speedModifier(), variables.get(MOVE_SPEED_MODIFIER), 1.0e-6f);
    }

    @Test
    void dodgePreservesTheSpeedModifierAndKeepsMoving() {
        enterSprint();
        float sprintModifier = variables.get(MOVE_SPEED_MODIFIER);
        assertEquals(Gait.SPRINT, variables.get(GAIT));
        assertEquals(1f, sprintModifier, 1.0e-6f);

        machine.broadcastEvent("dodge");

        assertEquals(Gait.DODGE, variables.get(GAIT));
        assertEquals(sprintModifier, variables.get(MOVE_SPEED_MODIFIER), 1.0e-6f,
                "dodge 必须保留进入前的倍率");
        assertTrue(variables.get(GAIT_CAN_MOVE), "dodge 期间仍应允许自主移动");
        assertTrue(variables.get(GAIT_CAN_JUMP), "dodge 不禁用跳跃");
    }
}
