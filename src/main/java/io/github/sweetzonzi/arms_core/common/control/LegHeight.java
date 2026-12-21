package io.github.sweetzonzi.arms_core.common.control;

/** 物理线程。腿只报告相对本步实际位姿的竖直差，整机在世界高度上合并行程约束。 */
final class LegHeight {
    /** 每个支撑点独立保持同一落点测得的行程。根移动到边界时，残差自然会归零。 */
    static final class Contact {
        private float lower, upper;
        private float groundY, hipY, reachX, reachZ;
        private int direction;

        Contact() { clear(); }

        void clear() {
            lower = Float.NEGATIVE_INFINITY;
            upper = Float.POSITIVE_INFINITY;
            groundY = Float.NaN;
            direction = 0;
        }

        void observe(float actualY, float deltaY, boolean extended, boolean folded, float length,
                     float surface, float hip, float x, float z) {
            float tolerance = 0.01f * length;
            if (!Float.isFinite(groundY) || Math.abs(surface - groundY) > tolerance
                    || Math.abs(hip - hipY) > tolerance || Math.abs(x - reachX) > tolerance
                    || Math.abs(z - reachZ) > tolerance) {
                clear();
                groundY = surface;
                hipY = hip;
                reachX = x;
                reachZ = z;
            }
            int sign = deltaY < -0.005f * length && extended ? -1
                    : deltaY > 0.005f * length && folded ? 1 : 0;
            if (sign != 0 && sign == direction) {
                // 连续两步确认限位。绝对边界不能加到尚未跟上的站高指令上。
                if (sign < 0) upper = actualY + deltaY;
                else lower = actualY + deltaY;
            }
            direction = sign;
        }
    }

    private float lower, upper, travel;
    private int count;

    LegHeight() { begin(); }

    void begin() {
        lower = Float.NEGATIVE_INFINITY;
        upper = Float.POSITIVE_INFINITY;
        travel = Float.POSITIVE_INFINITY;
        count = 0;
    }

    void add(Contact foot, float length) {
        lower = Math.max(lower, foot.lower);
        upper = Math.min(upper, foot.upper);
        travel = Math.min(travel, length * 0.2f);
        count++;
    }

    int count() { return count; }

    /** 返回相对自然站高的偏移。高低脚无法同时满足时，优先让高脚离开地形内部。 */
    float offset(float naturalY) {
        if (count == 0) return 0f;
        float target = Math.max(lower, Math.min(upper, naturalY));
        return Math.clamp(target - naturalY, -travel, travel);
    }
}
