package io.github.sweetzonzi.arms_core.util.control;

import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WheelDriveTest {
    private static final LegDriveAttr LEG = new LegDriveAttr(350, 100, 3, 10, 20, 0, 450, 0f);
    private static final WheelDrive.Leg LEFT = new WheelDrive.Leg(LEG, 0.2);
    private static final WheelDrive.Leg RIGHT = new WheelDrive.Leg(LEG, -0.2);
    private static final List<WheelDrive.Leg> BOTH = List.of(LEFT, RIGHT);
    private static final double[] JOG = {0.0, 1.0, 0.0};

    private static WheelDrive.Plan plan(List<WheelDrive.Leg> legs, double throttle, double turn, double speed) {
        return WheelDrive.evaluate(legs, JOG, throttle, turn, speed, 0, 1, 100, 0.01, 1, 1000);
    }

    @Test
    void steeringAndThrottleSharePerLegCapacityAndGrip() {
        assertEquals(new WheelDrive.Plan(700, 0), plan(BOTH, 1, 0, 0));
        assertEquals(new WheelDrive.Plan(350, 70), plan(BOTH, 1, 0.5, 0));
        assertEquals(new WheelDrive.Plan(0, -140), plan(BOTH, 0, -1, 0));
        var ice = WheelDrive.evaluate(BOTH, JOG, 0, 1, 0, 0, 1, 100, 0.01, 0.1, 1000);
        assertEquals(0, ice.force());
        assertEquals(20, ice.yawTorque(), 1e-5);
        assertEquals(0, WheelDrive.steering(2, 6, 6));
        assertTrue(WheelDrive.steering(1, 6, 6) < 0);
        assertTrue(WheelDrive.steering(0, 2, 6) < 0);
        assertEquals(0, WheelDrive.steering(1, 1, 0));
    }

    @Test
    void lateralGripOpposesSlipWithoutReversingOrReusingDifferentialGrip() {
        var sliding = WheelDrive.evaluate(BOTH, JOG, 1, 0, 0, 0, 1, 100, .01, 1, 1000, 3);
        assertEquals(700, sliding.force());
        assertEquals(-Math.sqrt(1000 * 1000 - 700 * 700), sliding.sideForce(), 1e-6);
        var slow = WheelDrive.evaluate(BOTH, JOG, 0, 0, 0, 0, 1, 100, .01, 1, 1000, -.01);
        assertEquals(100, slow.sideForce(), 1e-6);
        var pivot = WheelDrive.evaluate(BOTH, JOG, 0, 1, 0, 0, 1, 100, .01, .1, 1000, 3);
        assertEquals(0, pivot.sideForce(), 1e-6);
        assertEquals(WheelDrive.Plan.ZERO, WheelDrive.evaluate(List.of(), JOG, 1, 0, 0, 0, 1, 100, .01, 1, 1000, 3));
    }

    @Test
    void lateralAssistUsesConfiguredShareOfCentripetalForce() {
        assertEquals(0.5 * 100 * 10 * 2, WheelDrive.lateralAssistForce(100, 10, 2, 0.5), 1e-9);
        assertEquals(0, WheelDrive.lateralAssistForce(100, 0, 2, 0.5));
        assertEquals(0, WheelDrive.lateralAssistForce(100, 10, 2, 0));
        assertEquals(100 * 10 * 2, WheelDrive.lateralAssistForce(100, 10, 2, 2), 1e-9);
        assertEquals(2, WheelDrive.targetRate(1, 2));
        assertEquals(-2, WheelDrive.targetRate(-1, 2));
    }

    @Test
    void unsupportedAndSingleLegCannotPivotButOffsetThrustStillYaws() {
        assertEquals(WheelDrive.Plan.ZERO, plan(List.of(), 1, 1, 0));
        assertEquals(WheelDrive.Plan.ZERO, plan(List.of(LEFT), 0, 1, 0));
        assertEquals(new WheelDrive.Plan(350, 70), plan(List.of(LEFT), 1, 1, 0));
        assertEquals(new WheelDrive.Plan(-450, 90), plan(List.of(RIGHT), 0, 0, 5));
    }

    @Test
    void singleGearWheelIgnoresOtherCurvesAndStillBrakes() {
        var slow = new LegDriveAttr(350, 100, 3, 0, 0, 1, 450, 0, Gait.CREEP.bit());
        var legs = List.of(new WheelDrive.Leg(slow, 0));
        assertEquals(0, plan(legs, 1, 0, 0).force());
        assertEquals(0, plan(legs, 1, 0, 20).force());
        var drive = WheelDrive.evaluate(legs, new double[]{0.5, 0.5, 0},
                1, 0, 1.5, 0, 1, 100, 0.01, 1, 1000);
        assertEquals(0.5 * 350 * 0.75, drive.force(), 1e-9);
        assertTrue(plan(legs, 0, 0, 1).force() < 0);
    }

    @Test
    void reverseDragAndReleaseBrakeHaveDistinctLimits() {
        assertEquals(-700, plan(BOTH, -1, 0, 2).force());
        assertEquals(0, plan(BOTH, -1, 0, -10).force());
        assertEquals(200, plan(BOTH, -1, 0, -20).force());
        assertEquals(900, plan(BOTH, 0, 0, -10).force());
        assertEquals(-10, plan(BOTH, 0, 0, 0.001).force(), 1e-6);
        var coast = new LegDriveAttr(350, 100, 3, 10, 20, 1, 0, 0f);
        assertEquals(0, plan(List.of(new WheelDrive.Leg(coast, 0)), 0, 0, 1).force());
        assertEquals(0, GroundDrive.evaluate(List.of(coast), JOG, false, 1, 0.01, 100, 1, 1000, 10).brakeMagnitude());
    }

    @Test
    void rollingResistanceActsEvenWithNoBrakeAndUsesRemainingMomentum() {
        var grip = new WheelDrive.Grip(1, .4, .05);
        assertEquals(-50, grip.resist(2, 0, 1000, 100, .01), 1e-6);
        assertEquals(50, grip.resist(-2, 0, 1000, 100, .01), 1e-6);
        assertEquals(-10, grip.resist(.001, -8, 1000, 100, .01), 1e-6);
        assertEquals(0, grip.resist(0, 0, 1000, 100, .01), 1e-6);
        var plan = WheelDrive.evaluate(BOTH, JOG, 1, 0, 0, 0, 1, 100, .01, grip, 1000, 3);
        assertEquals(650, plan.force(), 1e-6);
        assertEquals(-400 * Math.sqrt(1 - .7 * .7), plan.sideForce(), 1e-6);
        var sideOnly = WheelDrive.evaluate(BOTH, JOG, 1, 0, 0, 0, 1, 100, .01,
                new WheelDrive.Grip(0, .4, 0), 1000, -3);
        assertEquals(0, sideOnly.force(), 1e-6);
        assertEquals(400, sideOnly.sideForce(), 1e-6);
    }
}
