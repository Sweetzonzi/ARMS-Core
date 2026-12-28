package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 控制器朝向与「移动意图 → 世界方向」变换的判据。
 * <p>
 * 覆盖两条契约：
 * <ol>
 *   <li>{@link MechaCharacter#setBodyYaw} 是朝向的绝对权威 —— 写入即等于该角（并归一化到
 *       [−π, π)），不累积；</li>
 *   <li>{@link MechaCharacter#setMoveIntent} 是唯一一处「意图 → 世界」变换 —— 前进沿当前朝向，
 *       左移是朝向的左侧，且朝向只被计入一次。</li>
 * </ol>
 * 全部断言不步进物理（不调 {@code prePhysicsTick}），因此不需要地形与 native 射线检测；
 * 构造函数仍需 jme3 native 可加载（NeoForge unitTest 运行时提供），与
 * {@code MechaControlTest} 同前提。带物理步的朝向判据见
 * {@code MechaCharacterStepTest#walkDirectionFollowsFacing}。
 *
 * @author Sweetzonzi
 */
class MechaCharacterFacingTest {

    private MechaCharacter kcc;

    @BeforeEach
    void setUp() {
        PhysicsSpace space = new PhysicsSpace(
                new Vector3f(-50f, -50f, -50f), new Vector3f(50f, 50f, 50f));
        kcc = new MechaCharacter(MechaBodyPreset.newBodyShape(), space);
    }

    // ═══════════════════════════════════════════════
    // 朝向权威
    // ═══════════════════════════════════════════════

    /** 写入的视野偏航覆盖而非累积，并归一化到 [−π, π)。 */
    @Test
    void bodyYawOverwritesAndWrapsToPmPi() {
        kcc.setBodyYaw(90f);
        assertEquals((float) Math.toRadians(90f), kcc.getCurrentYaw(), 1.0e-5f);

        // 再写一次是覆盖而不是叠加
        kcc.setBodyYaw(0f);
        assertEquals(0f, kcc.getCurrentYaw(), 1.0e-6f);

        kcc.setBodyYaw(370f);
        assertEquals((float) Math.toRadians(10f), kcc.getCurrentYaw(), 1.0e-5f);
        kcc.setBodyYaw(-370f);
        assertEquals((float) Math.toRadians(-10f), kcc.getCurrentYaw(), 1.0e-5f);
        // 180° 与 540° 均归一到 −π
        kcc.setBodyYaw(180f);
        assertEquals((float) -Math.PI, kcc.getCurrentYaw(), 1.0e-5f);
        kcc.setBodyYaw(540f);
        assertEquals((float) -Math.PI, kcc.getCurrentYaw(), 1.0e-5f);
    }

    // ═══════════════════════════════════════════════
    // 意图 → 世界方向的唯一变换
    // ═══════════════════════════════════════════════

    /** 移动意图按调用时刻的当前朝向一次旋转到世界方向，且零意图清空方向。 */
    @Test
    void intentMapsRelativeToCurrentFacingAndClearsOnZero() {
        // 默认朝向（南 +Z）：前 → +Z，左 → +X
        kcc.setMoveIntent(1f, 0f);
        assertTrue(kcc.getMoveIntent().present());
        assertEquals(0f, kcc.getMoveIntent().x(), 1.0e-6f);
        assertEquals(1f, kcc.getMoveIntent().z(), 1.0e-6f);

        kcc.setMoveIntent(0f, 1f);
        assertEquals(1f, kcc.getMoveIntent().x(), 1.0e-6f);
        assertEquals(0f, kcc.getMoveIntent().z(), 1.0e-6f);

        // yaw=90（西 −X）：前 → −X，左 → +Z
        kcc.setBodyYaw(90f);
        kcc.setMoveIntent(1f, 0f);
        assertEquals(-1f, kcc.getMoveIntent().x(), 1.0e-5f);
        assertEquals(0f, kcc.getMoveIntent().z(), 1.0e-5f);

        kcc.setMoveIntent(0f, 1f);
        assertEquals(0f, kcc.getMoveIntent().x(), 1.0e-5f);
        assertEquals(1f, kcc.getMoveIntent().z(), 1.0e-5f);

        // 零意图清空世界方向
        kcc.setMoveIntent(0f, 0f);
        assertFalse(kcc.getMoveIntent().present());
        assertEquals(0f, kcc.getMoveIntent().x(), 1.0e-6f);
        assertEquals(0f, kcc.getMoveIntent().z(), 1.0e-6f);
    }

    /** 斜向意图归一化为单位向量，且仅改朝向不回改此前已解算的世界方向。 */
    @Test
    void diagonalIntentNormalizesAndResolvesAtSetTime() {
        kcc.setMoveIntent(1f, 1f);
        float length = (float) Math.hypot(kcc.getMoveIntent().x(), kcc.getMoveIntent().z());
        assertEquals(1f, length, 1.0e-6f);
        assertEquals(0.70710678f, kcc.getMoveIntent().x(), 1.0e-5f);
        assertEquals(0.70710678f, kcc.getMoveIntent().z(), 1.0e-5f);

        // 仅改朝向不改写已解算的方向（编排层每步重发意图以反映新朝向）
        kcc.setMoveIntent(1f, 0f);
        kcc.setBodyYaw(90f);
        assertEquals(0f, kcc.getMoveIntent().x(), 1.0e-6f);
        assertEquals(1f, kcc.getMoveIntent().z(), 1.0e-6f);
    }
}
