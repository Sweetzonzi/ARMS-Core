package io.github.sweetzonzi.arms_core.common.control.state.domain;

import org.jetbrains.annotations.Nullable;

/**
 * 逻辑步态，供表现层选片和地面驱动选档。各驱动部件用零出力速度声明可用档位。
 *
 * @author Sweetzonzi
 */
public enum Gait {

    /** 静止 — 无自主水平移动 */
    IDLE("idle"),

    /** 低速/精细移动 — 蹲走、匍匐、水中慢游、空中微调等 */
    CREEP("creep", 1),

    /** 常速移动 — 慢跑、游泳、空中转向等 */
    JOG("jog", 2),

    /** 高速移动 — 冲刺、冲刺游泳，可消耗能量 */
    SPRINT("sprint", 4),

    /** 滑行。松键后有残余水平速度，或步行实速超过腿部迈步能力。 */
    DRIFT("drift"),

    /** 闪避施加一次水平冲量，保留进入前的控制力修正。 */
    DODGE("dodge"),

    /** 硬直 — 受击后禁止水平输入，重力正常 */
    STUN("stun"),

    /** 重落地恢复 — 高坠落着地后的恢复动画，期间禁止输入，可被 dodge 取消 */
    HARD_LAND("hard_land");

    public static final int ALL_GEARS = CREEP.bit | JOG.bit | SPRINT.bit;

    private final String molangName;
    private final int bit;

    Gait(String molangName) {
        this(molangName, 0);
    }

    Gait(String molangName, int bit) {
        this.molangName = molangName;
        this.bit = bit;
    }

    /** 自主移动档位占一位，待机、滑行与独立动作均为零。 */
    public int bit() { return bit; }

    /** 普通移动优先常速，其次慢走。冲刺需要独立请求和许可。 */
    public static Gait defaultGear(int mask) {
        if ((mask & JOG.bit) != 0) return JOG;
        if ((mask & CREEP.bit) != 0) return CREEP;
        return IDLE;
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
