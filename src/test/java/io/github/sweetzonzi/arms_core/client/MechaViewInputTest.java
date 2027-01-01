package io.github.sweetzonzi.arms_core.client;

import com.electronwill.nightconfig.core.CommentedConfig;
import io.github.sweetzonzi.arms_core.client.ControlProfile.Facing;
import io.github.sweetzonzi.arms_core.client.ControlProfile.Movement;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MechaViewInputTest {
    private static final float CAMERA = 73;
    private static final float BODY = -27;
    private static final WorldDirection FRONT = WorldDirection.relative(CAMERA, 1, 0);
    private static final Vec3 LOOK = new Vec3(1, -1, 0).normalize();

    @Test
    void configDefinesIndependentCameraDefaultsForEveryModeAndPose() {
        var toml = CommentedConfig.inMemory();
        ARMSClientConfig.SPEC.correct(toml);
        assertTrue(ARMSClientConfig.SPEC.isCorrect(toml));
        for (var mode : LocomotionMode.values()) {
            String prefix = "controls." + mode.molangName();
            for (String key : List.of("normal", "hip", "aiming")) {
                assertEquals(Movement.CAMERA, toml.get(prefix + ".movement." + key));
                if (mode == LocomotionMode.DRIVE) {
                    assertFalse(toml.contains(prefix + ".facing"));
                } else if (mode == LocomotionMode.FLIGHT) {
                    assertEquals(Facing.VIEW, toml.get(prefix + ".facing." + key));
                } else {
                    assertEquals(key.equals("aiming") ? Facing.VIEW : Facing.MOVEMENT, toml.get(prefix + ".facing." + key));
                }
            }
            var normal = ARMSClientConfig.row(mode, CombatPose.READY);
            var hip = ARMSClientConfig.row(mode, CombatPose.HIP);
            assertNotSame(normal.movement(), hip.movement());
            if (mode != LocomotionMode.DRIVE) assertNotSame(normal.facing(), hip.facing());
        }
    }

    @Test
    void cameraDriveLeavesSteeringToTheMoveDirectionEvenWhenAiming() {
        for (var pose : CombatPose.values()) {
            var profile = ControlProfile.defaults(LocomotionMode.DRIVE, pose);
            assertEquals(CAMERA, profile.movementYaw(CAMERA, BODY));
            for (boolean firstPerson : new boolean[]{true, false}) {
                assertEquals(WorldDirection.NONE, profile.requestedFacing(firstPerson, CAMERA, BODY, LOOK));
            }
        }
    }

    @Test
    void manualDriveEncodesThrottleAndSteeringOnTheSameAxisInBothViews() {
        var drive = new ControlProfile(Movement.BODY, null);
        for (boolean firstPerson : new boolean[]{true, false}) {
            var basis = drive.requestedFacing(firstPerson, CAMERA, BODY, LOOK);
            assertEquals(WorldDirection.relative(BODY, 1, 0), basis);
            var reverseLeft = WorldDirection.relative(drive.movementYaw(CAMERA, BODY), -1, 1);
            assertEquals(WorldDirection.relative(BODY, -1, 1), reverseLeft);
        }
    }

    @Test
    void onlyBodyRelativeTranslationLocksFacingToTheView() {
        var profile = new ControlProfile(Movement.BODY, Facing.MOVEMENT);
        assertEquals(Facing.VIEW, profile.facing());
        assertEquals(BODY, profile.movementYaw(CAMERA, BODY));
        assertEquals(new WorldDirection(1, 0), profile.requestedFacing(false, CAMERA, BODY, LOOK));
        assertEquals(Facing.MOVEMENT, new ControlProfile(Movement.CAMERA, Facing.MOVEMENT).facing());
        assertEquals(Facing.VIEW, new ControlProfile(Movement.CAMERA, Facing.VIEW).facing());
    }

    @Test
    void firstPersonStrafingKeepsViewYawEvenWhenLookingStraightDown() {
        for (var facing : Facing.values()) {
            var profile = new ControlProfile(Movement.CAMERA, facing);
            assertEquals(FRONT, profile.requestedFacing(true, CAMERA, BODY, LOOK));
            assertEquals(FRONT, profile.requestedFacing(true, CAMERA, BODY, new Vec3(0, -1, 0)));
        }
    }

    @Test
    void thirdPersonOnlyFollowsTheEyeRayWhileAimingByDefault() {
        for (var mode : List.of(LocomotionMode.WALK, LocomotionMode.SLIDE, LocomotionMode.HOVER)) {
            var normal = ControlProfile.defaults(mode, CombatPose.READY);
            assertEquals(normal, ControlProfile.defaults(mode, CombatPose.HIP));
            assertEquals(WorldDirection.NONE, normal.requestedFacing(false, CAMERA, BODY, LOOK));
            var aim = ControlProfile.defaults(mode, CombatPose.AIM);
            assertEquals(new WorldDirection(1, 0), aim.requestedFacing(false, CAMERA, BODY, LOOK));
            assertEquals(FRONT, aim.requestedFacing(false, CAMERA, BODY, new Vec3(0, 1, 0)));
        }
    }

    @Test
    void aimingOffsetsOnlyApplyToThirdPersonWalkAndHoverUsingCameraMovement() {
        for (var mode : LocomotionMode.values()) {
            var aim = ControlProfile.defaults(mode, CombatPose.AIM);
            assertEquals(mode == LocomotionMode.WALK || mode == LocomotionMode.HOVER,
                    aim.usesAimFacing(mode, false, true));
            assertFalse(aim.usesAimFacing(mode, true, true));
            assertFalse(aim.usesAimFacing(mode, false, false));
            assertFalse(new ControlProfile(Movement.BODY, Facing.VIEW).usesAimFacing(mode, false, true));
            assertFalse(new ControlProfile(Movement.CAMERA, Facing.MOVEMENT).usesAimFacing(mode, false, true));
        }
    }

    @Test
    void oppositeDiagonalsShareOneFacingAndStrafingKeepsTheSightLine() {
        for (var mode : List.of(LocomotionMode.WALK, LocomotionMode.HOVER)) {
            var input = new ARMSClient.AimFacing();
            for (float yaw : new float[]{0, 73, 171, -179}) {
                var target = WorldDirection.relative(yaw, 1, 0);
                for (int forward = -1; forward <= 1; forward++) {
                    for (int left = -1; left <= 1; left++) {
                        if (forward == 0 && left == 0) continue;
                        var move = WorldDirection.relative(yaw, forward, left);
                        var expected = WorldDirection.relative(yaw, 1, forward * left);
                        var actual = input.step(mode, move, target);
                        assertEquals(expected.x(), actual.x(), 1e-5);
                        assertEquals(expected.z(), actual.z(), 1e-5);
                    }
                }
            }
        }
    }

    @Test
    void offAxisAimFollowsTheNearestTravelAxisAndEasesToStrafeOnBothSides() {
        var input = new ARMSClient.AimFacing();
        var mode = LocomotionMode.WALK;
        var target = new WorldDirection(0, 1);
        for (int sign : new int[]{-1, 1}) {
            float last = 0;
            for (int i = 0; i <= 180; i++) {
                var move = WorldDirection.relative(i * sign, 1, 0);
                float yaw = input.step(mode, move, target).yawDegrees() * sign;
                assertTrue(Math.abs(yaw) <= 45.0001f);
                assertTrue(Math.abs(yaw - last) < 2f, "方向跨越 " + i + "° 时应连续");
                if (i <= 45) assertEquals(i, yaw, 1e-4);
                else if (i < 80) assertTrue(yaw > 0 && yaw < last);
                else if (i <= 100) assertEquals(0, yaw, 1e-4);
                else if (i < 135) assertTrue(yaw < 0 && yaw < last);
                else assertEquals(i - 180, yaw, 1e-4);
                last = yaw;
            }
        }
    }

    @Test
    void releasingMovementBrieflyKeepsOnlyTheOffsetAndAChangedRequestTakesPriority() {
        var input = new ARMSClient.AimFacing();
        var walk = LocomotionMode.WALK;
        var hover = LocomotionMode.HOVER;
        var left = WorldDirection.relative(CAMERA, 1, 1);
        var right = WorldDirection.relative(CAMERA, 1, -1);
        var shifted = new WorldDirection(0, 1);
        input.step(walk, left, FRONT);
        for (int i = 0; i < 3; i++) {
            assertEquals(-45, input.step(walk, WorldDirection.NONE, shifted).yawDegrees(), 1e-4);
        }
        assertEquals(shifted, input.step(walk, WorldDirection.NONE, shifted));
        input.step(walk, left, FRONT);
        assertEquals(CAMERA + 45, input.step(walk, right, FRONT).yawDegrees(), 1e-4);
        assertEquals(FRONT, input.step(hover, WorldDirection.NONE, FRONT));
        assertEquals(FRONT, input.step(walk, WorldDirection.NONE, FRONT));
        input.step(hover, right, FRONT);
        input.clear();
        assertEquals(FRONT, input.step(hover, WorldDirection.NONE, FRONT));
    }

    @Test
    void localHipFireIsImmediateAndAimWinsThroughoutTheReleaseWindow() {
        var input = new ARMSClient.HipInput();
        assertEquals(CombatPose.HIP, input.pose(false, true, true, CombatPose.READY));
        input.tick(true, true);
        assertEquals(CombatPose.AIM, input.pose(true, true, true, CombatPose.HIP));
        for (int tick = 1; tick < 20; tick++) {
            input.tick(true, false);
            assertEquals(CombatPose.HIP, input.pose(false, true, false, CombatPose.READY));
        }
        input.tick(true, false);
        assertEquals(CombatPose.READY, input.pose(false, true, false, CombatPose.READY));
        assertEquals(CombatPose.HIP, input.pose(false, true, false, CombatPose.HIP));
        assertEquals(CombatPose.READY, input.pose(false, true, false, CombatPose.AIM));
    }

    @Test
    void switchingCoreOrLeavingCombatClearsPredictedHipButAllowsExploreAim() {
        var input = new ARMSClient.HipInput();
        input.tick(true, true);
        input.clear();
        assertEquals(CombatPose.READY, input.pose(false, true, false, CombatPose.READY));
        input.tick(true, true);
        input.tick(false, false);
        assertEquals(CombatPose.READY, input.pose(false, false, true, CombatPose.HIP));
        assertEquals(CombatPose.READY, input.pose(false, true, false, CombatPose.READY));
        assertEquals(CombatPose.AIM, input.pose(true, false, false, CombatPose.READY));
    }
}
