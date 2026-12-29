package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;
import static io.github.sweetzonzi.arms_core.common.control.WalkFootprint.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class WalkPredictionTest {
    private static final float DT = 0.01f;
    private static final float HALF_PI = (float) (Math.PI / 2);
    private final FootGaitCoordinator gait = new FootGaitCoordinator();
    private final List<FootInput> feet = List.of(leg("a", -0.2f), leg("b", 0.2f));

    private static FootInput leg(String id, float x) {
        var foot = new FootInput();
        foot.available = foot.hasRestOffset = true;
        foot.hip = id;
        foot.restOffsetX = x;
        foot.restX = foot.animX = foot.hipX = -x;
        foot.chainLength = 2f;
        foot.hipY = 1.4;
        foot.surfaceSampler = (wx, wz) -> 0f;
        return foot;
    }

    private static WalkCycle clip(float speed) {
        return new WalkCycle(1f, speed, List.of(
                new WalkCycle.Foot("a", new Stance(0f, 0.6f, speed), List.of()),
                new WalkCycle.Foot("b", new Stance(0.5f, 0.1f, speed), List.of())));
    }

    private void move(WalkCycle clip, float phase, float speed) {
        gait.plan.motion(0, 0, 0, 0, speed, 0, 0, 3);
        gait.plan.rhythm(clip, null, phase, 1f, 1f, true, false, DT);
        gait.advance(feet, DT, 0);
    }

    @Test
    void straightContactsUseObservedSpeedRegardlessOfAuthoredStride() {
        for (float natural : new float[]{0.1f, 10f}) {
            gait.clear();
            move(clip(natural), 0.2f, 1.5f);
            var marks = WalkFootprint.capture(gait, feet);
            assertEquals(6, marks.size());
            assertEquals(SUPPORT, marks.getFirst().kind());
            assertEquals(ACTIVE, marks.get(1).kind());
            assertEquals(gait.state(1).endZ, marks.get(1).z());
            for (int i = 1; i < marks.size(); i++) {
                var mark = marks.get(i);
                assertEquals(i % 2, mark.leg());
                assertEquals(0.3 + 0.5 * (i - 1), mark.seconds(), 1e-5);
                assertEquals(1.5 * (mark.seconds() + 0.3), mark.z(), 1e-5);
            }
        }
    }

    @Test
    void landingUsesTheAuthoredCenterOfEachContactWindowIncludingWrap() {
        var leg = feet.getFirst();
        leg.restOffsetZ = 0.35f;
        leg.restZ = -0.35;
        var samples = new java.util.ArrayList<WalkCycle.Sample>();
        for (float z : new float[] {-1f, -0.875f, 0f, 0.375f, 0.5f, 0.625f, 0f, -1.125f}) {
            samples.add(new WalkCycle.Sample(-0.2f, -1.4f, z));
        }
        var windows = List.of(new Stance(0.375f, 0.625f, 1f), new Stance(0.875f, 0.125f, 1f));
        var track = new WalkCycle.Foot(leg.hip, windows.getFirst(), samples, windows);
        var cycle = new WalkCycle(1, 1, List.of(track));
        var p = gait.plan;
        p.motion(0, 0, 0, 0, 1, 0, 0, 0);
        p.rhythm(cycle, null, 0, 1, 1, true, true, DT);
        for (int window = 0; window < 2; window++) {
            var st = new FootState();
            plantAt(st, leg.restX, 0, leg.restZ, 0, 0);
            assertTrue(gait.prepareStep(leg, st, 0, window, 0.25f));
            double center = window == 0 ? -0.5 : 1.0;
            assertEquals(center + 0.25 + 0.125, st.endZ, 1e-5);
            assertEquals(leg.restX, st.endX, 1e-5);
        }
        assertEquals(-0.35, leg.restZ);
        assertEquals(1, p.vz);
    }

    @Test
    void reachBudgetKeepsTheArrivalDisplacementAndTheLateralStance() {
        var leg = feet.getFirst();
        leg.chainLength = 2;
        leg.hipX = 0;
        leg.hipY = 1.5;
        leg.tipAboveSole = 0.1f;
        var stance = new Stance(0f, 0.5f, 2);
        var samples = List.of(new WalkCycle.Sample(-0.2f, -1.4f, -1.3f),
                new WalkCycle.Sample(-0.2f, -1.4f, -0.8f), new WalkCycle.Sample(-0.2f, -1.4f, -0.3f),
                new WalkCycle.Sample(-0.2f, -1, -0.5f));
        var track = new WalkCycle.Foot(leg.hip, stance, samples, List.of(stance), 1, 1.7f);
        var p = gait.plan;
        p.motion(0, 0, 0, 0, 2, 0, 0, 0);
        p.rhythm(new WalkCycle(1, 2, List.of(track)), null, 0, 1, 1, true, true, DT);
        var st = new FootState();
        plantAt(st, 0.2, 0, 0, leg.tipAboveSole, 0);
        assertTrue(gait.prepareStep(leg, st, 0, 0, 0.5f));
        assertEquals(1.0, p.landingHipZ, 1e-5);
        assertEquals(0.2, st.endX, 1e-5);
        double z = 1 + Math.sqrt(1.7 * 1.7 - 1.4 * 1.4 - 0.2 * 0.2);
        assertEquals(z, st.endZ, 1e-5);
        // 摆动中段髋和根一起上升。触地高度仍取原片触地样本相对根的位移。
        leg.hipY += 0.2;
        leg.rootY = leg.hipY;
        p.predict(leg, st, 0.5f);
        assertEquals(z, p.goalZ, 1e-5);
    }

    @Test
    void changingStrideScalesExcursionAboutTheActualStepChord() {
        var leg = feet.getFirst();
        leg.chainLength = 3;
        leg.hipY = 1;
        leg.restOffsetZ = -0.25f;
        var stance = new Stance(0.75f, 0.25f, 1);
        var samples = List.of(new WalkCycle.Sample(-0.2f, -1f, -1f),
                new WalkCycle.Sample(-0.2f, -1f, -0.75f), new WalkCycle.Sample(-0.2f, -0.7f, -1.2f),
                new WalkCycle.Sample(-0.2f, -1f, -1.25f));
        var cycle = new WalkCycle(1, 1, List.of(new WalkCycle.Foot(leg.hip, stance, samples)));
        var p = gait.plan;
        for (int i = 0; i <= 25; i++) {
            float t = i * DT;
            leg.hipZ = 1.5 * t;
            leg.restZ = leg.hipZ + 0.25;
            leg.animZ = leg.hipZ + 1.2;
            leg.animY = 0.3;
            p.motion(0, leg.hipZ, 0, 0, 1.5f, 0, 0, 0);
            p.rhythm(cycle, null, 0.25f + t, 1, 1, true, true, DT);
            gait.advance(List.of(leg), DT, 0);
        }
        var st = gait.state(0);
        assertEquals(0.5, st.progress, 1e-5);
        assertEquals(1, -st.centerZ, 1e-5);
        assertEquals(1.5, st.strideScale, 1e-5);
        assertEquals((st.startZ + st.endZ) / 2 + 0.2 * st.strideScale, st.targetZ, 1e-5);
    }

    @Test
    void turningBodyDoesNotRotateVelocityAgainAndHipRotatesAboutArrivingRoot() {
        var p = gait.plan;
        p.motion(0, 0, 0, -2, 0, 2, HALF_PI, 2);
        p.rhythm(clip(1), null, 0f, 1f, 1f, true, false, DT);
        var st = gait.state(0);
        st.travel = true;
        st.clip = p.cycle();
        st.track = p.track(feet.getFirst());
        p.predict(feet.getFirst(), st, 1f);
        assertEquals(-2, p.landingHipX, 1e-6);
        assertEquals(0.2, p.landingHipZ, 1e-6);
        assertEquals(-2, p.landingVx);
        assertEquals(0, p.landingVz);
        assertEquals(HALF_PI, p.goalYaw, 1e-6);
        var future = new WalkStepPlan();
        p.projectInto(future, 2f);
        assertEquals(-4, future.rootX, 1e-6);
        assertEquals(0, future.rootZ, 1e-6);
        assertEquals(HALF_PI, future.yaw, 1e-6);
    }

    @Test
    void steadyInputPredictsTheSameArcAcrossAlternatingYawRatesAndYawWrap() {
        var p = gait.plan;
        var walk = clip(1);
        for (int i = 0; i < 5; i++) {
            float yaw = wrapAngle(3.05f + i * 0.05f);
            p.motion(0, 0, yaw, 0, 1, i % 2 == 0 ? 0.4f : 1.6f, wrapAngle(yaw + 0.3f), 2);
            p.rhythm(walk, null, 0, 1, 1, true, false, 0.05f);
            if (i < 2) continue;
            assertEquals(0.4f, p.turnAhead(0.4f), 1e-5);
            var future = new WalkStepPlan();
            p.projectInto(future, 0.2f);
            assertEquals(0.2f, future.turnAhead(0.2f), 1e-5);
        }
        // 输入不再更新时，不能继续按上一段弯道外推。
        p.rhythm(walk, null, 0, 1, 1, true, false, 0.15f);
        assertEquals(p.turnError(), p.turnAhead(0.4f), 1e-5);
    }

    @Test
    void unevenInputIntervalsShareElapsedTimeAcrossTheTurn() {
        var plan = gait.plan;
        var walk = clip(1);
        // 同向更新相隔 2、8 个物理步。输入转得更快，预览只按机身和实速方向的实测变化率外推。
        float heading = 0;
        for (int i = 0; i <= 15; i++) {
            if (i == 5 || i == 7 || i == 15) heading += 0.08f;
            float x = (float) -Math.sin(i * DT), z = (float) Math.cos(i * DT);
            plan.motion(0, 0, i * DT, x, z, 1, heading, 3);
            plan.rhythm(walk, null, 0, 1, 1, true, false, DT);
        }
        assertEquals(0.4, plan.turnAhead(0.4f), 1e-5);
        var preview = new WalkStepPlan();
        plan.projectInto(preview, 0.4f);
        assertEquals(0.55, preview.yaw, 1e-5);
        assertEquals(heading, preview.yaw + preview.turnError(), 1e-5);
        assertEquals(-Math.sin(0.55), preview.vx, 1e-5);
        assertEquals(Math.cos(0.55), preview.vz, 1e-5);
    }

    @Test
    void circularMotionUsesMeasuredCourseAndWorksInBothDirections() {
        for (int direction : new int[]{-1, 1}) {
            for (boolean strafe : new boolean[]{false, true}) {
                var p = new WalkStepPlan();
                for (int i = -2; i <= 0; i++) {
                    float a = direction * i * 0.05f;
                    p.motion(0, 0, a, strafe ? 0 : -(float) Math.sin(a), strafe ? 1 : (float) Math.cos(a),
                            direction, a, 2);
                    p.rhythm(clip(1), null, 0f, 1f, 1f, true, false, 0.05f);
                }
                var at = new WalkStepPlan();
                p.projectInto(at, HALF_PI);
                assertEquals(strafe ? 0 : -direction, at.rootX, 1e-6);
                assertEquals(strafe ? HALF_PI : 1, at.rootZ, 1e-6);
                assertEquals(direction * HALF_PI, at.yaw, 1e-6);
                var st = new FootState();
                st.travel = true;
                p.predict(feet.getFirst(), st, HALF_PI);
                assertEquals(at.rootX, p.landingHipX, 1e-6);
                assertEquals(at.rootZ + 0.2 * direction, p.landingHipZ, 1e-6);
            }
        }
    }

    @Test
    void predictionsProbeFutureTreadsOnlyAndSkipVoidsAndMissingLegs() {
        move(clip(1), 0.2f, 1f);
        feet.getFirst().landingSampler = (x, z, time, yaw) -> {
            assertEquals(time + 0.3, z, 1e-5);
            return (float) Math.floor(time) * 0.5f;
        };
        feet.getLast().landingSampler = (x, z, time, yaw) -> Float.NaN;
        var future = WalkFootprint.capture(gait, feet).stream().filter(m -> m.kind() == FORECAST).toList();
        assertFalse(future.isEmpty());
        assertTrue(future.stream().allMatch(m -> m.leg() == 0));
        assertTrue(future.getLast().y() > future.getFirst().y());
        feet.getFirst().available = false;
        assertEquals(List.of(ACTIVE), WalkFootprint.capture(gait, feet).stream().map(WalkFootprint::kind).toList());
    }

    @Test
    void pivotHasFiniteCatchUpAndNoIdleMarch() {
        var p = gait.plan;
        p.motion(0, 0, 0, 0, 0, 0, 0, 6);
        p.rhythm(null, clip(1), Float.NaN, 1, 1, false, false, DT);
        gait.advance(feet, DT, 0);
        assertTrue(WalkFootprint.capture(gait, feet).stream().allMatch(m -> m.kind() == SUPPORT));
        p.motion(0, 0, 0, 0, 0, 0, HALF_PI, 6);
        gait.advance(feet, DT, 0);
        var marks = WalkFootprint.capture(gait, feet);
        assertEquals(List.of(SUPPORT, ACTIVE, FORECAST), marks.stream().map(WalkFootprint::kind).toList());
        assertNotEquals(marks.get(1).leg(), marks.get(2).leg());
        assertEquals(HALF_PI, marks.getLast().yaw(), 1e-5);
    }

    @Test
    void continuousPivotLooksPastTheWaitForTheNextRelease() {
        var p = gait.plan;
        var clip = clip(1);
        p.motion(0, 0, 0, 0, 0, 0, 0, 2);
        p.rhythm(null, clip, 0, 1, 1, false, false, DT);
        gait.advance(feet, DT, 0);
        p.motion(0, 0, 0.05f, 0, 0, 1, 0.05f, 2);
        p.rhythm(null, clip, 0, 1, 1, false, false, DT);
        gait.advance(feet, DT, 0);
        assertTrue(WalkFootprint.capture(gait, feet).stream().allMatch(m -> m.kind() == SUPPORT));
        p.motion(0, 0, 0.10f, 0, 0, 1, 0.10f, 2);
        p.rhythm(null, clip, 0, 1, 1, false, false, DT);
        gait.advance(feet, DT, 0);
        var marks = WalkFootprint.capture(gait, feet);
        assertEquals(2, marks.stream().filter(m -> m.kind() == SUPPORT).count());
        assertTrue(marks.stream().filter(m -> m.kind() == FORECAST).count() >= 2);
        assertTrue(marks.get(2).seconds() > 0f);
        assertTrue(marks.get(3).seconds() > marks.get(2).seconds());
    }

    @Test
    void asymmetricThreeLegCycleSchedulesContactsAcrossPhaseWrap() {
        var inputs = List.of(leg("a", -0.2f), leg("b", 0.2f), leg("c", 0f));
        var clip = new WalkCycle(1.2f, 1f, List.of(
                new WalkCycle.Foot("a", new Stance(0.8f, 0.51f, 1f), List.of()),
                new WalkCycle.Foot("b", new Stance(0.15f, 0.8f, 1f), List.of()),
                new WalkCycle.Foot("c", new Stance(0.5f, 0.18f, 1f), List.of())));
        gait.plan.motion(0, 0, 0, 0, 1, 0, 0, 3);
        gait.plan.rhythm(clip, null, 0.9f, 1.2f, 1, true, false, DT);
        gait.advance(inputs, DT, 0);
        var events = WalkFootprint.capture(gait, inputs).stream().filter(m -> m.kind() != SUPPORT).toList();
        assertEquals(List.of(1, 2, 0, 1, 2), events.stream().map(WalkFootprint::leg).toList());
        assertEquals(0.25f, events.get(0).seconds(), 1e-5);
        assertEquals(0.60f, events.get(1).seconds(), 1e-5);
        assertEquals(0.90f, events.get(2).seconds(), 1e-5);
    }

    @Test
    void uphillStrideIsMeasuredAlongTheSurfaceAndProjectedHorizontallyOnce() {
        var p = gait.plan;
        float scale = (float) Math.sqrt(2.0);
        p.motion(0, 0, 0, 0, 2f / scale, 0, 0, 0);
        p.rhythm(clip(2), null, 0.75f, 1f, scale, true, false, DT);
        var st = gait.state(0);
        st.travel = true;
        st.clip = p.cycle();
        st.track = p.track(feet.getFirst());
        float span = p.untilLanding(st.track);
        float seconds = p.seconds(span);
        assertEquals(0.25f, seconds, 1e-6f);
        assertEquals(1f, p.strideScale(span, seconds), 1e-6f);
        p.predict(feet.getFirst(), st, seconds);
        assertEquals(0.5f / scale, p.landingHipZ, 1e-6f);
        assertEquals(1.1f / scale, p.goalZ, 1e-6f);
    }

    @Test
    void pivotTranslatesTheMassCenterAndRotatesRootHipAndStanceAroundIt() {
        var plan = gait.plan;
        plan.motion(10, -2, 0, 2, 0, 0, HALF_PI, HALF_PI);
        plan.rhythm(null, null, Float.NaN, 1, 1, false, false, DT);
        plan.pivotOffset(0, 1);
        var in = feet.getFirst();
        in.hipX = 10.2;
        in.hipZ = -2;
        in.restOffsetZ = -1.6f;
        plan.predict(in, gait.state(0), 1);
        // 质心由 (10,-1) 平移到 (12,-1)。髋在它后方，脚在它前方，转完后二者分居左右。
        assertEquals(13, plan.landingHipX, 1e-6);
        assertEquals(-0.8, plan.landingHipZ, 1e-6);
        assertEquals(11.4, plan.goalX, 1e-6);
        assertEquals(-0.8, plan.goalZ, 1e-6);

        var half = new WalkStepPlan();
        var end = new WalkStepPlan();
        plan.projectInto(half, 0.5f);
        half.projectInto(end, 0.5f);
        assertEquals(13, end.rootX, 1e-6);
        assertEquals(-1, end.rootZ, 1e-6);
        assertEquals(HALF_PI, end.yaw, 1e-6);
        assertEquals(2, end.vx, 1e-6);
    }

    @Test
    void offCenterTurnCanExhaustSupportBeforeTheTwistLimit() {
        var plan = gait.plan;
        var in = leg("rear", 0);
        in.chainLength = 1.6f;
        var st = gait.state(0);
        plantAt(st, 0, 0, 0, 0, 0);
        float turn = (float) Math.toRadians(30);
        plan.motion(0, 0, 0, 0, 0, 0, turn, turn);
        plan.rhythm(null, null, Float.NaN, 1, 1, false, false, DT);
        plan.pivotOffset(0, 2);
        assertEquals(0, plan.supportExcess(in, st, 0));
        assertTrue(plan.supportExcess(in, st, 1) > 0);
        assertTrue(plan.deadline(in, st, 1) < 1);
        // 下一步没有偏心量时不能残留上次的转心。已经锁定的脚始终留在原处。
        plan.motion(0, 0, 0, 0, 0, 0, turn, turn);
        assertEquals(0, plan.supportExcess(in, st, 1));
        assertEquals(Float.POSITIVE_INFINITY, plan.deadline(in, st, 1));
        assertEquals(0, st.targetX);
        assertEquals(0, st.targetZ);
    }

    @Test
    void pivotAimsForMidSupportAndSharesAChangedPredictionOverRemainingSteps() {
        var p = gait.plan;
        var feet = List.of(leg("left", -0.6f), leg("right", 0.6f));
        p.motion(0, 0, 0, 0, 0, 0, 0, 1);
        p.rhythm(null, null, Float.NaN, 1, 1, false, false, DT);
        gait.advance(feet, DT, 0);
        p.motion(0, 0, 0, 0, 0, 0, HALF_PI, 1);
        gait.advance(feet, DT, 0);
        var st = gait.state(1);
        assertEquals(Mode.SWINGING, st.mode);
        assertEquals(st.duration + st.duration / 2, st.targetYaw, 1e-6);
        for (int i = 0; i < 10; i++) gait.advance(feet, DT, 0);
        float heading = st.targetYaw;
        p.motion(0, 0, 0, 0, 0, 0, 0, 1);
        gait.advance(feet, DT, 0);
        float fraction = DT / (DT + (WalkSwingPlanner.COMMIT_PROGRESS - st.progress) * st.duration);
        assertEquals(heading * (1 - fraction), st.targetYaw, 1e-6);
        assertEquals(-0.6 * Math.cos(st.targetYaw), st.endX, 1e-6);
        assertEquals(-0.6 * Math.sin(st.targetYaw), st.endZ, 1e-6);
        assertEquals(Mode.PLANTED, gait.state(0).mode);
    }

    @Test
    void compactStanceCanFinishTheTurnInOneExchange() {
        var p = gait.plan;
        p.motion(0, 0, 0, 0, 0, 0, HALF_PI, HALF_PI * 2);
        p.rhythm(null, null, Float.NaN, 1, 1, false, false, DT);
        var st = gait.state(0);
        st.duration = 0.25f;
        p.predict(feet.getFirst(), st, st.duration);
        assertEquals(HALF_PI, p.goalYaw, 1e-6);
        assertEquals(0, p.goalX, 1e-6);
        assertEquals(0.2, p.goalZ, 1e-6);
    }

    @Test
    void steeringLimitCapsSnapTurnAtActualReachableYaw() {
        var p = gait.plan;
        p.motion(0, 0, 0, 0, 0, 20f, HALF_PI, 1f);
        p.rhythm(null, null, 0, 1, 1, false, false, DT);
        var st = gait.state(0);
        p.predict(feet.getFirst(), st, 0.25f);
        assertEquals(0.25f, p.goalYaw, 1e-6);
        assertEquals(0.2 * Math.cos(0.25), p.goalX, 1e-6);
        assertEquals(0.2 * Math.sin(0.25), p.goalZ, 1e-6);
    }

    @Test
    void outerFootTravelsFurtherOnMirroredCurves() {
        double[] distances = new double[2];
        for (int direction : new int[]{-1, 1}) {
            var p = new WalkStepPlan();
            var cycle = clip(2);
            for (int i = -2; i <= 0; i++) {
                float a = direction * i * 0.05f;
                p.motion(0, 0, a, -2f * (float) Math.sin(a), 2f * (float) Math.cos(a), direction, a, 2);
                p.rhythm(cycle, null, 0f, 1f, 1f, true, false, 0.05f);
            }
            for (int i = 0; i < 2; i++) {
                var in = feet.get(i);
                var st = new FootState();
                st.travel = true;
                st.clip = p.cycle();
                st.track = p.track(in);
                p.predict(in, st, 0.25f);
                double distance = Math.hypot(p.goalX - in.restX, p.goalZ - in.restZ);
                if (direction == -1) distances[i] = distance;
                else assertEquals(distances[1 - i], distance, 1e-5);
            }
        }
        assertTrue(distances[1] > distances[0]);
    }

    @Test
    void invalidStateCannotPublishAFictitiousMotionOrPhase() {
        var p = gait.plan;
        p.motion(0, 0, Float.NaN, Float.NaN, Float.POSITIVE_INFINITY, 0, Float.NaN, 0);
        p.rhythm(null, null, Float.NaN, Float.NaN, 1f, false, false, DT);
        gait.advance(feet, DT, 0);
        assertTrue(WalkFootprint.capture(gait, feet).stream().allMatch(mark -> mark.kind() == SUPPORT));
        assertEquals(0, p.phaseAdvance(1f));
        var future = new WalkStepPlan();
        p.projectInto(future, 0.4f);
        assertEquals(0, future.rootX);
        assertEquals(0, future.rootZ);
        var diagnostic = new StringBuilder();
        p.clear();
        p.appendForecast(diagnostic);
        assertTrue(diagnostic.isEmpty());
    }

    @Test
    void samplingDoesNotAdvanceOrModifyLiveState() {
        var other = new FootGaitCoordinator();
        var clip = clip(1);
        var drives = List.of(new LegDriveAttr(900, 900, 2, 4, 8, 1, 500, 0));
        double[] gears = {1, 0, 0};
        for (int i = 0; i < 210; i++) {
            float z = i * DT;
            for (var in : feet) in.hipZ = in.animZ = in.restZ = z;
            for (var c : List.of(gait, other)) {
                c.plan.trajectory().drive(drives, gears, 0, true, 0, 1, 1, 1, DT, 100, 1, 981, 9.81f, 0, 0, 0, 0);
                c.plan.motion(0, z, 0, 0, 1, 0, 0, 2);
                c.plan.rhythm(clip, null, z, 1, 1, true, false, DT);
                c.advance(feet, DT, 0);
            }
            var marks = WalkFootprint.capture(gait, feet);
            gait.plan.appendForecast(new StringBuilder());
            assertEquals(marks, WalkFootprint.capture(gait, feet));
            assertEquals(other.plan.goalX, gait.plan.goalX);
            assertEquals(other.plan.goalZ, gait.plan.goalZ);
            assertEquals(other.plan.vz, gait.plan.vz);
            for (int j = 0; j < feet.size(); j++) {
                var a = gait.state(j);
                var b = other.state(j);
                assertEquals(b.mode, a.mode);
                assertEquals(b.needsSettle, a.needsSettle);
                assertEquals(b.progress, a.progress);
                assertEquals(b.targetX, a.targetX);
                assertEquals(b.targetZ, a.targetZ);
                assertEquals(b.endZ, a.endZ);
            }
        }
    }
}
