package io.github.sweetzonzi.arms_core.common.control.state.domain;

import org.jetbrains.annotations.Nullable;

/**
 * 逻辑步态，供表现层选片和地面驱动选档。各驱动部件独立定义三档零出力速度。
 *
 * @author Sweetzonzi
 */
public enum Gait {

    /** 静止 — 无自主水平移动 */
    IDLE("idle"),

    /** 低速/精细移动 — 蹲走、匍匐、水中慢游、空中微调等 */
    CREEP("creep"),

    /** 常速移动 — 慢跑、游泳、空中转向等 */
    JOG("jog"),

    /** 高速移动 — 冲刺、冲刺游泳，可消耗能量 */
    SPRINT("sprint"),

    /** 惯性滑行 — 无输入但有残余水平速度（冰面、松键减速期） */
    DRIFT("drift"),

    /** 闪避施加一次水平冲量，保留进入前的控制力修正。 */
    DODGE("dodge"),

    /** 硬直 — 受击后禁止水平输入，重力正常 */
    STUN("stun"),

    /** 重落地恢复 — 高坠落着地后的恢复动画，期间禁止输入，可被 dodge 取消 */
    HARD_LAND("hard_land");

    private final String molangName;

    Gait(String molangName) {
        this.molangName = molangName;
    }

    /** MoLang 表达式中使用的字符串值 */
    public String molangName() { return molangName; }

    /**
     * {@link #molangName()} 的反向换算：字符串 → 枚举。
     * <p>
     * 供客户端从同步数据还原逻辑层状态用：{@code common/ArmsCore.java#DATA_GAIT} 携带的是
     * {@link #molangName()}，而姿态机与表现层的条件读的是枚举。
     *
     * @param name MoLang 名
     * @return 对应枚举；{@code null} 或未知字符串返回 {@code null}
     */
    public static @Nullable Gait fromMolangName(String name) {
        for (Gait value : values()) {
            if (value.molangName.equals(name)) return value;
        }
        return null;
    }
}
