package io.github.sweetzonzi.arms_core.common.control;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;

/**
 * 每条腿独立的接触状态。调度器保证踏面交接，只有回撤与可达范围同时允许的部分锁在世界坐标。
 * 这里的承重是由运动学估算的约束区间，不测量接触力，也不驱动身体和动画时钟。
 */
final class WalkContact {
    private WalkCycle clip;
    private double start, correctionX, correctionZ;
    private double releaseX, releaseZ;
    private boolean released;
    private float settleSeconds, settleProgress, settleLift;
    double exitX, exitZ;
    private float approach, swingSpan, peakLift;
    private float span, fade;
    float lift;
    double anchorX, anchorZ;
    float weight;
    boolean limited;

    void clear() {
        clip = null;
        released = false;
        settleSeconds = settleProgress = settleLift = 0;
        exitX = exitZ = 0;
        weight = lift = 0;
        limited = false;
    }

    boolean canYield(WalkStepPlan plan) {
        return clip != null && plan.follows(clip);
    }

    boolean ended(double clock) {
        return clip != null && clock - start >= span;
    }

    /** 离开锁定后已经经过的过渡不能在起摆时重放。提前起摆则只扣除确实走过的部分。 */
    float remainingRelease(double clock, float fallback) {
        if (clip == null || !(approach > 0)) return fallback;
        float elapsed = Math.clamp((float) (clock - start) - (span - fade), 0f, fade);
        return Math.max(0, approach - elapsed);
    }

    void begin(WalkStepPlan plan, FootState st, double clock) {
        if (st.track.samples().isEmpty()) return;
        clip = st.clip;
        start = clock;
        span = plan.support(st.track, st.window);
        approach = st.entrySpan > 0 ? st.span * st.contactBlend : 0;
        // 跨事件的摆动已经承诺了锁定起点。落地时重新估计弧长会让足端在两条曲线间跳变。
        fade = approach > 0 ? st.entrySpan : (span - plan.lockSpan(st, span)) * 0.5f;
        swingSpan = st.span;
        peakLift = st.peakLift;
        anchorX = st.targetX;
        anchorZ = st.targetZ;
        releaseX = plan.rootX;
        releaseZ = plan.rootZ;
        if (approach > 0) {
            // 触地处的伸展投影或踏面修正只在余程内消退，首样本必须衔接实际到达的位置。
            st.path.swing(st, 1f);
            correctionX = st.targetX - st.path.x;
            correctionZ = st.targetZ - st.path.z;
            anchorX = st.endX;
            anchorZ = st.endZ;
        }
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
            // 制动或反向时相位时钟可能在滚入、滚出中途消失。保持当前水平位置，
            // 按离锁定边界还剩的时间落下，不能在失去片段的那一帧把脚砸到地面。
            if (clip != null) {
                settleLift = lift;
                settleProgress = 0;
                clip = null;
                exitX = exitZ = 0;
                limited = false;
            }
            anchorX = st.targetX;
            anchorZ = st.targetZ;
            if (settleLift > 0 && settleSeconds > 0) {
                settleProgress = Math.min(1, settleProgress + plan.stepSeconds / settleSeconds);
                lift = settleLift * (1 - smoothstep(settleProgress));
                st.targetTipY = st.targetGroundY + in.tipAboveSole + lift;
            }
            if (!(lift > 0)) {
                clear();
                weight = 1;
            }
            // 从静止、转步或另一片段继承的支点也可能被迫等另一脚落地。行进时从
            // 可达边界退让，避免在解锁瞬间才把一个腿长以外的旧支点投影回摆动轨迹。
            if (plan.travelling()) constrain(plan, in, st, anchorX, anchorZ);
            return;
        }
        weight = lockWeight(clock);
        double x = anchorX, z = anchorZ;
        lift = 0;
        if (weight == 1) {
            releaseX = plan.rootX;
            releaseZ = plan.rootZ;
        }
        if (approach > 0 && weight < 1) {
            float age = Math.min(span, (float) (clock - start));
            float left = Math.max(0, fade - Math.min(age, span - age));
            settleSeconds = left * clip.period() / plan.rate();
            float tail = left / (swingSpan + fade);
            if (age < fade) {
                st.path.arrive(age, swingSpan);
                float remaining = smoothstep(left / fade);
                x = st.path.x + correctionX * remaining;
                z = st.path.z + correctionZ * remaining;
            } else if (released) {
                // 下一步仍未获准，不能再用整段等待时间的位移继续拖动支点。
                x = st.targetX;
                z = st.targetZ;
                exitX = exitZ = 0;
            } else if (left > 0) {
                // 解锁后已有净空，但下一步还没有选定落点。仅用这段时间内已发生的根位移，
                // 让原片无法表达的侧向、反向运动从静止平滑过渡到随根移动。
                released = age == span;
                st.path.release(plan.rootX - releaseX, plan.rootZ - releaseZ, plan.yaw);
                float u = left / fade;
                // 积分 smoothstep 速度得到位移，交接时的切线以米/相位保存。
                double fraction = u * u * (1 - 0.5 * u);
                x += st.path.x * fraction;
                z += st.path.z * fraction;
                double rate = smoothstep(u) / left;
                exitX = st.path.x * rate;
                exitZ = st.path.z * rate;
            }
            lift = clearanceHeight(peakLift * (float) Math.sin(Math.PI * tail), (1 - weight) * in.animationLift());
        }
        st.targetTipY = st.targetGroundY + in.tipAboveSole + lift;
        constrain(plan, in, st, x, z);
    }

    /**
     * 物理线程按真实髋高复核足端可达性。带踝点的链检查近端可达球，球足和轮心直接检查末端。
     *
     * @param plan 本步根位置、朝向及腾空许可
     * @param in 本腿的髋位、链长与踏面采样
     * @param st 待更新的接触目标
     * @param x 候选足心世界 X（m）
     * @param z 候选足心世界 Z（m）
     */
    private void constrain(WalkStepPlan plan, FootInput in, FootState st, double x, double z) {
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
        if (limited) exitX = exitZ = 0;
        if (limited && horizontal > 0) {
            // 只有够不到支点时才调整回收方向。先避开机身中线，再按髋部可达范围收短。
            float width = canYield(plan) ? st.releaseWidth(plan, in) : 0f;
            if (width > 0 && budget > 0) {
                double side = Math.signum(in.restOffsetX);
                double nx = -Math.cos(plan.yaw) * side, nz = -Math.sin(plan.yaw) * side;
                double inset = width - nx * (x - plan.rootX) - nz * (z - plan.rootZ);
                if (inset > 0) {
                    dx += nx * inset;
                    dz += nz * inset;
                    horizontal = dx * dx + dz * dz;
                }
            }
            double scale = horizontal > budget ? Math.sqrt(Math.max(0, budget) / horizontal) : 1;
            x = cx + dx * scale;
            z = cz + dz * scale;
        }
        if (x == st.targetX && z == st.targetZ) return;
        float floor = in.surfaceSampler.sample(x, z);
        if (!Float.isFinite(floor) || Math.abs(floor - st.targetGroundY) > WalkSwingPlanner.FLAT_THRESHOLD) {
            // 不沿释放轨迹滑下台阶，旧踏面失效由协调器处理。
            limited = true;
            exitX = exitZ = 0;
            return;
        }
        st.targetX = x;
        st.targetZ = z;
        st.targetGroundY = floor;
        st.targetTipY = floor + in.tipAboveSole + lift;
    }
}
