package io.github.sweetzonzi.arms_core.common.control.state.domain;

import org.jetbrains.annotations.Nullable;

/**
 * 垂直模式枚举 —— 区分在地面、起跳助推、空中推进、空中摔落、滑翔、悬浮、飞行等持久状态。
 *
 * <p>
 * 仅 stand 和 air posture 拥有 vertical 子状态机。
 * stand 的 vertical 仅含地面；离地后姿势切 air，垂直由 air_vert 接管。
 *
 * <p>
 * 瞬时事件（跳跃施加冲量、二段跳）不进状态机，直接在 KCC 上调用。
 *
 * @author Sweetzonzi
 */
public enum Vertical {

    /** 着地 — 正常站立/蹲伏/卧倒状态 */
    GROUND("ground"),

    /** 空中蹬伸助推窗口活跃 — 按住跳跃键期间持续施加向上助推 */
    JUMP_BOOST("jump_boost"),

    /** 按住跳跃键调用喷口持续爬升，松开后保留竖直速度。 */
    AIR_BOOST("air_boost"),

    /** 下落时用持续推力限制落速，水平移动仍由当前地面模式控制。 */
    DESCENT_ASSIST("descent_assist"),

    /** 自然摔落 — 无动力的空中上升或下落（全重力），统一为 fall */
    FALL("fall"),

    /** 鞘翅滑翔 — 减重力 + 俯仰→升力转换，需要水平速度 */
    GLIDE("glide"),

    /** 悬浮驱动在空中的垂直状态 */
    HOVER("hover"),

    /** 保留的飞行表现词条 */
    FLY("fly");

    private final String molangName;

    Vertical(String molangName) {
        this.molangName = molangName;
    }

    /** MoLang 表达式中使用的字符串值 */
    public String molangName() { return molangName; }

    /**
     * {@link #molangName()} 的反向换算：字符串 → 枚举。
     * <p>
     * 供客户端从同步数据还原逻辑层状态用：{@code common/ArmsCore.java#DATA_VERTICAL} 携带的是
     * {@link #molangName()}，而姿态机与表现层的条件读的是枚举。
     *
     * @param name MoLang 名
     * @return 对应枚举；{@code null} 或未知字符串返回 {@code null}
     */
    public static @Nullable Vertical fromMolangName(String name) {
        for (Vertical value : values()) {
            if (value.molangName.equals(name)) return value;
        }
        return null;
    }
}
