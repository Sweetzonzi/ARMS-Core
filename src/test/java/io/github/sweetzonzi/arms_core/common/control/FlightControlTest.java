package io.github.sweetzonzi.arms_core.common.control;

import com.google.gson.JsonParser;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import net.minecraft.core.Rotations;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FlightControlTest {
    private static final WorldDirection FRONT = new WorldDirection(0, -1);
    private static final Vec3 VIEW = new Vec3(0, 0, -1);
    private static final Vector3f CRUISE = new Vector3f(0, 0, -45);
    private final FlightControl control = new FlightControl(new ArmsFrame.Flight(3, 20, 15, 150, 3, List.of()));

    private static MechaConditionSnapshot pilot(Vec3 view) {
        return MechaConditionSnapshot.builder().facingWorld(FRONT).moveWorld(FRONT).flightView(view)
                .lookWorld(new Vec3(0, -1, 0)).build();
    }

    private Rotations step(Vector3f speed, MechaConditionSnapshot input) {
        return control.guide(Quaternion.IDENTITY, Vector3f.ZERO, speed, input, 10, 12);
    }

    @Test void steadyFlightBalancesOnlyNormalGravityAndCoastingRemovesTheRequest() {
        var input = pilot(VIEW);
        var commands = step(CRUISE, input);
        assertEquals(0, commands.getX(), 1e-6);
        assertEquals(0, commands.getY(), 1e-6);
        assertEquals(0, commands.getZ(), 1e-6);
        assertEquals(120, control.force.y, 1e-4);
        assertEquals(0, control.force.dot(CRUISE), 1e-4);
        assertEquals(-1, control.drive.z, 1e-6);
        step(CRUISE, input.toBuilder().moveWorld(WorldDirection.NONE).build());
        assertEquals(0, control.force.length());
        assertEquals(0, control.drive.length());
        assertEquals(-45, CRUISE.z);
    }

    @Test void rightTurnBanksRightAndReversedTurnMirrorsTheLateralDemand() {
        var right = step(CRUISE, pilot(new Vec3(1, 0, 0)));
        assertTrue(right.getY() > 0 && right.getZ() > 0);
        assertTrue(control.force.x > 0);
        assertEquals(30 * 9.80665, control.force.length(), 1e-3);
        assertEquals(0, control.force.dot(control.track), 1e-4);
        var left = step(CRUISE, pilot(new Vec3(-1, 0, 0)));
        assertEquals(-right.getY(), left.getY(), 1e-5);
        assertEquals(-right.getZ(), left.getZ(), 1e-5);
        assertTrue(control.force.x < 0);
    }

    @Test void verticalAndOppositeTracksKeepAValidBasis() {
        for (int sign : new int[]{1, -1}) {
            for (float z : new float[]{0, .01f, -.01f}) {
                step(new Vector3f(0, 60 * sign, z), pilot(new Vec3(0, sign, 0)));
                assertEquals(1, control.side.length(), 1e-5);
                assertEquals(1, control.normal.length(), 1e-5);
                assertEquals(0, control.side.dot(control.track), 1e-5);
                assertEquals(0, control.normal.dot(control.track), 1e-5);
                assertTrue(Vector3f.isValidVector(control.force));
            }
        }
        step(CRUISE, pilot(VIEW.reverse()));
        assertTrue(control.force.x > 0);
        assertEquals(0, control.force.z, 1e-5);
    }

    @Test void highSpeedLimitsPitchAndSlipButSlowFlightCanPointAtTheView() {
        var noLead = new FlightControl(new ArmsFrame.Flight(2, 0, 0, 300, 3, List.of()));
        var target = pilot(new Vec3(1, 1, -1));
        var fast = noLead.guide(Quaternion.IDENTITY, Vector3f.ZERO, CRUISE, target, 10, 12);
        assertEquals(0, fast.getX(), 1e-6);
        assertEquals(0, fast.getY(), 1e-6);
        var slow = noLead.guide(Quaternion.IDENTITY, Vector3f.ZERO, Vector3f.ZERO, target, 10, 12);
        assertTrue(slow.getX() > 0 && slow.getY() > 0);
        var damping = noLead.guide(Quaternion.IDENTITY, Vector3f.UNIT_X, CRUISE, pilot(VIEW), 10, 12);
        assertTrue(damping.getX() < 0);
    }

    @Test void manualAxesUseTheBodyBasisAndStayNormalized() {
        var input = pilot(VIEW).toBuilder().moveWorld(new WorldDirection(1, 1)).jumpPressed(true).build();
        step(CRUISE, input);
        assertEquals(1, control.drive.length(), 1e-5);
        assertTrue(control.drive.x > 0 && control.drive.y > 0 && control.drive.z > 0);
        step(CRUISE, input.toBuilder().tryCrouch(true).build());
        assertEquals(0, control.drive.y, 1e-5);
        control.reset();
        assertEquals(0, control.force.length());
        assertEquals(0, control.drive.length());
    }

    @Test void limitsAreCheckedAndSteeringSpeedUsesDegreesOnDisk() {
        var codec = ArmsFrame.Locomotion.CODEC;
        var data = JsonParser.parseString("""
                {"flight":{"steering_speed":90}}
                """).getAsJsonObject();
        var settings = codec.parse(JsonOps.INSTANCE, data).getOrThrow().flight().orElseThrow();
        assertEquals(Math.PI / 2, settings.steeringSpeed(), 1e-6);
        var flight = data.getAsJsonObject("flight");
        for (var key : List.of("max_load_g", "max_aoa", "max_sideslip", "steering_torque", "steering_speed")) {
            flight.addProperty(key, -1);
            assertTrue(codec.parse(JsonOps.INSTANCE, data).isError(), key);
            flight.remove(key);
        }
        flight.addProperty("max_aoa", 91);
        assertTrue(codec.parse(JsonOps.INSTANCE, data).isError());
    }

    @Test void reverseThrustAcrossZeroSpeedKeepsTheNoseForward() {
        var reverse = pilot(VIEW).toBuilder().moveWorld(new WorldDirection(0, 1)).build();
        for (float vz : new float[]{-2, 0, 25}) {
            var input = step(new Vector3f(0, 0, vz), reverse);
            assertEquals(0, input.getY(), 1e-5);
            assertEquals(0, input.getZ(), 1e-5);
            assertEquals(1, control.drive.z, 1e-5);
            assertFalse(control.permits(new Vector3f(0, 0, -1)));
            assertTrue(control.permits(Vector3f.UNIT_Z));
            assertTrue(control.permits(Vector3f.UNIT_Y));
            assertEquals(0, control.force.x, 1e-5);
        }
    }

    @Test void freeLookAndWeaponAimDoNotSteerTheCoastingBody() {
        var camera = new Vec3(1, 0, 0);
        var coast = pilot(camera).toBuilder().moveWorld(WorldDirection.NONE).flightView(Vec3.ZERO).build();
        assertEquals(0, step(CRUISE, coast).getY(), 1e-6);
        assertTrue(step(CRUISE, coast.toBuilder().flightView(camera).build()).getY() > 0);
        assertEquals(0, control.force.length());
        assertEquals(0, control.drive.length());
    }

    @Test void manualTranslationWinsWhenGuidanceAsksForTheOppositeTurn() {
        var leftView = pilot(new Vec3(-1, 0, -1)).toBuilder().moveWorld(new WorldDirection(1, 0)).build();
        step(CRUISE, leftView);
        assertTrue(control.force.x > 0);
        assertFalse(control.permits(new Vector3f(-1, 0, 0)));
        assertTrue(control.permits(Vector3f.UNIT_X));
        assertTrue(control.permits(Vector3f.UNIT_Y));
        var vertical = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(-1, 0))
                .facingWorld(new WorldDirection(1, 0)).flightView(new Vec3(0, 1, 0)).build();
        assertEquals(-1, vertical.flightThrottle());
        assertEquals(0, vertical.flightStrafe(), 1e-5);
    }
}
