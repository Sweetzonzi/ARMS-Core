package io.github.sweetzonzi.arms_core.util.control;

import io.github.sweetzonzi.arms_core.common.control.attr.HoverDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverHorizontalAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link HoverDrive} 的纯物理判据涵盖斜距地效、快慢混装、多件不同作用距离的升力叠加、
 * 推重比爬升与超重缓降、推力球偏转、升限平滑衰减与双端同源表现推算。
 */
class HoverDriveTest {

    private static final double[] JOG = {0.0, 1.0, 0.0};
    private static final double[] SPRINT = {0.0, 0.0, 1.0};
    private static final double DT = 0.01;
    private static final double MASS = 70.0;
    private static final double GRAVITY = 9.81;

    @Test
    void obliqueDistanceMatchesFlatGroundCosineAndIncreasesOnTilt() {
        double flat = HoverDrive.obliqueDistance(1.0, 0, 0, 1, 0, 0);
        double tilted = HoverDrive.obliqueDistance(1.0, 0, 0, 1, -30, 0);
        assertEquals(1.0, flat, 1e-9);
        assertEquals(1.0 / Math.cos(Math.toRadians(30)), tilted, 1e-6);
        assertTrue(HoverDrive.groundEffectEnvelope(tilted, 2.0) < HoverDrive.groundEffectEnvelope(flat, 2.0));
    }

    @Test
    void fastAndSlowHoverPartsComposeWithoutSlowPartDraggingWhenDragLimitZero() {
        var slowLeg = new HoverDriveAttr(900f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(300f, 0f, 3f, 8f, 10f, Float.NaN, 0.5f, 0f));
        var fastBooster = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(600f, 0f, 6f, 16f, 24f, Float.NaN, 0.5f, 0f));

        // 速度 12 m/s 超过慢件冲刺档 10 m/s，慢件 drag_limit=0 退出不拖后腿，快件继续正向推进。
        var res = HoverDrive.evaluateHover(List.of(slowLeg, fastBooster), List.of(), SPRINT,
                true, 1, 0, 0, 12, 0, 0, 64, 10, 0, 0, 1, MASS, GRAVITY, DT);
        double expectedFast = 600.0 * (1.0 - (12.0 / 24.0) * (12.0 / 24.0));
        assertEquals(expectedFast, res.forceFwd(), 1e-6);

        // 若慢件显式配置 drag_limit = 200 N，则在超速时产生负向反拖。
        var draggyLeg = new HoverDriveAttr(900f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(300f, 200f, 3f, 8f, 10f, Float.NaN, 0.5f, 0f));
        var dragged = HoverDrive.evaluateHover(List.of(draggyLeg, fastBooster), List.of(), SPRINT,
                true, 1, 0, 0, 12, 0, 0, 64, 10, 0, 0, 1, MASS, GRAVITY, DT);
        assertTrue(dragged.forceFwd() < res.forceFwd() - 50.0);
    }

    @Test
    void pureGroundEffectCanClimbAndHoldNearGroundButCannotSupportAnOverloadedCraft() {
        var cushion = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 1400f, 2f, 0f, HoverHorizontalAttr.DEFAULT_HOVER);
        double h = 0.1;
        double vy = 0.0;
        for (int step = 0; step < 300; step++) {
            var res = HoverDrive.evaluateHover(List.of(cushion), List.of(), JOG,
                    false, 0, 0, step < 10 ? 1 : 0, 0, 0, vy, 64, h, 0, 0, 1, MASS, GRAVITY, DT);
            vy += (res.forceUp() / MASS - GRAVITY) * DT;
            h += vy * DT;
        }
        assertTrue(h > 0.2 && h < 0.6, "松开升降后应浮在地效能承重的范围内，实际 h=" + h);
        assertEquals(0.0, vy, 1e-6);
        double heavyMass = 170.0;
        for (double clearance : new double[]{0, h, 2, 3, Double.NaN}) {
            var res = HoverDrive.evaluateHover(List.of(cushion), List.of(), JOG,
                    false, 0, 0, 1, 0, 0, 0, 64, clearance, 0, 0, 1, heavyMass, GRAVITY, DT);
            assertTrue(res.forceUp() < heavyMass * GRAVITY);
            if (!(clearance < 2)) assertEquals(0.0, res.forceUp());
        }
    }

    @Test
    void partsWithDifferentGroundEffectHeightsLoseLiftIndependently() {
        var low = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 1000f, 1f, 0f, HoverHorizontalAttr.DEFAULT_HOVER);
        var high = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 350f, 2f, 0f, HoverHorizontalAttr.DEFAULT_HOVER);
        var parts = List.of(low, high);
        var near = HoverDrive.evaluateHover(parts, List.of(), JOG,
                false, 0, 0, 1, 0, 0, 0, 64, 0.5, 0, 0, 1, MASS, GRAVITY, DT);
        assertEquals(1000 * 0.25 + 350 * 0.5625, near.forceUp(), 1e-9);
        var far = HoverDrive.evaluateHover(parts, List.of(), JOG,
                false, 0, 0, 1, 0, 0, 0, 64, 1, 0, 0, 1, MASS, GRAVITY, DT);
        assertEquals(0.0, far.parts().getFirst().forceUp());
        assertEquals(350 * 0.25, far.forceUp(), 1e-9);
    }

    @Test
    void waterSurfaceGatesOnlyGroundEffectPerPartForPhysicsAndPresentation() {
        var land = new HoverDriveAttr(100f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 1200f, 2f, false, 0f, HoverHorizontalAttr.DEFAULT_HOVER);
        var amphibious = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 800f, 2f, true, 0f, HoverHorizontalAttr.DEFAULT_HOVER);
        var parts = List.of(land, amphibious);
        var physical = HoverDrive.evaluateHover(parts, List.of(), JOG,
                false, 0, 0, 1, 0, 0, 0, 64, 1, true, false, 0, 0, 1, MASS, GRAVITY, DT);
        var visual = HoverDrive.estimatePresentation(parts, List.of(), 0, 0, 0, 0, 0, Gait.JOG,
                64, 1, true, false, MASS, GRAVITY, DT);
        for (var result : List.of(physical, visual)) {
            assertEquals(100.0, result.parts().getFirst().forceUp(), 1e-9);
            assertEquals(0.0, result.parts().getFirst().groundEffectRatio());
            assertEquals(0.25, result.parts().getLast().groundEffectRatio());
            assertEquals(300.0, result.forceUp(), 1e-9);
            assertEquals(0.1, result.telemetry().groundEffectRatio(), 1e-9);
        }
    }

    @Test
    void hoverClimbRateScalesWithThrustToWeightAndOverweightSinksSlowly() {
        var rotor = new HoverDriveAttr(1400f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(0f, 0f, 4f, 12f, 20f, Float.NaN, 0.8f, 30f));

        // 轻载 70kg（TWR ≈ 2.04）：爬升稳态速度应接近 6 * sqrt(1 - mg/1400) ≈ 4.28 m/s
        double vy = 0.0;
        for (int i = 0; i < 400; i++) {
            var res = HoverDrive.evaluateHover(List.of(rotor), List.of(), JOG,
                    false, 0, 0, 1.0, 0, 0, vy, 64, 20, 0, 0, 1, MASS, GRAVITY, DT);
            vy += (res.forceUp() / MASS - GRAVITY) * DT;
        }
        double expected = 6.0 * Math.sqrt(1.0 - (MASS * GRAVITY) / 1400.0);
        assertEquals(expected, vy, 0.05);

        // 超重 160kg（mg ≈ 1570 N > 1400 N）：满油门也爬不上去，应缓慢下沉。
        double heavyVy = 0.0;
        var heavyRes = HoverDrive.evaluateHover(List.of(rotor), List.of(), JOG,
                false, 0, 0, 1.0, 0, 0, heavyVy, 64, 20, 0, 0, 1, 160.0, GRAVITY, DT);
        assertEquals(1400.0, heavyRes.forceUp(), 1e-6);
        assertTrue(heavyRes.forceUp() < 160.0 * GRAVITY);
    }

    @Test
    void tiltedRotorGeneratesHorizontalForceBoundedByThrustBallAndConeAndTracksTilt() {
        var rotor = new HoverDriveAttr(1200f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(0f, 0f, 4f, 14f, 24f, Float.NaN, 0.8f, 30f));

        // 轻载悬停（mg = 686.7 N）同时向前加速：可偏转水平推力上限为 min(sqrt(1200²-686.7²), 686.7*tan30°) ≈ 396.5 N
        var lightRes = HoverDrive.evaluateHover(List.of(rotor), List.of(), JOG,
                true, 1, 0, 0, 0, 0, 0, 64, 20, 0, 0, 1, MASS, GRAVITY, DT);
        double expectedConeCap = (MASS * GRAVITY) * Math.tan(Math.toRadians(30));
        assertEquals(expectedConeCap, lightRes.forceFwd(), 1e-3);
        assertTrue(lightRes.parts().getFirst().nextTiltPitchDeg() < 0.0, "向前加速应前倾（pitch < 0）");

        // 重载 118 kg（mg ≈ 1157.6 N）：推力球剩余仅 sqrt(1200² - 1157.6²) ≈ 316 N < 倾角锥上限，水平加速变弱。
        double heavyMass = 118.0;
        var heavyRes = HoverDrive.evaluateHover(List.of(rotor), List.of(), JOG,
                true, 1, 0, 0, 0, 0, 0, 64, 20, 0, 0, 1, heavyMass, GRAVITY, DT);
        double expectedBallCap = Math.sqrt(1200.0 * 1200.0 - Math.pow(heavyMass * GRAVITY, 2));
        assertEquals(expectedBallCap, heavyRes.forceFwd(), 1e-2);
        assertTrue(heavyRes.forceFwd() < lightRes.forceFwd());
    }

    @Test
    void tiltedGroundEffectReducesVerticalLiftCapForTiltingPartOnly() {
        var uprightSkirt = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 600f, 1.5f, true, 0f,
                new HoverHorizontalAttr(0f, 0f, 3f, 10f, 18f, Float.NaN, 0.3f, 0f));
        var tiltingNozzle = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 600f, 1.5f, true, 0f,
                new HoverHorizontalAttr(0f, 0f, 3f, 10f, 18f, Float.NaN, 0.3f, 30f));

        var states = List.of(new HoverDrive.PartState(-30, 0), new HoverDrive.PartState(-30, 0));
        var res = HoverDrive.evaluateHover(List.of(uprightSkirt, tiltingNozzle), states, JOG,
                false, 0, 0, 1, 0, 0, 0, 64, 0.5, 0, 0, 1, MASS, GRAVITY, DT);
        assertEquals(4.0 / 9.0, res.parts().get(0).groundEffectRatio(), 1e-6);
        assertEquals(HoverDrive.groundEffectEnvelope(0.5 / Math.cos(Math.toRadians(30)), 1.5),
                res.parts().get(1).groundEffectRatio(), 1e-6);
        assertTrue(res.parts().get(1).groundEffectRatio() < res.parts().get(0).groundEffectRatio());
    }

    @Test
    void hoverCeilingAttenuatesLiftSmoothlyForBothAltitudeAndAgl() {
        assertEquals(1.0, HoverDrive.ceilingFactor(100, 180, HoverDriveAttr.CeilingMode.ALTITUDE), 1e-9);
        assertEquals(0.5, HoverDrive.ceilingFactor(172, 180, HoverDriveAttr.CeilingMode.ALTITUDE), 1e-6);
        assertEquals(0.0, HoverDrive.ceilingFactor(180, 180, HoverDriveAttr.CeilingMode.ALTITUDE), 1e-9);

        assertEquals(1.0, HoverDrive.ceilingFactor(4.0, 6.0, HoverDriveAttr.CeilingMode.AGL), 1e-9);
        assertTrue(HoverDrive.ceilingFactor(5.2, 6.0, HoverDriveAttr.CeilingMode.AGL) > 0.0
                && HoverDrive.ceilingFactor(5.2, 6.0, HoverDriveAttr.CeilingMode.AGL) < 1.0);
        assertEquals(0.0, HoverDrive.ceilingFactor(6.0, 6.0, HoverDriveAttr.CeilingMode.AGL), 1e-9);
        assertEquals(0.0, HoverDrive.ceilingFactor(Double.NaN, 6.0, HoverDriveAttr.CeilingMode.AGL), 1e-9);
    }

    @Test
    void hoverIgeBoostsLiftNearGroundAndFadesAtAltitude() {
        var heli = new HoverDriveAttr(900f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 300f, 2.5f, 0f,
                new HoverHorizontalAttr(0f, 0f, 4f, 12f, 20f, Float.NaN, 0.8f, 25f));
        // 100 kg（981 N）：高空无地效时 900 N 托不住；离地 0.4 m 时 IGE 补足升力可悬停。
        var oge = HoverDrive.evaluateHover(List.of(heli), List.of(), JOG,
                false, 0, 0, 0, 0, 0, 0, 64, 20, 0, 0, 1, 100.0, GRAVITY, DT);
        var ige = HoverDrive.evaluateHover(List.of(heli), List.of(), JOG,
                false, 0, 0, 0, 0, 0, 0, 64, 0.4, 0, 0, 1, 100.0, GRAVITY, DT);
        assertEquals(900.0, oge.forceUp(), 1e-6);
        assertEquals(981.0, ige.forceUp(), 1e-3);
        assertTrue(ige.parts().getFirst().groundEffectRatio() > 0.5);
    }

    @Test
    void presentationEstimationProducesDistinctPerPartTiltAndThrustWithZeroInput() {
        var uprightLift = new HoverDriveAttr(700f, 0f, 6f, 6f,
                Float.POSITIVE_INFINITY, HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(0f, 0f, 4f, 10f, 14f, Float.NaN, 0.8f, 0f));
        var tiltingRotor = new HoverDriveAttr(700f, 0f, 6f, 6f,
                Float.POSITIVE_INFINITY, HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 0f,
                new HoverHorizontalAttr(0f, 0f, 4f, 14f, 24f, Float.NaN, 0.8f, 30f));

        var est = HoverDrive.estimatePresentation(
                List.of(uprightLift, tiltingRotor), List.of(),
                4.0, 0.0, 0.0, 6.0, 0.0, Gait.JOG, 64.0, 10.0, false, MASS, GRAVITY, 0.05);
        assertEquals(0.0, est.parts().get(0).nextTiltPitchDeg(), 1e-6);
        assertTrue(est.parts().get(1).nextTiltPitchDeg() < -1.0, "可偏转部件应随前向加速度前倾");
        assertTrue(est.telemetry().thrustRatio() > 0.3 && est.telemetry().thrustRatio() <= 1.0);
    }

    @Test
    void hoverUnderwaterEfficiencyScalesForcesOnlyWithoutChangingTargetSpeed() {
        var airOnly = new HoverDriveAttr(1000f, 300f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 200f, 2.5f, 0f,
                new HoverHorizontalAttr(400f, 100f, 4f, 10f, 20f, 300f, 0.5f, 20f));
        var amphibious = new HoverDriveAttr(1000f, 300f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 200f, 2.5f, 0.4f,
                new HoverHorizontalAttr(400f, 100f, 4f, 10f, 20f, 300f, 0.5f, 0f));

        // 常规空气推进器（underwater_efficiency = 0）在水下不产生任何升力、水平推力或反拖。
        var dryRes = HoverDrive.evaluateHover(List.of(airOnly), List.of(), JOG,
                true, 1, 0, 1.0, 15, 0, 0, 64, 0.5, false, true, 0, 0, 1, MASS, GRAVITY, DT);
        assertEquals(0.0, dryRes.forceUp(), 1e-9);
        assertEquals(0.0, dryRes.forceFwd(), 1e-9);
        assertEquals(0.0, dryRes.parts().getFirst().thrustRatio(), 1e-9);

        // 两栖推进器（underwater_efficiency = 0.4）只折减推力与地效上限，目标速度保持 10 m/s（v=5 m/s 时出力为 75% 的折减上限）。
        var airRef = HoverDrive.evaluateHover(List.of(amphibious), List.of(), JOG,
                true, 1, 0, 1.0, 5, 0, 0, 64, 1.0, false, false, 0, 0, 1, MASS, GRAVITY, DT);
        var waterRes = HoverDrive.evaluateHover(List.of(amphibious), List.of(), JOG,
                true, 1, 0, 1.0, 5, 0, 0, 64, 1.0, false, true, 0, 0, 1, MASS, GRAVITY, DT);
        assertEquals(airRef.forceUp() * 0.4, waterRes.forceUp(), 1e-4);
        assertEquals(airRef.forceFwd() * 0.4, waterRes.forceFwd(), 1e-4);
    }

    @Test
    void underwaterGroundEffectIgnoresWaterSurfaceAndUsesSolidSeabedByEfficiency() {
        var airCushion = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 1000f, 2f, true, 0f,
                new HoverHorizontalAttr(400f, 0f, 3f, 10f, 18f, 300f, 0.3f, 10f));
        var hydro = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 1000f, 2f, true, 0.5f,
                new HoverHorizontalAttr(400f, 0f, 3f, 10f, 18f, 300f, 0.3f, 0f));

        // 常规气垫水下完全失效。
        var airInWater = HoverDrive.evaluateHover(List.of(airCushion), List.of(), JOG,
                true, 1, 0, 1, 0, 0, 0, 64, 0.4, false, true, 0, 0, 1, MASS, GRAVITY, DT);
        assertEquals(0.0, airInWater.forceUp(), 1e-9);
        assertEquals(0.0, airInWater.forceFwd(), 1e-9);

        // 水下贴底机构：即使误传水面（onWater=true）也不把水面当支撑；面对水底实体（onWater=false）按 0.5 效率工作。
        var hydroOnWaterSurface = HoverDrive.evaluateHover(List.of(hydro), List.of(), JOG,
                false, 0, 0, 1, 0, 0, 0, 64, 0.4, true, true, 0, 0, 1, MASS, GRAVITY, DT);
        assertEquals(0.0, hydroOnWaterSurface.forceUp(), 1e-9);

        var hydroOnSeabed = HoverDrive.evaluateHover(List.of(hydro), List.of(), JOG,
                true, 1, 0, 1, 0, 0, 0, 64, 0.6, false, true, 0, 0, 1, MASS, GRAVITY, DT);
        assertEquals(0.49, hydroOnSeabed.parts().getFirst().groundEffectRatio(), 1e-6);
        assertEquals(245.0, hydroOnSeabed.forceUp(), 1e-6);
        assertEquals(200.0, hydroOnSeabed.forceFwd(), 1e-6, "独立水平推力 400N×0.5=200N");
    }
}
