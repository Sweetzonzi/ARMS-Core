package io.github.sweetzonzi.arms_core.util.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link ContactBudget} 的数值判据：动量限幅制动、保持速度门上界与执行裁剪。
 *
 * @author Sweetzonzi
 */
class ContactBudgetTest {

    private static final double MASS = 70.0;
    private static final double GRAVITY = 9.81;
    private static final double DT = 0.01;

    @Test
    void brakeRequestIsMomentumLimitedNearZero() {
        // 6 m/s 时 m·v/dt = 42000 N 远超 600 N，取能力上限
        assertEquals(600.0, ContactBudget.brakeForce(6.0, 600.0, MASS, DT), 1e-9);
        // 0.05 m/s 时 m·v/dt = 350 N，取动量项
        assertEquals(350.0, ContactBudget.brakeForce(0.05, 600.0, MASS, DT), 1e-9);
        assertEquals(350.0, ContactBudget.brakeForce(-0.05, 600.0, MASS, DT), 1e-9);
        assertEquals(0.0, ContactBudget.brakeForce(0.0, 600.0, MASS, DT), 1e-9);
    }

    @Test
    void holdSpeedBoundIsTheSmallerOfActuatorAndAdhesion() {
        // B·dt/m = 0.085714…，μ·g·dt = 0.0981
        assertEquals(0.08571428571428572,
                ContactBudget.holdSpeedBound(600.0, MASS, DT, 1.0, GRAVITY), 1e-12);
        // 300 N 时主动项 0.042857 更小
        assertEquals(0.04285714285714286,
                ContactBudget.holdSpeedBound(300.0, MASS, DT, 1.0, GRAVITY), 1e-12);
        // 低附着时 μ·g·dt 更小
        assertEquals(0.00981,
                ContactBudget.holdSpeedBound(600.0, MASS, DT, 0.1, GRAVITY), 1e-12);
    }

    @Test
    void executionIsClampedByBothCapabilityAndAdhesion() {
        // 两个上限都不触发的正常区间：6.867 N·s 一步对应 686.7 N，够 600 N
        assertEquals(600.0, ContactBudget.executeForce(600.0, 700.0, 6.867, DT), 1e-9);
        // 能力上限 700 N 先到：7 N·s 小于 7.5 N·s 的附着额度
        assertEquals(700.0, ContactBudget.executeForce(800.0, 700.0, 7.5, DT), 1e-9);
        // 附着上限 686.7 N 先到：6.867 N·s 小于 10 N·s 的能力额度
        assertEquals(686.7, ContactBudget.executeForce(800.0, 1000.0, 6.867, DT), 1e-6);
        // 低附着甲板：3 N·s 一步只能兑现 300 N，且正负对称
        assertEquals(300.0, ContactBudget.executeForce(600.0, 1000.0, 3.0, DT), 1e-9);
        assertEquals(-300.0, ContactBudget.executeForce(-600.0, 1000.0, 3.0, DT), 1e-9);
    }
}