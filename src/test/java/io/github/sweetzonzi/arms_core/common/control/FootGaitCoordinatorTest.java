package io.github.sweetzonzi.arms_core.common.control;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FootGaitCoordinatorTest {
    private static final float DT = 0.01f;

    private static FootGaitCoordinator.FootInput foot(double restX, double restZ, float chainLength,
                                                      FootGaitCoordinator.SurfaceSampler surface) {
        var in = new FootGaitCoordinator.FootInput();
        in.available = true;
        in.chainLength = chainLength;
        in.tipAboveSole = 0f;
        in.hipX = restX;
        in.hipY = chainLength * 0.9;
        in.hipZ = restZ;
        in.animX = restX;
        in.animY = 0.0;
        in.animZ = restZ;
        in.restX = restX;
        in.restZ = restZ;
        in.surfaceSampler = surface;
        in.floorSampler = surface::sample;
        return in;
    }

    @Test
    void staticEntryPlantsBothFeetDirectlyAtRestWithoutSettlingSwing() {
        var coordinator = new FootGaitCoordinator();
        FootGaitCoordinator.SurfaceSampler flat = (x, z) -> 0f;
        var left = foot(0.12, 0.0, 1.0f, flat);
        var right = foot(-0.12, 0.0, 1.0f, flat);

        coordinator.advanceStanding(List.of(left, right), DT, 0f);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(0).mode);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(1).mode);
        assertEquals(0.12, coordinator.state(0).targetX, 1e-6);
        assertEquals(-0.12, coordinator.state(1).targetX, 1e-6);
        assertEquals(0.0, coordinator.state(0).targetTipY, 1e-6);
        assertEquals(0.0, coordinator.state(1).targetTipY, 1e-6);

        // 静态站在雪层/台阶分界处：即使低侧踏面暂时略超未降骨盆前的腿长，也必须提交 PLANTED 供 LegHeight 降低骨盆。
        var snowCoordinator = new FootGaitCoordinator();
        FootGaitCoordinator.SurfaceSampler snowSplit = (x, z) -> x >= 0.0 ? 0.125f : 0.0f;
        var highFoot = foot(0.10, 0.0, 1.0f, snowSplit);
        highFoot.hipY = 1.125;
        var lowFoot = foot(-0.10, 0.0, 1.0f, snowSplit);
        lowFoot.hipY = 1.125;
        snowCoordinator.advanceStanding(List.of(highFoot, lowFoot), DT, 0.125f);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, snowCoordinator.state(0).mode);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, snowCoordinator.state(1).mode);
        assertEquals(0.125, snowCoordinator.state(0).targetGroundY, 1e-6);
        assertEquals(0.0, snowCoordinator.state(1).targetGroundY, 1e-6);
    }

    @Test
    void flatStopPreservesStanceAnchorAndSettlesTrailingFootOneAtATime() {
        var coordinator = new FootGaitCoordinator();
        FootGaitCoordinator.SurfaceSampler flat = (x, z) -> 0f;
        coordinator.onMoving();

        var left = foot(0.12, 1.0, 1.0f, flat);
        left.hasWalkAnchor = true;
        left.walkAnchorX = 0.12;
        left.walkAnchorGroundY = 0.0;
        left.walkAnchorZ = 0.95; // 距理想站位 0.05 m（死区内，保持承重）

        var right = foot(-0.12, 1.0, 1.0f, flat);
        right.hasWalkAnchor = true;
        right.walkAnchorX = -0.12;
        right.walkAnchorGroundY = 0.0;
        right.walkAnchorZ = 0.65; // 拖后 0.35 m（超过 0.16 L 死区，需抬脚收步）

        double peakLift = 0.0;
        boolean sawRightSwing = false;
        for (int step = 0; step < 30; step++) {
            coordinator.advanceStanding(List.of(left, right), DT, 0f);
            left.hasWalkAnchor = false;
            right.hasWalkAnchor = false;
            var sL = coordinator.state(0);
            var sR = coordinator.state(1);
            // 承重左脚全程锁死在原世界锚点，不滑步。
            assertEquals(FootGaitCoordinator.Mode.PLANTED, sL.mode);
            assertEquals(0.95, sL.targetZ, 1e-6);
            if (sR.mode == FootGaitCoordinator.Mode.SWINGING) {
                sawRightSwing = true;
                peakLift = Math.max(peakLift, sR.targetGroundY);
            }
        }
        assertTrue(sawRightSwing, "拖后脚应发起一次抬脚收步");
        assertTrue(peakLift >= FootGaitCoordinator.SETTLE_MIN_LIFT * 0.9f,
                "平地收步应明显离地抬脚而非擦地平移: peakLift=" + peakLift);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(1).mode);
        assertEquals(1.0, coordinator.state(1).targetZ, 1e-5);
        assertEquals(1, coordinator.lastSwungIndex(), "右脚完成收步落稳后应记录为最近摆动脚");
    }

    @Test
    void stairStopPreservesStanceAndStepsOverLipSequentially() {
        var coordinator = new FootGaitCoordinator();
        // z < 1.0 为低踏面 0.0，z >= 1.0 为高踏面 0.5。
        FootGaitCoordinator.SurfaceSampler stairs = (x, z) -> z >= 1.0 ? 0.5f : 0.0f;
        coordinator.onMoving();

        // 机体停在台阶过渡处（restZ = 1.2，骨盆由 LegHeight 协调至 0.90 高度，使 1m 腿可同时够到 0.0 与 0.5 踏面）。
        var left = foot(0.12, 1.2, 1.0f, stairs);
        left.hipY = 0.90;
        left.hasWalkAnchor = true;
        left.walkAnchorX = 0.12;
        left.walkAnchorGroundY = 0.0;
        left.walkAnchorZ = 0.85;

        var right = foot(-0.12, 1.2, 1.0f, stairs);
        right.hipY = 0.90;
        right.animZ = 1.05;
        right.hadWalkSwing = true;
        right.walkSwingTipY = 0.55;

        boolean rightSwung = false;
        boolean leftSwung = false;
        double leftPeakY = 0.0;
        for (int step = 0; step < 60; step++) {
            coordinator.advanceStanding(List.of(left, right), DT, 0.5f);
            left.hasWalkAnchor = false;
            right.hadWalkSwing = false;
            var sL = coordinator.state(0);
            var sR = coordinator.state(1);
            // 任何一步都不能双脚同时摆动。
            assertFalse(sL.mode == FootGaitCoordinator.Mode.SWINGING && sR.mode == FootGaitCoordinator.Mode.SWINGING,
                    "收步期间禁止双脚同时离地 step=" + step);
            if (sR.mode == FootGaitCoordinator.Mode.SWINGING) {
                rightSwung = true;
                assertEquals(FootGaitCoordinator.Mode.PLANTED, sL.mode, "右脚落稳前左脚应保持低踏面承重");
                assertEquals(0.0, sL.targetGroundY, 1e-5);
            }
            if (sL.mode == FootGaitCoordinator.Mode.SWINGING) {
                leftSwung = true;
                assertEquals(FootGaitCoordinator.Mode.PLANTED, sR.mode, "左脚上阶时右脚应已在高踏面承重");
                assertEquals(0.5, sR.targetGroundY, 1e-5);
                leftPeakY = Math.max(leftPeakY, sL.targetGroundY);
            }
        }
        assertTrue(rightSwung, "停步瞬间的摆动右脚应先收步落地");
        assertTrue(leftSwung, "右脚踩稳后，留在低踏面且超死区的左脚应接力迈上高踏面");
        assertTrue(leftPeakY > 0.55, "左脚跨上 0.5m 半砖时应先抬高越过立面: leftPeakY=" + leftPeakY);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(0).mode);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(1).mode);
        assertEquals(0.5, coordinator.state(0).targetGroundY, 1e-5);
        assertEquals(0.5, coordinator.state(1).targetGroundY, 1e-5);
    }

    @Test
    void straddlingDifferentStepsKeepsEachFootOnItsOwnTread() {
        var coordinator = new FootGaitCoordinator();
        // 左右分界（或斜向台阶）：x >= 0 为 0.5m，x < 0 为 0.0m。
        FootGaitCoordinator.SurfaceSampler split = (x, z) -> x >= 0.0 ? 0.5f : 0.0f;
        coordinator.onMoving();

        var left = foot(0.12, 1.0, 1.0f, split);
        left.hipY = 0.90;
        left.hasWalkAnchor = true;
        left.walkAnchorX = 0.12;
        left.walkAnchorGroundY = 0.5;
        left.walkAnchorZ = 0.95;

        var right = foot(-0.12, 1.0, 1.0f, split);
        right.hipY = 0.90;
        right.hasWalkAnchor = true;
        right.walkAnchorX = -0.12;
        right.walkAnchorGroundY = 0.0;
        right.walkAnchorZ = 0.70;

        for (int step = 0; step < 30; step++) {
            coordinator.advanceStanding(List.of(left, right), DT, 0.25f);
            left.hasWalkAnchor = false;
            right.hasWalkAnchor = false;
        }
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(0).mode);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(1).mode);
        assertEquals(0.5, coordinator.state(0).targetGroundY, 1e-5);
        assertEquals(0.0, coordinator.state(1).targetGroundY, 1e-5);
    }

    @Test
    void cliffEdgeRestPositionFallsBackToNearestValidSurfaceAndDurationScalesWithLegLength() {
        assertEquals(0.24f, FootGaitCoordinator.stepDuration(1.0f), 1e-5f);
        assertEquals(0.48f, FootGaitCoordinator.stepDuration(4.0f), 1e-5f);

        var coordinator = new FootGaitCoordinator();
        // z > 0.9 为悬崖空洞（NaN），仅 z <= 0.9 有踏面。
        FootGaitCoordinator.SurfaceSampler cliff = (x, z) -> z <= 0.9 ? 0.0f : Float.NaN;
        coordinator.onMoving();

        var left = foot(0.12, 0.85, 1.0f, cliff);
        left.hasWalkAnchor = true;
        left.walkAnchorX = 0.12;
        left.walkAnchorGroundY = 0.0;
        left.walkAnchorZ = 0.85;

        var right = foot(-0.12, 1.05, 1.0f, cliff);
        right.hipY = 0.85;
        right.hasWalkAnchor = true;
        right.walkAnchorX = -0.12;
        right.walkAnchorGroundY = 0.0;
        right.walkAnchorZ = 0.70;

        for (int step = 0; step < 30; step++) {
            coordinator.advanceStanding(List.of(left, right), DT, 0f);
            left.hasWalkAnchor = false;
            right.hasWalkAnchor = false;
        }
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(1).mode);
        assertTrue(coordinator.state(1).targetZ <= 0.9 + 1e-6,
                "理想站位落入悬崖时应回退到最近有效踏面: z=" + coordinator.state(1).targetZ);
        assertEquals(0.0, coordinator.state(1).targetGroundY, 1e-5);
    }

    @Test
    void inPlaceTurnTriggersAlternatingStepsAcrossSlowAndFastSpinRates() {
        FootGaitCoordinator.SurfaceSampler flat = (x, z) -> 0f;
        float[] ratesDegPerSec = {30f, 60f, -180f, 360f};
        float restOffset = 0.14f;
        for (float rateDeg : ratesDegPerSec) {
            var coordinator = new FootGaitCoordinator();
            float yawRate = (float) Math.toRadians(rateDeg);
            float yaw = 0f;
            var left = foot(restOffset, 0.0, 1.0f, flat);
            left.hasRestOffset = true;
            left.restOffsetX = -restOffset;
            left.restOffsetZ = 0f;
            var right = foot(-restOffset, 0.0, 1.0f, flat);
            right.hasRestOffset = true;
            right.restOffsetX = restOffset;
            right.restOffsetZ = 0f;

            // 先静态落稳
            coordinator.advanceStanding(List.of(left, right), DT, 0f, 0.0, 0.0, yaw, 0f, 0f, 0f);
            assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(0).mode);
            assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(1).mode);

            int turnSteps = (int) Math.ceil(200.0 / Math.abs(rateDeg) / DT);
            int settleSteps = 80;
            int leftStarts = 0, rightStarts = 0;
            boolean prevLeftSwinging = false, prevRightSwinging = false;
            double minSwingRadius = Double.POSITIVE_INFINITY;

            for (int step = 0; step < turnSteps + settleSteps; step++) {
                float curRate = step < turnSteps ? yawRate : 0f;
                yaw = FootGaitCoordinator.wrapAngle(yaw + curRate * DT);
                float sin = (float) Math.sin(yaw), cos = (float) Math.cos(yaw);
                left.restX = -cos * left.restOffsetX + sin * left.restOffsetZ;
                left.restZ = -sin * left.restOffsetX - cos * left.restOffsetZ;
                left.hipX = left.restX;
                left.hipZ = left.restZ;
                right.restX = -cos * right.restOffsetX + sin * right.restOffsetZ;
                right.restZ = -sin * right.restOffsetX - cos * right.restOffsetZ;
                right.hipX = right.restX;
                right.hipZ = right.restZ;

                coordinator.advanceStanding(List.of(left, right), DT, 0f, 0.0, 0.0, yaw, 0f, 0f, curRate);
                var sL = coordinator.state(0);
                var sR = coordinator.state(1);

                assertFalse(sL.mode == FootGaitCoordinator.Mode.SWINGING && sR.mode == FootGaitCoordinator.Mode.SWINGING,
                        "原地旋转禁止双脚同时离地 rate=" + rateDeg + " step=" + step);
                assertTrue(sL.mode == FootGaitCoordinator.Mode.PLANTED || sR.mode == FootGaitCoordinator.Mode.PLANTED,
                        "原地旋转必须始终至少一脚承重 rate=" + rateDeg + " step=" + step);

                boolean lSwing = sL.mode == FootGaitCoordinator.Mode.SWINGING;
                boolean rSwing = sR.mode == FootGaitCoordinator.Mode.SWINGING;
                if (lSwing && !prevLeftSwinging) leftStarts++;
                if (rSwing && !prevRightSwinging) rightStarts++;
                if (lSwing) minSwingRadius = Math.min(minSwingRadius, Math.hypot(sL.targetX, sL.targetZ));
                if (rSwing) minSwingRadius = Math.min(minSwingRadius, Math.hypot(sR.targetX, sR.targetZ));
                prevLeftSwinging = lSwing;
                prevRightSwinging = rSwing;
            }

            assertTrue(leftStarts >= 1 && rightStarts >= 1,
                    "200° 旋转应双脚交替迈步 rate=" + rateDeg + " left=" + leftStarts + " right=" + rightStarts);
            assertTrue(leftStarts + rightStarts <= 8,
                    "200° 旋转不应退化成高频小碎步 rate=" + rateDeg + " totalSteps=" + (leftStarts + rightStarts));
            assertTrue(minSwingRadius >= restOffset * 0.90,
                    "旋转迈步应沿圆弧绕过中心避免穿腿 rate=" + rateDeg + " minR=" + minSwingRadius);
            // 停转后双脚应全部落稳并与最终朝向对齐
            for (int i = 0; i < 2; i++) {
                var st = coordinator.state(i);
                var in = i == 0 ? left : right;
                assertEquals(FootGaitCoordinator.Mode.PLANTED, st.mode, "停转后应落稳 rate=" + rateDeg);
                double posErr = Math.hypot(st.targetX - in.restX, st.targetZ - in.restZ);
                float yawErr = Math.abs(FootGaitCoordinator.wrapAngle(yaw - st.plantedYaw));
                assertTrue(posErr <= FootGaitCoordinator.SETTLE_DEADZONE_RATIO + 1e-4,
                        "停转后站位误差超死区 rate=" + rateDeg + " posErr=" + posErr);
                assertTrue(yawErr <= FootGaitCoordinator.SETTLE_YAW_DEADZONE + 1e-4f,
                        "停转后偏航误差超死区 rate=" + rateDeg + " yawErrDeg=" + Math.toDegrees(yawErr));
            }
        }
    }

    @Test
    void externalPushTriggersCorrectiveStepAndSmallNudgeStaysPlanted() {
        FootGaitCoordinator.SurfaceSampler flat = (x, z) -> 0f;
        var coordinator = new FootGaitCoordinator();
        var left = foot(0.14, 0.0, 1.0f, flat);
        left.hasRestOffset = true;
        left.restOffsetX = -0.14f;
        var right = foot(-0.14, 0.0, 1.0f, flat);
        right.hasRestOffset = true;
        right.restOffsetX = 0.14f;

        coordinator.advanceStanding(List.of(left, right), DT, 0f, 0.0, 0.0, 0f, 0f, 0f, 0f);
        // 15° 轻微朝向微调不应引起踏步抖动
        float smallYaw = (float) Math.toRadians(15);
        float sin = (float) Math.sin(smallYaw), cos = (float) Math.cos(smallYaw);
        left.restX = -cos * left.restOffsetX;
        left.restZ = -sin * left.restOffsetX;
        right.restX = -cos * right.restOffsetX;
        right.restZ = -sin * right.restOffsetX;
        for (int step = 0; step < 20; step++) {
            coordinator.advanceStanding(List.of(left, right), DT, 0f, 0.0, 0.0, smallYaw, 0f, 0f, 0f);
            assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(0).mode);
            assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(1).mode);
        }

        // 外力把根水平推开 0.30 m（超 STEP_TRIGGER_RADIUS_RATIO = 0.26 L）：双脚依次补步跟上
        double pushZ = 0.30;
        left.restX = 0.14;
        left.restZ = pushZ;
        left.hipX = 0.14;
        left.hipZ = pushZ;
        right.restX = -0.14;
        right.restZ = pushZ;
        right.hipX = -0.14;
        right.hipZ = pushZ;
        boolean sawSwing = false;
        for (int step = 0; step < 80; step++) {
            coordinator.advanceStanding(List.of(left, right), DT, 0f, 0.0, pushZ, 0f, 0f, 0f, 0f);
            var sL = coordinator.state(0);
            var sR = coordinator.state(1);
            assertFalse(sL.mode == FootGaitCoordinator.Mode.SWINGING && sR.mode == FootGaitCoordinator.Mode.SWINGING);
            if (sL.mode == FootGaitCoordinator.Mode.SWINGING || sR.mode == FootGaitCoordinator.Mode.SWINGING) {
                sawSwing = true;
            }
        }
        assertTrue(sawSwing, "外力推移超过 0.26 L 应触发补步");
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(0).mode);
        assertEquals(FootGaitCoordinator.Mode.PLANTED, coordinator.state(1).mode);
        assertEquals(pushZ, coordinator.state(0).targetZ, 1e-4);
        assertEquals(pushZ, coordinator.state(1).targetZ, 1e-4);
    }
}
