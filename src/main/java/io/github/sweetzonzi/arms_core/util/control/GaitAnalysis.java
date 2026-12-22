package io.github.sweetzonzi.arms_core.util.control;

import org.jetbrains.annotations.Nullable;

/**
 * 装配加载时从单脚的循环轨迹推断支撑期。只使用动画几何，不查询地形或物理接触。
 * 每只脚独立分析，整段动画的自然速度由调用方对各脚结果取平均。
 */
public final class GaitAnalysis {
    private static final float MAX_STANCE_CLEARANCE = 0.01f;

    private GaitAnalysis() {}

    /**
     * 单脚在一个动画循环中最长的低位回撤段。两端均为采样相位，范围 {@code [0, 1)}。
     * 离地相位小于落地相位表示支撑跨过循环起点。
     *
     * @param landingPhase 低位回撤的首个样本相位，作为候选落地时刻
     * @param liftOffPhase 低位回撤的最后一个样本相位，作为候选离地时刻
     * @param naturalSpeed 原速播放时，使该脚支撑段首尾水平投影重合所需的机体前进速度（m/s）
     */
    public record Stance(float landingPhase, float liftOffPhase, float naturalSpeed) {
        /** 首末样本之间经过的时间占整个周期的比例。 */
        public float fraction() {
            return liftOffPhase >= landingPhase ? liftOffPhase - landingPhase : 1f + liftOffPhase - landingPhase;
        }

        /**
         * 归一化步相在候选支撑期内的进度，范围 {@code [0, 1]}。
         * 处于摆动期或步相无效时返回 {@link Float#NaN}。
         */
        public float progress(float phase) {
            if (!(phase >= 0f && phase < 1f)) return Float.NaN;
            float elapsed = phase - landingPhase;
            if (elapsed < 0f) elapsed += 1f;
            float span = fraction();
            if (elapsed > span) return Float.NaN;
            return span > 0f ? elapsed / span : 0f;
        }

        /**
         * 归一化步相在摆动期内的进度，范围 {@code [0, 1]}（刚离地为 0，临落地为 1）。
         * 处于候选支撑期或步相无效时返回 {@link Float#NaN}。
         */
        public float swingProgress(float phase) {
            if (!(phase >= 0f && phase < 1f)) return Float.NaN;
            float swingSpan = 1f - fraction();
            if (!(swingSpan > 0f)) return Float.NaN;
            float elapsed = phase - liftOffPhase;
            if (elapsed < 0f) elapsed += 1f;
            if (elapsed > swingSpan) return Float.NaN;
            return elapsed / swingSpan;
        }
    }

    /**
     * 在足底接近同帧最低足底、且末端沿移动方向回撤时标记支撑候选。
     * 两个数组按相同时间间隔覆盖一个周期，末尾不重复第一个样本。
     *
     * @param along 末端相对根质心在移动方向上的投影（m），沿移动方向为正
     * @param soleClearance 该脚支撑形状最低 Y 减去同帧所有脚的最低 Y（m），用于排除抬高的脚
     * @param period 原速播放一个完整循环所需的时间（s）
     * @return 最长的候选支撑段，输入无效或缺少连续回撤时返回 {@code null}
     */
    public static @Nullable Stance findStance(float[] along, float[] soleClearance, float period) {
        int n = along.length;
        if (n < 4 || soleClearance.length != n || !Float.isFinite(period) || period <= 0f) return null;
        // 从一个不满足条件的样本之后开始扫描，循环边界不会把支撑期拆成两段。
        int gap = -1;
        for (int i = 0; i < n; i++) {
            if (!Float.isFinite(along[i]) || !Float.isFinite(soleClearance[i])) return null;
            if (!isCandidate(along, soleClearance, i)) gap = i;
        }
        if (gap < 0) return null;
        int length = 0, longest = 0, end = 0;
        for (int step = 1; step < n; step++) {
            int i = (gap + step) % n;
            length = isCandidate(along, soleClearance, i) ? length + 1 : 0;
            if (length > longest) {
                longest = length;
                end = i;
            }
        }
        if (longest < 2) return null;
        int start = (end - longest + 1 + n) % n;
        float distance = along[start] - along[end];
        // 首末样本之间只有 longest - 1 个时间间隔。
        float speed = distance / (period * (longest - 1) / n);
        if (!(distance > 0f) || !Float.isFinite(speed)) return null;
        return new Stance((float) start / n, (float) end / n, speed);
    }

    private static boolean isCandidate(float[] along, float[] soleClearance, int i) {
        int n = along.length;
        return soleClearance[i] <= MAX_STANCE_CLEARANCE && along[(i + n - 1) % n] > along[(i + 1) % n];
    }
}
