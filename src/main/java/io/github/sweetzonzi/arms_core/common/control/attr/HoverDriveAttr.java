package io.github.sweetzonzi.arms_core.common.control.attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;

/**
 * 单个部件的自由悬浮（{@code hover} / VTOL）物理参数。
 *
 * <p>{@code liftForce > 0} 时提供自由升力并参与解锁整机 {@code hover} 模式；
 * {@code liftForce == 0} 且 {@code horizontal.maxForce() > 0} 表示纯水平推进挂件，
 * 不单独解锁 {@code hover}，但在整机具备自由升力时叠加水平推力。
 *
 * @param liftForce          最大持续向上自由推力（N），非负
 * @param downForce          主动向下反推力（N），非负，0 表示仅靠重力下降
 * @param climbSpeed         额定无载爬升速度（m/s），正数
 * @param descentSpeed       受控最大下降速度（m/s），正数
 * @param ceiling            实用升限（m）；{@link Float#POSITIVE_INFINITY} 表示不限高度
 * @param ceilingMode        升限参照方式：世界海拔 Y 或相对地面高度 AGL
 * @param groundEffectForce    可选贴地额外增升（N），非负
 * @param groundEffectHeight   可选贴地增升作用斜距上限（m），非负；有增升时须为正
 * @param underwaterEfficiency 浸没水中时的推力效率倍率 {@code [0, 1]}，默认 {@code 0}（水下停用）
 * @param horizontal           水平驱动与推力偏转参数
 */
public record HoverDriveAttr(
        float liftForce,
        float downForce,
        float climbSpeed,
        float descentSpeed,
        float ceiling,
        CeilingMode ceilingMode,
        float groundEffectForce,
        float groundEffectHeight,
        float underwaterEfficiency,
        HoverHorizontalAttr horizontal
) {
    public static final float DEFAULT_CLIMB_SPEED = 6.0f;
    public static final float DEFAULT_UNDERWATER_EFFICIENCY = 0f;

    public HoverDriveAttr(float liftForce, float downForce, float climbSpeed, float descentSpeed,
                          float ceiling, CeilingMode ceilingMode,
                          float groundEffectForce, float groundEffectHeight,
                          HoverHorizontalAttr horizontal) {
        this(liftForce, downForce, climbSpeed, descentSpeed, ceiling, ceilingMode,
                groundEffectForce, groundEffectHeight, DEFAULT_UNDERWATER_EFFICIENCY, horizontal);
    }

    public enum CeilingMode {
        ALTITUDE("altitude"),
        AGL("agl");

        public static final Codec<CeilingMode> CODEC = Codec.STRING.comapFlatMap(name -> switch (name) {
            case "altitude" -> DataResult.success(ALTITUDE);
            case "agl" -> DataResult.success(AGL);
            default -> DataResult.error(() -> "未知 ceiling_mode: " + name + "，应为 altitude 或 agl");
        }, CeilingMode::serializedName);

        private final String serializedName;

        CeilingMode(String serializedName) {
            this.serializedName = serializedName;
        }

        public String serializedName() {
            return serializedName;
        }
    }

    public HoverDriveAttr {
        if (horizontal == null) {
            throw new IllegalArgumentException("horizontal 不能为空");
        }
        if (ceilingMode == null) {
            throw new IllegalArgumentException("ceilingMode 不能为空");
        }
        requireNonNegative("liftForce", liftForce);
        requireNonNegative("downForce", downForce);
        requirePositive("climbSpeed", climbSpeed);
        requirePositive("descentSpeed", descentSpeed);
        requireNonNegative("groundEffectForce", groundEffectForce);
        requireNonNegative("groundEffectHeight", groundEffectHeight);
        if (groundEffectForce > 0f && groundEffectHeight <= 0f) {
            throw new IllegalArgumentException("配置 ground_effect_force 时 ground_effect_height 必须为正");
        }
        if (Float.isNaN(ceiling) || ceiling == Float.NEGATIVE_INFINITY) {
            throw new IllegalArgumentException("ceiling 不能为 NaN 或负无穷");
        }
        if (ceilingMode == CeilingMode.AGL && Float.isFinite(ceiling) && ceiling <= 0f) {
            throw new IllegalArgumentException("agl 模式下 ceiling 必须为正数，实际为 " + ceiling);
        }
        if (!Float.isFinite(underwaterEfficiency) || underwaterEfficiency < 0f || underwaterEfficiency > 1f) {
            throw new IllegalArgumentException("underwaterEfficiency 必须在 [0,1] 内且有限，实际为 "
                    + underwaterEfficiency);
        }
        if (liftForce <= 0f && horizontal.maxForce() <= 0f) {
            throw new IllegalArgumentException("hover 的 lift_force 与 max_force 不能同时为 0");
        }
    }

    /** 是否具备独立解锁 {@code hover} 所需的垂向自由升力。 */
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

    /** 是否配置了有限实用升限。 */
    public boolean hasCeiling() {
        return Float.isFinite(ceiling);
    }

    private static void requireNonNegative(String name, float value) {
        if (!Float.isFinite(value) || value < 0f) {
            throw new IllegalArgumentException(name + " 必须是有限的非负数，实际为 " + value);
        }
    }

    private static void requirePositive(String name, float value) {
        if (!Float.isFinite(value) || value <= 0f) {
            throw new IllegalArgumentException(name + " 必须是有限的正数，实际为 " + value);
        }
    }
}
