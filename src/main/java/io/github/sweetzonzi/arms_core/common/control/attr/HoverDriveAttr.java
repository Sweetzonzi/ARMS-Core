package io.github.sweetzonzi.arms_core.common.control.attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;

/**
 * 单个部件的悬浮物理参数。
 *
 * <p>自由升力或地效升力为正的部件均可解锁悬浮。纯水平推进挂件只在整机具备悬浮能力时提供推力。
 *
 * @param liftForce          最大持续向上自由推力（N），非负
 * @param downForce          主动向下反推力（N），非负，0 表示仅靠重力下降
 * @param climbSpeed         额定无载爬升速度（m/s），正数
 * @param descentSpeed       受控最大下降速度（m/s），正数
 * @param ceiling            实用升限（m）；{@link Float#POSITIVE_INFINITY} 表示不限高度
 * @param ceilingMode        升限参照方式：世界海拔 Y 或相对地面高度 AGL
 * @param groundEffectForce    贴近承载面时的最大地效升力（N），非负
 * @param groundEffectHeight   地效作用斜距上限（m），有地效升力时须为正
 * @param overWater           水面能否提供地效升力，浸水时仅水底实体表面有效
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
        boolean overWater,
        float underwaterEfficiency,
        HoverHorizontalAttr horizontal
) {
    public static final float DEFAULT_CLIMB_SPEED = 6.0f;
    public static final float DEFAULT_UNDERWATER_EFFICIENCY = 0f;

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

    /** 加载期或物理线程构造允许水面地效的悬浮源，单位与主构造器一致。 */
    public HoverDriveAttr(float liftForce, float downForce, float climbSpeed, float descentSpeed,
                          float ceiling, CeilingMode ceilingMode, float groundEffectForce, float groundEffectHeight,
                          float underwaterEfficiency, HoverHorizontalAttr horizontal) {
        this(liftForce, downForce, climbSpeed, descentSpeed, ceiling, ceilingMode, groundEffectForce,
                groundEffectHeight, true, underwaterEfficiency, horizontal);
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
        if (liftForce <= 0f && groundEffectForce <= 0f && horizontal.maxForce() <= 0f) {
            throw new IllegalArgumentException("hover 的 lift_force、ground_effect_force 和 max_force 至少有一项为正");
        }
    }

    /**
     * 物理线程与表现更新线程按部件求竖直探测范围。
     * @return 地效斜距上限与有限离地升限中的较大值（m），两者都不用时返回零
     */
    public float probeRange() {
        float range = groundEffectForce > 0f ? groundEffectHeight : 0f;
        return ceilingMode == CeilingMode.AGL && hasCeiling() ? Math.max(range, ceiling) : range;
    }

    /**
     * 物理线程与表现更新线程判断表面能否提供地效，距离衰减由求解器计算。
     * @param onWater 探测面是否为水面
     * @param inWater 机体是否浸水
     * @return 配有地效升力且介质、表面均允许时为真
     */
    public boolean allowsGroundEffect(boolean onWater, boolean inWater) {
        return groundEffectForce > 0f && efficiency(inWater) > 0.0 && (!onWater || !inWater && overWater);
    }

    /**
     * 加载期与物理线程判断部件能否提供悬浮能力。
     * @return 自由升力或地效升力为正时为真，实际出力受距离和介质影响
     */
    public boolean providesLift() {
        return liftForce > 0f || groundEffectForce > 0f;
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
