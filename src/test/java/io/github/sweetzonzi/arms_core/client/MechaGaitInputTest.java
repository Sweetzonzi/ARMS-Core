package io.github.sweetzonzi.arms_core.client;

import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload.BIT_TRY_CROUCH;
import static io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload.BIT_TRY_SPRINT;
import static io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload.BIT_TRY_WALK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MechaGaitInputTest {
    private final ARMSClient.GaitInput input = new ARMSClient.GaitInput();

    @Test
    void crouchAndDescentNeverChooseAGear() {
        assertEquals(BIT_TRY_CROUCH, input.advance(false, false, false, true));
        assertEquals(BIT_TRY_CROUCH, input.advance(true, false, false, true));
        assertEquals(BIT_TRY_SPRINT | BIT_TRY_CROUCH, input.advance(true, false, true, true));
        assertEquals(BIT_TRY_SPRINT, input.advance(true, false, false, false));
        assertEquals(BIT_TRY_SPRINT | BIT_TRY_CROUCH, input.advance(true, false, false, true));
        assertEquals(0, input.advance(false, false, false, false));
    }

    @Test
    void jumpDoubleTapConsumesOnlyTheSecondPressAndExpiresAtSevenTicks() {
        assertFalse(input.pressJump(true));
        for (int i = 0; i < 6; i++) input.advance(false, false, false, false);
        assertTrue(input.pressJump(true));
        assertFalse(input.pressJump(true));
        for (int i = 0; i < 7; i++) input.advance(false, false, false, false);
        assertFalse(input.pressJump(true));
        assertTrue(input.pressJump(true));
    }

    @Test
    void jumpDoubleTapCannotCarryAcrossTargetsOrMissingHoverCapability() {
        assertFalse(input.pressJump(false));
        assertFalse(input.pressJump(false));
        assertFalse(input.pressJump(true));
        input.clear();
        assertFalse(input.pressJump(true));
        assertFalse(input.pressJump(false));
        assertFalse(input.pressJump(true));
        assertEquals(0, input.advance(true, true, false, false));
        assertTrue(input.pressJump(true));
        input.advance(false, false, false, true);
        assertEquals(BIT_TRY_SPRINT | BIT_TRY_CROUCH, input.advance(true, true, false, true));
    }

    @Test
    void walkIsIndependentOfCrouchAndSurvivesAStop() {
        assertEquals(0, input.advance(true, true, false, false));
        input.toggleWalk();
        assertEquals(BIT_TRY_WALK, input.advance(true, true, false, false));
        assertEquals(BIT_TRY_WALK, input.advance(false, false, false, false));
        assertEquals(BIT_TRY_WALK | BIT_TRY_CROUCH, input.advance(true, false, false, true));
        assertEquals(BIT_TRY_WALK, input.advance(true, false, false, false));
        input.toggleWalk();
        assertEquals(0, input.advance(true, false, false, false));
        assertEquals(BIT_TRY_CROUCH, input.advance(true, false, false, true));
        assertEquals(0, input.advance(true, false, false, false));
    }

    @Test
    void sprintKeyExitsWalkEvenWhenStationary() {
        input.toggleWalk();
        assertEquals(0, input.advance(false, false, true, false));
        assertEquals(0, input.advance(true, false, false, false));
        input.toggleWalk();
        assertEquals(BIT_TRY_SPRINT, input.advance(true, false, true, false));
        assertEquals(BIT_TRY_SPRINT, input.advance(true, true, false, false));
        assertEquals(0, input.advance(false, false, false, false));
        assertEquals(0, input.advance(true, false, false, false));
    }

    @Test
    void doubleTapExitsWalkAndWalkKeyEndsSprint() {
        input.toggleWalk();
        assertEquals(BIT_TRY_WALK, input.advance(true, true, false, false));
        input.advance(false, false, false, false);
        assertEquals(BIT_TRY_SPRINT, input.advance(true, true, false, false));
        input.advance(false, false, false, false);
        assertEquals(0, input.advance(true, true, false, false));
        input.advance(true, true, true, false);
        input.toggleWalk();
        assertEquals(BIT_TRY_WALK, input.advance(true, true, false, false));
    }

    @Test
    void dodgeClearsWalkAndPendingDoubleTap() {
        input.toggleWalk();
        input.advance(true, true, false, false);
        input.advance(false, false, false, false);
        input.onDodge();
        assertEquals(0, input.advance(true, true, false, false));
        input.toggleWalk();
        input.onDodge();
        assertEquals(0, input.advance(true, true, false, false));
    }

    @Test
    void changingTargetClearsGaitAndDoubleTap() {
        input.toggleWalk();
        input.advance(true, true, false, false);
        input.advance(false, false, false, false);
        input.clear();
        assertEquals(0, input.advance(true, true, false, false));
        input.advance(true, true, true, false);
        input.clear();
        assertEquals(0, input.advance(true, false, false, false));
    }
}
