package io.github.sweetzonzi.arms_core.common.control.presentation;

import it.unimi.dsi.fastutil.bytes.ByteImmutableList;

/** 共享轨道在前，腿按安装序排列。只在相邻的两个呈现样本之间插值。 */
final class WalkPhases {
    private ByteImmutableList from = ByteImmutableList.of(), to = from;
    private long index;
    private float fraction;
    private double start;
    double shared;
    float[] seconds = new float[0];

    /** 首尾相接的 256 个等分点。缺轨道的腿跟随共享相位。 */
    static byte[] pack(byte[] reuse, double shared, float[] seconds, float period) {
        if (reuse == null || reuse.length != seconds.length + 1) reuse = new byte[seconds.length + 1];
        reuse[0] = (byte) Math.round((shared - Math.floor(shared)) * 256);
        for (int i = 0; i < seconds.length; i++) {
            reuse[i + 1] = Float.isFinite(seconds[i]) ? (byte) Math.round(seconds[i] / period * 256f) : reuse[0];
        }
        return reuse;
    }

    /** 跨周期沿短弧取时，停包时停在右端。跳帧或换片时直接定位，向调用者报告需静默寻址。 */
    boolean sample(ByteImmutableList phases, long next, float period, float dt, boolean reset) {
        // 共享轨道只向前派发通知。方向不确定时从右端恢复。
        boolean snap = reset || phases.size() != to.size() || next < index || next > index + 1
                || next != index && (byte) (phases.getByte(0) - to.getByte(0)) < 0;
        if (snap) {
            if (seconds.length != phases.size() - 1) seconds = new float[phases.size() - 1];
            from = to = phases;
            start = value(to, 0);
            fraction = 1f;
        } else if (next != index) {
            start += delta(0);
            from = to;
            to = phases;
            fraction = 0f;
        }
        index = next;
        fraction = Math.min(1f, fraction + dt * 20f);
        shared = start + fraction * delta(0);
        for (int i = 0; i < seconds.length; i++) {
            float phase = value(from, i + 1) + fraction * delta(i + 1);
            seconds[i] = (phase - (float) Math.floor(phase)) * period;
        }
        return snap;
    }

    private float delta(int i) { return (byte) (to.getByte(i) - from.getByte(i)) / 256f; }

    private static float value(ByteImmutableList phases, int i) {
        return Byte.toUnsignedInt(phases.getByte(i)) / 256f;
    }
}
