package io.github.sweetzonzi.arms_core.common.control;

import net.minecraft.world.phys.Vec3;
import lombok.Builder;

/**
 * 每物理帧由装配体采集的条件快照。
 * <p>
 * 包含外部输入（世界移动与朝向）和宿主环境条件（水中、死亡、睡觉等）。
 * 不包括 KCC 推导状态（onGround、speed 等）—— 这些由 MechaControl 内部
 * 从 {@link MechaCharacter} 直接采集，与快照一同汇入 StateVariableContainer。
 * <p>
 * 线程模型：不可变 record。装配体在主线程（或物理线程）采集后，通过
 * {@link MechaControl#applyConditionSnapshot(MechaConditionSnapshot)} 连同请求边沿原子发布，物理线程帧首读取。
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
        /** 眼位指向观察目标的世界单位向量，零表示没有观察意图。 */
        Vec3 lookWorld,
        /** 自由回望的候选世界方向，零表示不回望。只影响头部姿态。 */
        Vec3 glanceWorld,
        /** 飞行驾驶的世界系单位方向，缺省取观察方向，零表示滑翔时允许自由观察。 */
        Vec3 flightView,
        /** 玩家主动精瞄。指定水平朝向也可用于普通转身。 */
        boolean aiming,
        /** 轮足方向驾驶精瞄时，1 表示前进，-1 表示倒车，0 表示按实际车头朝向选择。 */
        int driveLongitudinal,
        /** 交互期间及短暂收尾时允许身体协助转向。 */
        boolean interacting,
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
        lookWorld = unit(lookWorld);
        glanceWorld = unit(glanceWorld);
        flightView = flightView == null ? lookWorld : unit(flightView);
    }

    /**
     * 物理线程在相机水平基准中还原飞行驾驶轴。仰视或俯视时保留输入包中的偏航。
     * @return [-1, 1]，前推为正
     */
    float flightThrottle() {
        if (facingWorld.present()) return moveWorld.x() * facingWorld.x() + moveWorld.z() * facingWorld.z();
        double length = flightView.horizontalDistance();
        return length > 1e-6 ? (float) ((moveWorld.x() * flightView.x + moveWorld.z() * flightView.z) / length)
                : moveWorld.z();
    }

    /**
     * 物理线程在相机水平基准中还原飞行侧移轴。
     * @return [-1, 1]，向右为正
     */
    float flightStrafe() {
        if (facingWorld.present()) return moveWorld.z() * facingWorld.x() - moveWorld.x() * facingWorld.z();
        double length = flightView.horizontalDistance();
        return length > 1e-6 ? (float) ((moveWorld.z() * flightView.x - moveWorld.x() * flightView.z) / length)
                : -moveWorld.x();
    }

    /** @param v 输入源提供的世界方向，可空。非有限分量和近零向量按无意图处理。 */
    private static Vec3 unit(Vec3 v) {
        if (v == null || !Double.isFinite(v.lengthSqr()) || v.lengthSqr() < 1e-8) return Vec3.ZERO;
        return v.normalize();
    }

    /** 全零/全 false 的空快照（MechaControl 构造初值）。 */
    public static final MechaConditionSnapshot EMPTY = MechaConditionSnapshot.builder().build();
}
