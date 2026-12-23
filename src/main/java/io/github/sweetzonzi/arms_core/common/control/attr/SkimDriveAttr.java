package io.github.sweetzonzi.arms_core.common.control.attr;

/**
 * 单个部件的地效悬浮（{@code skim}）物理参数。
 *
 * <p>{@code liftForce > 0} 时提供垂向地效托举并参与解锁整机 {@code skim} 模式；
 * {@code liftForce == 0} 且 {@code horizontal.maxForce() > 0} 表示纯水平推进挂件，
 * 不单独解锁 {@code skim}，但在整机具备地效升力时叠加水平推力。
 *
 * @param liftForce            标称高度（{@code hoverHeight}）处的额定垂向托举力（N），非负
 * @param hoverHeight          标称竖直离地间隙（m），正数
 * @param maxHeight            地效归零斜距与跌落缓冲起点（m），须不小于 {@code hoverHeight}
 * @param overWater            是否将水面视为有效支撑面（仅水面之上生效）
 * @param underwaterEfficiency 浸没水中时的推力效率倍率 {@code [0, 1]}，默认 {@code 0}（水下停用）
 * @param horizontal           水平驱动与推力偏转参数
 */
public record SkimDriveAttr(
        float liftForce,
        float hoverHeight,
        float maxHeight,
        boolean overWater,
        float underwaterEfficiency,
        HoverHorizontalAttr horizontal
) {
    public static final float DEFAULT_HOVER_HEIGHT = 0.5f;
    public static final boolean DEFAULT_OVER_WATER = true;
    public static final float DEFAULT_UNDERWATER_EFFICIENCY = 0f;

    public SkimDriveAttr(float liftForce, float hoverHeight, float maxHeight,
                         boolean overWater, HoverHorizontalAttr horizontal) {
        this(liftForce, hoverHeight, maxHeight, overWater, DEFAULT_UNDERWATER_EFFICIENCY, horizontal);
    }

    public SkimDriveAttr {
        if (horizontal == null) {
            throw new IllegalArgumentException("horizontal 不能为空");
        }
        if (!Float.isFinite(liftForce) || liftForce < 0f) {
            throw new IllegalArgumentException("liftForce 必须是有限的非负数，实际为 " + liftForce);
        }
        if (!Float.isFinite(hoverHeight) || hoverHeight <= 0f) {
            throw new IllegalArgumentException("hoverHeight 必须是有限的正数，实际为 " + hoverHeight);
        }
        if (!Float.isFinite(maxHeight) || maxHeight < hoverHeight) {
            throw new IllegalArgumentException("maxHeight 必须有限且不小于 hoverHeight ("
                    + hoverHeight + ")，实际为 " + maxHeight);
        }
        if (!Float.isFinite(underwaterEfficiency) || underwaterEfficiency < 0f || underwaterEfficiency > 1f) {
            throw new IllegalArgumentException("underwaterEfficiency 必须在 [0,1] 内且有限，实际为 "
                    + underwaterEfficiency);
        }
        if (liftForce <= 0f && horizontal.maxForce() <= 0f) {
            throw new IllegalArgumentException("skim 的 lift_force 与 max_force 不能同时为 0");
        }
    }

    /** 是否具备独立解锁 {@code skim} 所需的垂向地效升力。 */
    public boolean providesLift() {
        return liftForce > 0f;
    }

    /** 当前介质下的有效出力效率倍率（空气中恒为 1，水中取 {@link #underwaterEfficiency()}）。 */
    public double efficiency(boolean inWater) {
        return inWater ? underwaterEfficiency : 1.0;
    }

    /** 是否能在浸没水中继续提供有效推力。 */
    public boolean worksUnderwater() {
        return underwaterEfficiency > 0f;
    }
}
