package io.github.sweetzonzi.arms_core.common.control.state.domain;

import org.jetbrains.annotations.Nullable;

/**
 * 机娘姿态枚举 —— 逻辑层 posture 顶层状态机的可能取值。
 *
 * <p>
 * 姿态之间互斥，即时切换无过渡。决定 KCC 物理胶囊配置：
 * 碰撞体尺寸、跳跃开关、基础移动速度上限、步高等。
 *
 * <p>
 * 自主移动时，{@link #speedModifier()} 经 {@code ctrl.move_speed_modifier} 调整控制力。
 * 三档零出力速度由驱动部件定义。
 *
 * <p>
 * MoLang 侧通过 {@code ctrl.posture == 'stand'} 等条件读取，
 * 本枚举的 {@link #molangName()} 提供对应的字符串值。
 *
 * @author Sweetzonzi
 */
public enum Posture {

    /** 站立 — 默认姿态，1.8m 胶囊，全行动能力 */
    STAND("stand", 1.0f),

    /**
     * 空中 — 离地状态，1.8m 胶囊。
     * <p>
     * 空中倍率取中性 1.0：空中的控制力强度由 {@code MechaWalkingAttr.AIR_CONTROL} 单独
     * 给出，姿态这里再压一次会把两者相乘（0.05 × 0.30 = 1.5%），空中彻底失去操作。
     * 空中相对地面的差异来自行走物理模型的分支（无侧向抓地、无摩擦刹车、控制力换成
     * {@code F_max × AIR_CONTROL}），不来自姿态倍率。
     */
    AIR("air", 1.0f),

    /** 水中 — 浸水状态，无地面摩擦，浮力接管 */
    WATER("water", 0.5f),

    /** 蹲伏 — 1.2m 胶囊，降低轮廓，禁用跳跃 */
    CROUCH("crouch", 0.3f),

    /** 卧倒 — 0.6m 胶囊，最低轮廓，禁用跳跃 */
    PRONE("prone", 0.1f),

    /** 骑乘 — 作为乘客乘坐载具，KCC 完全抑制，无自主移动 */
    RIDING("riding", 0f),

    /** 布娃娃 — 物理完全接管，无自主移动 */
    RAGDOLL("ragdoll", 0f);

    private final String molangName;
    private final float speedModifier;

    Posture(String molangName, float speedModifier) {
        this.molangName = molangName;
        this.speedModifier = speedModifier;
    }

    /** MoLang 表达式中使用的字符串值，如 {@code ctrl.posture == 'stand'} */
    public String molangName() { return molangName; }

    /**
     * {@link #molangName()} 的反向换算：字符串 → 枚举。
     * <p>
     * 供客户端从同步数据还原逻辑层状态用：{@code common/ArmsCore.java#DATA_POSTURE} 携带的是
     * {@link #molangName()}，而姿态机与表现层的条件读的是枚举。
     *
     * @param name MoLang 名
     * @return 对应枚举；{@code null} 或未知字符串返回 {@code null}
     */
    public static @Nullable Posture fromMolangName(String name) {
        for (Posture value : values()) {
            if (value.molangName.equals(name)) return value;
        }
        return null;
    }

    /** 姿态对自主移动控制力的修正系数。 */
    public float speedModifier() { return speedModifier; }
}
