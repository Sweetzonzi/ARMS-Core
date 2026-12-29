package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MechaEventWindowTest {
    @Test
    void aTapCountsOnceEvenWhenItsPacketIsRepeated() {
        var window = new ARMSClient.EventWindow();
        window.queue(MechaEvent.JUMP_PRESS);
        assertTrue(window.justQueued(MechaEvent.JUMP_PRESS));
        window.sent();
        assertFalse(window.justQueued(MechaEvent.JUMP_PRESS));
        assertEquals(1 << MechaEvent.JUMP_PRESS.ordinal(), window.bits());
    }

    @Test
    void jumpReleaseDuringResendDoesNotRepeatModeSwitch() {
        var window = new ARMSClient.EventWindow();
        window.queue(MechaEvent.TOGGLE_DRIVE);
        int sequence = window.sequence();
        window.sent();
        assertEquals(sequence, window.sequence());
        assertEquals(1 << MechaEvent.TOGGLE_DRIVE.ordinal(), window.bits());
        window.queue(MechaEvent.JUMP_RELEASE);
        assertEquals(sequence + 1, window.sequence());
        assertEquals(1 << MechaEvent.JUMP_RELEASE.ordinal(), window.bits());
        window.queue(MechaEvent.DODGE);
        int combined = (1 << MechaEvent.JUMP_RELEASE.ordinal()) | (1 << MechaEvent.DODGE.ordinal());
        for (int i = 0; i < 3; i++) {
            assertEquals(sequence + 1, window.sequence());
            assertEquals(combined, window.bits());
            window.sent();
        }
        assertEquals(0, window.bits());
        window.queue(MechaEvent.TOGGLE_DRIVE);
        assertEquals(sequence + 2, window.sequence());
        window.clear();
        assertEquals(0, window.bits());
    }

    /** 同批重发保留首次按下的方向，下一批事件不能继承。 */
    @Test
    void dodgeDirectionBelongsToTheEventBatch() {
        var window = new ARMSClient.EventWindow();
        var left = WorldDirection.relative(90, 0, 1);
        window.queueDodge(left);
        window.queueDodge(WorldDirection.relative(90, 0, -1));
        window.queue(MechaEvent.JUMP_RELEASE);
        window.sent();
        assertEquals(left, window.dodgeWorld());
        window.queue(MechaEvent.TOGGLE_PRONE);
        assertEquals(WorldDirection.NONE, window.dodgeWorld());
    }
}
