package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import io.github.sweetzonzi.arms_core.util.control.GearResponse;
import io.github.sweetzonzi.arms_core.util.control.GroundDrive;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalkTrajectoryTest {
    private static final List<LegDriveAttr> LEGS = List.of(new LegDriveAttr(900, 900, 2, 4, 8, 1, 500, 0));
    private static final float DT = 0.01f;
    private final WalkTrajectory path = new WalkTrajectory();

    private void begin(double[] gears, boolean moving, float vx, float vz, float wallZ) {
        path.drive(LEGS, gears, 2, moving, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, wallZ);
        path.start(vx, vz, 0f, 1f, 1f);
    }

    @Test
    void currentForceAppliedExactlyOnceThenOnlyCopyAdvances() {
        double[] weights = {0.1, 0, 0.3};
        begin(weights, true, 0, 0, 0);
        var force = new Vector3f();
        GroundDrive.driveForce(LEGS, weights, true, 0, 1, 0, 0, 1, 1, DT, 100, 1, 981, 9.81f, force);
        path.sample(DT);
        assertEquals(force.z * DT / 100, path.velocityZ, 1e-7);
        assertEquals(path.velocityZ * DT, path.offsetZ, 1e-7);
        path.sample(0.2f);
        float position = path.offsetZ;
        assertTrue(position > 0f);
        path.sample(0.75f);
        path.sample(0.2f);
        assertEquals(position, path.offsetZ);
        assertArrayEquals(new double[]{0.1, 0, 0.3}, weights);
    }

    @Test
    void slowOnlyWalkForecastMatchesDriveAfterDiscardingFasterGears() {
        var legs = List.of(new LegDriveAttr(900, 900, 2, 0, 0, 1, 500, 0, Gait.CREEP.bit()));
        double[] weights = {0.1, 0.2, 0.7};
        GearResponse.retainGears(weights, Gait.CREEP.bit());
        int target = GearResponse.GEARS.indexOf(Gait.CREEP);
        path.drive(legs, weights, target, true, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, 0);
        path.start(0, 0, 0, 1, 1);

        float speed = 0f;
        var force = new Vector3f();
        var simulated = weights.clone();
        double alpha = GearResponse.alpha(DT, MechaWalkingAttr.RESPONSE_TAU);
        for (int i = 1; i <= 60; i++) {
            GroundDrive.driveForce(legs, simulated, true, 0, 1, 0, speed, 1, 1, DT, 100, 1, 981, 9.81f, force);
            speed += force.z * DT / 100;
            path.sample(i * DT);
            assertEquals(speed, path.velocityZ, 1e-6);
            GearResponse.stepInto(simulated, alpha, target, simulated);
        }
        assertTrue(speed > 1f && speed < 2f);
        assertArrayEquals(new double[]{0.1, 0, 0}, weights);
    }

    @Test
    void accumulatedPhaseRoundTripsIncludingFractionalStepsAndBeyondBudget() {
        begin(new double[]{0, 0, 0.2}, true, 0, 0, 0);
        path.timing(new WalkCycle(0.8f, 4f, List.of()), WalkCycle.MAX_STRIDE_SCALE);
        for (float t : new float[]{0f, 0.003f, 0.25f, 0.313f, 2.1f, 0.1f}) {
            assertEquals(t, path.timeAt(path.phaseAt(t)), 1e-5);
        }
    }

    @Test
    void paceUsesRealizableTravelOverOneAuthoredStepWithoutChangingThePath() {
        var clip = new WalkCycle(0.505f, 4f, List.of());
        begin(new double[]{0, 0, 1}, true, 0, 0, 0);
        path.sample(clip.period());
        float z = path.offsetZ;
        float rate = path.timing(clip, WalkCycle.MAX_STRIDE_SCALE);
        assertEquals(Math.sqrt(z / clip.stride()), rate, 1e-6);
        assertTrue(rate > WalkCycle.MIN_RATE);
        assertEquals(rate, path.phaseAt(DT) * clip.period() / DT, 1e-6);
        path.sample(clip.period());
        assertEquals(z, path.offsetZ);

        path.reset();
        begin(new double[]{0, 0, 1}, true, 0, 0, -1);
        assertEquals(WalkCycle.MIN_RATE, path.timing(clip, WalkCycle.MAX_STRIDE_SCALE));
        assertEquals(0, path.distanceBetween(0, clip.period()));
    }

    @Test
    void sameMeasuredVelocityRespondsToTheRequestedGearAndBlockedThrust() {
        var clip = new WalkCycle(0.5f, 4f, List.of());
        float[] rates = new float[2];
        for (int i = 0; i < rates.length; i++) {
            path.reset();
            path.drive(LEGS, new double[]{1, 0, 0}, i * 2, true, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f,
                    0, 0, 0, 0);
            path.start(0, 2, 0, 1, 1);
            rates[i] = path.timing(clip, 1.5f);
            path.sample(0);
            assertEquals(2, path.velocityZ);
        }
        assertEquals(Math.sqrt(0.5), rates[0], 1e-6);
        assertTrue(rates[1] > rates[0]);
        // 下一步仍停留在同一速度，说明上一步请求的加速度没有实现。
        begin(new double[]{0, 0, 1}, true, 0, 2, 0);
        begin(new double[]{0, 0, 1}, true, 0, 2, 0);
        assertEquals(rates[0], path.timing(clip, 1.5f), 1e-6);
    }

    @Test
    void rejectsUnrealizedAccelerationAndDoesNotLearnFromDebugQueries() {
        double[] weights = {0, 0, 1};
        begin(weights, true, 0, 1, 0);
        path.sample(0.2f);
        assertTrue(path.offsetZ > 0.2f);
        path.sample(1f);
        for (int i = 0; i < 12; i++) {
            begin(weights, true, 0, 1, 0);
            path.sample(0.2f);
            assertEquals(0.2f, path.offsetZ, 1e-6);
            assertEquals(1f, path.velocityZ, 1e-6);
        }
        path.reset();
        begin(weights, true, 0, 1, 0);
        path.sample(0.2f);
        assertTrue(path.offsetZ > 0.2f);
    }

    @Test
    void partialResponseScalesThrustContinuouslyAndLeavesBrakingIntact() {
        double[] weights = {0, 0, 1};
        begin(weights, true, 0, 1, 0);
        path.sample(DT);
        float observed = 1f + (path.velocityZ - 1f) * 0.5f;
        begin(weights, true, 0, observed, 0);
        path.sample(DT);
        var force = new Vector3f();
        GroundDrive.driveForce(LEGS, weights, true, 0, 1, 0, observed, 1, 1, DT, 100, 1, 981, 9.81f, force);
        assertEquals(observed + 0.5f * force.z * DT / 100, path.velocityZ, 1e-6);
        begin(weights, false, 0, observed, 0);
        path.sample(DT);
        assertTrue(path.velocityZ < observed);
    }

    @Test
    void projectionLandingAndRecordingUseOneTrajectoryEvenFromRest() {
        var plan = new WalkStepPlan();
        var clip = new WalkCycle(0.8f, 4f, List.of());
        double[] weights = {0, 0, 1};
        plan.trajectory().drive(LEGS, weights, 2, true, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, 0);
        plan.motion(8, 16, 0, 0, 0, 0, 0, 2);
        plan.rhythm(clip, null, 0.2f, 0.35f, 1f, true, true, DT);
        plan.prepareTiming();
        var future = new WalkStepPlan();
        plan.projectInto(future, 0.2f);
        assertTrue(future.rootZ > plan.rootZ);
        var in = new FootGaitCoordinator.FootInput();
        in.hipX = plan.rootX;
        in.hipZ = plan.rootZ;
        var state = new FootGaitCoordinator.FootState();
        state.travel = true;
        plan.predict(in, state, 0.2f);
        assertEquals(future.rootZ, plan.landingHipZ, 1e-6);
        assertEquals(future.vz, plan.landingVz);
        var record = new StringBuilder();
        plan.appendForecast(record);
        assertTrue(record.toString().contains("|walk_forecast_200=0.0/" + (float) (future.rootZ - plan.rootZ) + "|"));
        assertEquals(plan.seconds(1.5f), 0.2f + future.seconds(1.5f - plan.phaseAdvance(0.2f)), 1e-5f);
        assertTrue(plan.seconds(1.5f) < 1.5f * plan.seconds(1f));
        assertEquals(0, plan.vz);
        assertArrayEquals(new double[]{0, 0, 1}, weights);
    }

    @Test
    void switchingClipsRetainsPredictedLandingTimeWithoutAdvancingPoseEarly() {
        var plan = new WalkStepPlan();
        var gait = new Stance(0f, 0.5f, 4f);
        var foot = new WalkCycle.Foot("hip", gait, List.of());
        var clip = new WalkCycle(0.8f, 4f, List.of(foot));
        var state = new FootGaitCoordinator.FootState();
        state.travel = true;
        state.clip = clip;
        state.track = foot;
        state.span = 0.5f;
        plan.trajectory().drive(LEGS, new double[]{0, 0, 1}, 2, true, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, 0);
        plan.motion(0, 0, 0, 0, 0.1f, 0, 0, 2);
        plan.rhythm(null, clip, Float.NaN, 1f, 1f, true, true, DT);
        plan.prepareTiming();
        state.progress = plan.advance(state, DT);
        assertTrue(plan.rate() > WalkCycle.MIN_RATE, "起步已有可实现的加速度");
        assertEquals(plan.phaseAdvance(DT) / state.span, state.progress, 1e-6);
        float eta = plan.seconds(state.span * (1f - state.progress));
        assertTrue(eta < state.span * clip.period() / WalkCycle.MIN_RATE - DT);
        var sprint = new WalkCycle(0.6f, 6f, List.of(foot));
        plan.trajectory().drive(LEGS, new double[]{0, 0, 1}, 2, true, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, 0);
        plan.motion(0, 0, 0, 0, 0.18f, 0, 0, 2);
        plan.rhythm(sprint, null, 0f, 0.35f, 1f, true, true, DT);
        plan.prepareTiming();
        state.progress = plan.advance(state, DT);
        assertEquals(eta - DT, state.remaining(), 1e-6);
    }

    @Test
    void brakingForecastFindsEdgeTimeOnTheActualPathAndStopsExtendingAtRest() {
        begin(new double[]{0, 1, 0}, false, 0, 1, 0);
        float stop = path.brakingTime(4);
        assertTrue(stop > 0);
        path.sample(stop);
        float distance = path.offsetZ;
        assertTrue(distance > 0 && distance < 4);
        float halfway = path.brakingTime(distance / 2);
        assertTrue(halfway < stop / 2);
        path.sample(halfway);
        assertEquals(distance / 2, path.offsetZ, 1e-5f);
        path.reset();
        assertEquals(0, path.brakingTime(4));
    }

    @Test
    void brakingStopsAndReversalAccumulatesAbsoluteTravel() {
        begin(new double[]{0, 0, 1}, false, 0, 1, 0);
        path.sample(1f);
        assertTrue(path.offsetZ > 0f && path.offsetZ < 1f);
        assertTrue(path.velocityZ >= 0f && path.velocityZ < 0.001f);
        begin(new double[]{0, 0, 1}, true, 0, -1, 0);
        path.sample(0.5f);
        assertTrue(path.velocityZ > 0f);
        assertTrue(path.distance > Math.abs(path.offsetZ));
    }

    @Test
    void wallRejectsOnlyInwardMotion() {
        begin(new double[]{0, 0, 1}, true, 1, 0, -1);
        path.sample(0.3f);
        assertEquals(0f, path.offsetZ);
        assertTrue(path.offsetX > 0f);
    }

    @Test
    void turnFollowsObservedCourseRegardlessOfInputIntervalAndLeavesWorldVelocityAtOrigin() {
        double[] gears = {0, 0, 1};
        for (int i = 0; i < 5; i++) {
            path.drive(LEGS, gears, 2, true, (float) Math.sin(0.05), (float) Math.cos(0.05),
                    1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, 0);
            path.start(0, 3, 0f, 1f, 1f);
        }
        path.drive(LEGS, gears, 2, true, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, 0);
        path.start(0, 3, 1f, 1f, 1f);
        path.sample(DT);
        assertEquals(0f, path.offsetX);
        path.sample(2 * DT);
        assertTrue(path.offsetX < 0f);
        path.sample(0.3f);
        assertTrue(path.offsetX < 0f);
        assertTrue(path.offsetZ > 0f);
        float x = path.offsetX, z = path.offsetZ;
        path.sample(0f);
        assertEquals(0f, path.offsetX);
        assertEquals(3f, path.velocityZ);

        // 下一次更新比上个间隔晚到。给定相同的实速与转速，轨迹不能随输入到达时间变化。
        for (int i = 0; i < 6; i++) {
            path.drive(LEGS, gears, 2, true, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, 0);
            path.start(0, 3, 1f, 1f, 1f);
        }
        path.sample(0.3f);
        assertEquals(x, path.offsetX, 1e-6);
        assertEquals(z, path.offsetZ, 1e-6);
    }
}
