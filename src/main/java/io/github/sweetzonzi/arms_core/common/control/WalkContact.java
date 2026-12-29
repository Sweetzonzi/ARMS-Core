package io.github.sweetzonzi.arms_core.common.control;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;

/**
 * 每条腿独立的接触状态。调度器保证踏面交接，只有回撤与可达范围同时允许的部分锁在世界坐标。
 * 这里的承重是由运动学估算的约束区间，不测量接触力，也不驱动身体和动画时钟。
 */
final class WalkContact {
    private WalkCycle clip;
    private double start, lastSample, referenceX, referenceZ, remainingX, remainingZ;
    private double rollX, rollZ;
    private float approach, swingSpan, pathSpan, peakLift;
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
        approach = st.entrySpan > 0 ? st.span * st.contactBlend : 0;
        // 跨事件的摆动已经承诺了锁定起点。落地时重新估计弧长会让足端在两条曲线间跳变。
        fade = approach > 0 ? st.entrySpan : (span - plan.lockSpan(st, span)) * 0.5f;
        centerX = st.centerX;
        centerZ = st.centerZ;
        scale = st.strideScale;
        swingSpan = st.span;
        pathSpan = st.span * (1 - st.redirectProgress);
        peakLift = st.peakLift;
        // 踏面或伸展投影改变了落点时，脚不能贴地追赶原计划。腾空步只继续已经开始的余程。
        anchorX = approach > 0 ? st.endX : st.targetX;
        anchorZ = approach > 0 ? st.endZ : st.targetZ;
        remainingX = st.targetX - anchorX;
        remainingZ = st.targetZ - anchorZ;
        sampleRoll(plan, in, clock, true);
    }

    /** 在随身体转动的坐标系中比较原片回撤和整机实际平移。偏航扫过的圆弧不算脚的主动位移。 */
    private void sampleRoll(WalkStepPlan plan, FootInput in, double clock, boolean reset) {
        double adjust = plan.strideAdjustment(in, centerX, centerZ, scale);
        double x = in.animX - plan.rootX + adjust * plan.vx;
        double z = in.animZ - plan.rootZ + adjust * plan.vz;
        double cos = Math.cos(plan.yaw), sin = Math.sin(plan.yaw);
        double localX = cos * x + sin * z, localZ = cos * z - sin * x;
        if (reset) {
            referenceX = localX;
            referenceZ = localZ;
            rollX = rollZ = 0;
        } else {
            // 同一时刻复核不同踏面不能重复积分身体位移。
            if (clock > lastSample) {
                referenceX -= (cos * plan.vx + sin * plan.vz) * plan.stepSeconds;
                referenceZ -= (cos * plan.vz - sin * plan.vx) * plan.stepSeconds;
            }
            rollX = localX - referenceX;
            rollZ = localZ - referenceZ;
        }
        lastSample = clock;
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
        double x = anchorX, z = anchorZ;
        // 跨触地事件的摆动已有水平余程。等它结束后再接手，避免同一段回撤计算两次。
        if (weight == 1) {
            sampleRoll(plan, in, clock, true);
        } else if (clock > start && (approach == 0 || clock - start >= fade)) {
            sampleRoll(plan, in, clock, false);
            double c = Math.cos(st.plantedYaw), s = Math.sin(st.plantedYaw);
            x += (c * rollX - s * rollZ) * (1 - weight);
            z += (s * rollX + c * rollZ) * (1 - weight);
        }
        lift = 0;
        if (approach > 0 && weight < 1) {
            float age = Math.min(span, (float) (clock - start));
            float left = Math.max(0, fade - Math.min(age, span - age));
            float tail = left / (swingSpan + fade);
            if (age < fade) {
                float portion = smoothstep(left / (pathSpan + fade)) / smoothstep(fade / (pathSpan + fade));
                x += remainingX * portion;
                z += remainingZ * portion;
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
