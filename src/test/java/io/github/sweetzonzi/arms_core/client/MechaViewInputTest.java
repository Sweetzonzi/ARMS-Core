package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MechaViewInputTest {
    private static final WorldDirection FRONT = WorldDirection.relative(73, 1, 0);
    private static final Vec3 LOOK = new Vec3(1, -1, 0).normalize();

    @Test
    void freeDriveLeavesSteeringToCameraRelativeMovementInBothViews() {
        for (boolean firstPerson : new boolean[]{true, false}) {
            assertEquals(WorldDirection.NONE, ARMSClient.requestedFacing(firstPerson, true, false, FRONT, LOOK));
            assertEquals(FRONT, ARMSClient.requestedFacing(firstPerson, true, true, FRONT, LOOK));
        }
    }

    @Test
    void firstPersonStrafingKeepsViewYawEvenWhenLookingStraightDown() {
        assertEquals(FRONT, ARMSClient.requestedFacing(true, false, false, FRONT, LOOK));
        assertEquals(FRONT, ARMSClient.requestedFacing(true, false, true, FRONT, new Vec3(0, -1, 0)));
    }

    @Test
    void thirdPersonWalkOnlyFollowsTheEyeRayWhileAiming() {
        assertEquals(WorldDirection.NONE, ARMSClient.requestedFacing(false, false, false, FRONT, LOOK));
        assertEquals(new WorldDirection(1, 0), ARMSClient.requestedFacing(false, false, true, FRONT, LOOK));
        assertEquals(FRONT, ARMSClient.requestedFacing(false, false, true, FRONT, new Vec3(0, 1, 0)));
    }
}
