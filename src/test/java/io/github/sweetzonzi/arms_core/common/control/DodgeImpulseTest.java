package io.github.sweetzonzi.arms_core.common.control;

import org.junit.jupiter.api.Test;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class DodgeImpulseTest {
    private static final WorldDirection FORWARD = new WorldDirection(1, 0);

    @Test void projectionPreservesTheAvailableBudget() {
        var solver = new DodgeImpulse(2);
        solver.begin(FORWARD, 0, 400);
        solver.add(1, 0, 1000);
        assertTrue(solver.solve());
        assertEquals(800, 1000 * solver.ux * solver.ux, 1e-6);
        assertEquals(0, 400 + 1000 * solver.ux * solver.uz, 1e-6);
        solver.begin(FORWARD, 0, 640);
        solver.add(1, 0, 1000);
        assertTrue(solver.solve());
        assertEquals(140, 640 + 1000 * solver.ux * solver.uz, 1e-6);
        solver.begin(FORWARD, 0, 640);
        solver.add(1, 0, 1000);
        solver.add(0, -1, 400);
        assertTrue(solver.solve());
        double budget = 1000 * solver.ux - 400 * solver.uz;
        assertEquals(0, 640 + budget * solver.uz, 1e-6);
        assertEquals(10.13, budget * solver.ux / 80, .01);
    }

    @Test void coneIncludesTangenciesAndRejectsAnEmptyImpulse() {
        var solver = new DodgeImpulse(4);
        solver.begin(FORWARD, -1200, 0);
        solver.add(.5, 0, 100);
        solver.add(.5, Math.sqrt(.75), 200);
        solver.add(.5, -Math.sqrt(.75), 200);
        solver.add(-1, 0, 500);
        assertTrue(solver.solve());
        assertTrue(solver.selected(.5, 0));
        assertFalse(solver.selected(-1, 0));
        assertEquals(1, solver.ux, 1e-10);
        solver.begin(FORWARD, 15, 0);
        solver.add(.49, 0, 400);
        solver.add(-1, 0, 500);
        assertFalse(solver.solve());
    }

    @Test void analyticSolutionMatchesOrBeatsDenseAngularScan() {
        var random = new Random(342);
        var solver = new DodgeImpulse(9);
        for (int sample = 0; sample < 128; sample++) {
            double px = random.nextDouble(-1200, 850);
            double pz = random.nextDouble(-1000, 1000);
            solver.begin(FORWARD, px, pz);
            double[] x = new double[9], z = new double[9], impulse = new double[9];
            for (int j = 0; j < x.length; j++) {
                double angle = random.nextDouble(-Math.PI, Math.PI);
                double horizontal = random.nextDouble(.3, 1);
                x[j] = Math.cos(angle) * horizontal;
                z[j] = Math.sin(angle) * horizontal;
                impulse[j] = random.nextDouble(5, 400);
                solver.add(x[j], z[j], impulse[j]);
            }
            solver.solve();
            double error = Double.POSITIVE_INFINITY, forward = Double.NEGATIVE_INFINITY;
            for (int i = -1; i <= 9000; i++) {
                double angle = Math.copySign(Math.PI * i / 18000, -pz);
                double a = i == -1 ? solver.ux : Math.cos(angle);
                double b = i == -1 ? solver.uz : Math.sin(angle);
                double projection = 0;
                for (int j = 0; j < x.length; j++) {
                    double dot = a * x[j] + b * z[j];
                    if (dot >= .5 - 1e-12) projection += impulse[j] * dot;
                }
                double result = px + a * projection;
                double distance = Math.hypot(Math.min(result, 0), pz + b * projection);
                if (i == -1) { error = distance; forward = result; }
                else if (distance < error - 1e-6 || distance < 1e-7 && result > forward + 1e-6)
                    fail("样本 " + sample + " 解析 " + error + "/" + forward + " 采样 " + distance + "/" + result);
            }
        }
    }
}
