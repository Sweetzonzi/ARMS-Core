package io.github.sweetzonzi.arms_core.client;

import org.junit.jupiter.api.Test;

import static io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload.BIT_TRY_CROUCH;
import static io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload.BIT_TRY_SPRINT;
import static io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload.BIT_TRY_WALK;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MechaGaitInputTest {
    private final ARMSClient.GaitInput input = new ARMSClient.GaitInput();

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
        assertEquals(BIT_TRY_WALK | BIT_TRY_CROUCH, input.advance(true, false, false, true));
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
