package io.github.sweetzonzi.arms_core.common.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WalkHeightPlanTest {
    private final WalkHeightPlan plan = new WalkHeightPlan();

    @Test
    void startsOnlyWhenTimeToClimbRunsOut() {
        plan.reset();
        plan.at(.1f).clip(1.9f, 2.4f);
        assertEquals(1.7f, plan.project(1.5f, 1.5f, 2, 0, 0, 10), 1e-5);
        assertTrue(plan.feasible);
        plan.at(0).clip(.8f, 1.65f);
        assertEquals(1.5f, plan.project(1.5f, 1.5f, 2, 0, 0, 10));
        assertFalse(plan.feasible);
        plan.reset();
        assertEquals(1.5f, plan.project(1.5f, 1.5f, 2, 0, 0, 10));
        assertTrue(plan.feasible);
    }

    @Test
    void worldHeightUsesAnkleAndDoesNotTurnNegativeRadicandIntoAContact() {
        var leg = new FootGaitCoordinator.FootInput();
        leg.rootY = 22;
        leg.hipY = 21.8;
        leg.chainLength = 3;
        leg.tipAboveSole = .1f;
        leg.proximalReach = 1;
        leg.ankleX = .6f;
        leg.ankleY = .2f;
        var b = new WalkHeightPlan.Bands();
        assertTrue(b.all().reach(leg, 0, 0, 20, 0));
        assertEquals(21.3f, b.nearest(23, 23), 1e-5);
        assertFalse(b.all().reach(leg, .5, 0, 20, 0));
        assertTrue(b.all().reach(leg, .5, 0, 20, (float) Math.PI));
    }

    @Test
    void droppingIsLimitedByGravityAndExistingMomentum() {
        plan.reset();
        plan.at(.2f).clip(0, 1);
        assertEquals(1.2, plan.project(2, 2, 0, 0, 0, 10), 1e-5);
        assertEquals(1, plan.project(2, 2, 0, 0, 2, 10), 1e-5);
        assertEquals(1.4, plan.project(2, 2, 0, 0, -1, 10), 1e-5);
    }

    @Test
    void approachCannotCrossAForbiddenHeightEvenWithEnoughTime() {
        plan.reset();
        plan.at(1).clip(3, 4);
        plan.approach(1).exclude(1, 2);
        plan.at(0).clip(.1f, .9f);
        assertEquals(.5f, plan.project(.5f, .5f, 10, 10, 0, 0));
        assertFalse(plan.feasible);
    }

    private static void mask(WalkHeightPlan.Bands bands, int mask) {
        bands.clip(0, 3);
        for (int i = 0; i < 4; i++) {
            if ((mask & (1 << i)) == 0) bands.exclude(i - 1f, i + 1f);
            else bands.exclude(i, i + 1f);
        }
    }

    @Test
    void inversePropagationMatchesExhaustiveThreeEventPaths() {
        for (int a = 0; a < 16; a++) for (int b = 0; b < 16; b++) for (int c = 0; c < 16; c++) {
            plan.reset();
            mask(plan.at(2), c);
            mask(plan.at(0), a);
            mask(plan.at(1), b);
            for (int up = 0; up < 3; up++) for (int down = 0; down < 3; down++) {
                int starts = 0;
                for (int i = 0; i <= 3; i++) if ((a & 1 << i) != 0) {
                    for (int j = Math.max(0, i-down); j <= Math.min(3, i+up); j++) if ((b & 1 << j) != 0) {
                        for (int k = Math.max(0, j-down); k <= Math.min(3, j+up); k++) {
                            if ((c & 1 << k) != 0) starts |= 1 << i;
                        }
                    }
                }
                for (int i = 0; i <= 3; i++) {
                    float y = plan.project(i, i, up, down, 0, 0);
                    assertEquals((starts & 1 << i) != 0, plan.feasible && y == i);
                }
            }
        }
    }
}
