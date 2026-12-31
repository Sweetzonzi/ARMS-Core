package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.machine_max.common.control.WrenchAllocator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThrusterDriveTest {
    @Test
    void descentDoesNotForceADiveAndTracksTheRequestedSpeedWithinAvailableLift() {
        double mass = 80, gravity = 9.81, dt = .01;
        assertEquals(0, ThrusterDrive.descentLift(-1, 4, mass, gravity, dt));
        assertEquals(mass * gravity, ThrusterDrive.descentLift(-4, 4, mass, gravity, dt), 1e-8);
        for (double target : new double[]{2.5, 4}) {
            double falling = -15, weak = falling;
            for (int i = 0; i < 300; i++) {
                double lift = ThrusterDrive.descentLift(falling, target, mass, gravity, dt);
                falling += (Math.min(lift, 2 * mass * gravity) / mass - gravity) * dt;
                assertTrue(falling <= -target + 1e-8);
                double limited = ThrusterDrive.descentLift(weak, target, mass, gravity, dt);
                weak += (Math.min(limited, .8 * mass * gravity) / mass - gravity) * dt;
            }
            assertEquals(-target, falling, 1e-4);
            assertTrue(weak < -15);
        }
    }

    /** 纯计算验证两侧对称、同向饱和和弱侧预算，适用于力和力矩。 */
    @Test
    void assistOnlySuppliesTheWeakerDirectionWithinItsBudget() {
        for (int sign : new int[]{1, -1}) {
            assertEquals(35 * sign, ThrusterDrive.balanced(35 * sign, 80 * sign, 0));
            assertEquals(35 * sign, ThrusterDrive.balanced(35 * sign, 80 * sign, 60 * sign));
            assertEquals(65 * sign, ThrusterDrive.balanced(35 * sign, 80 * sign, -60 * sign));
            assertEquals(50 * sign, ThrusterDrive.balanced(35 * sign, 50 * sign, -60 * sign));
        }
    }

    /** 纯计算验证非请求轴、过量和反向偏载只保留有用分量。 */
    @Test
    void unwantedImpulseIsNeutralizedWithoutCreatingATurn() {
        assertEquals(0, ThrusterDrive.balanced(120, 0, -80));
        assertEquals(0, ThrusterDrive.balanced(-120, 30, 0));
        assertEquals(12, ThrusterDrive.balanced(40, 12, 0));
    }

    /** 对称翻转安装和需求，两侧都从保留参考油门的常规能力逐渐过渡到极限。 */
    @Test
    void correctionFollowsRemainingSideMomentumInEitherDirection() {
        for (int sign : new int[]{1, -1}) {
            var allocator = new WrenchAllocator.Workspace(2)
                    .wrench(0, 200 * sign, 0, 0, 0, 0, 0).limits(0, 0, .5)
                    .wrench(1, -100 * sign, 0, 300, 0, 0, 0).limits(1, 0, .8).preferred(1, .4);
            var problem = allocator.problem();
            // 极限能力 100 N，常规能力 60 N。剩余冲量相同，改变步长不影响两者的插值。
            for (double dt : new double[]{.01, .02}) {
                double demand = sign * 15 / dt;
                allocator.target(demand, 0, 0, 0, 30, 0);
                assertEquals(sign * 80, ThrusterDrive.limitSideDemand(problem, demand, dt), 1e-9);
                assertEquals(sign * 80, problem.target()[0], 1e-9);
                assertEquals(30, problem.target()[4]);
                assertEquals(.4, problem.preferredControls()[1]);
                assertEquals(.5, problem.upperBounds()[0]);
            }
            allocator.target(20 * sign, 0, 0, 0, 0, 0);
            assertEquals(20 * sign, ThrusterDrive.limitSideDemand(problem, 20 * sign, .01));
            assertEquals(20 * sign, problem.target()[0]);
            allocator.target(3000 * sign, 0, 0, 0, 0, 0);
            assertEquals(100 * sign, ThrusterDrive.limitSideDemand(problem, 3000 * sign, .01), 1e-9);
            assertEquals(100 * sign, problem.target()[0], 1e-9);
        }
    }

    /** 关闭的列即使保留参考量也不贡献能力。常规能力耗尽时允许逐渐收小抵消侧推的主推。 */
    @Test
    void correctionTracksAvailableJetsAndHandlesZeroAuthority() {
        var allocator = new WrenchAllocator.Workspace(2)
                .wrench(0, 100, 0, 0, 0, 0, 0).limits(0, 0, 1)
                .wrench(1, -200, 0, 400, 0, 0, 0).limits(1, 0, 1).preferred(1, .8);
        var problem = allocator.problem();
        allocator.target(1500, 0, 0, 0, 0, 0);
        assertEquals(50, ThrusterDrive.limitSideDemand(problem, 1500, .01), 1e-9);
        allocator.disable(1).target(1500, 0, 0, 0, 0, 0);
        assertEquals(100, ThrusterDrive.limitSideDemand(problem, 1500, .01));
        allocator.disable(0).limits(1, 0, 1).target(1500, 0, 0, 0, 0, 0);
        assertEquals(0, ThrusterDrive.limitSideDemand(problem, 1500, .01));
        assertEquals(0, problem.target()[0]);
    }

    /** 固定燃烧只扣一次。辅助的净目标不能放大侧滑，也不能让固定段把速度推过零。 */
    @Test
    void fixedBurnAndAdjustableCorrectionShareTheNetLimit() {
        var allocator = new WrenchAllocator.Workspace(2)
                .wrench(0, 100, 0, 0, 0, 0, 0).limits(0, 0, 1)
                .wrench(1, -100, 0, 0, 0, 0, 0).limits(1, 0, 1).preferred(1, .4);
        var problem = allocator.problem();
        allocator.target(1800, 0, 0, 0, 0, 0).subtractKnown(300, 0, 0, 0, 0, 0);
        assertEquals(380, ThrusterDrive.limitSideDemand(problem, 1800, .01), 1e-9);
        assertEquals(80, problem.target()[0], 1e-9);
        allocator.target(20, 0, 0, 0, 0, 0).subtractKnown(150, 0, 0, 0, 0, 0);
        assertEquals(20, ThrusterDrive.limitSideDemand(problem, 20, .01));
        assertEquals(-100, problem.target()[0]);
        allocator.target(20, 0, 0, 0, 0, 0).subtractKnown(-150, 0, 0, 0, 0, 0);
        assertEquals(0, ThrusterDrive.limitSideDemand(problem, 20, .01));
        allocator.target(20, 0, 0, 0, 0, 0).subtractKnown(20, 0, 0, 0, 0, 0);
        assertEquals(20, ThrusterDrive.limitSideDemand(problem, 20, .01));
        assertEquals(0, problem.target()[0]);
    }
}
