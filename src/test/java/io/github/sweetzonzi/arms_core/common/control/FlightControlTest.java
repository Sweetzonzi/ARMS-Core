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
    private static final float DT = .01f;
    private static final Vector3f CRUISE = new Vector3f(0, 0, -45);
    private final FlightControl control = new FlightControl(new ArmsFrame.Flight(3, 20, 15, 150, 3, 1, List.of()));

    private static MechaConditionSnapshot pilot(Vec3 view) {
        return MechaConditionSnapshot.builder().facingWorld(FRONT).moveWorld(FRONT).flightView(view)
                .lookWorld(new Vec3(0, -1, 0)).build();
    }

    private Rotations step(Vector3f speed, MechaConditionSnapshot input) {
        var result = control.guide(Quaternion.IDENTITY, Vector3f.ZERO, speed, input, 10, 12, DT);
        control.demand(0);
        return result;
    }

    /**
     * 测试线程构造模拟物理步的机头姿态。
     * @param degrees 水平偏角，向右为正（度）
     * @return 机体到世界的旋转
     */
    private static Quaternion yaw(float degrees) {
        return new Quaternion().fromAngleNormalAxis((float) Math.toRadians(-degrees), Vector3f.UNIT_Y);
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

    @Test void poweredGuidanceBalancesOnlyTheRemainingWeight() {
        for (float scale : new float[]{0, .3f, 1}) {
            var flight = new FlightControl(new ArmsFrame.Flight(3, 20, 15, 150, 3, scale, List.of()));
            var level = flight.guide(Quaternion.IDENTITY, Vector3f.ZERO, CRUISE, pilot(VIEW), 10, 12, DT);
            flight.demand(0);
            assertEquals(120 * scale, flight.force.y, 1e-4);
            assertEquals(0, level.getZ(), 1e-5);
            flight.guide(Quaternion.IDENTITY, Vector3f.ZERO, CRUISE,
                    pilot(VIEW).toBuilder().moveWorld(WorldDirection.NONE).build(), 10, 12, DT);
            flight.demand(0);
            assertEquals(0, flight.force.length());
            flight.guide(yaw(15), Vector3f.ZERO, CRUISE, pilot(new Vec3(1, 0, 0)), 10, 12, DT);
            flight.demand(1500);
            assertEquals(30 * 9.80665, flight.force.length(), 1e-3);
        }
    }

    @Test void flightAssistKeepsAxialImpulseAndCorrectsAnUnbalancedInstallation() {
        var flight = new FlightControl(new ArmsFrame.Flight(3, 20, 15, 150, 3, 0, List.of()));
        var input = pilot(VIEW);
        var actual = new Vector3f(3, -2, -9);
        var extra = new Vector3f();
        flight.guide(Quaternion.IDENTITY, Vector3f.ZERO, CRUISE, input, 10, 12, DT);
        flight.demand(0);
        flight.balance(actual, .01f, extra);
        assertEquals(new Vector3f(-3, 2, 0), extra);
        assertEquals(new Vector3f(3, -2, -9), actual);

        var vertical = new Vector3f(0, 45, 0);
        var verticalAttitude = new Quaternion().fromAngleNormalAxis((float) (Math.PI / 2), Vector3f.UNIT_X);
        flight.guide(verticalAttitude, Vector3f.ZERO, vertical, pilot(new Vec3(0, 1, 0)), 10, 12, DT);
        flight.demand(0);
        flight.balance(actual, .01f, extra);
        assertEquals(new Vector3f(-3, 0, 9), extra);

        flight.guide(Quaternion.IDENTITY, Vector3f.ZERO, CRUISE,
                input.toBuilder().moveWorld(WorldDirection.NONE).build(), 10, 12, DT);
        flight.demand(0);
        flight.balance(actual, .01f, extra);
        assertEquals(0, extra.length());
    }

    @Test void turnAssistNeedsThrustAndRespectsTheRequestedLoad() {
        control.guide(yaw(12), Vector3f.ZERO, CRUISE, pilot(new Vec3(1, 0, 0)), 10, 12, DT);
        control.demand(900);
        var extra = new Vector3f();
        control.balance(Vector3f.ZERO, .01f, extra);
        assertEquals(0, extra.length());
        control.balance(new Vector3f(0, 0, -1), .01f, extra);
        assertEquals(.5, extra.length(), 1e-5);
        assertEquals(0, extra.z);
        var tilted = new Vector3f(1, -1, -20);
        control.balance(tilted, .01f, extra);
        var result = extra.add(tilted);
        assertEquals(tilted.z, result.z);
        result.z = 0;
        assertEquals(0, result.distance(control.force.mult(.01f)), 1e-5);
    }

    @Test void lookingIntoATurnLeadsWithAttitudeAndOnlyTheActualNoseSteersThrust() {
        var flight = new FlightControl(new ArmsFrame.Flight(3, 20, 15, 150, 3, 0, List.of()));
        var turn = pilot(new Vec3(1, 0, 0));
        for (var start : List.of(CRUISE, Vector3f.ZERO)) {
            var input = flight.guide(Quaternion.IDENTITY, Vector3f.ZERO, start, turn, 10, 12, DT);
            assertTrue(input.getY() > 0);
            if (start == CRUISE) assertTrue(input.getZ() > 0);
            assertEquals(500, flight.demand(500), 1e-4);
            assertEquals(0, flight.force.length(), 1e-5);
            assertEquals(0, flight.drive.x, 1e-5);
        }
        var attitude = yaw(10);
        flight.guide(attitude, Vector3f.ZERO, CRUISE, turn, 10, 12, DT);
        float along = flight.demand(500);
        var normalForce = flight.force.clone();
        assertTrue(normalForce.x > 0);
        assertTrue(along < 500 * Math.cos(Math.toRadians(10)));
        var counter = flight.guide(attitude, Vector3f.ZERO, CRUISE, pilot(new Vec3(-1, 0, 0)), 10, 12, DT);
        assertTrue(counter.getY() < 0 && counter.getZ() < 0);
        assertEquals(along, flight.demand(500), 1e-4);
        assertEquals(0, normalForce.distance(flight.force), 1e-4);
        var coast = turn.toBuilder().moveWorld(WorldDirection.NONE).build();
        flight.guide(attitude, Vector3f.ZERO, CRUISE, coast, 10, 12, DT);
        assertEquals(0, flight.demand(500));
        assertEquals(0, flight.force.length());
    }

    @Test void mainThrustConsumesTheSameTurnBudgetAndKeepsItsUsefulComponent() {
        var flight = new FlightControl(new ArmsFrame.Flight(3, 20, 30, 150, 3, 0, List.of()));
        flight.guide(yaw(15), Vector3f.ZERO, CRUISE, pilot(VIEW), 10, 12, DT);
        double angle = Math.toRadians(15);
        double half = 3 * 9.80665 * 10 / 2;
        var impulse = new Vector3f();
        var extra = new Vector3f();
        for (float thrust : new float[]{200, 800, 2000}) {
            var along = flight.demand(thrust);
            double normal = Math.min(2 * half, Math.max(thrust * Math.sin(angle), half * Math.cos(angle)));
            assertEquals(normal, flight.force.x, 1e-3);
            assertTrue(along <= thrust * Math.cos(angle) + 1e-3);
            impulse.set(flight.nose).multLocal(thrust * DT);
            flight.balance(impulse, DT, extra);
            assertEquals(normal * DT, impulse.x + extra.x, 1e-4);
            assertEquals(0, extra.z, 1e-5);
        }
    }

    @Test void crossflowCorrectionCannotReverseDriftOrAddEnergy() {
        var flight = new FlightControl(new ArmsFrame.Flight(3, 1, 1, 150, 3, 0, List.of()));
        var velocity = new Vector3f(.01f, -.02f, -25);
        for (float seconds : new float[]{.01f, .025f, .05f}) {
            flight.guide(Quaternion.IDENTITY, Vector3f.ZERO, velocity, pilot(VIEW), 10, 12, seconds);
            var along = flight.demand(0);
            var request = flight.track.mult(along).addLocal(flight.force);
            assertTrue(request.dot(velocity) < 0);
            var result = request.multLocal(seconds / 10).addLocal(velocity);
            assertTrue(result.x >= -1e-6f && result.x < velocity.x);
            assertTrue(result.y <= 1e-6f && result.y > velocity.y);
            assertEquals(velocity.z, result.z, 1e-5);
        }
    }

    @Test void rollDoesNotRotateTheEnvelopeAndZeroSideslipStillTurnsWithLag() {
        var flight = new FlightControl(new ArmsFrame.Flight(3, 20, 0, 150, 3, 0, List.of()));
        var view = pilot(new Vec3(1, 0, 0));
        var speed = new Vector3f(1, 0, -45);
        float expected = Float.NaN;
        for (float roll : new float[]{0, .5f, 1.2f}) {
            flight.guide(new Quaternion().fromAngles(0, 0, roll), Vector3f.ZERO, speed, view, 10, 12, DT);
            flight.demand(200);
            assertTrue(flight.force.x > 0);
            assertEquals(0, flight.force.y, 1e-4);
            if (Float.isFinite(expected)) assertEquals(expected, flight.force.x, 1e-3);
            expected = flight.force.x;
        }
    }

    @Test void handFlownAxesKeepTheirShareInsideTheCombinedLoadLimit() {
        var rightAndForward = pilot(new Vec3(-1, 0, 0)).toBuilder().moveWorld(new WorldDirection(1, -1)).build();
        var frame = new ArmsFrame.Flight(3, 20, 15, 150, 3, 0, List.of());
        var flight = new FlightControl(frame);
        var speed = new Vector3f(0, -25, -45);
        flight.guide(Quaternion.IDENTITY, Vector3f.ZERO, speed, rightAndForward, 10, 12, DT);
        flight.demand(2000);
        double cap = frame.maxLoadG() * 9.80665 * 10;
        assertEquals(cap / Math.sqrt(2), flight.force.x, 1e-3);
        assertTrue(flight.force.y > 0);
        assertEquals(cap, flight.force.length(), 1e-3);
    }

    @Test void rightTurnBanksRightAndReversedTurnMirrorsTheLateralDemand() {
        var right = control.guide(yaw(10), Vector3f.ZERO, CRUISE, pilot(new Vec3(1, 0, 0)), 10, 12, DT);
        control.demand(2000);
        assertTrue(right.getY() > 0 && right.getZ() > 0);
        assertTrue(control.force.x > 0);
        assertEquals(30 * 9.80665, control.force.length(), 1e-3);
        assertEquals(0, control.force.dot(control.track), 1e-4);
        var left = control.guide(yaw(-10), Vector3f.ZERO, CRUISE, pilot(new Vec3(-1, 0, 0)), 10, 12, DT);
        control.demand(2000);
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
        var turn = step(CRUISE, pilot(VIEW.reverse()));
        assertTrue(turn.getY() > 0);
        assertEquals(0, control.force.x);
        control.guide(yaw(10), Vector3f.ZERO, CRUISE, pilot(VIEW.reverse()), 10, 12, DT);
        control.demand(900);
        assertTrue(control.force.x > 0);
        assertEquals(0, control.force.z, 1e-5);
    }

    @Test void highSpeedLimitsPitchAndSlipButSlowFlightCanPointAtTheView() {
        var noLead = new FlightControl(new ArmsFrame.Flight(2, 0, 0, 300, 3, 1, List.of()));
        var target = pilot(new Vec3(1, 1, -1));
        var fast = noLead.guide(Quaternion.IDENTITY, Vector3f.ZERO, CRUISE, target, 10, 12, DT);
        noLead.demand(0);
        assertTrue(noLead.force.x > 0 && noLead.force.y > 0);
        assertEquals(0, fast.getX(), 1e-6);
        assertEquals(0, fast.getY(), 1e-6);
        var slow = noLead.guide(Quaternion.IDENTITY, Vector3f.ZERO, Vector3f.ZERO, target, 10, 12, DT);
        assertTrue(slow.getX() > 0 && slow.getY() > 0);
        var damping = noLead.guide(Quaternion.IDENTITY, Vector3f.UNIT_X, CRUISE, pilot(VIEW), 10, 12, DT);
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
        assertEquals(1f, settings.gravityScale());
        var flight = data.getAsJsonObject("flight");
        for (float scale : new float[]{0, .3f, 1}) {
            flight.addProperty("gravity_scale", scale);
            var frame = codec.parse(JsonOps.INSTANCE, data).getOrThrow();
            var encoded = codec.encodeStart(JsonOps.INSTANCE, frame).getOrThrow();
            assertEquals(scale, codec.parse(JsonOps.INSTANCE, encoded).getOrThrow().flight().orElseThrow().gravityScale());
        }
        flight.addProperty("gravity_scale", 1.1);
        assertTrue(codec.parse(JsonOps.INSTANCE, data).isError());
        flight.remove("gravity_scale");
        for (var key : List.of("max_load_g", "max_aoa", "max_sideslip", "steering_torque", "steering_speed", "gravity_scale")) {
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
