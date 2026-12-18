package io.github.sweetzonzi.arms_core.common.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DriveIntentTest {
    @Test
    void freeMovementTurnsBeforeAcceleratingAndNeverReverses() {
        var back = WorldDirection.relative(0, -1, 0);
        var request = DriveIntent.resolve(back, WorldDirection.NONE, 0, 0, false, (float) Math.toRadians(360));
        assertEquals(180, Math.abs(request.yaw()), 1e-4);
        assertEquals(0, request.throttle());
        assertEquals(1, DriveIntent.resolve(back, WorldDirection.NONE, 180, 180, false, (float) Math.toRadians(360)).throttle());
        var left = DriveIntent.resolve(WorldDirection.relative(0, 0, 1), WorldDirection.NONE, 0, 0, false, (float) Math.toRadians(360));
        assertEquals(-90, left.yaw(), 1e-4);
        assertEquals(0, left.throttle());
    }

    @Test
    void aimedKeysUseCameraBasisWithoutTurningTowardTheCamera() {
        for (int yaw : new int[]{0, 71, 179, -125}) {
            var front = WorldDirection.relative(yaw, 1, 0);
            for (int forward = -1; forward <= 1; forward++) {
                for (int left = -1; left <= 1; left++) {
                    var move = WorldDirection.relative(yaw, forward, left);
                    var input = DriveIntent.resolve(move, front, 12, 12, false, (float) Math.toRadians(360));
                    assertEquals(forward, input.throttle());
                    assertEquals(-left, Math.signum(input.yaw() - 12));
                    assertEquals(left != 0, input.steering());
                }
            }
            var release = DriveIntent.resolve(WorldDirection.NONE, front, 12, 75, true, 360);
            assertEquals(12, release.yaw());
            assertEquals(0, release.throttle());
        }
    }
}
