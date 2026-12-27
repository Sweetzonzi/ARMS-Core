package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalkSwingPlannerTest {
    private static final WalkCycle.Foot FOOT = new WalkCycle.Foot(
            "right_hip", new Stance(0.50f, 0.90f, 1.5f), List.of(new WalkCycle.Sample(0, -0.6f, 0)));
    private static final WalkCycle CYCLE = new WalkCycle(1f, 1.5f, List.of(FOOT));
    private static final float CHAIN = 0.70f;

    @Test
    void patchSurfaceUsesMajorityCoverageAndRejectsIsolatedEdge() {
        // 平地与均匀斜坡精确返回脚心高度
        assertEquals(10.0f, GroundProbe.selectPatchSurface(10.0f, 10.0f, 10.0f), 1e-6f);
        assertEquals(10.0f, GroundProbe.selectPatchSurface(10.0f, 10.03f, 9.97f), 1e-6f);
        // 脚尖刚擦到高半砖（前高、中低、后低）保持低面
        assertEquals(10.0f, GroundProbe.selectPatchSurface(10.0f, 10.5f, 10.0f), 1e-6f);
        // 脚心已越过棱边（前高、中高、后低）切换高面
        assertEquals(10.5f, GroundProbe.selectPatchSurface(10.5f, 10.5f, 10.0f), 1e-6f);
        // 脚尖悬空但脚心与脚跟在高面，保持高面
        assertEquals(10.5f, GroundProbe.selectPatchSurface(10.5f, Float.NaN, 10.5f), 1e-6f);
        // 脚心跨过窄缝、前后均有踏面，取较高面
        assertEquals(10.5f, GroundProbe.selectPatchSurface(Float.NaN, 10.5f, 10.0f), 1e-6f);
        // 仅单侧边缘命中时拒绝虚空踏面
        assertTrue(Float.isNaN(GroundProbe.selectPatchSurface(Float.NaN, 10.5f, Float.NaN)));
    }

    @Test
    void ignoresFlatGroundWithoutObstacle() {
        var planner = new WalkSwingPlanner();
        planner.onStance(CYCLE, 10.0f);
        assertFalse(planner.update(CYCLE, 0.4f, 0.01f, 10.0f, 10.01f, 10.0f,
                10.04, 0f, 0.0, 10.65, 0.0, CHAIN));
        assertFalse(planner.isActive());
    }

    @Test
    void stepUpLiftsEarlyToClearRiserAndLandsOnUpperTread() {
        float start = WalkSwingPlanner.evaluateSoleHeight(0f, 0.5f, 0.5f, 0f, 0f);
        float mid = WalkSwingPlanner.evaluateSoleHeight(0f, 0.5f, 0.5f, 0.45f, 0f);
        float end = WalkSwingPlanner.evaluateSoleHeight(0f, 0.5f, 0.5f, 1f, 0f);
        assertEquals(0f, start, 1e-5f);
        assertTrue(mid > 0.55f, "上阶过立面时应提前抬高越过 0.5 m 半砖并留净空，实际=" + mid);
        assertEquals(0.5f, end, 1e-5f);
    }

    @Test
    void stepDownHoldsHighClearanceBeforeDescending() {
        float start = WalkSwingPlanner.evaluateSoleHeight(0.5f, 0f, 0.5f, 0f, 0f);
        float early = WalkSwingPlanner.evaluateSoleHeight(0.5f, 0f, 0.5f, 0.25f, 0f);
        float end = WalkSwingPlanner.evaluateSoleHeight(0.5f, 0f, 0.5f, 1f, 0f);
        assertEquals(0.5f, start, 1e-5f);
        assertTrue(early >= 0.5f, "下阶前半程应先水平跨出高阶棱边，实际=" + early);
        assertEquals(0f, end, 1e-5f);
    }

    @Test
    void clearsMidPathObstacleEvenBetweenEqualEndpoints() {
        float mid = WalkSwingPlanner.evaluateSoleHeight(0f, 0f, 0.30f, 0.45f, 0f);
        assertTrue(mid > 0.36f, "平地跨过 0.30 m 障碍时中段应留出净空，实际=" + mid);
    }

    @Test
    void hysteresisConfirmsTreadChangeSmoothlyAndLocksNearLanding() {
        var planner = new WalkSwingPlanner();
        planner.onStance(CYCLE, 10.0f);

        // 起摆首帧预测 10.5 m，立即初始化为上阶规划
        assertTrue(planner.update(CYCLE, 0.10f, 0.01f, 10.1f, 10.5f, 10.5f,
                10.15, 0f, 0.0, 10.85, 0.0, CHAIN));
        assertEquals(10.5f, planner.targetGroundY(), 1e-5f);

        // 单步或两步毛刺预测 10.0 m 不得切换目标踏面
        assertTrue(planner.update(CYCLE, 0.20f, 0.01f, 10.1f, 10.0f, 10.5f,
                10.15, 0f, 0.0, 10.85, 0.0, CHAIN));
        assertTrue(planner.update(CYCLE, 0.25f, 0.01f, 10.1f, 10.0f, 10.5f,
                10.15, 0f, 0.0, 10.85, 0.0, CHAIN));
        assertEquals(10.5f, planner.targetGroundY(), 1e-5f);

        // 连续第 3 步确认后才开始按 TREAD_SPEED 平滑过渡（不单步瞬移到 10.0）
        assertTrue(planner.update(CYCLE, 0.30f, 0.01f, 10.1f, 10.0f, 10.5f,
                10.15, 0f, 0.0, 10.85, 0.0, CHAIN));
        assertEquals(10.5f - WalkSwingPlanner.TREAD_SPEED * 0.01f, planner.targetGroundY(), 1e-5f);

        // 进入摆动末段（u >= COMMIT_PROGRESS）后锁层，连续多次外部跳变不再改踏面
        float committedBeforeLock = planner.targetGroundY();
        for (int i = 0; i < 6; i++) {
            planner.update(CYCLE, 0.82f + i * 0.02f, 0.01f, 10.1f, 10.5f, 10.5f,
                    10.15, 0f, 0.0, 10.85, 0.0, CHAIN);
        }
        // 已锁在 10.0 方向上，平滑向 10.0 收敛而不会被 10.5 抢回去
        assertTrue(planner.targetGroundY() < committedBeforeLock);
    }

    @Test
    void clampsSwingHeightWithinHipClearanceAndChainReach() {
        // 极高目标不能超过 hipY - MIN_HIP_CLEARANCE
        float high = WalkSwingPlanner.clampReach(10.90f, 0.0, 10.70, 0.0, CHAIN);
        assertEquals(10.70f - WalkSwingPlanner.MIN_HIP_CLEARANCE, high, 1e-5f);

        // 极低目标不能超出链长下探极限
        float low = WalkSwingPlanner.clampReach(9.50f, 0.0, 10.70, 0.0, CHAIN);
        assertEquals(10.70f - WalkSwingPlanner.MAX_REACH_RATIO * CHAIN, low, 1e-4f);
    }

    @Test
    void multiStepClimbTransitionsTowardSlopeChordAndRespectsUnderFootEnvelope() {
        // 奔跑一步跨越 3 级 0.5 m 台阶（delta = 1.5 m，腿长 L = 1.0 m）：
        // 相比单级前凸（u=0.45 已接近 1.5 m），跨多级基线向斜坡弦线过渡，避免前半程提前顶髋，
        // 同时叠加当前脚下局部地形 currentFloorY = 0.75 m，保证越过中间台阶棱角。
        float singleStepRatio = WalkSwingPlanner.evaluateSoleHeight(0f, 0.5f, 0.5f, Float.NaN, 0.45f, 0f, 1.0f) / 0.5f;
        float multiAtMid = WalkSwingPlanner.evaluateSoleHeight(0f, 1.5f, 1.5f, 0.75f, 0.45f, 0f, 1.0f);
        float multiAtEnd = WalkSwingPlanner.evaluateSoleHeight(0f, 1.5f, 1.5f, 1.5f, 1.0f, 0f, 1.0f);
        assertTrue(singleStepRatio > 1.1f);
        assertTrue(multiAtMid < 1.35f, "跨多级前半程不应提前拉满至 3 级终点高度，实际=" + multiAtMid);
        assertTrue(multiAtMid >= 0.75f + WalkSwingPlanner.STEP_CLEARANCE * 0.9f,
                "跨多级中段应高于当前脚下中间台阶棱角，实际=" + multiAtMid);
        assertEquals(1.5f, multiAtEnd, 1e-5f);
    }

    @Test
    void scalesClearanceTreadSpeedAndHipLimitForLargeMecha() {
        float largeLeg = 3.5f;
        // 大机体跨越 1.5 m（0.43 L，等同常规腿跨单级台阶），净空按腿长等比例放大
        float midLarge = WalkSwingPlanner.evaluateSoleHeight(0f, 1.5f, 1.5f, 0.75f, 0.45f, 0f, largeLeg);
        assertTrue(midLarge > 1.5f + WalkSwingPlanner.STEP_CLEARANCE * largeLeg * 0.8f,
                "大机体单步跨多级 0.5 m 梯时抬脚净空应随腿长比例放大，实际=" + midLarge);

        // 大机体髋部净空按腿长等比例放大
        float hipClamped = WalkSwingPlanner.clampReach(15.0f, 0.0, 14.0, 0.0, largeLeg);
        assertEquals(14.0f - WalkSwingPlanner.MIN_HIP_CLEARANCE * largeLeg, hipClamped, 1e-4f);

        // 大机体换层限速按腿长等比例放大
        var planner = new WalkSwingPlanner();
        planner.onStance(CYCLE, 10.0f);
        assertTrue(planner.update(CYCLE, 0.10f, 0.01f, 10.0f, 12.0f, 11.0f, 10.5f,
                10.2, 0f, 0.0, 13.4, 0.0, largeLeg));
        for (int i = 0; i < WalkSwingPlanner.CONFIRM_STEPS; i++) {
            planner.update(CYCLE, 0.20f + i * 0.05f, 0.01f, 10.0f, 10.0f, 11.0f, 10.5f,
                    10.2, 0f, 0.0, 13.4, 0.0, largeLeg);
        }
        assertEquals(12.0f - WalkSwingPlanner.TREAD_SPEED * largeLeg * 0.01f, planner.targetGroundY(), 1e-4f);
    }

    @Test
    void slopePathScaleProjectsHorizontalSpeedByCosineAndClampsExtremeGrades() {
        assertEquals(1.0f, MechaCharacter.slopePathScale(0f), 1e-6f);
        assertEquals((float) Math.hypot(1.0, 0.5), MechaCharacter.slopePathScale(0.5f), 1e-6f);
        assertEquals((float) Math.hypot(1.0, 1.0), MechaCharacter.slopePathScale(1.0f), 1e-6f);
        assertEquals((float) Math.hypot(1.0, 1.0), MechaCharacter.slopePathScale(-1.0f), 1e-6f);
        assertEquals((float) Math.hypot(1.0, MechaCharacter.MAX_WALK_SLOPE_GRADE),
                MechaCharacter.slopePathScale(4.0f), 1e-6f);
    }
}
