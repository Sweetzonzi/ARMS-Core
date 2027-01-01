package io.github.sweetzonzi.arms_core.common.control;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 装配物理线程上的 WALK 接触状态。一次装配只维护一份支撑锚点和在途摆动，
 * 片段、速度、运动方向发生变化时均从上一物理步的脚位继续。
 */
final class FootGaitCoordinator {
    /** 停步收步死区（相对链长 L）：足端在死区内保持当前支点。 */
    static final float SETTLE_DEADZONE_RATIO = 0.16f;
    /** 站立或缓动期间因水平位移误差主动触发迈步的阈值（相对链长 L）。 */
    static final float STEP_TRIGGER_RADIUS_RATIO = 0.26f;
    /** 站立或原地转向期间因相对躯干偏航扭角触发迈步的阈值（rad，40°），既避免高频小碎步，又给髋部 ±45° 限位留出跨阶余量。 */
    static final float STEP_TRIGGER_YAW = (float) Math.toRadians(40);
    /** 转向停下后另一只脚收步对齐朝向的偏航死区（rad，18°）。 */
    static final float SETTLE_YAW_DEADZONE = (float) Math.toRadians(18);
    /** 起落点相对根中心张角超过该阈值（rad，20°）时沿圆弧外推水平路径，避免切过承重腿。 */
    private static final float TURN_ARC_MIN_ANGLE = (float) Math.toRadians(20);
    /** 支撑脚相对髋部水平投影的最大允许伸展比例（相对链长 L），超限必须收步；竖直行程交由 LegHeight 协调骨盆高度。 */
    static final float MAX_STAND_HORIZ_REACH_RATIO = 0.70f;
    /** 停步后单脚平地收步时的最大柔和抬脚高度（m，基准腿长 1 m，大机体等比例放大）；小幅转脚按步距线性缩低。 */
    static final float SETTLE_MIN_LIFT = 0.06f;
    /** 原地小幅转脚在纯平地上的保底抬脚高度（m，基准腿长 1 m），轻贴地掠过避免高抬腿踏步感。 */
    static final float PIVOT_MIN_LIFT = 0.025f;
    /** 支撑点地面发生突变时的失效容差（m）。 */
    static final float MAX_SURFACE_JUMP = 0.06f;
    static final float MIN_SWING_FRACTION = 0.18f;
    static final float MIN_SWING_SECONDS = 0.08f;
    static final float TURNING_RATE = 0.10f;
    private final WalkHeightPlan.Bands candidate = new WalkHeightPlan.Bands();

    enum Mode {
        INACTIVE,
        PLANTED,
        SWINGING
    }

    @FunctionalInterface
    interface SurfaceSampler {
        /** 探测水平坐标 (x, z) 对应的静态踏面高度 Y（不含轮半径与倾角补偿），无有效踏面返回 NaN。 */
        float sample(double x, double z);
    }

    @FunctionalInterface
    interface LandingSampler {
        float sample(double x, double z, float remaining, float yaw);
    }

    /** 单条腿在本物理步送入协调器的快照。 */
    static final class FootInput {
        boolean available;
        /** 自然足印缺地时，落点须在当前站高下可达，不能依赖整机迁就悬空腿。 */
        boolean missingTread;
        float halfWidth;
        float chainLength;
        float tipAboveSole;
        // 中性接触帧中从足端到最后主动枢轴的向量。仅用于评估优先姿态的余量。
        float ankleX, ankleY, ankleZ, proximalReach;
        double hipX, hipY, hipZ, rootY = Double.NaN;
        float gravity, massFraction;
        double animX, animY, animZ, animGroundY;
        double restX, restZ;
        boolean hasRestOffset;
        float restOffsetX, restOffsetZ;
        String hip;
        LandingSampler landingSampler;
        SurfaceSampler surfaceSampler;
        /** 摆动中点用单射线估计障碍高度，脚掌边缘允许短暂穿入台阶。 */
        SurfaceSampler floorSampler;

        /** 只取原片相对自身地面的抬脚量。台阶高差由轨迹处理，根的物理起伏也不再计入。 */
        float animationLift() {
            return (float) Math.max(0, animY - animGroundY - tipAboveSole);
        }

        /** 自然站位落空时，允许在本侧收窄站距。沿可用站距的偏差不触发反复收步。 */
        double stanceError(double x, double z, float yaw) {
            double dx = x - restX, dz = z - restZ;
            if (missingTread && hasRestOffset && halfWidth > 0 && halfWidth < Math.abs(restOffsetX)) {
                double c = Math.cos(yaw), s = Math.sin(yaw), side = Math.signum(restOffsetX);
                double offset = side * Math.clamp(side * (c * dx + s * dz), 0, Math.abs(restOffsetX) - halfWidth);
                dx -= c * offset;
                dz -= s * offset;
            }
            return Math.hypot(dx, dz);
        }
    }

    /** 协调器对单条腿的本步输出。 */
    static final class FootState {
        Mode mode = Mode.INACTIVE;
        double targetX, targetGroundY, targetTipY, targetZ;
        float plantedYaw = Float.NaN;
        boolean needsSettle;
        // 摆动段内部状态
        double startX, startGroundY, startZ;
        double startSide;
        double endX, endGroundY, endZ;
        double swingCenterX = Double.NaN, swingCenterZ = Double.NaN;
        float targetYaw = Float.NaN;
        float obstacleGroundY = Float.NaN;
        float progress;
        float duration, span, redirectProgress;
        int window;
        // 本次目标支撑窗在装配根坐标系的中点。取时重定向只改变行程，不缩放站位。
        float centerX, centerZ, landingY;
        float sampleEnd, sampleSpan;
        long sequence;
        /** 当前物理步从摆动转入有效支撑的步序号，同步腿组以腿标识区分。 */
        long contact;
        final WalkContact support = new WalkContact();
        final WalkFootPath path = new WalkFootPath();
        boolean travel, keepSide, narrow;
        float entrySpan, peakLift;
        // 支撑约束在离地和触地两端的作用范围，按实际支撑半窗占本次摆动的比例计。
        float contactBlend, releaseBlend, strideScale = 1f, initialLift;
        @Nullable WalkCycle clip;
        @Nullable WalkCycle.Foot track;
        final WalkSwingPlanner terrain = new WalkSwingPlanner();

        float stanceWidth(FootInput in) {
            if (narrow) return in.halfWidth;
            float idle = Math.abs(in.restOffsetX);
            return travel && track != null ? Math.min(idle, Math.abs(centerX)) : idle;
        }

        /**
         * 物理线程计算换脚时足心在本侧需要保留的横向距离。连续支撑时外脚须等另一脚着地，
         * 让出半个脚掌的宽度，窄站姿以自身站宽为限。
         *
         * @param plan 本步的移动与腾空许可
         * @param in 本腿的站位与足底尺寸
         * @return 交接时的横向距离（m），允许腾空或缺少站位时为零
         */
        float releaseWidth(WalkStepPlan plan, FootInput in) {
            if (!keepSide || !in.hasRestOffset || !plan.travelling() || plan.permitsFlight()) return 0f;
            return Math.min(in.halfWidth, stanceWidth(in));
        }

        /** 从摆动末段到锁定起点用同一条曲线，触地事件两侧不能各做一轮减速。 */
        float approachPose(float u) {
            return smoothstep((1 - u + entrySpan / span) / contactBlend);
        }

        /** 摆动最后一刻和接触第一刻用同一净空做可达性投影。 */
        float entryLift(FootInput in) {
            if (!(entrySpan > 0)) return 0;
            float tail = entrySpan / (span + entrySpan);
            return clearanceHeight(peakLift * (float) Math.sin(Math.PI * tail), approachPose(1) * in.animationLift());
        }

        float remaining() {
            return (1f - progress) * duration;
        }

        boolean leavingPose(WalkStepPlan plan) {
            return travel && !plan.travelling() || contactBlend > 0f && !plan.follows(clip);
        }

        float handoffDuration() {
            return Math.max(MIN_SWING_SECONDS, remaining());
        }

        float heading() {
            if (mode != Mode.SWINGING) return plantedYaw;
            return plantedYaw + wrapAngle(targetYaw - plantedYaw) * smoothstep(progress);
        }

        void reset() {
            mode = Mode.INACTIVE;
            plantedYaw = Float.NaN;
            needsSettle = false;
            swingCenterX = Double.NaN;
            swingCenterZ = Double.NaN;
            targetYaw = Float.NaN;
            obstacleGroundY = Float.NaN;
            progress = 0f;
            duration = 0f;
            window = 0;
            sequence = contact = 0;
            support.clear();
            travel = keepSide = narrow = false;
            entrySpan = 0;
            clip = null;
            track = null;
            terrain.clear();
            path.clear();
        }
    }

    private final List<FootState> states = new ArrayList<>();
    final WalkStepPlan plan = new WalkStepPlan();
    final WalkScheduler scheduler = new WalkScheduler();
    private boolean prepared;
    private boolean initialized;
    private boolean wasTravelling;
    private boolean wasTurning;
    private float swingFraction;
    private int lastSwungIndex = -1;

    void clear() {
        clearSteps();
        plan.clear();
    }

    /**
     * 物理线程在创建本步计划前检查上一步的步态。行进结束时，双脚即使都已落地也要先复核站位。
     *
     * @return 有行进步态、在途摆腿或待调支点时为真，腿部任务被中断后为假
     */
    boolean hasStepsToSettle() {
        if (wasTravelling) return true;
        for (int i = 0; i < states.size(); i++) {
            var st = states.get(i);
            if (st.mode == Mode.SWINGING || (st.mode == Mode.PLANTED && st.needsSettle)) return true;
        }
        return false;
    }

    /** 物理线程释放各腿的锁定与摆动历史，保留本步地形预判使用的运动轨迹。 */
    private void clearSteps() {
        for (int i = 0; i < states.size(); i++) states.get(i).reset();
        initialized = prepared = false;
        scheduler.clear();
        wasTravelling = false;
        wasTurning = false;
        lastSwungIndex = -1;
    }

    /**
     * 物理线程在滑行期间按动画足端的水平位置逐脚探地。支撑面只约束高度和朝向，
     * 踏面缺失时释放该脚，停稳或起步时从当前站位建立接触。
     *
     * @param inputs 本步已采样基础动画的各腿输入，位置单位为米
     */
    void followTerrain(List<FootInput> inputs) {
        clearSteps();
        for (int i = 0; i < inputs.size(); i++) {
            var in = inputs.get(i);
            if (!in.available) continue;
            float ground = in.surfaceSampler.sample(in.animX, in.animZ);
            if (Float.isFinite(ground)) plantAt(state(i), in.animX, ground, in.animZ, in.tipAboveSole, plan.yaw);
        }
    }

    /** 最近一次在停步收步或原地踏步中摆动落稳的腿下标，无记录时返回 -1。 */
    int lastSwungIndex() {
        return lastSwungIndex;
    }

    /** 按单摆固有周期 √L 缩放基础补步时长，短腿轻快、长腿沉稳。 */
    static float stepDuration(float chainLength) {
        return stepDuration(chainLength, 0.5 * (Float.isFinite(chainLength) && chainLength > 0f ? chainLength : 1f), 0f);
    }

    /** 按腿长自然摆频 √L 与步距比例共同决定收步时长：小幅收步轻快，大跨步与长腿更沉稳。 */
    static float stepDuration(float chainLength, double stepDistance) {
        return stepDuration(chainLength, stepDistance, 0f);
    }

    /** 按腿长 √L、步距比例与机体偏航角速度共同决定补步时长：转脚贴近前进步行摆腿节奏（~0.35 s），仅高速旋转时平滑提速。 */
    static float stepDuration(float chainLength, double stepDistance, float yawRate) {
        float l = Float.isFinite(chainLength) && chainLength > 0f ? chainLength : 1f;
        float sqrtL = (float) Math.sqrt(l);
        float absOmega = Float.isFinite(yawRate) ? Math.abs(yawRate) : 0f;
        if (absOmega > 0.35f) {
            // 原地/慢速转向：单步目标覆盖约 45° 转角，时长落在 [0.16√L, 0.38√L]（常人慢转约 0.35 s，匹配前进步行步频）。
            float minTurn = Math.clamp(0.16f * sqrtL, 0.14f, 0.32f);
            float maxTurn = Math.clamp(0.38f * sqrtL, 0.32f, 0.72f);
            return Math.clamp((float) (Math.toRadians(45) / absOmega), minTurn, maxTurn);
        }
        float base = Math.clamp(0.24f * sqrtL, 0.20f, 0.48f);
        float distScale = Double.isFinite(stepDistance)
                ? Math.clamp((float) (0.58 + 0.84 * (stepDistance / l)), 0.70f, 1.15f) : 1f;
        return base * distScale;
    }

    FootState state(int index) {
        ensureCapacity(index + 1);
        return states.get(index);
    }

    private void ensureCapacity(int size) {
        while (states.size() < size) states.add(new FootState());
    }

    /** 物理线程在骨骼采样前调用，只读支点并产生本步候选。 */
    void prepare(List<FootInput> inputs, float dt) {
        ensureCapacity(inputs.size());
        plan.measureStride(inputs);
        plan.prepareTiming();
        scheduler.begin(this, inputs, dt);
        prepared = true;
    }

    /** 基础姿态给出真实髋位与足底几何后复核，推进和提交各一次。 */
    void advance(List<FootInput> inputs, float dt, float groundY) {
        int count = inputs.size();
        ensureCapacity(count);
        if (count == 0 || !Float.isFinite(groundY)) {
            clear();
            return;
        }
        if (!Float.isFinite(dt) || dt < 0f) dt = 0f;
        boolean turning = Math.abs(plan.omega) > TURNING_RATE;
        boolean stopping = (wasTravelling && !plan.travelling()) || (wasTurning && !turning);
        wasTurning = turning;
        wasTravelling = plan.travelling();

        if (!prepared) prepare(inputs, dt);
        prepared = false;
        // 同时摆动的支路共用整机的竖直支撑余量，在逐脚提交前汇总以免依赖遍历顺序。
        float swingingMass = 0;
        for (int i = 0; i < count; i++) {
            if (inputs.get(i).available && states.get(i).mode == Mode.SWINGING) {
                swingingMass += inputs.get(i).massFraction;
            }
        }
        swingFraction = Math.min(1, swingingMass);
        int planted = 0, swinging = 0;
        for (int i = 0; i < count; i++) {
            var in = inputs.get(i);
            var st = states.get(i);
            if (!in.available || !(in.chainLength > 0f)) {
                st.reset();
                continue;
            }
            st.contact = 0;
            if (!initialized) plantAtRestOrAnim(in, st, plan.yaw);
            if (st.mode == Mode.PLANTED) {
                float surf = in.surfaceSampler.sample(st.targetX, st.targetZ);
                if (!Float.isFinite(surf) || Math.abs(surf - st.targetGroundY) > MAX_SURFACE_JUMP) {
                    st.support.clear();
                    st.mode = Mode.INACTIVE;
                    st.needsSettle = true;
                } else {
                    st.targetGroundY = surf;
                    st.targetTipY = surf + in.tipAboveSole;
                }
            } else if (st.mode == Mode.SWINGING) {
                advanceSwing(in, st, dt);
                if (st.mode == Mode.PLANTED) {
                    lastSwungIndex = i;
                    st.contact = st.sequence;
                    if (st.track != null && plan.follows(st.clip)) {
                        st.support.begin(plan, st, scheduler.clock());
                    }
                }
            }
            if (st.mode == Mode.PLANTED) {
                // 先按实测髋位把落点收回同一踏面的可达范围，再决定能否接续支撑。
                st.support.apply(plan, in, st, scheduler.clock());
                if (in.missingTread && !fitsHeight(in, in.hipX - st.targetX, in.hipZ - st.targetZ,
                        st.targetGroundY, st.plantedYaw)) {
                    st.reset();
                } else planted++;
            }
            if (st.mode == Mode.SWINGING) swinging++;
            if (stopping && st.mode != Mode.INACTIVE) st.needsSettle = true;
        }
        initialized = true;
        if (planted == 0 && swinging == 0 && !plan.permitsFlight()) {
            int anchor = pickBestImmediatePlant(inputs);
            if (anchor >= 0 && plantAtRestOrAnim(inputs.get(anchor), states.get(anchor), plan.yaw)) planted++;
        }

        if (scheduler.enabled() && commitGroup(inputs, planted, groundY)) return;
        if (swinging > 0 && !plan.travelling()) return;
        int candidate = recover(inputs, groundY);
        if (candidate < 0) candidate = pickAdjustment(inputs, planted);
        if (candidate < 0) return;
        var in = inputs.get(candidate);
        var st = states.get(candidate);
        if (st.mode == Mode.INACTIVE || prepareStep(in, st, groundY)) {
            if (!st.travel && in.proximalReach > 0 && planted == 2) {
                // 另一脚要独撑到本脚落地。若届时踝点会越界，先缩短交接时间，再重算未来落点。
                for (int j = 0; j < inputs.size(); j++) {
                    if (j == candidate || states.get(j).mode != Mode.PLANTED) continue;
                    var other = inputs.get(j);
                    var fixed = states.get(j);
                    if (plan.supportExcess(other, fixed, 0) > 0 ||
                            plan.supportExcess(other, fixed, st.duration) == 0) continue;
                    float old = st.duration;
                    float deadline = plan.deadline(other, fixed, old);
                    st.duration = Math.clamp(deadline, MIN_SWING_SECONDS, Math.max(old, MIN_SWING_SECONDS));
                    if (st.duration < old && !retarget(in, st, st.duration, true, 0)) st.duration = old;
                }
            }
            scheduler.slot(candidate).reason = WalkScheduler.Reason.ADJUST;
            startStepSwing(in, st, scheduler.nextSequence());
            for (int j = 0; j < count; j++) {
                if (states.get(j).mode == Mode.PLANTED) states.get(j).needsSettle = true;
            }
        } else if (st.mode == Mode.PLANTED && plan.permitsFlight()
                && !reachable(in, st.targetX, st.targetTipY, st.targetZ)) {
            // 悬空处既没有可达的新踏面，又已经够不到旧支点。释放锁定，避免从腿长之外起摆。
            st.reset();
        }
    }

    /** 无步态轨道时，只有找到可达踏面的悬空腿才优先补步。 */
    private int recover(List<FootInput> inputs, float groundY) {
        int best = -1;
        double distance = -1;
        for (int i = 0; i < inputs.size(); i++) {
            var st = states.get(i);
            if (st.mode != Mode.INACTIVE) continue;
            var in = inputs.get(i);
            if (!in.available || !(in.chainLength > 0) || plan.travelling() && plan.track(in) != null) continue;
            if (!prepareStep(in, st, groundY)) continue;
            double d = horizontalError(st.startX, st.startZ, st.endX, st.endZ);
            if (d > distance) {
                distance = d;
                best = i;
            }
        }
        return best;
    }

    /** 先确认整组的地面与可达性，再提交可用成员。未命中者不消费事件。 */
    private boolean commitGroup(List<FootInput> inputs, int planted, float groundY) {
        int count = 0, usable = 0;
        int hold = -1;
        for (int i = 0; i < inputs.size(); i++) {
            var in = inputs.get(i);
            if (!in.available) continue;
            var st = states.get(i);
            if (st.mode != Mode.INACTIVE) usable++;
            var s = scheduler.slot(i);
            if (s.foot == null || st.mode == Mode.SWINGING) continue;
            if (st.mode == Mode.INACTIVE) {
                s.selected = true;
                s.reason = WalkScheduler.Reason.RECOVER;
                st.needsSettle = false;
            }
            if (!s.selected) continue;
            if (!prepareStep(in, st, groundY, s.window, s.gap)) {
                s.selected = false;
                s.reason = WalkScheduler.Reason.NO_SURFACE;
                // 允许承重中的脚搭在岸边。接触窗已结束且本腿找不到接替点时，交还给动画。
                boolean expired = in.missingTread && st.support.ended(scheduler.clock());
                boolean exceeded = plan.permitsFlight()
                        && (st.support.limited || !reachable(in, st.targetX, st.targetTipY, st.targetZ));
                if (st.mode == Mode.PLANTED && (expired || exceeded)) {
                    st.reset();
                    planted--;
                    usable--;
                }
                continue;
            }
            if (st.mode == Mode.INACTIVE) usable++;
            // 在计划的展开时长附近取原片相位差，保留跨整圈的提前解锁及本腿局部相位。
            float offset = (float) Math.IEEEremainder(st.sampleEnd - s.sample - st.span, 1.0);
            st.sampleSpan = st.span + offset;
            if (st.sampleSpan <= 1e-6f) st.sampleSpan = st.span;
            if (st.mode == Mode.PLANTED) {
                count++;
                if (hold < 0 || s.deadline > scheduler.slot(hold).deadline
                        || s.deadline == scheduler.slot(hold).deadline && in.hip.compareTo(inputs.get(hold).hip) > 0) {
                    hold = i;
                }
            }
        }
        // 不能让同步组带走最后的支点。原片有明确腾空或仅剩一条可用腿时允许跨过空档。
        if (hold >= 0 && count == planted && usable > 1 && !allowsOverlap(inputs)) {
            var s = scheduler.slot(hold);
            s.selected = false;
            s.reason = WalkScheduler.Reason.SUPPORT;
        }
        long sequence = 0;
        for (int i = 0; i < inputs.size(); i++) {
            var s = scheduler.slot(i);
            var st = states.get(i);
            if (!s.selected || !inputs.get(i).available || st.mode == Mode.SWINGING) continue;
            if (sequence == 0) sequence = scheduler.nextSequence();
            startStepSwing(inputs.get(i), st, sequence);
            s.source = s.reason == WalkScheduler.Reason.RECOVER ? null : s.group;
            s.mappedSequence = 0;
            s.next();
        }
        if (sequence == 0) return false;
        for (int i = 0; i < inputs.size(); i++) if (states.get(i).mode == Mode.PLANTED) states.get(i).needsSettle = true;
        return true;
    }

    private boolean allowsOverlap(List<FootInput> inputs) {
        if (!plan.permitsFlight() || !scheduler.flightWindow()) return false;
        boolean replacing = false;
        for (int i = 0; i < inputs.size(); i++) {
            if (!inputs.get(i).available) continue;
            var s = scheduler.slot(i);
            if (s.foot == null || s.foot.samples().isEmpty()) return false;
            var st = states.get(i);
            if (st.mode == Mode.SWINGING && st.travel && st.progress < 1f) replacing = true;
        }
        return replacing;
    }

    /** 仅在预览副本上选择收步腿，保留最近着地顺序和转向状态。 */
    int nextPivot(List<FootInput> inputs, int previous) {
        lastSwungIndex = previous;
        wasTurning = Math.abs(plan.omega) > TURNING_RATE;
        int planted = 0;
        for (var in : inputs) if (in.available) planted++;
        return pickAdjustment(inputs, planted);
    }

    private int pickBestImmediatePlant(List<FootInput> inputs) {
        int best = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int i = 0; i < inputs.size(); i++) {
            var in = inputs.get(i);
            if (!in.available || !(in.chainLength > 0f)) continue;
            double d = horizontalError(in.animX, in.animZ, in.restX, in.restZ);
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }

    /** 转身、收步与缺轨腿按几何误差补步。已绑定的行进腿由事件表裁决。 */
    private int pickAdjustment(List<FootInput> inputs, int plantedCount) {
        float rootYaw = plan.yaw;
        float yawRate = plan.omega;
        int best = -1;
        double bestScore = -1.0;
        double worstExcess = 0;
        int availableCount = 0;
        for (int i = 0; i < inputs.size(); i++) {
            if (inputs.get(i).available && states.get(i).mode != Mode.INACTIVE) availableCount++;
        }
        for (int i = 0; i < inputs.size(); i++) {
            var in = inputs.get(i);
            var st = states.get(i);
            if (!in.available || !(in.chainLength > 0f)) continue;
            if (st.mode != Mode.PLANTED) continue;
            // 双足及以上至少保留一条支撑腿；仅单腿可用时只在水平超限时允许自救。
            boolean overReach = !isHorizontallyReachable(in, st.targetX, st.targetZ, MAX_STAND_HORIZ_REACH_RATIO);
            if (plan.travelling() && plan.track(in) != null) continue;
            if (availableCount >= 2 && plantedCount < 2) continue;

            double posErr = in.stanceError(st.targetX, st.targetZ, rootYaw);
            double yawErr = Float.isFinite(st.plantedYaw) ? Math.abs(wrapAngle(rootYaw - st.plantedYaw)) : 0.0;
            double triggerDist = STEP_TRIGGER_RADIUS_RATIO * in.chainLength;
            // 直腿附近水平余量很小。尤其在半砖边缘，残留的前后错位会让两脚够不到踏面。
            double settleDist = (in.hipY - st.targetTipY > 0.96f * in.chainLength
                    ? 0.05f : SETTLE_DEADZONE_RATIO) * in.chainLength;

            boolean posTrigger = posErr > triggerDist;
            float horizon = stepDuration(in.chainLength);
            float ahead = plan.turnAhead(horizon);
            // 换脚时先释放预计最先失去伸展余量的腿。脚掌偏转仍可退让，
            // 因此只改变补步顺序，绝不移动已锁支点，也不解锁最后一条腿。
            // 台阶导致的既有竖直缺口由站高控制器处理。只比较转动新引起的不可达，
            // 避免在较低踏面反复抬起同一只脚，另一腿一直无法换步。
            double excess = Math.abs(ahead) > 0 && in.hasRestOffset && plan.supportExcess(in, st, 0) == 0
                    ? plan.supportExcess(in, st, horizon) : 0;
            float requestedError = Math.abs(wrapAngle(rootYaw + plan.turnError() - st.plantedYaw));
            float predictedError = Math.abs(wrapAngle(rootYaw + ahead - st.plantedYaw));
            boolean yawTrigger = yawErr > STEP_TRIGGER_YAW
                    || requestedError > STEP_TRIGGER_YAW && predictedError > SETTLE_YAW_DEADZONE
                    || predictedError > STEP_TRIGGER_YAW && yawErr > SETTLE_YAW_DEADZONE;
            boolean settleTrigger = !wasTurning && st.needsSettle
                    && (posErr > settleDist || yawErr > SETTLE_YAW_DEADZONE);
            if (!overReach && !posTrigger && !yawTrigger && !settleTrigger && !(excess > 0 && posErr > settleDist)) {
                if (!wasTurning && st.needsSettle) st.needsSettle = false;
                continue;
            }

            double normPos = posErr / triggerDist;
            double normYaw = yawErr / STEP_TRIGGER_YAW;
            double score = Math.max(normPos, normYaw) + (overReach ? 100.0 : 0.0);
            // 优先交替换脚，避免持续旋转时反复只迈同一条腿。
            if (i != lastSwungIndex) score += 0.15;
            // 静态对称起转时优先迈出转向内侧脚（左转先开左脚、右转先开右脚），腾出外侧腿跟进空间。
            if (in.hasRestOffset && in.restOffsetX * (Math.abs(plan.turnError()) > 0.1f ? plan.turnError() : yawRate) > 0f) {
                if (requestedError > STEP_TRIGGER_YAW) score += 0.25;
                else if (i != lastSwungIndex) score += 0.05;
            }
            if (i == lastSwungIndex && plantedCount > 1) excess = 0;
            if (excess > worstExcess || excess == worstExcess && score > bestScore) {
                worstExcess = excess;
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    /**
     * 物理线程从实际起脚位置接续摆动。若交接时已向内偏移，沿摆程逐渐恢复站宽。
     *
     * @param in 本腿的站位与足底尺寸
     * @param st 已写入本次起点的足端状态
     */
    private void beginPath(FootInput in, FootState st) {
        double lateral = insideMargin(plan, in, st.startX, st.startZ) * Math.abs(in.restOffsetX);
        st.startSide = Math.min(st.releaseWidth(plan, in), lateral);
        st.path.begin(st);
    }

    private void startStepSwing(FootInput in, FootState st, long sequence) {
        st.sequence = sequence;
        beginPath(in, st);
        st.support.clear();
        st.mode = Mode.SWINGING;
        st.swingCenterX = st.travel ? Double.NaN : plan.rootX;
        st.swingCenterZ = st.travel ? Double.NaN : plan.rootZ;
        st.obstacleGroundY = (float) Math.min(st.startGroundY, st.endGroundY);
        st.terrain.clear();
        st.needsSettle = false;
        evaluateSwing(in, st, 0f, 0f);
    }

    /** 只求下一次触地，预览在独立状态上调用同一段选点和探地逻辑。 */
    boolean prepareStep(FootInput in, FootState st, float groundY) {
        var track = plan.track(in);
        return prepareStep(in, st, groundY, track == null ? 0 : track.contacts().indexOf(track.stance()),
                !plan.travelling() || track == null ? 0f : plan.untilLanding(track));
    }

    boolean prepareStep(FootInput in, FootState st, float groundY, int window, float gap) {
        boolean planted = st.mode == Mode.PLANTED;
        st.startX = planted || st.needsSettle ? st.targetX : in.animX;
        st.startZ = planted || st.needsSettle ? st.targetZ : in.animZ;
        st.startGroundY = planted || st.needsSettle ? st.targetGroundY : Math.max(groundY, in.animY - in.tipAboveSole);
        if (!Float.isFinite(st.plantedYaw)) st.plantedYaw = plan.yaw;
        st.track = plan.track(in);
        st.clip = plan.cycle();
        st.window = window;
        st.travel = plan.travelling();
        st.centerX = in.restOffsetX;
        st.centerZ = in.restOffsetZ;
        st.landingY = Float.NaN;
        if (st.travel && st.track != null) {
            var contact = st.track.contacts().get(window);
            var samples = st.track.samples();
            int n = samples.size();
            // 与 GaitAnalysis 的低位回撤拟合共用首末样本，跨零窗也直接按事件端点取值。
            int first = (int) Math.ceil(contact.landingPhase() * n);
            int last = (int) Math.floor((contact.landingPhase() + contact.fraction()) * n);
            if (last > first) {
                var start = samples.get(first % n);
                var end = samples.get(last % n);
                st.landingY = start.y();
                st.centerX = 0.5f * (start.x() + end.x());
                st.centerZ = 0.5f * (start.z() + end.z());
            }
        }
        st.keepSide = st.travel;
        st.narrow = false;
        st.entrySpan = 0;
        st.initialLift = planted ? st.support.lift : 0f;
        st.contactBlend = st.redirectProgress = 0f;
        st.strideScale = 1;
        double distance = horizontalError(st.startX, st.startZ, in.restX, in.restZ);
        float angular = Math.max(Math.abs(plan.omega), Math.abs(plan.turnAhead(0.4f)) / 0.4f);
        st.duration = stepDuration(in.chainLength, distance, angular);
        if (st.travel && st.track != null) {
            float span = plan.swingSpan(st.track, window);
            boolean missed = gap < MIN_SWING_FRACTION * span;
            // 跑姿允许提前释放支点，但触地仍按展开事件计时。每次从解锁点重算完整摆动
            // 会让连续超限的腿逐圈抢拍，最终与在途的另一组同时落脚。
            if (plan.permitsFlight() && !missed) st.span = gap;
            else st.span = missed ? span : Math.min(span, gap);
            st.sampleEnd = st.track.contacts().get(window).landingPhase();
            st.sampleSpan = st.span;
            st.duration = Math.max(MIN_SWING_SECONDS, plan.seconds(st.span));
            if (!missed && plan.follows(st.clip) && !st.track.samples().isEmpty()) {
                // 只在相邻的实际支撑半窗内接管姿态。多次落地时前后两段支撑时长可以不同。
                float before = plan.support(st.track, st.track.previous(window));
                float after = plan.support(st.track, window);
                st.contactBlend = Math.min(0.5f, 0.5f * after / st.span);
                float release = st.support.remainingRelease(scheduler.clock(), 0.5f * before);
                st.releaseBlend = Math.min(0.5f, (release + Math.max(0f, span - st.span)) / st.span);
                st.strideScale = Math.min(st.track.maxStrideScale(), plan.strideScale(st.span, st.duration));
                // 有腾空证据才允许跨触地事件延续净空。过渡按已承诺的摆动时长换算为原片相位。
                if (plan.permitsFlight() && scheduler.flightWindow()) {
                    float lock = plan.lockSpan(st, after, st.duration);
                    st.entrySpan = (after - lock) * 0.5f;
                    if (lock > 0) st.contactBlend = Math.min(0.5f, 0.5f * lock / st.span);
                }
            }
        } else if (angular > 0.35f && st.track != null) {
            // 大步转身的节奏由原片落地间隔限制，短小修正沿用按腿长缩放的时长。
            st.duration = Math.min(st.duration, st.clip.period() * st.clip.landingInterval(st.track));
        }
        st.progress = 0f;
        if (!retarget(in, st, st.duration, true, 0f)) return false;
        double dist = horizontalError(st.startX, st.startZ, st.endX, st.endZ);
        if (planted && dist <= 0.02f * in.chainLength
                && Math.abs(st.endGroundY - st.startGroundY) <= WalkSwingPlanner.FLAT_THRESHOLD
                && Math.abs(wrapAngle(st.targetYaw - st.plantedYaw)) < SETTLE_YAW_DEADZONE) {
            st.needsSettle = false;
            return false;
        }
        return true;
    }

    /** 先试未来站位，踏面不足时向实际根下收短。临近触地逐渐减弱修正。 */
    private boolean retarget(FootInput in, FootState st, float remaining, boolean initial, float dt) {
        plan.predict(in, st, remaining);
        float blend = initial ? 1f : 1f - smoothstep((st.progress - 0.5f) / 0.30f);
        double reach = in.chainLength * WalkSwingPlanner.MAX_REACH_RATIO;
        boolean redirect = st.travel && !initial && horizontalError(
                st.endX, st.endZ, plan.landingHipX, plan.landingHipZ) > reach;
        // 超出整条腿长时，限速后的候选也可能全部不可达。直接复核新目标，保持触地时刻。
        if (redirect) blend = 1f;
        else if (st.travel && !initial) {
            // 逐步收紧着地点允许移动的距离，避免微小速度抖动在临近触地时横向抽脚。
            double distance = horizontalError(st.endX, st.endZ, plan.goalX, plan.goalZ);
            double maxDelta = in.chainLength * (1f - st.progress) * 4f * dt;
            // 切换方向时旧落点可能已经落在预计着地髋位之后，此时应在摆动前段及时换到新轨迹。
            double vx = plan.landingVx, vz = plan.landingVz;
            double dx = st.endX - plan.landingHipX;
            double dz = st.endZ - plan.landingHipZ;
            if (dx * vx + dz * vz < -0.10f * in.chainLength * Math.hypot(vx, vz)) {
                maxDelta = Math.max(maxDelta, 10f * in.chainLength * dt);
            }
            if (distance > maxDelta) blend *= (float) (maxDelta / distance);
        } else if (!initial && dt > 0f) {
            // 连续转向停止时，预测会从继续旋转切到最终朝向。按还能修改落点的时间
            // 分摊这次变化，让位置与朝向一起接续，避免把整段预测差在一个物理步内施加给脚。
            float untilCommit = (WalkSwingPlanner.COMMIT_PROGRESS - st.progress) * st.duration;
            blend *= dt / (dt + untilCommit);
        }
        double x = initial ? plan.goalX : st.endX + (plan.goalX - st.endX) * blend;
        double z = initial ? plan.goalZ : st.endZ + (plan.goalZ - st.endZ) * blend;
        if (!initial && !st.travel && Double.isFinite(st.swingCenterX) && Double.isFinite(st.swingCenterZ)) {
            // 在转步圆弧上改落点。连续插值直线弦会不断缩短半径，把脚拉向另一条腿。
            double ax = st.endX - st.swingCenterX, az = st.endZ - st.swingCenterZ;
            double bx = plan.goalX - st.swingCenterX, bz = plan.goalZ - st.swingCenterZ;
            double startRadius = Math.hypot(ax, az);
            if (startRadius > 0) {
                double angle = blend * Math.atan2(ax * bz - az * bx, ax * bx + az * bz);
                double radius = startRadius + blend * (Math.hypot(bx, bz) - startRadius);
                double cos = Math.cos(angle), sin = Math.sin(angle);
                x = st.swingCenterX + radius * (cos * ax - sin * az) / startRadius;
                z = st.swingCenterZ + radius * (sin * ax + cos * az) / startRadius;
            }
        }
        float yaw = initial ? plan.goalYaw : st.targetYaw + wrapAngle(plan.goalYaw - st.targetYaw) * blend;
        float surface = landing(in, x, z, yaw, remaining, reach);
        // 选点时按当前站高验腿长。已起摆后髋随动画起伏，只要原踏面和可达的水平范围
        // 都在，就保留已确认的落点，触地时按实测髋位复核。
        if (!Float.isFinite(surface) && !initial && st.travel && !redirect) {
            float known = in.surfaceSampler.sample(st.endX, st.endZ);
            if (Float.isFinite(known) && !in.missingTread) return true;
            if (Math.abs(known - st.endGroundY) <= MAX_SURFACE_JUMP
                    && withinSpan(in, plan.landingHipX - st.endX, plan.landingHipZ - st.endZ,
                    known, st.targetYaw)) return true;
        }
        // 踏面落空时先保留前伸量，沿落脚时的横轴向内试探到脚底半宽处。
        if (!Float.isFinite(surface) && in.hasRestOffset && in.halfWidth > 0
                && in.halfWidth < st.stanceWidth(in)
                && (in.missingTread || !Float.isFinite(in.surfaceSampler.sample(x, z)))) {
            double turn = plan.turnAhead(remaining);
            double cos = Math.cos(plan.yaw + turn), sin = Math.sin(plan.yaw + turn);
            double side = Math.signum(in.restOffsetX);
            double lateral = Math.cos(plan.yaw) * (in.hipX - plan.rootX)
                    + Math.sin(plan.yaw) * (in.hipZ - plan.rootZ)
                    + cos * (x - plan.landingHipX) + sin * (z - plan.landingHipZ);
            double shift = lateral + side * in.halfWidth;
            if (side * shift < 0) {
                double ax = x - cos * shift, az = z - sin * shift;
                surface = landing(in, ax, az, yaw, remaining, reach);
                if (Float.isFinite(surface)) {
                    x = ax;
                    z = az;
                    st.narrow = true;
                }
            }
        }
        if (!Float.isFinite(surface)) {
            double ax = in.restX, az = in.restZ;
            surface = landing(in, ax, az, yaw, remaining, reach);
            if (!Float.isFinite(surface)) {
                // 自然足印落空时，保留可达的当前支点，但不能把它或空中的起摆位置当作下一步。
                if (in.missingTread) return false;
                // 长步的起点可能已经不在未来的可达圆内，先把搜索起点投到圆内。
                double dx = st.startX - plan.landingHipX, dz = st.startZ - plan.landingHipZ;
                double scale = Math.min(1, (reach - GroundProbe.EPSILON)
                        / Math.max(GroundProbe.EPSILON, Math.hypot(dx, dz)));
                ax = plan.landingHipX + scale * dx;
                az = plan.landingHipZ + scale * dz;
                surface = landing(in, ax, az, yaw, remaining, reach);
                if (!Float.isFinite(surface)) return false;
            }
            // 从可落脚的一侧逼近踏面边界，终止精度与实际碰撞几何一致。
            double distance = horizontalError(ax, az, x, z);
            double lo = 0, hi = 1;
            while ((hi - lo) * distance > GroundProbe.EPSILON) {
                double mid = (hi + lo) * .5;
                float y = landing(in, ax + (x - ax) * mid, az + (z - az) * mid, yaw, remaining, reach);
                if (Float.isFinite(y)) {
                    lo = mid;
                    surface = y;
                } else hi = mid;
            }
            x = ax + (x - ax) * lo;
            z = az + (z - az) * lo;
        }
        // 还有可靠支点时才拒绝过迟的换层。旧踏面消失、超出可达域或被迫改向仍以安全落脚为先。
        if (!initial && st.travel && !redirect && !in.missingTread
                && !WalkSwingPlanner.canChangeLevel(surface - st.endGroundY, remaining, swingFraction, in.gravity)) {
            float old = landing(in, st.endX, st.endZ, st.targetYaw, remaining, reach);
            if (Math.abs(old - st.endGroundY) <= WalkSwingPlanner.FLAT_THRESHOLD) return true;
        }
        if (redirect) {
            st.startX = st.targetX;
            st.startZ = st.targetZ;
            st.redirectProgress = st.progress;
        }
        st.endX = x;
        st.endZ = z;
        st.endGroundY = surface;
        st.targetYaw = yaw;
        if (redirect) beginPath(in, st);
        return true;
    }

    private float landing(FootInput in, double x, double z, float yaw, float seconds, double reach) {
        double dx = plan.landingHipX - x, dz = plan.landingHipZ - z;
        if (dx * dx + dz * dz > reach * reach) return Float.NaN;
        float y = in.landingSampler == null ? in.surfaceSampler.sample(x, z)
                : in.landingSampler.sample(x, z, seconds, yaw);
        if (!Float.isFinite(y)) return Float.NaN;
        if (in.missingTread) return fitsHeight(in, dx, dz, y, yaw) ? y : Float.NaN;
        return withinSpan(in, dx, dz, y, yaw) ? y : Float.NaN;
    }

    private boolean withinSpan(FootInput in, double dx, double dz, double ground, float yaw) {
        return !Double.isFinite(in.rootY) || candidate.all().reach(in, dx, dz, ground, yaw);
    }

    private static boolean fitsHeight(FootInput in, double dx, double dz, double ground, float yaw) {
        return WalkStepPlan.extension(in, dx, in.hipY - ground - in.tipAboveSole, dz, yaw) == 0;
    }

    /** 换片或制动时，从当前在途位置走完余程，避免新相位在旧落点前突然拉直腿。 */
    private void leavePose(FootInput in, FootState st) {
        st.startX = st.targetX;
        st.startZ = st.targetZ;
        st.startGroundY += st.progress * (st.endGroundY - st.startGroundY);
        st.initialLift = (float) Math.max(0.0, st.targetTipY - in.tipAboveSole - st.startGroundY);
        st.plantedYaw = st.heading();
        st.duration = st.handoffDuration();
        st.progress = st.contactBlend = st.redirectProgress = 0f;
        st.track = null;
        st.entrySpan = 0;
        beginPath(in, st);
        st.terrain.handoff(!plan.travelling());
    }

    private void advanceSwing(FootInput in, FootState st, float dt) {
        if (st.leavingPose(plan)) leavePose(in, st);
        // 急拐制动时外推速度可能暂时失效。已经离地的腿仍须留在原侧，直到本次落脚完成。
        st.keepSide |= st.travel || plan.travelling();
        boolean braking = st.travel && !plan.travelling();
        if (braking) {
            st.travel = false;
            st.duration = Math.min(st.duration, stepDuration(in.chainLength));
            // 已从当前足端重新计时。直接选制动轨迹上的站位，不能让水平落点慢慢退过棱边，
            // 否则脚已向旧踏面下探才发现该收回。新位置不可达时仍保留原先的有效支点。
            if (in.hasRestOffset) retarget(in, st, st.duration, true, 0);
            // 原片退出后不再有落脚时钟的截止时间。至少给悬脚留出从当前高度自然落下的时间。
            double drop = st.targetTipY - in.tipAboveSole - st.endGroundY;
            if (drop > 0 && in.gravity > 0) {
                float fall = (float) Math.sqrt(2 * drop / in.gravity);
                st.duration = Math.max(st.duration, fall);
            }
            st.needsSettle = true;
        }
        st.progress = plan.advance(st, dt);
        if (st.progress >= 1f) {
            float surface = in.surfaceSampler.sample(st.endX, st.endZ);
            if (!Float.isFinite(surface)) {
                st.reset();
                return;
            }
            // 腾空步在接触事件后还有余程。探地和可达性都从本次实际到达的位置接手。
            double touchX = st.endX, touchZ = st.endZ;
            if (st.entrySpan > 0) {
                st.path.swing(st, 1f);
                double x = st.path.x, z = st.path.z;
                float tread = in.surfaceSampler.sample(x, z);
                if (Math.abs(tread - surface) <= WalkSwingPlanner.FLAT_THRESHOLD) {
                    touchX = x;
                    touchZ = z;
                    surface = tread;
                }
            }
            double lift = st.entryLift(in);
            double tip = surface + in.tipAboveSole + lift;
            double scale = horizontalScale(in, st, touchX, tip, touchZ);
            if (scale < 1.0) {
                double x = in.hipX + scale * (touchX - in.hipX);
                double z = in.hipZ + scale * (touchZ - in.hipZ);
                float corrected = in.surfaceSampler.sample(x, z);
                if (Math.abs(corrected - surface) <= WalkSwingPlanner.FLAT_THRESHOLD) {
                    touchX = x;
                    touchZ = z;
                    surface = corrected;
                }
            }
            if (st.travel && !reachable(in, touchX, surface + in.tipAboveSole + lift, touchZ)) {
                // 前方的踏面可以等髋部靠近。已经被越过的落点必须从当前在途脚位重新规划，
                // 不能把进度留在 1 并瞬移到髋下，再把追赶目标的物理脚错误地记为支撑。
                double along = (st.endX - in.hipX) * plan.vx + (st.endZ - in.hipZ) * plan.vz;
                if (along <= 0.0) {
                    st.startX = st.targetX;
                    st.startZ = st.targetZ;
                    st.startGroundY = st.targetTipY - in.tipAboveSole;
                    st.plantedYaw = st.heading();
                    st.progress = st.redirectProgress = 0f;
                    st.duration = stepDuration(in.chainLength, 0.0);
                    st.contactBlend = st.initialLift = 0f;
                    st.entrySpan = 0;
                    st.clip = null;
                    st.track = null;
                    beginPath(in, st);
                    st.terrain.clear();
                    if (!retarget(in, st, st.duration, true, dt)) {
                        st.reset();
                        return;
                    }
                    st.obstacleGroundY = (float) Math.min(st.startGroundY, st.endGroundY);
                    return;
                }
                evaluateSwing(in, st, 1f, dt);
                return;
            }
            // 落地也沿用摆动末段的侧界，避免最后一帧跳回被挡住的落点。
            if (sideInset(in, st, touchX, touchZ, 1) > 0) {
                float corrected = in.surfaceSampler.sample(st.targetX, st.targetZ);
                if (Float.isFinite(corrected)) {
                    touchX = st.endX = st.targetX;
                    touchZ = st.endZ = st.targetZ;
                    surface = corrected;
                }
            }
            plantAt(st, touchX, surface, touchZ, in.tipAboveSole, st.targetYaw);
            return;
        }
        if (!braking && st.progress < WalkSwingPlanner.COMMIT_PROGRESS && in.hasRestOffset) {
            if (!retarget(in, st, st.remaining(), false, dt) && in.missingTread) {
                st.reset();
                return;
            }
            // 前半步探地不足仍有机会恢复原计划。过中点落点仍在预计髋后，就用余程收脚。
            if (st.contactBlend > 0f && st.progress >= 0.5f
                    && (st.endX - plan.landingHipX) * plan.landingVx + (st.endZ - plan.landingHipZ) * plan.landingVz < 0) {
                st.contactBlend = Math.max(st.contactBlend, 1f - st.progress);
            }
        }
        evaluateSwing(in, st, st.progress, dt);
    }

    /** 按本步预计的足高复核伸展，避免靠压直膝盖或额外抬脚来够平地上的远点。 */
    private static double horizontalScale(FootInput in, FootState st, double x, double y, double z) {
        if (!st.travel || st.track == null || Math.abs(st.endGroundY - st.startGroundY) > WalkSwingPlanner.FLAT_THRESHOLD) return 1;
        double reach = Math.min(st.track.poseReach(), in.chainLength * WalkSwingPlanner.MAX_REACH_RATIO);
        double height = in.hipY - y;
        double budget = reach * reach - height * height;
        double dx = x - in.hipX, dz = z - in.hipZ;
        double radius2 = dx * dx + dz * dz;
        return budget > 0 && radius2 > budget ? Math.sqrt(budget / radius2) : 1;
    }

    private void evaluateSwing(FootInput in, FootState st, float u, float dt) {
        // 摆动的空间曲线终点是承重开始。调度仍在原片触地时转入接触窗，余程由 WalkContact 继续。
        float lockAt = st.entrySpan > 0 ? 1 + st.entrySpan / st.span : 1;
        float h = smoothstep(u / lockAt);
        st.path.swing(st, u);
        double x = st.path.x, z = st.path.z;
        // 旋转迈步时若起落点绕根张角较大，将直线弦径向投影到圆弧半径，避免摆动脚切入中心穿过承重腿。
        if (Double.isFinite(st.swingCenterX) && Double.isFinite(st.swingCenterZ)) {
            double sx = st.startX - st.swingCenterX, sz = st.startZ - st.swingCenterZ;
            double ex = st.endX - st.swingCenterX, ez = st.endZ - st.swingCenterZ;
            double rStart = Math.hypot(sx, sz);
            double rEnd = Math.hypot(ex, ez);
            if (rStart > 1e-4 && rEnd > 1e-4) {
                double cosAng = Math.clamp((sx * ex + sz * ez) / (rStart * rEnd), -1.0, 1.0);
                double ang = Math.acos(cosAng);
                if (ang > TURN_ARC_MIN_ANGLE) {
                    double px = x - st.swingCenterX, pz = z - st.swingCenterZ;
                    double rChord = Math.hypot(px, pz);
                    double rArc = rStart + (rEnd - rStart) * h;
                    if (rChord > 1e-4 && rChord < rArc) {
                        double blend = Math.clamp((ang - TURN_ARC_MIN_ANGLE) / TURN_ARC_MIN_ANGLE, 0.0, 1.0);
                        double targetR = rChord + (rArc - rChord) * blend;
                        double scale = targetR / rChord;
                        x = st.swingCenterX + px * scale;
                        z = st.swingCenterZ + pz * scale;
                    }
                }
            }
        }
        // 高度从本帧混合后的足底求取，保留全脚同时腾空时的净空。
        float pose = st.contactBlend > 0f
                ? Math.min(st.releaseBlend > 0 ? smoothstep(u / st.releaseBlend) : 1, st.approachPose(u)) : 0f;
        double guard = sideInset(in, st, x, z, u);
        if (guard > 0) {
            double correction = Math.signum(in.restOffsetX) * guard;
            x -= Math.cos(plan.yaw) * correction;
            z -= Math.sin(plan.yaw) * correction;
        }
        float legScale = WalkSwingPlanner.scaleForLeg(in.chainLength);
        double stepDist = horizontalError(st.startX, st.startZ, st.endX, st.endZ);
        st.peakLift = Math.clamp(
                (float) (PIVOT_MIN_LIFT + 0.12 * (stepDist / Math.max(0.1f, in.chainLength))),
                PIVOT_MIN_LIFT, SETTLE_MIN_LIFT) * legScale;
        float lift = st.initialLift * (1f - h) + st.peakLift * (float) Math.sin(Math.PI * u / lockAt);
        if (st.contactBlend > 0f) {
            lift = clearanceHeight(lift, pose * in.animationLift());
        } else if (st.track != null) {
            float amplitude = Math.clamp((float) (stepDist / st.clip.stride()), 0f, 1f);
            lift = Math.max(lift, st.track.lift(st.window, u) * amplitude);
        }
        double scale = horizontalScale(in, st, x, st.startGroundY + lift + in.tipAboveSole, z);
        if (scale < 1) scale = 1 + (scale - 1) * smoothstep(2 * u);
        x = in.hipX + scale * (x - in.hipX);
        z = in.hipZ + scale * (z - in.hipZ);
        if (in.floorSampler != null) {
            float mid = in.floorSampler.sample((st.startX + st.endX) * .5, (st.startZ + st.endZ) * .5);
            if (Float.isFinite(mid)) st.obstacleGroundY = Math.max(mid, st.obstacleGroundY);
        }
        float soleY = st.terrain.plan((float) st.startGroundY, (float) st.endGroundY, st.obstacleGroundY,
                u, st.duration, dt, lift, in.tipAboveSole, x - in.hipX, in.hipY, z - in.hipZ, in.chainLength);
        st.targetX = x;
        st.targetZ = z;
        st.targetGroundY = soleY;
        st.targetTipY = soleY + in.tipAboveSole;
    }

    /** 原片净空与越障下限平滑相接，边界高度和斜率连续。 */
    static float clearanceHeight(float minimum, float animated) {
        return animated < 2 * minimum ? minimum + animated * animated / (4 * minimum) : animated;
    }

    private boolean plantAtRestOrAnim(FootInput in, FootState st, float yaw) {
        // 站立贴地允许竖直目标暂时超过当前腿长，使 LegIk#evaluate 观察到伸直残差并驱动 LegHeight 降低骨盆。
        float restSurf = in.surfaceSampler.sample(in.restX, in.restZ);
        if (canPlant(in, in.restX, restSurf, in.restZ, yaw)) {
            plantAt(st, in.restX, restSurf, in.restZ, in.tipAboveSole, yaw);
            return true;
        }
        float animSurf = in.surfaceSampler.sample(in.animX, in.animZ);
        if (canPlant(in, in.animX, animSurf, in.animZ, yaw)) {
            plantAt(st, in.animX, animSurf, in.animZ, in.tipAboveSole, yaw);
            return true;
        }
        st.reset();
        return false;
    }

    private static boolean canPlant(FootInput in, double x, float y, double z, float yaw) {
        return Float.isFinite(y) && isHorizontallyReachable(in, x, z, WalkSwingPlanner.MAX_REACH_RATIO)
                && (!in.missingTread || fitsHeight(in, in.hipX - x, in.hipZ - z, y, yaw));
    }

    static void plantAt(FootState st, double x, double groundY, double z, float tipAboveSole, float yaw) {
        st.support.clear();
        st.mode = Mode.PLANTED;
        st.targetX = x;
        st.targetGroundY = groundY;
        st.targetTipY = groundY + tipAboveSole;
        st.targetZ = z;
        st.plantedYaw = wrapAngle(yaw);
        st.swingCenterX = Double.NaN;
        st.swingCenterZ = Double.NaN;
        st.targetYaw = Float.NaN;
        st.obstacleGroundY = Float.NaN;
        st.progress = 0f;
        st.duration = 0f;
    }

    static float wrapAngle(float angle) {
        if (!Float.isFinite(angle)) return 0f;
        float a = angle;
        while (a > Math.PI) a -= (float) (2.0 * Math.PI);
        while (a < -Math.PI) a += (float) (2.0 * Math.PI);
        return a;
    }

    private static double horizontalError(double x1, double z1, double x2, double z2) {
        return Math.hypot(x1 - x2, z1 - z2);
    }

    /** 起脚时沿用交接侧界，到摆动中点恢复站宽并维持到触地。 */
    private double sideInset(FootInput in, FootState st, double x, double z, float progress) {
        if (!st.keepSide || !in.hasRestOffset || Math.abs(in.restOffsetX) < 1e-4f) return 0;
        double lateral = insideMargin(plan, in, x, z) * Math.abs(in.restOffsetX);
        float local = (progress - st.redirectProgress) / (1 - st.redirectProgress);
        double width = st.startSide + (st.stanceWidth(in) - st.startSide) * smoothstep(2 * local);
        return Math.max(0, width - lateral);
    }

    static double insideMargin(WalkStepPlan plan, FootInput in, double x, double z) {
        if (!in.hasRestOffset || Math.abs(in.restOffsetX) < 1e-4f) return 1.0;
        return (-Math.cos(plan.yaw) * (x - plan.rootX) - Math.sin(plan.yaw) * (z - plan.rootZ)) / in.restOffsetX;
    }

    private static boolean reachable(FootInput in, double x, double y, double z) {
        double dx = x - in.hipX, dy = y - in.hipY, dz = z - in.hipZ;
        // 前面的投影已留出伸展余量。最终验收用实际链长，避免舍入到投影球外时无故多等一个物理步。
        double max = in.chainLength;
        return dx * dx + dy * dy + dz * dz <= max * max;
    }

    private static boolean isHorizontallyReachable(FootInput in, double x, double z, float ratio) {
        double dx = x - in.hipX;
        double dz = z - in.hipZ;
        double max = ratio * in.chainLength;
        return dx * dx + dz * dz <= max * max;
    }

    static float smoothstep(float x) {
        float t = Math.clamp(x, 0f, 1f);
        return t * t * (3f - 2f * t);
    }
}
