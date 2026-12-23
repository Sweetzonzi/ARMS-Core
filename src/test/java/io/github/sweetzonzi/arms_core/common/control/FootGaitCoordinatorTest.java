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
        assertEquals(0.20f, FootGaitCoordinator.stepDuration(1.0f), 1e-5f);
        assertEquals(0.40f, FootGaitCoordinator.stepDuration(4.0f), 1e-5f);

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
}
