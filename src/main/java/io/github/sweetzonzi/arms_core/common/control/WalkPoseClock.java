package io.github.sweetzonzi.arms_core.common.control;

/**
 * 共享骨骼的展开相位。输入为按腿映回原片的相位，所有修正只用于采样。
 * 每个同步组一票，组内缺腿不会提高其余组的相对权重。缓冲只在容量不足时扩展。
 */
final class WalkPoseClock {
    private WalkCycle.EventGroup[] groups = new WalkCycle.EventGroup[0];
    private int[] members = new int[0];
    private double[] x = new double[0], y = new double[0];
    private double phase, reference, prediction;
    private double[] horizon = new double[0];
    private float coherence, rate;
    private int count;
    private boolean starting;

    void begin(double clock, int legs, boolean reset) {
        if (groups.length < legs) {
            groups = new WalkCycle.EventGroup[legs];
            members = new int[legs];
            x = new double[legs];
            y = new double[legs];
            horizon = new double[legs];
        }
        if (reset) {
            phase = reference = clock;
            java.util.Arrays.fill(groups, null);
        }
        starting = reset;
        prediction = phase + (clock - reference);
        count = 0;
    }

    void vote(WalkCycle.EventGroup group, float sample, float remaining) {
        if (group == null || !Float.isFinite(sample) || !Float.isFinite(remaining) || remaining < 0f) return;
        int i = 0;
        while (i < count && groups[i] != group) i++;
        if (i == count) {
            groups[count++] = group;
            members[i] = 0;
            x[i] = y[i] = horizon[i] = 0;
        }
        double angle = Math.TAU * (sample - WalkCycle.wrap(prediction));
        members[i]++;
        x[i] += Math.cos(angle);
        y[i] += Math.sin(angle);
        horizon[i] += remaining;
    }

    void finish(double clock, float period, float dt, float plannedRate) {
        double real = 0, imaginary = 0, until = 0;
        for (int i = 0; i < count; i++) {
            real += x[i] / members[i];
            imaginary += y[i] / members[i];
            until += horizon[i] / members[i];
        }
        coherence = count == 0 ? 0f : (float) Math.min(1, Math.hypot(real, imaginary) / count);
        double advance = clock - reference;
        reference = clock;
        rate = plannedRate;
        if (starting || !(dt > 0f && advance > 0)) return;
        if (count > 0) until /= count;
        // 同一套组权重同时估计相位和纠偏余时，避免最早触地的一条腿要求所有组立即对齐。
        // 相抵时圆周均值方向不确定，其贡献随模长趋零。
        double error = coherence == 0f ? 0 : Math.atan2(imaginary, real) / Math.TAU * coherence;
        double correction = error * advance / (until + advance);
        double step = Math.clamp(advance + correction, 0, Math.max(advance, dt * WalkCycle.MAX_RATE / period));
        phase += step;
        rate = (float) (step * period / dt);
    }

    double phase() { return phase; }
    float coherence() { return coherence; }
    float rate() { return rate; }
    int count() { return count; }
}
