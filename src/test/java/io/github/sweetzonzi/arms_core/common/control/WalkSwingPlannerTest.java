package io.github.sweetzonzi.arms_core.common.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WalkSwingPlannerTest {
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
        assertEquals(10.15f, planner.plan(10, 10, 10, .4f, .5f, .01f,
                .15f, 0, 0, 10.7, 0, CHAIN), 1e-5f);
    }

    @Test
    void stepUpClearsAMidpointRiserAndLandsOnUpperTread() {
        float start = WalkSwingPlanner.evaluateSoleHeight(0f, 0.5f, 0.5f, 0f, 0f);
        float mid = WalkSwingPlanner.evaluateSoleHeight(0f, 0.5f, 0.5f, 0.5f, 0f);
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
    void changedTreadContinuesTheCurrentVelocityAndStillReachesTheNewHeight() {
        for (float scale : new float[]{1, 3}) {
            for (float step : new float[]{.5f, -.5f}) {
                var planner = new WalkSwingPlanner();
                float dt = .01f;
                float before = planner.plan(0, 0, 0, .38f, 1, dt, .19f * scale, 0, 0, scale, 0, 2 * scale);
                float at = planner.plan(0, 0, 0, .39f, 1, dt, .2f * scale, 0, 0, scale, 0, 2 * scale);
                float next = planner.plan(0, step * scale, 0, .4f, 1, dt, .21f * scale,
                        0, 0, scale, 0, 2 * scale);
                assertEquals(at - before, next - at, .001f * scale);
                assertEquals(step * scale, planner.plan(0, step * scale, 0, 1, 1, dt, 0,
                        0, 0, scale, 0, 2 * scale), 1e-5f);
            }
        }
    }

    @Test
    void changingLevelDependsOnTotalSwingingMassAndTimeLeftInEitherDirection() {
        // 半格、三分之一整机质量，三次接续在剩余 1/√g 秒时达到整机重量。
        for (double h : new double[]{.5, -.5}) {
            assertTrue(WalkSwingPlanner.canChangeLevel(h, .4f, 1f / 3, 10));
            assertFalse(WalkSwingPlanner.canChangeLevel(h, .2f, 1f / 3, 10));
            assertTrue(WalkSwingPlanner.canChangeLevel(h, .2f, .1f, 10));
            assertFalse(WalkSwingPlanner.canChangeLevel(h, .2f, .1f + .1f, 10));
            assertTrue(WalkSwingPlanner.canChangeLevel(h, .2f, 1f / 3, 0));
        }
    }

    @Test
    void coastingDoesNotAddASecondLiftAndNewSwingsDoNotInheritIt() {
        var planner = new WalkSwingPlanner();
        planner.plan(0, 0, 0, .5f, .6f, .01f, .4f, 0, 0, 1, 0, 2);
        planner.handoff(true);
        float previous = .4f;
        for (int i = 1; i <= 30; i++) {
            float y = planner.plan(0, 0, 0, i / 30f, .3f, .01f, .4f, 0, 0, 1, 0, 2);
            assertTrue(y <= previous);
            previous = y;
        }
        assertEquals(0, previous, 1e-5f);
        planner.clear();
        assertEquals(.4f, planner.plan(0, 0, 0, .5f, .6f, .01f, .4f, 0, 0, 1, 0, 2), 1e-5f);
    }

    @Test
    void newObstacleIsBlendedIntoTheSwingInsteadOfLiftingTheFootInOneStep() {
        var planner = new WalkSwingPlanner();
        float y = planner.plan(0, 0, 0, .3f, .6f, .01f, .1f, 0, 0, 1.5, 0, 2);
        float next = planner.plan(0, 0, .5f, .32f, .6f, .01f, .1f, 0, 0, 1.5, 0, 2);
        assertTrue(next > y && next - y < .01f);
        assertEquals(0, planner.plan(0, 0, .5f, 1, .6f, .01f, 0, 0, 0, 1.5, 0, 2), 1e-5f);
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
    void climbUsesTheSampledMidpointInsteadOfAssumingTheTopTreadIsAlreadyUnderTheFoot() {
        // 起落点完全相同，只改变两点之间的实际踏面。没有提前撞到立面时应使用完整步时。
        float slope = WalkSwingPlanner.evaluateSoleHeight(0, 1.5f, .75f, .5f, 0, 1);
        float earlyRiser = WalkSwingPlanner.evaluateSoleHeight(0, 1.5f, 1.5f, .5f, 0, 1);
        assertEquals(.75f + WalkSwingPlanner.STEP_CLEARANCE, slope, 1e-5f);
        assertEquals(1.5f + WalkSwingPlanner.STEP_CLEARANCE, earlyRiser, 1e-5f);
        assertEquals(1.5f, WalkSwingPlanner.evaluateSoleHeight(0, 1.5f, .75f, 1, 0, 1), 1e-5f);
        assertEquals(.75f + .25f, WalkSwingPlanner.evaluateSoleHeight(0, 1.5f, .75f, .5f, .25f, 1), 1e-5f);
    }

    @Test
    void scalesClearanceAndHipLimitForLargeMecha() {
        float largeLeg = 3.5f;
        // 大机体跨越 1.5 m（0.43 L，等同常规腿跨单级台阶），净空按腿长等比例放大
        float midLarge = WalkSwingPlanner.evaluateSoleHeight(0f, 1.5f, 1.5f, 0.5f, 0f, largeLeg);
        assertTrue(midLarge > 1.5f + WalkSwingPlanner.STEP_CLEARANCE * largeLeg * 0.8f,
                "大机体单步跨多级 0.5 m 梯时抬脚净空应随腿长比例放大，实际=" + midLarge);

        // 大机体髋部净空按腿长等比例放大
        float hipClamped = WalkSwingPlanner.clampReach(15.0f, 0.0, 14.0, 0.0, largeLeg);
        assertEquals(14.0f - WalkSwingPlanner.MIN_HIP_CLEARANCE * largeLeg, hipClamped, 1e-4f);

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
