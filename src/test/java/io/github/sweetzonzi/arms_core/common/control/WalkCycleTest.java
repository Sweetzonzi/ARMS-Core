package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.joml.Vector2f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalkCycleTest {
    private static final WalkCycle.Sample ZERO = new WalkCycle.Sample(0, 0, 0);
    private static final WalkCycle.Sample TIP = new WalkCycle.Sample(0.1f, -1, -0.2f);
    private static final WalkCycle.Foot FOOT = new WalkCycle.Foot("hip", new Stance(0.75f, 0.25f, 2f),
            List.of(ZERO, ZERO, ZERO, TIP));
    private static final WalkCycle CYCLE = new WalkCycle(1f, 2f, List.of(FOOT));

    @Test
    void predictsFromPhaseEvenWhenSpeedChanges() {
        var out = new Vector2f();
        assertEquals(0.5f, CYCLE.predictLanding(FOOT, 0.5f, 0.5f, 0f, 0, 1.1f, out));
        assertEquals(-0.1f, out.x, 1e-6f);
        assertEquals(0.7f, out.y, 1e-6f);
        assertEquals(0.25f, CYCLE.predictLanding(FOOT, 0.5f, 1f, (float) Math.PI / 2, -2, 0, out));
        assertEquals(-0.7f, out.x, 1e-6f);
        assertEquals(-0.1f, out.y, 1e-6f);
    }

    @Test
    void handlesWrappedSwingAndRateLimits() {
        var foot = new WalkCycle.Foot("hip", new Stance(0.25f, 0.75f, 2f), List.of(ZERO, TIP, ZERO, ZERO));
        var cycle = new WalkCycle(1f, 2f, List.of(foot));
        var out = new Vector2f();
        assertEquals(0.25f, cycle.predictLanding(foot, 0.75f, 2f, 0f, 0, 8, out));
        assertEquals(2.2f, out.y, 1e-6f);
        assertEquals(0.25f, cycle.predictLanding(foot, 0f, 1f, 0f, 0, 2, out));
        assertEquals(0.7f, out.y, 1e-6f);
        cycle.predictLanding(foot, 0f, 0.35f, 0f, 0, 0.14f, out);
        assertEquals(0.3f, out.y, 1e-6f);
    }

    @Test
    void predictsShorterHorizontalStepOnSlopesAndStairs() {
        var out = new Vector2f();
        float pathScale = (float) Math.hypot(1.0, 1.0); // 45° 坡度，cos θ = 1 / √2
        float vz = 2f / pathScale; // 3D 沿坡速度恰等于自然速度 2 m/s，倍率保持 1.0
        assertEquals(0.25f, CYCLE.predictLanding(FOOT, 0.5f, 1f, pathScale, 0f, 0, vz, out), 1e-6f);
        assertEquals(-0.1f, out.x, 1e-6f);
        assertEquals(0.5f / pathScale + 0.2f, out.y, 1e-5f);
    }

    @Test
    void ignoresStanceAndStationaryOrInvalidSamples() {
        var out = new Vector2f(4, 5);
        for (float phase : new float[]{0, 0.125f, 0.75f, 0.875f, Float.NaN, 1f}) {
            assertTrue(Float.isNaN(CYCLE.predictLanding(FOOT, phase, 1, 0, 0, 1, out)));
        }
        assertTrue(Float.isNaN(CYCLE.predictLanding(FOOT, 0.5f, 1, 0, 0, 0, out)));
        assertEquals(new Vector2f(4, 5), out);
    }

    @Test
    void playbackRateRetainsMinFloorWhileDrivingAndCoastsToZeroWhileDrifting() {
        assertEquals(0.35f, CYCLE.playbackRate(0.1, true), 1e-6f);
        assertEquals(0.35f, CYCLE.playbackRate(0.0, true), 1e-6f);
        assertEquals(0.05f, CYCLE.playbackRate(0.1, false), 1e-6f);
        assertEquals(0.0f, CYCLE.playbackRate(0.0, false), 1e-6f);
        assertEquals(2.0f, CYCLE.playbackRate(10.0, false), 1e-6f);
    }

    @Test
    void strideScalePreservesCruisingShrinksOnLowSpeedAndDriftAndSharesOverspeedWithCadence() {
        // 主动常规速度段 [0.35, 1.25] * 2.0 m/s 保持 1.0 原片步幅
        assertEquals(1.0f, CYCLE.strideScale(0.7, true), 1e-6f);
        assertEquals(1.0f, CYCLE.strideScale(2.0, true), 1e-6f);
        assertEquals(1.0f, CYCLE.strideScale(2.5, true), 1e-6f);
        // 主动低速/顶墙：walkRate(0.35) * strideScale == speed / naturalSpeed
        assertEquals(0.5f, CYCLE.strideScale(0.35, true), 1e-6f);
        assertEquals(0.0f, CYCLE.strideScale(0.0, true), 1e-6f);
        // 超速区间（> 1.25x）：步频与步幅按 √excess 共同分担，且乘积保持等于 speed / naturalSpeed 直到 3.0x
        for (double speed : new double[]{3.0, 4.0, 5.0, 6.0}) {
            float rate = CYCLE.playbackRate(speed, true);
            float stride = CYCLE.strideScale(speed, true);
            assertEquals((float) (speed / 2.0), rate * stride, 1e-4f, "rate*stride 应匹配真实速度比 speed=" + speed);
        }
        assertTrue(CYCLE.playbackRate(4.0, true) < 1.65f, "2x 自然速度时步频应由步幅分担而显著低于 2.0x");
        assertEquals(WalkCycle.MAX_RATE, CYCLE.playbackRate(6.0, true), 1e-6f);
        assertEquals(WalkCycle.MAX_STRIDE_SCALE, CYCLE.strideScale(6.0, true), 1e-6f);
        assertEquals(WalkCycle.MAX_STRIDE_SCALE, CYCLE.strideScale(10.0, true), 1e-6f);
        // DRIFT 减速：低于 0.75 * naturalSpeed 平滑收缩向 0
        assertEquals(1.0f, CYCLE.strideScale(1.5, false), 1e-6f);
        assertEquals(0.5f, CYCLE.strideScale(0.75, false), 1e-6f);
        assertEquals(0.0f, CYCLE.strideScale(0.0, false), 1e-6f);
    }

    @Test
    void predictLandingScalesLandingOffsetAroundRestPosition() {
        // TIP = (0.1, -1, -0.2), rest = (0.1, 0.0), strideScale = 0.5 -> lx = 0.1, lz = -0.1
        var out = new Vector2f();
        assertEquals(0.25f, CYCLE.predictLanding(FOOT, 0.5f, 1f, 1f, 0.5f, 0.1f, 0f, 0f, 0, 2, out), 1e-6f);
        assertEquals(-0.1f, out.x, 1e-6f);
        assertEquals(0.6f, out.y, 1e-6f);
    }

    @Test
    void predictLandingWithZeroYawRateMatchesStraightOverload() {
        var straight = new Vector2f();
        var curved = new Vector2f();
        float s0 = CYCLE.predictLanding(FOOT, 0.5f, 1f, 1f, 0.8f, 0.1f, 0f, 0.4f, 0.5f, 1.8f, straight);
        float s1 = CYCLE.predictLanding(FOOT, 0.5f, 1f, 1f, 0.8f, 0.1f, 0f, 0.4f, 0f, 0.5f, 1.8f, curved);
        assertEquals(s0, s1);
        assertEquals(straight.x, curved.x);
        assertEquals(straight.y, curved.y);
    }

    @Test
    void predictLandingExtrapolatesCircularArcAndSeparatesOuterInnerFeet() {
        var rightTip = new WalkCycle.Sample(0.2f, -1f, -0.2f);
        var leftTip = new WalkCycle.Sample(-0.2f, -1f, -0.2f);
        var rightFoot = new WalkCycle.Foot("hip_r", new Stance(0.75f, 0.25f, 2f),
                List.of(ZERO, ZERO, ZERO, rightTip));
        var leftFoot = new WalkCycle.Foot("hip_l", new Stance(0.75f, 0.25f, 2f),
                List.of(ZERO, ZERO, ZERO, leftTip));
        var cycle = new WalkCycle(1f, 2f, List.of(leftFoot, rightFoot));
        float omega = 2.0f; // 右转 2 rad/s，剩余 0.25 s -> 偏航角 +0.5 rad
        float theta = 0.5f;
        float sinc = (float) (Math.sin(theta) / theta);
        float cosc = (float) ((1.0 - Math.cos(theta)) / theta);
        float rootDx = -0.5f * cosc;
        float rootDz = 0.5f * sinc;
        float sin = (float) Math.sin(theta), cos = (float) Math.cos(theta);

        var rightOut = new Vector2f();
        var leftOut = new Vector2f();
        assertEquals(0.25f, cycle.predictLanding(rightFoot, 0.5f, 1f, 1f, 1f, 0.2f, 0f, 0f, omega, 0f, 2f, rightOut), 1e-6f);
        assertEquals(0.25f, cycle.predictLanding(leftFoot, 0.5f, 1f, 1f, 1f, -0.2f, 0f, 0f, omega, 0f, 2f, leftOut), 1e-6f);

        assertEquals(rootDx - cos * 0.2f + sin * -0.2f, rightOut.x, 1e-5f);
        assertEquals(rootDz - sin * 0.2f - cos * -0.2f, rightOut.y, 1e-5f);
        assertEquals(rootDx - cos * -0.2f + sin * -0.2f, leftOut.x, 1e-5f);
        assertEquals(rootDz - sin * -0.2f - cos * -0.2f, leftOut.y, 1e-5f);

        // 右转时左脚为外侧脚、右脚为内侧脚：左脚从静立点 (-(-0.2), 0) 到落点的弦长大于右脚从 (-0.2, 0) 到落点的弦长
        double leftChord = Math.hypot(leftOut.x - 0.2f, leftOut.y);
        double rightChord = Math.hypot(rightOut.x + 0.2f, rightOut.y);
        assertTrue(leftChord > rightChord + 0.1, "右转外侧左脚步距应大于内侧右脚: " + leftChord + " vs " + rightChord);

        // 左转对称：右脚变为外侧脚
        var rightOutLeft = new Vector2f();
        var leftOutLeft = new Vector2f();
        assertEquals(0.25f, cycle.predictLanding(rightFoot, 0.5f, 1f, 1f, 1f, 0.2f, 0f, 0f, -omega, 0f, 2f, rightOutLeft), 1e-6f);
        assertEquals(0.25f, cycle.predictLanding(leftFoot, 0.5f, 1f, 1f, 1f, -0.2f, 0f, 0f, -omega, 0f, 2f, leftOutLeft), 1e-6f);
        double leftTurnRightChord = Math.hypot(rightOutLeft.x + 0.2f, rightOutLeft.y);
        double leftTurnLeftChord = Math.hypot(leftOutLeft.x - 0.2f, leftOutLeft.y);
        assertTrue(leftTurnRightChord > leftTurnLeftChord + 0.1,
                "左转外侧右脚步距应大于内侧左脚: " + leftTurnRightChord + " vs " + leftTurnLeftChord);
        assertEquals(leftChord, leftTurnRightChord, 1e-5);
        assertEquals(rightChord, leftTurnLeftChord, 1e-5);
    }

    @Test
    void predictLandingClampsExtremeYawRateAndSupportsInPlaceTurn() {
        var extreme = new Vector2f();
        var capped = new Vector2f();
        float capOmega = WalkCycle.MAX_PREDICT_TURN / 0.25f;
        assertEquals(0.25f, CYCLE.predictLanding(FOOT, 0.5f, 1f, 1f, 1f, 0.1f, 0f, 0f, 20f, 0f, 2f, extreme), 1e-6f);
        assertEquals(0.25f, CYCLE.predictLanding(FOOT, 0.5f, 1f, 1f, 1f, 0.1f, 0f, 0f, capOmega, 0f, 2f, capped), 1e-6f);
        assertEquals(capped.x, extreme.x, 1e-5f);
        assertEquals(capped.y, extreme.y, 1e-5f);

        // 纯原地角速度（v = 0, omega != 0）仍应返回按未来偏航旋转后的有限落点
        var inPlace = new Vector2f();
        float omega = 1.0f;
        float theta = 0.25f;
        assertEquals(0.25f, CYCLE.predictLanding(FOOT, 0.5f, 1f, 1f, 1f, 0.1f, 0f, 0f, omega, 0f, 0f, inPlace), 1e-6f);
        assertEquals((float) (-Math.cos(theta) * 0.1 + Math.sin(theta) * -0.2), inPlace.x, 1e-5f);
        assertEquals((float) (-Math.sin(theta) * 0.1 - Math.cos(theta) * -0.2), inPlace.y, 1e-5f);
    }
}
