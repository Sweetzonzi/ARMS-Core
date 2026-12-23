package io.github.sweetzonzi.arms_core.common.control.attr;

import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;

/**
 * 悬浮模式（{@code skim} 与 {@code hover}）共用的水平驱动参数。
 *
 * <p>与 {@link LegDriveAttr} 共享同一套力速曲线语义，差异在于：
 * <ul>
 *   <li>{@code dragLimit} 默认为 {@code 0}：慢速悬浮源超速时默认自动退出，不反拖高速推进器。</li>
 *   <li>{@code maxForce} 允许为 {@code 0}：支持纯升力件，以及无独立水平推力、仅靠垂向推力偏转
 *       （{@code maxTiltAngle > 0}）产生水平移动的旋翼／矢量推进构型。</li>
 *   <li>{@code brakeForce} 为 {@link Float#NaN} 表示省略（自动使用本步全部可用水平推力上限）；
 *       显式填非负数时作为本件松键制动上限（含 {@code 0} 允许纯滑行）。</li>
 * </ul>
 *
 * @param maxForce     独立水平最大推力（N），非负
 * @param dragLimit    超速反拖上限（N），非负，默认 0
 * @param walkSpeed    慢速档无载速度（m/s），正数
 * @param jogSpeed     常速巡航档无载速度（m/s），正数
 * @param sprintSpeed  冲刺档无载速度（m/s），正数
 * @param brakeForce   显式松键制动上限（N），非负；{@code NaN} 表示跟随本步可用水平推力上限
 * @param brakeAssist  低速稳停辅助比例 {@code [0, 1]}
 * @param maxTiltAngle 允许垂向推力偏转服务于水平移动的最大倾角（度），范围 {@code [0, 60]}
 */
public record HoverHorizontalAttr(
        float maxForce,
        float dragLimit,
        float walkSpeed,
        float jogSpeed,
        float sprintSpeed,
        float brakeForce,
        float brakeAssist,
        float maxTiltAngle
) {
    /** 允许配置的最大推力偏转角（度）。 */
    public static final float MAX_ALLOWED_TILT_DEGREES = 60f;

    public static final HoverHorizontalAttr DEFAULT_SKIM = new HoverHorizontalAttr(
            0f, 0f, 3.0f, 10.0f, 18.0f, Float.NaN, 0.3f, 0f
    );

    public static final HoverHorizontalAttr DEFAULT_HOVER = new HoverHorizontalAttr(
            0f, 0f, 4.0f, 9.0f, 18.0f, Float.NaN, 0.8f, 0f
    );

    public HoverHorizontalAttr {
        requireNonNegative("maxForce", maxForce);
        requireNonNegative("dragLimit", dragLimit);
        requirePositiveSpeed("walkSpeed", walkSpeed);
        requirePositiveSpeed("jogSpeed", jogSpeed);
        requirePositiveSpeed("sprintSpeed", sprintSpeed);
        if (!Float.isNaN(brakeForce)) {
            requireNonNegative("brakeForce", brakeForce);
        }
        if (!Float.isFinite(brakeAssist) || brakeAssist < 0f || brakeAssist > 1f) {
            throw new IllegalArgumentException("brakeAssist 必须在 [0,1] 内且有限，实际为 " + brakeAssist);
        }
        if (!Float.isFinite(maxTiltAngle) || maxTiltAngle < 0f || maxTiltAngle > MAX_ALLOWED_TILT_DEGREES) {
            throw new IllegalArgumentException("maxTiltAngle 必须在 [0," + MAX_ALLOWED_TILT_DEGREES
                    + "] 内且有限，实际为 " + maxTiltAngle);
        }
    }

    /** 该部件是否可能产生水平驱动力（独立水平推力或垂向推力偏转）。 */
    public boolean canDriveHorizontally() {
        return maxForce > 0f || maxTiltAngle > 0f;
    }

    /** 本步松键制动上限（N）。未显式填写时跟随本步可用水平推力上限。 */
    public double effectiveBrakeCap(double availableHorizontalCap) {
        return effectiveBrakeCap(availableHorizontalCap, 1.0);
    }

    /** 按推力效率倍率缩放后的本步松键制动上限（N）。未显式填写时跟随本步可用水平推力上限。 */
    public double effectiveBrakeCap(double availableHorizontalCap, double forceScale) {
        if (availableHorizontalCap <= 0.0 || forceScale <= 0.0) return 0.0;
        return Float.isNaN(brakeForce) ? availableHorizontalCap : Math.min(brakeForce * forceScale, availableHorizontalCap);
    }

    /** 该档位的无载速度（m/s）。 */
    public double noLoadSpeed(Gait gait) {
        return switch (gait) {
            case CREEP -> walkSpeed;
            case JOG -> jogSpeed;
            case SPRINT -> sprintSpeed;
            default -> throw new IllegalArgumentException("不是驱动档位: " + gait);
        };
    }

    private static void requireNonNegative(String name, float value) {
        if (!Float.isFinite(value) || value < 0f) {
            throw new IllegalArgumentException(name + " 必须是有限的非负数，实际为 " + value);
        }
    }

    private static void requirePositiveSpeed(String name, float value) {
        if (!Float.isFinite(value) || value <= 0f) {
            throw new IllegalArgumentException(name + " 必须是有限的正数，实际为 " + value);
        }
    }
}
