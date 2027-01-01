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
    void aimedCameraChoosesTheSameHeadingForOppositeDiagonalsAcrossWorldYawSeams() {
        for (int yaw : new int[]{0, 71, 179, -125}) {
            for (int left = -1; left <= 1; left++) {
                var forward = WorldDirection.relative(yaw, 1, left);
                var backward = WorldDirection.relative(yaw, -1, -left);
                var ahead = DriveIntent.directional(forward, yaw, yaw, 1);
                var reverse = DriveIntent.directional(backward, yaw, yaw, -1);
                assertEquals(0, Math.IEEEremainder(ahead.yaw() - yaw + 45 * left, 360), 1e-4);
                assertEquals(0, Math.IEEEremainder(reverse.yaw() - ahead.yaw(), 360), 1e-4);
                assertEquals(left == 0 ? 1 : Math.sqrt(.5), ahead.throttle(), 1e-5);
                assertEquals(-ahead.throttle(), reverse.throttle(), 1e-5);
                assertEquals(-1, DriveIntent.directional(backward, reverse.yaw(), yaw, -1).throttle(), 1e-5);
            }
        }
    }

    @Test
    void aimedDriveHoldsTheThrottleUntilTheSelectedEndCanMoveTowardTheRequest() {
        var south = new WorldDirection(0, 1);
        assertEquals(0, DriveIntent.directional(south, 0, 0, -1).throttle());
        assertEquals(0, DriveIntent.directional(south, 90, 0, -1).throttle());
        assertEquals(-.5, DriveIntent.directional(south, 120, 0, -1).throttle(), 1e-5);
        assertEquals(0, DriveIntent.directional(south, 120, 0, 1).throttle());
        assertEquals(1, DriveIntent.directional(south, 0, 0, 1).throttle());
    }

    @Test
    void lateralDriveUsesTheClosestEndAndKeepsTheLastHeadingNearATie() {
        var right = WorldDirection.relative(0, 0, -1);
        var left = WorldDirection.relative(0, 0, 1);
        assertEquals(90, DriveIntent.directional(right, 0, 0, 0).yaw(), 1e-5);
        for (float jitter : new float[]{-6, 0, 6}) {
            assertEquals(90, DriveIntent.directional(right, jitter, 90, 0).yaw(), 1e-5);
            assertEquals(-90, DriveIntent.directional(right, jitter, -90, 0).yaw(), 1e-5);
        }
        assertEquals(-90, DriveIntent.directional(right, -12, 90, 0).yaw(), 1e-5);
        assertEquals(90, DriveIntent.directional(right, 12, -90, 0).yaw(), 1e-5);
        var opposite = DriveIntent.directional(left, 90, 90, 0);
        assertEquals(90, opposite.yaw(), 1e-5);
        assertEquals(-1, opposite.throttle(), 1e-5);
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
