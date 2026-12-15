package io.github.sweetzonzi.arms_core.common.control;

/**
 * 平滑接地姿态的离散跳变。输入是根相对圆柱中心的高度（m），不含台阶或移动平台的位移。
 * 连续动画直接通过，只有突变量在有限时间内消退，避免每帧重新开始插值。
 */
final class SupportHeight {
    private float previous = Float.NaN;
    private float residual;
    private float elapsed;
    private float duration;

    /** 离地或传送后不能把上个支撑面的高度差带到新位置。 */
    void reset() {
        previous = Float.NaN;
        residual = elapsed = duration = 0f;
    }

    /** 单向约束只能向上推，较大的高度差需留出更长的重力减速时间。 */
    float update(float target, boolean continuous, float dt) {
        if (!continuous) reset();
        if (Float.isFinite(previous) && Math.abs(target - previous) > Math.max(0.04f, 3f * dt)) {
            residual = previous + remainder() - target;
            elapsed = 0f;
            duration = (float) Math.sqrt(Math.abs(residual) / 0.2f) * 0.25f;
        }
        previous = target;
        elapsed = Math.min(duration, elapsed + dt);
        return target + remainder();
    }

    /** 两端斜率为零，避免插值结束时再给下限一个速度突变。 */
    private float remainder() {
        if (elapsed >= duration) return 0f;
        float t = elapsed / duration;
        return residual * (1f - t * t * (3f - 2f * t));
    }
}
