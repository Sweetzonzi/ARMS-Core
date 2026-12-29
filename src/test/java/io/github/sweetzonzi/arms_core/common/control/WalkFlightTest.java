package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

class WalkFlightTest {
    private final FootGaitCoordinator gait = new FootGaitCoordinator();
    private final FootGaitCoordinator.FootInput in = new FootGaitCoordinator.FootInput();
    private final Stance contact = new Stance(0.9f, 0.3f, 3f);
    private final WalkCycle.Foot track = new WalkCycle.Foot("leg", contact,
            List.of(new WalkCycle.Sample(0, -1, 0), new WalkCycle.Sample(0, -0.5f, 0.5f)),
            List.of(contact), WalkCycle.MAX_STRIDE_SCALE, Float.POSITIVE_INFINITY, List.of(0.6f));
    private final WalkCycle cycle = new WalkCycle(1f, 3f, List.of(track));

    @Test
    void sharesRateAndStrideWithoutFeedingEitherBackIntoMotion() {
        var plan = gait.plan;
        plan.motion(0, 0, 0, 0, 2.43f, 0, 0, 0);
        plan.rhythm(cycle, null, 0f, 1f, 1f, true, true, 0.01f);
        for (double ratio : new double[]{0.04, 0.81, 1, 1.44, 2.56}) {
            double speed = ratio * cycle.naturalSpeed();
            float rate = cycle.playbackRate(speed);
            float stride = cycle.strideAtRate(speed, rate);
            assertEquals(ratio, rate * stride, 1e-5);
            if (ratio >= 0.81 && ratio <= 1.44) assertEquals(rate, stride, 1e-5);
        }
        assertEquals(WalkCycle.MIN_RATE, cycle.playbackRate(0f));
        assertEquals(WalkCycle.MAX_RATE, cycle.playbackRate(100f));
        assertEquals(WalkCycle.MAX_STRIDE_SCALE, cycle.strideAtRate(100f, WalkCycle.MAX_RATE));
        assertEquals(2.43f, plan.vz);
    }

    private void frame(float t) {
        in.available = in.hasRestOffset = true;
        in.hip = track.hip();
        in.chainLength = 1f;
        in.hipY = 0.85;
        in.hipZ = in.restZ = 3 * t;
        in.animZ = in.hipZ - 0.6;
        in.animY = 0.45;
        in.surfaceSampler = (x, z) -> 0f;
        gait.plan.motion(0, in.hipZ, 0, 0, 3f, 0, 0, 0);
        gait.plan.rhythm(cycle, null, 0.2f + t, 1, 1, true, true, 0.01f);
    }

    @Test
    void limitedContactReachRaisesCadenceWithoutAcceleratingTheController() {
        var limited = new WalkCycle.Foot(track.hip(), track.stance(), track.samples(), track.contacts(), 1.05f, 1f);
        var clip = new WalkCycle(1f, 3f, List.of(limited));
        frame(0);
        var p = gait.plan;
        var drive = new LegDriveAttr(900, 900, 2, 4, 4.5f, 1, 500, 0);
        p.trajectory().drive(List.of(drive), new double[]{0, 0, 1}, 2, true, 0, 1, 1, 1, 0.01f,
                100, 1, 981, 9.81f, 0, 0, 0, 0);
        p.motion(0, 0, 0, 0, 4.5f, 0, 0, 0);
        p.rhythm(clip, null, 0, 1, 1, true, true, 0.01f);
        p.measureStride(List.of(in));
        p.prepareTiming();
        float rate = p.rate();
        assertEquals(1.5f / 1.05f, rate, 1e-5);
        assertEquals(1.05f, clip.strideAtRate(4.5, rate), 1e-5);
        assertEquals(4.5f, p.vz);
        in.available = false;
        p.measureStride(List.of(in));
        p.prepareTiming();
        assertEquals(Math.sqrt(1.5), p.rate(), 1e-5);
    }

    // 从相位 0.3 走到 1.0，根前进 2.1 m，足端在模型内再前移 0.3 m。
    // 实际落点在 2.7 m，多出的 0.3 m 在整段平滑分配。
    private static double swingZ(double phase) {
        double u = (phase - 0.3) / 0.7;
        return 3 * (phase - 0.3) + 0.3 - Math.min(phase, 1 - phase) + 0.3 * u * u * (3 - 2 * u);
    }

    @Test
    void onlyShortensTheLockAndKeepsTheOriginalSwingAndTouchEvents() {
        frame(0);
        assertEquals(0.6, gait.plan.swingSpan(track), 1e-5);
        assertEquals(0.7, gait.plan.untilLanding(track), 1e-5);
        assertEquals(0.4, track.stance().fraction(), 1e-5);
        var feet = List.of(in);
        gait.advance(feet, 0.01f, 0);
        var st = gait.state(0);
        assertEquals(PLANTED, st.mode);
        for (int i = 1; i <= 10; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
        }
        assertEquals(SWINGING, st.mode);
        assertEquals(0, st.targetZ, 1e-5);
        // 接触窗共 0.4 周，等速通过 0.6 m 只需 0.2 周。两端各有 0.1 周可继续摆动。
        assertEquals(0.1f, st.entrySpan, 1e-5);
        assertEquals(0.1f, st.contactBlend * st.span, 1e-5);
        assertEquals(0.2f, st.releaseBlend * st.span, 1e-5);
        double mark = st.endZ;
        assertEquals(2.7, mark, 1e-5);
        for (int i = 11; i <= 85; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
            if (i == 40) {
                // 水平运动从支点出发，仍保留原片的后蹬与双脚腾空高度。
                assertEquals(swingZ(0.6), st.targetZ, 1e-5);
                assertEquals(in.animY, st.targetTipY, 1e-5);
            }
            if (i == 75) {
                assertEquals(PLANTED, st.mode);
                assertTrue(st.support.weight > 0 && st.support.weight < 1);
                assertTrue(st.support.lift > 0);
            }
            if (i > 81) {
                assertEquals(1f, st.support.weight);
                assertEquals(0, st.support.lift);
                assertEquals(PLANTED, st.mode);
                assertEquals(mark, st.targetZ, 1e-5);
                assertEquals(0.1f, st.support.remainingRelease(gait.scheduler.clock(), 0.2f), 1e-5);
                assertEquals(0f, st.support.remainingRelease(gait.scheduler.clock() + 0.4f, 0.2f), 1e-5);
            }
        }
    }

    private FootGaitCoordinator.FootState insideSupport() {
        var feet = List.of(in);
        for (int i = 0; i <= 10; i++) {
            frame(i * 0.01f);
            // 身体已转过支点。按新横轴投影，旧支点不足原站宽的一半。
            in.restOffsetX = -0.25f;
            in.restX = in.hipX = in.animX = 0.25;
            if (i == 10) gait.state(0).targetX = 0.1;
            gait.advance(feet, 0.01f, 0);
        }
        return gait.state(0);
    }

    @Test
    void losingClockDuringTouchdownPreservesClearanceAndFinishesLanding() {
        var feet = List.of(in);
        for (int i = 0; i <= 72; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
        }
        var st = gait.state(0);
        assertEquals(PLANTED, st.mode);
        double z = st.targetZ, y = st.targetTipY;
        assertTrue(y > 0);
        // 这只脚已经在收步站位，调度器应让它完成着地，不另选一步。
        in.restZ = z;
        gait.plan.motion(0, in.hipZ, 0, 0, 0, 0, 0, 0);
        gait.plan.rhythm(null, cycle, Float.NaN, 1, 1, false, false, 0);
        gait.advance(feet, 0, 0);
        assertEquals(PLANTED, st.mode);
        assertEquals(z, st.targetZ, 1e-6);
        assertEquals(y, st.targetTipY, 1e-6);
        for (int i = 0; i < 10; i++) {
            gait.plan.rhythm(cycle, null, 0.4f, 1, 1, true, true, 0.01f);
            st.support.apply(gait.plan, in, st, gait.scheduler.clock());
            assertTrue(st.targetTipY <= y + 1e-6);
            if (i == 0) assertTrue(st.targetTipY > 0);
            assertEquals(z, st.targetZ, 1e-6);
            y = st.targetTipY;
        }
        assertEquals(0, y);
        assertEquals(1, st.support.weight);
    }

    @Test
    void delayedDispatchCannotDragAReleasedFootIndefinitely() {
        var feet = List.of(in);
        for (int i = 0; i <= 85; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
        }
        var st = gait.state(0);
        assertEquals(PLANTED, st.mode);
        // 直接推进接触窗，不批准新步。解锁段结束后，即使根继续侧移也应停在边界。
        double start = gait.scheduler.clock();
        in.chainLength = 3;
        gait.plan.motion(0.2, in.hipZ, 0, 1, 0, 0, 0, 0);
        st.support.apply(gait.plan, in, st, start + 0.4);
        double released = st.targetX;
        assertTrue(released > 0);
        gait.plan.motion(0.5, in.hipZ, 0, 1, 0, 0, 0, 0);
        st.support.apply(gait.plan, in, st, start + 0.8);
        assertEquals(released, st.targetX, 1e-6);
    }

    @Test
    void leavingAnInsideSupportStartsExactlyWhereTheFootWasPlanted() {
        var st = insideSupport();
        assertEquals(SWINGING, st.mode);
        assertEquals(0.1, st.startX, 1e-6);
        assertEquals(st.startX, st.targetX, 1e-6);
        assertEquals(st.startZ, st.targetZ, 1e-6);
        assertTrue(st.contactBlend > 0);
    }

    @Test
    void brakingAnInsideFootDoesNotSnapToRestWidthAtHandoff() {
        var st = insideSupport();
        assertEquals(SWINGING, st.mode);
        gait.plan.motion(0, in.hipZ, 0, 0, 0, 0, 0, 0);
        gait.plan.rhythm(null, cycle, Float.NaN, 1, 1, false, false, 0);
        gait.advance(List.of(in), 0, 0);
        assertEquals(0.1, st.targetX, 1e-6);
    }

    @Test
    void brakingBeforeAnEdgeReplansTheTreadAsSoonAsTheSwingChangesPath() {
        var feet = List.of(in);
        for (int i = 0; i <= 40; i++) {
            frame(i * .01f);
            in.surfaceSampler = (x, z) -> z > 2 ? -.5f : 0;
            gait.advance(feet, .01f, 0);
        }
        var st = gait.state(0);
        assertEquals(SWINGING, st.mode);
        assertEquals(-.5, st.endGroundY, 1e-5);
        double z = st.targetZ, y = st.targetTipY;
        gait.plan.motion(0, in.hipZ, 0, 0, 0, 0, 0, 0);
        gait.plan.rhythm(null, cycle, Float.NaN, 1, 1, false, false, 0);
        gait.advance(feet, 0, 0);
        assertEquals(0, st.endGroundY, 1e-5);
        assertEquals(in.restZ, st.endZ, 1e-5);
        assertEquals(z, st.targetZ, 1e-5);
        assertEquals(y, st.targetTipY, 1e-5);
    }

    @Test
    void risingBodyDoesNotAddTheStepHeightToTheAuthoredLift() {
        var feet = List.of(in);
        boolean swung = false;
        for (int i = 0; i <= 85; i++) {
            frame(i * .01f);
            gait.advance(feet, .01f, 0);
            if (swung && gait.state(0).mode == PLANTED) break;
            swung |= gait.state(0).mode == SWINGING;
        }
        var st = gait.state(0);
        assertTrue(swung);
        assertEquals(PLANTED, st.mode);
        // 同一片段、同一踏面。只移动原片的地面参考，进出承重区时抬脚量都应相同。
        double start = gait.scheduler.clock();
        for (double time : new double[]{start + .01, start + .39}) {
            in.animGroundY = 0;
            in.animY = .08;
            st.support.apply(gait.plan, in, st, time);
            assertTrue(st.support.weight > 0 && st.support.weight < 1);
            double y = st.targetTipY;
            for (double change : new double[]{.5, -.5}) {
                in.animGroundY = change;
                in.animY = change + .08;
                st.support.apply(gait.plan, in, st, time);
                assertEquals(y, st.targetTipY, 1e-5);
            }
        }
    }

    @Test
    void changedVelocityAtContactDoesNotRestartTheLandingCurve() {
        var feet = List.of(in);
        for (int i = 0; i < 70; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
        }
        var st = gait.state(0);
        assertEquals(SWINGING, st.mode);
        assertTrue(st.entrySpan > 0);
        st.progress = Math.nextDown(1f);
        frame(0.7f);
        // 这一刻按新速度重算会得到完整锁定，已承诺的落地曲线仍有余程。
        gait.plan.motion(0, in.hipZ, 0, 0, 1, 0, 0, 0);
        gait.plan.rhythm(cycle, null, 0.9f, 1, 1, true, true, 0.01f);
        double height = st.entryLift(in);
        double x = 0, z = swingZ(0.9);
        gait.advance(feet, 0.01f, 0);
        assertEquals(PLANTED, st.mode);
        assertTrue(height > 0);
        assertEquals(height, st.targetTipY, 1e-5);
        assertEquals(x, st.targetX, 1e-5);
        assertEquals(z, st.targetZ, 1e-5);
    }

    @Test
    void releasesUnreachableSupportAtAnEdgeAndOnlyReplansOntoAValidSurface() {
        var feet = List.of(in);
        in.landingSampler = (x, z, remaining, yaw) -> Float.NaN;
        for (int i = 0; i <= 25; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
            if (i == 10) assertEquals(PLANTED, gait.state(0).mode);
            if (i >= 18) assertEquals(INACTIVE, gait.state(0).mode);
        }
        in.landingSampler = null;
        frame(0.26f);
        gait.advance(feet, 0.01f, 0);
        var st = gait.state(0);
        assertEquals(SWINGING, st.mode);
        assertEquals(in.animZ, st.startZ);
        assertEquals(2.7, st.endZ, 1e-5);
    }

    @Test
    void missingProbeKeepsValidGoalAndDoesNotDiscardTheRestOfThePose() {
        var feet = List.of(in);
        for (int i = 0; i < 10; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
        }
        frame(0.10f);
        in.landingSampler = (x, z, remaining, yaw) -> z < 2 ? 0f : Float.NaN;
        gait.advance(feet, 0.01f, 0);
        var st = gait.state(0);
        assertEquals(SWINGING, st.mode);
        assertTrue(st.endZ < 2);
        in.landingSampler = null;
        for (int i = 11; i <= 40; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
        }
        assertEquals(2.7, st.endZ, 1e-5);
        assertEquals(swingZ(0.6), st.targetZ, 1e-5);
        double z = st.endZ;
        frame(0.41f);
        in.landingSampler = (x, at, time, yaw) -> at < 2 ? 0f : Float.NaN;
        gait.advance(feet, 0.01f, 0);
        assertEquals(z, st.endZ);
        assertEquals(swingZ(0.61), st.targetZ, 1e-5);
    }

    @Test
    void cornerReplacesImpossibleGoalWithinTheSameSwingAndRequiresASurface() {
        var feet = List.of(in);
        for (int i = 0; i <= 20; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
        }
        var st = gait.state(0);
        double first = st.endZ;
        long sequence = st.sequence;
        float remaining = st.remaining();
        // 控制器转了直角。在转向后的预计触地时刻，旧目标离髋超过整条腿长。
        gait.plan.motion(0, in.hipZ, 0, 3f, 0, 0, 0, 0);
        gait.plan.rhythm(null, cycle, Float.NaN, 1, 1, true, true, 0.01f);
        in.landingSampler = (x, z, time, yaw) -> Float.NaN;
        gait.advance(feet, 0.01f, 0);
        assertEquals(first, st.endZ, 1e-6);
        assertEquals(SWINGING, st.mode);
        double x = st.targetX, z = st.targetZ;
        in.landingSampler = null;
        gait.advance(feet, 0.01f, 0);
        assertEquals(sequence, st.sequence);
        assertEquals(remaining - 0.02f, st.remaining(), 1e-5);
        assertEquals(in.hipZ, st.endZ, 1e-5);
        assertEquals(3 * st.remaining(), st.endX, 1e-5);
        assertTrue(Math.hypot(st.targetX - x, st.targetZ - z) < 0.05);
    }

    @Test
    void losingClipReleasesPoseContinuouslyEvenIfTheNewFootPoseIsOpposite() {
        var feet = List.of(in);
        for (int i = 0; i <= 40; i++) {
            frame(i * 0.01f);
            gait.advance(feet, 0.01f, 0);
        }
        var st = gait.state(0);
        double z = st.targetZ, y = st.targetTipY;
        in.animZ = in.hipZ + 0.6;
        in.animY = 0;
        gait.plan.rhythm(null, cycle, Float.NaN, 1, 1, true, true, 0);
        gait.advance(feet, 0, 0);
        assertEquals(z, st.targetZ, 1e-5);
        assertEquals(y, st.targetTipY, 1e-5);
        assertEquals(SWINGING, st.mode);
        assertEquals(0.3, st.duration, 1e-5);
    }

    @Test
    void shortTravelKeepsAuthoredContactAndObstaclesOverrideTheFreePose() {
        frame(0);
        gait.plan.motion(0, 0, 0, 0, 1, 0, 0, 0);
        gait.plan.rhythm(cycle, null, 0.2f, 1, 1, true, true, 0.01f);
        assertEquals(0.6, gait.plan.swingSpan(track), 1e-5);
        assertEquals(0.7, gait.plan.untilLanding(track), 1e-5);
        var feet = List.of(in);
        for (int i = 0; i <= 40; i++) {
            frame(i * 0.01f);
            in.floorSampler = (x, z) -> 0.25f;
            in.animY = 0.03;
            gait.advance(feet, 0.01f, 0);
        }
        assertTrue(gait.state(0).targetTipY >= 0.25);
    }
}
