package io.github.sweetzonzi.arms_core.common.control;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;

/**
 * 每条腿独立的接触状态。调度器保证踏面交接，只有回撤与可达范围同时允许的部分锁在世界坐标。
 * 这里的承重是由运动学估算的约束区间，不测量接触力，也不驱动身体和动画时钟。
 */
final class WalkContact {
    private WalkCycle clip;
    private double start, referenceX, referenceZ, initialX, initialZ;
    private float approach, swingSpan, peakLift;
    private float centerX, centerZ, scale;
    private float span, fade;
    float lift;
    double anchorX, anchorZ;
    float weight;
    boolean limited;

    void clear() {
        clip = null;
        weight = lift = 0;
        limited = false;
    }

    boolean canYield(WalkStepPlan plan) {
        return clip != null && plan.follows(clip);
    }

    /** 离开锁定后已经经过的过渡不能在起摆时重放。提前起摆则只扣除确实走过的部分。 */
    float remainingRelease(double clock, float fallback) {
        if (clip == null || !(approach > 0)) return fallback;
        float elapsed = Math.clamp((float) (clock - start) - (span - fade), 0f, fade);
        return Math.max(0, approach - elapsed);
    }

    void begin(WalkStepPlan plan, FootInput in, FootState st, double clock) {
        if (st.track.samples().isEmpty()) return;
        clip = st.clip;
        start = clock;
        span = plan.support(st.track, st.window);
        fade = (span - plan.lockSpan(st, span)) * 0.5f;
        approach = st.entrySpan > 0 ? st.span * st.contactBlend : 0;
        centerX = st.centerX;
        centerZ = st.centerZ;
        scale = st.strideScale;
        // 在落地事件两侧连续取样同一条空间曲线。下一步的候选搜索可以改写 FootState 的起点。
        initialX = approach > 0 ? st.startX : st.targetX;
        initialZ = approach > 0 ? st.startZ : st.targetZ;
        swingSpan = st.span * (1 - st.redirectProgress);
        peakLift = st.peakLift;
        anchorX = st.endX;
        anchorZ = st.endZ;
        referenceX = in.animX;
        referenceZ = in.animZ;
    }

    /** 锁定内核两侧各用剩余半窗交接。即使调度推迟起摆，也不会重复进入同一个内核。 */
    float lockWeight(double clock) {
        float age = (float) (clock - start);
        if (age < 0) return 0;
        if (!(fade > 0)) return age < span ? 1 : 0;
        // 交接可能跨过事件所在物理步。起摆尚未提交时停在释放边界。
        age = Math.min(age, span);
        return 1 - smoothstep((fade - Math.min(age, span - age)) / (approach > 0 ? approach : fade));
    }

    void apply(WalkStepPlan plan, FootInput in, FootState st, double clock) {
        if (!canYield(plan)) {
            // 换片、制动从最后一个有效位置接手，禁止跳回此前的固定锚点。
            clear();
            weight = 1;
            anchorX = st.targetX;
            anchorZ = st.targetZ;
            return;
        }
        weight = lockWeight(clock);
        // 取混合后足端的相对位移。触地以规划点为起点，进入承重后以最近一次锁定的姿态为释放起点。
        if (weight == 1) {
            referenceX = in.animX;
            referenceZ = in.animZ;
        }
        boolean entering = clock - start < span * 0.5f;
        double freeX, freeZ;
        if (approach > 0) {
            double adjust = plan.strideAdjustment(in, centerX, centerZ, scale);
            freeX = in.animX + adjust * plan.vx;
            freeZ = in.animZ + adjust * plan.vz;
        } else {
            freeX = (entering ? initialX : anchorX) + (in.animX - referenceX);
            freeZ = (entering ? initialZ : anchorZ) + (in.animZ - referenceZ);
        }
        double x = anchorX + (freeX - anchorX) * (1 - weight);
        double z = anchorZ + (freeZ - anchorZ) * (1 - weight);
        lift = 0;
        if (approach > 0 && weight < 1) {
            float age = Math.min(span, (float) (clock - start));
            float left = Math.max(0, fade - Math.min(age, span - age));
            float tail = left / (swingSpan + fade);
            if (entering) {
                float correction = weight * smoothstep(tail);
                x += (initialX - anchorX) * correction;
                z += (initialZ - anchorZ) * correction;
            }
            float height = (float) Math.max(0, in.animY - st.targetGroundY - in.tipAboveSole);
            lift = clearanceHeight(peakLift * (float) Math.sin(Math.PI * tail), (1 - weight) * height);
        }
        st.targetTipY = st.targetGroundY + in.tipAboveSole + lift;
        // 用真实髋高复核。带踝点的链检查近端可达球，球足和轮心直接检查末端。
        double cx = in.hipX, cz = in.hipZ, height = in.hipY - st.targetTipY;
        double reach = in.chainLength;
        if (in.proximalReach > 0 && Float.isFinite(st.plantedYaw)) {
            double cos = Math.cos(st.plantedYaw), sin = Math.sin(st.plantedYaw);
            cx += cos * in.ankleX - sin * in.ankleZ;
            cz += sin * in.ankleX + cos * in.ankleZ;
            height -= in.ankleY;
            reach = in.proximalReach;
        }
        reach *= WalkSwingPlanner.MAX_REACH_RATIO;
        double dx = x - cx, dz = z - cz;
        double horizontal = dx * dx + dz * dz;
        double budget = reach * reach - height * height;
        limited = horizontal > budget;
        if (limited && horizontal > 0) {
            double scale = Math.sqrt(Math.max(0, budget) / horizontal);
            x = cx + dx * scale;
            z = cz + dz * scale;
        }
        if (x == st.targetX && z == st.targetZ) return;
        float floor = in.surfaceSampler.sample(x, z);
        if (!Float.isFinite(floor) || Math.abs(floor - st.targetGroundY) > WalkSwingPlanner.FLAT_THRESHOLD) {
            // 不沿释放轨迹滑下台阶，旧踏面失效由协调器处理。
            limited = true;
            return;
        }
        st.targetX = x;
        st.targetZ = z;
        st.targetGroundY = floor;
        st.targetTipY = floor + in.tipAboveSole + lift;
    }
}
