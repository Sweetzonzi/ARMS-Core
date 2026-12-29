package io.github.sweetzonzi.arms_core.common.control;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * 单次物理步的世界根高约束。事件时间相对当前步，单位 s，区间端点单位 m。
 * 每个事件可由多条腿共同裁剪。预报不修改接地许可、IK 历史或控制器速度。
 */
final class WalkHeightPlan {
    /** 按高度递增的闭区间。障碍内部为开区间，边界允许相切。 */
    static final class Bands {
        private float[] bounds = new float[4];
        private int size;

        Bands all() {
            size = 0;
            add(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY);
            return this;
        }

        private void add(float lo, float hi) {
            if (!(lo <= hi)) return;
            if (size > 0 && lo <= bounds[size - 1]) {
                bounds[size - 1] = Math.max(hi, bounds[size - 1]);
                return;
            }
            if (size == bounds.length) bounds = Arrays.copyOf(bounds, size * 2);
            bounds[size++] = lo;
            bounds[size++] = hi;
        }

        void clip(float lo, float hi) {
            int end = size;
            size = 0;
            for (int i = 0; i < end; i += 2) add(Math.max(bounds[i], lo), Math.min(bounds[i + 1], hi));
        }

        void exclude(float lo, float hi) {
            if (!(lo < hi)) return;
            for (int i = size - 2; i >= 0; i -= 2) {
                float a = bounds[i], b = bounds[i + 1];
                if (lo >= b || hi <= a) continue;
                if (a <= lo && hi <= b) {
                    if (size == bounds.length) bounds = Arrays.copyOf(bounds, size * 2);
                    System.arraycopy(bounds, i + 1, bounds, i + 3, size - i - 1);
                    size += 2;
                    bounds[i + 1] = lo;
                    bounds[i + 2] = hi;
                } else if (a <= lo) bounds[i + 1] = lo;
                else if (hi <= b) bounds[i] = hi;
                else {
                    size -= 2;
                    System.arraycopy(bounds, i + 2, bounds, i, size - i);
                }
            }
        }

        float nearest(float target, float previous) {
            float best = Float.NaN;
            for (int i = 0; i < size; i += 2) {
                float y = Math.clamp(target, bounds[i], bounds[i + 1]);
                if (!Float.isFinite(best) || Math.abs(y - target) < Math.abs(best - target)
                        || Math.abs(y - target) == Math.abs(best - target)
                        && Math.abs(y - previous) < Math.abs(best - previous)) best = y;
            }
            return best;
        }

        /** 区间内必须能走完整段。先按通道分段，再从未来事件反推可接续的起点。 */
        void backward(Bands start, Bands corridor, Bands end, float up, float down) {
            size = 0;
            for (int k = 0; k < corridor.size; k += 2) {
                float floor = corridor.bounds[k], roof = corridor.bounds[k + 1];
                for (int i = 0; i < start.size; i += 2) {
                    for (int j = 0; j < end.size; j += 2) {
                        float lo = Math.max(floor, end.bounds[j]), hi = Math.min(roof, end.bounds[j + 1]);
                        if (lo > hi) continue;
                        add(Math.max(start.bounds[i], Math.max(floor, lo - up)),
                                Math.min(start.bounds[i + 1], Math.min(roof, hi + down)));
                    }
                }
            }
        }

        /** 反算末端关节点。链长给出必要条件，不能代替关节限位和最终姿态求解。 */
        boolean reach(FootGaitCoordinator.FootInput leg, double dx, double dz, double ground, float yaw) {
            double length = leg.chainLength;
            double joint = ground + leg.tipAboveSole;
            if (leg.proximalReach > 0 && Float.isFinite(yaw)) {
                double c = Math.cos(yaw), s = Math.sin(yaw);
                dx += c * leg.ankleX - s * leg.ankleZ;
                dz += s * leg.ankleX + c * leg.ankleZ;
                joint += leg.ankleY;
                length = leg.proximalReach;
            }
            double square = length * length - dx * dx - dz * dz;
            if (!(square >= 0) || !Double.isFinite(leg.rootY) || !Double.isFinite(joint)) return false;
            double mid = joint - (leg.hipY - leg.rootY), radius = Math.sqrt(square);
            clip((float) (mid - radius), (float) (mid + radius));
            return size != 0;
        }
    }

    private static final class Event {
        float seconds;
        final Bands allowed = new Bands(), approach = new Bands();
    }

    private final ArrayList<Event> events = new ArrayList<>();
    private int used;
    private final Bands a = new Bands(), b = new Bands();
    boolean feasible;
    float target;

    void reset() {
        used = 0;
        feasible = true;
        target = Float.NaN;
        at(0f);
    }

    private Event event(float seconds) {
        int i = 0;
        while (i < used && events.get(i).seconds < seconds) i++;
        if (i < used && events.get(i).seconds == seconds) return events.get(i);
        if (used == events.size()) events.add(new Event());
        var item = events.get(used);
        for (int j = used++; j > i; --j) events.set(j, events.get(j - 1));
        events.set(i, item);
        item.seconds = seconds;
        item.allowed.all();
        item.approach.all();
        return item;
    }

    Bands at(float seconds) { return event(seconds).allowed; }
    Bands approach(float seconds) { return event(seconds).approach; }

    /** 无法接续时保留当步支点，未来约束交给下一次规划。下行以实测竖速和重力限制。 */
    float project(float desired, float previous, float upRate, float downRate, float vy, float gravity) {
        Bands next = events.get(used - 1).allowed;
        for (int i = used - 1; i > 0; i--) {
            var now = events.get(i - 1);
            var future = events.get(i);
            var result = next == a ? b : a;
            float dt = future.seconds - now.seconds;
            float fall = Math.max(0f, (.5f * gravity * (future.seconds + now.seconds) - vy) * dt);
            result.backward(now.allowed, future.approach, next, upRate * dt, downRate * dt + fall);
            next = result;
        }
        target = next.nearest(desired, previous);
        feasible = Float.isFinite(target);
        if (!feasible) target = events.get(0).allowed.nearest(desired, previous);
        return target;
    }
}
