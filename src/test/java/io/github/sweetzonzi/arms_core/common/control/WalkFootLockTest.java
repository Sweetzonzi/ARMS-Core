package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalkFootLockTest {
    private static final WalkCycle.Foot FOOT = new WalkCycle.Foot(
            "right_hip", new Stance(0.50f, 0.90f, 1.5f), List.of(new WalkCycle.Sample(0, -0.6f, 0)));
    private static final WalkCycle CYCLE = new WalkCycle(1f, 1.5f, List.of(FOOT));
    private static final WalkCycle OTHER_CYCLE = new WalkCycle(0.67f, 4.5f, List.of(FOOT));
    private static final float CHAIN_LENGTH = 0.70f;

    @Test
    void locksWorldPointDuringStanceAndReleasesForSwing() {
        var lock = new WalkFootLock();
        WalkFootLock.SurfaceSampler flat = (x, z) -> 10.0f;

        assertFalse(lock.update(CYCLE, FOOT, 0.20f, 0f, 0, 10.01, 0, 0, 10.6, 0, CHAIN_LENGTH, 0f, 10.0f, flat));
        assertFalse(lock.hasAnchor());

        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, 1.2, 10.02, 2.5, 1.2, 10.6, 2.3, CHAIN_LENGTH, 0f, 10.0f, flat));
        assertTrue(lock.isLocked());
        assertEquals(1.2, lock.lockX(), 1e-9);
        assertEquals(10.0, lock.lockGroundY(), 1e-6);
        assertEquals(2.5, lock.lockZ(), 1e-9);

        // 根与动画前移时，世界锁点保持不变。
        assertTrue(lock.update(CYCLE, FOOT, 0.70f, 0f, 1.25, 10.0, 2.62, 1.2, 10.6, 2.55, CHAIN_LENGTH, 0f, 10.0f, flat));
        assertEquals(1.2, lock.lockX(), 1e-9);
        assertEquals(2.5, lock.lockZ(), 1e-9);

        // 接近尾段释放阈值时平滑解锁，并保留锚点供淡出插值。
        assertFalse(lock.update(CYCLE, FOOT, 0.89f, 0f, 1.2, 10.0, 2.65, 1.2, 10.6, 2.65, CHAIN_LENGTH, 0f, 10.0f, flat));
        assertFalse(lock.isLocked());
        assertTrue(lock.hasAnchor());

        // 同一次支撑期内不会因仍在候选段而重新锁定。
        assertFalse(lock.update(CYCLE, FOOT, 0.895f, 0f, 1.2, 10.0, 2.65, 1.2, 10.6, 2.65, CHAIN_LENGTH, 0f, 10.0f, flat));
        lock.clearAnchor();
        assertFalse(lock.hasAnchor());

        // 进入摆动期后再回到下一次支撑期可重新锁定。
        assertFalse(lock.update(CYCLE, FOOT, 0.10f, 0f, 1.2, 10.1, 3.0, 1.2, 10.6, 3.0, CHAIN_LENGTH, 0f, 10.0f, flat));
        assertTrue(lock.update(CYCLE, FOOT, 0.52f, 0f, 1.2, 10.01, 3.5, 1.2, 10.6, 3.35, CHAIN_LENGTH, 0f, 10.0f, flat));
        assertEquals(3.5, lock.lockZ(), 1e-9);
    }

    @Test
    void accountsForTiltedSoleLiftSoTipDoesNotOverreachGround() {
        var lock = new WalkFootLock();
        WalkFootLock.SurfaceSampler flat = (x, z) -> 10.0f;

        // 脚掌倾斜导致末端中心高出最低角点 0.02 m，地面在 10.0、髋在 10.70（直接压到 10.0 会超 0.70 链长）。
        // 计入 tipAboveSole = 0.02 后，末端目标在 10.02（距髋 0.68 < 0.999 * 0.70），可平稳锁定。
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, 0, 10.02, 0, 0, 10.70, 0, CHAIN_LENGTH, 0.02f, 10.0f, flat));
        assertEquals(10.0, lock.lockGroundY(), 1e-6);
    }

    @Test
    void respectsSprintClearanceGatesAndSuppressesBounceRelock() {
        var lock = new WalkFootLock();
        WalkFootLock.SurfaceSampler flat = (x, z) -> 0.0f;

        // 冲刺候选起点离地 8.5 cm > TOUCH_CLEARANCE，不硬锁。
        assertFalse(lock.update(CYCLE, FOOT, 0.50f, 0f, 0, 0.085, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0.0f, flat));
        // 下落到 4 cm 时触发锁定。
        assertTrue(lock.update(CYCLE, FOOT, 0.58f, 0f, 0, 0.04, 0.1, 0, 0.6, 0.05, CHAIN_LENGTH, 0f, 0.0f, flat));
        // 冲刺末段脚抬离地面 11 cm > LIFT_CLEARANCE，提前解锁。
        assertFalse(lock.update(CYCLE, FOOT, 0.78f, 0f, 0, 0.11, 0.15, 0, 0.6, 0.25, CHAIN_LENGTH, 0f, 0.0f, flat));
        // 同一次支撑期内即使短暂压低回 2 cm 也不重锁，防止抽搐。
        assertFalse(lock.update(CYCLE, FOOT, 0.80f, 0f, 0, 0.02, 0.15, 0, 0.6, 0.26, CHAIN_LENGTH, 0f, 0.0f, flat));
    }

    @Test
    void handlesUphillAndDownhillSlopes() {
        var lock = new WalkFootLock();
        // 下坡：脚下地面比中央参考面低 0.12 m，动画贴近参考面且腿够得着时应锁到低处坡面。
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, 0, 10.02, 0.2, 0, 10.50, 0.1, CHAIN_LENGTH, 0f, 10.0f,
                (x, z) -> 9.88f));
        assertEquals(9.88, lock.lockGroundY(), 1e-6);

        lock.clear();
        // 上坡：脚下地面比中央参考面高 0.12 m，动画虽高于参考面 0.10 m 但已穿入上坡面，应立即锁定。
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, 0, 10.10, 0.2, 0, 10.60, 0.1, CHAIN_LENGTH, 0f, 10.0f,
                (x, z) -> 10.12f));
        assertEquals(10.12, lock.lockGroundY(), 1e-6);
    }

    @Test
    void releasesOnOverreachDriftTurnSurfaceJumpAndClipChange() {
        var lock = new WalkFootLock();
        WalkFootLock.SurfaceSampler flat = (x, z) -> 0.0f;

        // 接近直腿落地应正常锁定，达到物理行程极限（>= 0.999 L）时超行程释放
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, 0, 0.01, 0, 0, 0.69, 0, CHAIN_LENGTH, 0f, 0f, flat));
        assertFalse(lock.update(CYCLE, FOOT, 0.60f, 0f, 0, 0.01, 0, 0, 0.6, 0.45, CHAIN_LENGTH, 0f, 0f, flat));

        // 水平偏离动画过大释放
        lock.clear();
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, 0, 0.01, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0f, flat));
        assertFalse(lock.update(CYCLE, FOOT, 0.60f, 0f, 0.35, 0.01, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0f, flat));

        // 急转弯跨 ±π 释放
        lock.clear();
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 2.8f, 0, 0.01, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0f, flat));
        assertTrue(lock.update(CYCLE, FOOT, 0.60f, -2.9f, 0, 0.01, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0f, flat));
        assertFalse(lock.update(CYCLE, FOOT, 0.65f, -2.0f, 0, 0.01, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0f, flat));

        // 锁点地面突变释放
        lock.clear();
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, 0, 0.01, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0f, flat));
        assertFalse(lock.update(CYCLE, FOOT, 0.60f, 0f, 0, 0.01, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0f, (x, z) -> -0.2f));

        // 切换片段后解锁并在新片段有效支撑期重新锁定
        lock.clear();
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, 0, 0.01, 0, 0, 0.6, 0, CHAIN_LENGTH, 0f, 0f, flat));
        assertTrue(lock.update(OTHER_CYCLE, FOOT, 0.55f, 0f, 0.1, 0.01, 0.2, 0.1, 0.6, 0.2, CHAIN_LENGTH, 0f, 0f, flat));
        assertEquals(0.1, lock.lockX(), 1e-9);
        assertEquals(0.2, lock.lockZ(), 1e-9);
    }

    @Test
    void preservesDoublePrecisionAtLargeWorldCoordinates() {
        var lock = new WalkFootLock();
        double base = 1.0e7;
        assertTrue(lock.update(CYCLE, FOOT, 0.55f, 0f, base + 0.1234, 64.01, -base + 0.5678,
                base, 64.6, -base + 0.5, CHAIN_LENGTH, 0f, 64.0f, (x, z) -> 64.0f));
        assertEquals(0.1234, lock.lockX() - base, 1e-6);
        assertEquals(0.5678, lock.lockZ() + base, 1e-6);
    }
}
