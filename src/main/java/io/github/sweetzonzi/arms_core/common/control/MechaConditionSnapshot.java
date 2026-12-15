package io.github.sweetzonzi.arms_core.common.control;

import lombok.Builder;

/**
 * 每物理帧由 {@link MechaControlHolder} 采集的条件快照。
 * <p>
 * 包含外部输入（世界移动与朝向）和宿主环境条件（水中、死亡、睡觉等）。
 * 不包括 KCC 推导状态（onGround、speed 等）—— 这些由 MechaControl 内部
 * 从 {@link MechaCharacter} 直接采集，与快照一同汇入 StateVariableContainer。
 * <p>
 * 线程模型：不可变 record。Holder 在主线程（或物理线程）采集后，通过
 * {@link MechaControlHolder#writeConditionSnapshot(MechaConditionSnapshot)} 发布；
 * MechaControl 以 volatile 引用持有，物理线程帧首读取。final 字段 + volatile
 * 引用保证安全发布，不会出现字段撕裂。
 * <p>
 * 连续状态（世界方向、按键按住与否）放在快照里；离散边沿
 * （跳跃松开、TOGGLE_*、DODGE 等）由 {@link MechaEvent} 单独 latch，
 * 不能依赖“最新快照恰好被物理线程看到”。
 *
 * @author Sweetzonzi
 */
@Builder(toBuilder = true)
public record MechaConditionSnapshot(
        /** 世界水平移动意图，零向量表示松开方向键。 */
        WorldDirection moveWorld,
        /** 世界水平指定朝向，零向量表示随移动转身、静止保留朝向。 */
        WorldDirection facingWorld,
        /** 跳跃键是否按住（持续状态，用于保持跳跃助推窗口） */
        boolean jumpPressed,
        /** 冲刺请求：输入源想要冲刺；能否进入 sprint 由步态图判定 */
        boolean trySprint,
        /** 慢走请求：精细移动，触发 creep gait */
        boolean tryWalk,
        /** 蹲伏请求：驱动 posture stand ↔ crouch，hold 语义（蹲下即 crouch、撤回即 stand） */
        boolean tryCrouch,
        /** 宿主眼部位置在水中（用于游泳状态判断） */
        boolean inWater,
        /** 宿主在熔岩中 */
        boolean inLava,
        /** 宿主已死亡 */
        boolean isDead,
        /** 宿主在睡觉 */
        boolean isSleeping,
        /** 鞘翅飞行中 */
        boolean isFallFlying,
        /** 卡墙中（碰撞体积与方块重叠） */
        boolean isInWall,
        /** 宿主着火中 */
        boolean isOnFire
) {

    /** 构造器允许输入源省略任一世界方向，物理线程始终读到非空值。 */
    public MechaConditionSnapshot {
        if (moveWorld == null) moveWorld = WorldDirection.NONE;
        if (facingWorld == null) facingWorld = WorldDirection.NONE;
    }

    /** 全零/全 false 的空快照（MechaControl 构造初值）。 */
    public static final MechaConditionSnapshot EMPTY = MechaConditionSnapshot.builder().build();
}
