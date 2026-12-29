package io.github.sweetzonzi.arms_core.util.control;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 装配加载时从单脚的循环轨迹推断支撑期。只使用动画几何，不查询地形或物理接触。
 * 每只脚独立分析，整段动画的自然速度由调用方对各脚结果取平均。
 */
public final class GaitAnalysis {
    private static final float MAX_STANCE_CLEARANCE = 0.01f;

    private GaitAnalysis() {}

    /**
     * 单脚在一个动画循环中的一段低位回撤。两端均为采样相位，范围 {@code [0, 1)}。
     * 离地相位小于落地相位表示支撑跨过循环起点。
     *
     * @param landingPhase 低位回撤的首个样本相位，作为候选落地时刻
     * @param liftOffPhase 低位回撤的最后一个样本相位，作为候选离地时刻
     * @param naturalSpeed 原速播放时，使该脚支撑段首尾水平投影重合所需的机体前进速度（m/s）
     * @param rmsError 回撤曲线相对首末样本连线的均方根偏差（m）
     */
    public record Stance(float landingPhase, float liftOffPhase, float naturalSpeed, float rmsError) {
        public Stance(float landingPhase, float liftOffPhase, float naturalSpeed) {
            this(landingPhase, liftOffPhase, naturalSpeed, 0f);
        }

        public float center() { return (landingPhase + fraction() * 0.5f) % 1f; }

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
        return longest(findStances(along, soleClearance, period));
    }

    /** 单窗口调度沿用主支撑段。多次接触仍作为独立事件保存。 */
    public static @Nullable Stance longest(List<Stance> stances) {
        Stance best = null;
        for (var stance : stances) {
            if (best == null || stance.fraction() > best.fraction()) best = stance;
        }
        return best;
    }

    /** 从一个非支撑样本之后扫描整圈，末尾再次访问该间隙以结算跨零的最后一段。 */
    public static List<Stance> findStances(float[] along, float[] soleClearance, float period) {
        int n = along.length;
        if (n < 4 || soleClearance.length != n || !Float.isFinite(period) || period <= 0f) return List.of();
        int gap = -1;
        boolean[] contact = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (!Float.isFinite(along[i]) || !Float.isFinite(soleClearance[i])) return List.of();
            contact[i] = isCandidate(along, soleClearance, i);
            if (!retracting(along, i)) gap = i;
        }
        if (gap < 0) return List.of();
        // 每帧的相对净空由两只脚的最低点作差。两端各有一个接触容差时，
        // 同一次连续回撤中可能短暂越过单侧容差。只填充两端均有支撑证据的间隙。
        int previous = -1;
        for (int step = 1; step <= n; step++) {
            int i = (gap + step) % n;
            if (!retracting(along, i) || soleClearance[i] > 2 * MAX_STANCE_CLEARANCE) previous = -1;
            if (!contact[i]) continue;
            if (previous >= 0) {
                for (int j = previous + 1; j < step; j++) contact[(gap + j) % n] = true;
            }
            previous = step;
        }
        var result = new ArrayList<Stance>();
        int length = 0;
        for (int step = 1; step <= n; step++) {
            int i = (gap + step) % n;
            if (contact[i]) {
                length++;
                continue;
            }
            if (length >= 2) {
                int start = (i + n - length) % n, end = (i + n - 1) % n;
                float distance = along[start] - along[end];
                float speed = distance / (period * (length - 1) / n);
                if (speed > 0f && Float.isFinite(speed)) {
                    double sum = 0;
                    for (int j = 1; j < length - 1; j++) {
                        double error = along[(start + j) % n] - along[start] + (double) distance * j / (length - 1);
                        sum += error * error;
                    }
                    result.add(new Stance((float) start / n, (float) end / n, speed, (float) Math.sqrt(sum / length)));
                }
            }
            length = 0;
        }
        result.sort(Comparator.comparingDouble(Stance::landingPhase));
        return List.copyOf(result);
    }

    /**
     * 估算低位匀速回撤的等效行程。每段仅累计原片和匀速地面共同走过的距离，乘以足底在本窗
     * 高低范围内的相对下探深度。平底匀速段保留全长，脚已抬起但仍向后运动的部分留给过渡。
     * @param along 等间隔的周期采样，沿行进方向为正，单位 m
     * @param soleY 同一时刻的足底最低点相对根的高度，单位 m。腾空时保留所有脚共同的上升量
     * @param start 接触窗的起点下标
     * @param span 从起点到终点的采样间隔数，允许跨越循环零点
     * @return 可用的低位回撤行程，单位 m
     */
    public static double matchedTravel(float[] along, float[] soleY, int start, int span) {
        if (span <= 0) return 0;
        double step = (along[start] - along[(start + span) % along.length]) / (double) span;
        if (!(step > 0)) return 0;
        double low = soleY[start], high = low;
        for (int i = start + 1; i <= start + span; i++) {
            float y = soleY[i % along.length];
            low = Math.min(low, y);
            high = Math.max(high, y);
        }
        // 使用已有的触地分辨率，避免近乎平底的片段把亚毫米噪声放大成完整的升降。
        double range = Math.max(MAX_STANCE_CLEARANCE, high - low);
        double sum = 0;
        for (int i = start; i < start + span; i++) {
            int a = i % along.length, b = (i + 1) % along.length;
            double distance = along[a] - along[b];
            double height = ((soleY[a] - low) + (soleY[b] - low)) * 0.5;
            sum += Math.clamp(distance, 0, step) * (1 - height / range);
        }
        return sum;
    }

    private static boolean isCandidate(float[] along, float[] soleClearance, int i) {
        return soleClearance[i] <= MAX_STANCE_CLEARANCE && retracting(along, i);
    }

    private static boolean retracting(float[] along, int i) {
        int n = along.length;
        return along[(i + n - 1) % n] > along[(i + 1) % n];
    }
}
