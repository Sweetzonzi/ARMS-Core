package io.github.sweetzonzi.arms_core.common.control;

import java.util.ArrayList;
import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;

/**
 * 每套装配一条展开的事件时间轴。每腿独立持有下一次触地的窗号，只有成功起摆才消费该窗。
 * 调度与播放器无关，采样时将已承诺的摆动进度映回同一条原片轨道。
 */
final class WalkScheduler {
    enum Reason { WAIT, OPEN, EVENT, LIMIT, RECOVER, ADJUST, SUPPORT, NO_SURFACE }

    static final class Slot {
        WalkCycle.Foot foot;
        WalkCycle.EventGroup group, source;
        long mappedSequence;
        float mappedEnd, mappedSpan, mappedScale;
        boolean sampling;
        int window;
        double landing, anchor = Double.NaN;
        float local;
        float gap, span, deadline, sample;
        float openingHold, openingTime, openingMinimum;
        double openingSide;
        boolean selected;
        Reason reason;

        /** 以同一条腿的在途进度进入新片段，落地窗选择最接近已承诺触地时间的一个。 */
        void mapSwing(WalkStepPlan plan, FootInput in, FootState st, double expected) {
            int closest = 0;
            double best = Double.POSITIVE_INFINITY;
            for (int w = 0; w < foot.contacts().size(); w++) {
                double distance = Math.abs(Math.IEEEremainder(plan.landingPhase(in, foot, w) - expected, 1));
                if (distance < best) {
                    best = distance;
                    closest = w;
                }
            }
            // 离开跑姿时轨迹从当前脚位重新计进度，保留这一刻的摆动剩余比例，连续换片只折算一次。
            if (st.track != null) mappedScale = st.leavingPose(plan) ? 1f - st.progress : 1f;
            mappedSequence = st.sequence;
            mappedEnd = plan.landingPhase(in, foot, closest);
            mappedSpan = plan.swingSpan(in, foot, closest) * mappedScale;
            source = plan.cycle().liftGroup(foot, closest);
        }

        void next() {
            landing += foot.interval(window);
            window = foot.next(window);
        }

        /** 按离目标最近的下一次触地初始化，跨零窗口保留展开后的顺序。 */
        void align(WalkStepPlan plan, FootInput in, double clock) {
            double best = Double.POSITIVE_INFINITY;
            for (int w = 0; w < foot.contacts().size(); w++) {
                double at = foot.contacts().get(w).landingPhase();
                double shifted = at + plan.landingShift(in, foot, w);
                double turn = Math.floor(clock - shifted + 1e-6) + 1;
                if (shifted + turn < best) {
                    best = shifted + turn;
                    landing = at + turn;
                    window = w;
                }
            }
        }

        void update(WalkStepPlan plan, FootInput in, double clock) {
            for (int k = 0; k <= foot.contacts().size(); k++) {
                span = plan.swingSpan(in, foot, window);
                gap = (float) (landing - clock) + plan.landingShift(in, foot, window);
                if (gap > 1e-6f && gap + 1e-6f >= span * MIN_SWING_FRACTION) break;
                next();
            }
            group = plan.cycle().liftGroup(foot, window);
        }
    }

    private final ArrayList<Slot> slots = new ArrayList<>();
    final WalkPoseClock pose = new WalkPoseClock();
    private WalkCycle clip;
    private double clock;
    private long sequence;
    private boolean opening, flightWindow;
    private int chosen;
    private float[] samples = new float[0];

    Slot slot(int i) { return slots.get(i); }
    double clock() { return clock; }
    float[] samples() { return samples; }
    boolean enabled() { return clip != null; }
    boolean opening() { return opening && enabled(); }
    boolean flightWindow() { return clip != null && flightWindow; }
    long nextSequence() { return ++sequence; }

    void clear() {
        clip = null;
        clock = 0;
        sequence = 0;
        for (int i = 0; i < slots.size(); i++) {
            var s = slots.get(i);
            s.foot = null;
            s.group = s.source = null;
            s.mappedSequence = 0;
            s.sampling = false;
        }
        pose.begin(0, 0, true);
    }

    void begin(FootGaitCoordinator gait, List<FootInput> feet, float dt) {
        var plan = gait.plan;
        int n = feet.size();
        while (slots.size() < n) slots.add(new Slot());
        var next = plan.travelling() ? plan.cycle() : null;
        boolean changed = clip != next;
        opening = changed && clip == null && !Float.isFinite(plan.phase());
        chosen = -1;
        clip = next;
        if (next == null) {
            for (int i = 0; i < n; i++) {
                var s = slot(i);
                s.selected = false;
                s.foot = null;
                s.source = null;
                s.mappedSequence = 0;
                s.sampling = false;
                s.reason = Reason.WAIT;
            }
            return;
        }
        // 新片段独占自己的取时表，退场实例可以继续读取上一次提交的数值。
        if (changed || samples.length != n) samples = new float[n];
        if (changed) {
            flightWindow = next.hasFlightWindow();
            if (opening) clock = openingPhase(gait, feet);
            else if (Float.isFinite(plan.phase())) clock = plan.phase();
            else clock = transfer(gait, feet);
        } else {
            paceHandoff(gait, feet);
            clock += plan.tickPhase(dt);
        }
        plan.phase(clock);
        pose.begin(clock, n, changed);

        for (int i = 0; i < n; i++) {
            var in = feet.get(i);
            var st = gait.state(i);
            var s = slot(i);
            s.selected = false;
            s.reason = Reason.WAIT;
            s.deadline = Float.POSITIVE_INFINITY;
            float previous = s.sample;
            s.sample = plan.phase();
            var foot = in.available ? plan.track(in) : null;
            boolean bind = changed || foot != s.foot;
            s.foot = foot;
            if (foot == null) {
                s.group = s.source = null;
                s.mappedSequence = 0;
                s.sampling = false;
                continue;
            }
            if (bind) {
                boolean anchored = s.source != null;
                s.source = null;
                s.anchor = Double.NaN;
                s.align(plan, in, clock);
                // 换片不重新触发已有的摆动。同腿的接替窗由摆动剩余时长确定。
                if (st.mode == Mode.SWINGING) {
                    double free = clock + plan.phaseAdvance(st.remaining());
                    if (anchored && st.travel && st.clip != null && st.remaining() > 0f) {
                        s.mapSwing(plan, in, st, free);
                    }
                    double cutoff = free + plan.tickPhase(dt);
                    s.landing += Math.max(0, Math.floor(cutoff - s.landing));
                    for (int w = 0; w < foot.contacts().size()
                            && s.landing + plan.landingShift(in, foot, s.window) <= cutoff; w++) s.next();
                }
            }
            s.update(plan, in, clock);
            float horizon = Float.NaN;
            boolean swing = st.mode == Mode.SWINGING && st.travel;
            if (swing && st.clip != null && s.mappedSequence == st.sequence && s.mappedSequence != 0) {
                boolean detach = st.leavingPose(plan);
                float duration = detach ? st.handoffDuration() : st.remaining();
                float left = detach ? Math.max(0f, 1f - dt / duration) : 1f - plan.progress(st, dt);
                s.sample = WalkCycle.wrap(s.mappedEnd - s.mappedSpan * left);
                horizon = plan.phaseAdvance(Math.max(0f, duration - dt));
            } else if (swing && st.clip == clip && st.track == foot) {
                float left = 1f - plan.progress(st, dt);
                s.sample = WalkCycle.wrap(st.sampleEnd - left * st.sampleSpan);
                horizon = left * st.span;
            } else if (!bind && st.mode == Mode.PLANTED && Double.isFinite(s.anchor)) {
                // 触地提前时在支撑段追平相位，避免接触后下一帧跳回整机时钟。
                double lift = clock + s.gap - s.span;
                double duration = lift - s.anchor;
                if (clock < lift && duration > 0) {
                    double offset = Math.IEEEremainder(s.local - s.anchor, 1.0);
                    s.sample = WalkCycle.wrap(clock + offset * (lift - clock) / duration);
                    horizon = (float) (lift - clock);
                } else s.anchor = Double.NaN;
            }
            if (!bind && s.sampling) {
                // 支撑余时短于领先量时等待整机追上，避免局部时间倒放。
                double delta = Math.IEEEremainder(s.sample - previous, 1.0);
                if (delta < 0 && plan.tickPhase(dt) < 0.5f) s.sample = previous;
            }
            s.sampling = true;
            if (swing && Float.isFinite(horizon)) {
                s.anchor = clock;
                s.local = s.sample;
            }
            if (Float.isFinite(horizon) && (st.progress < 1f || st.mode == Mode.PLANTED)) {
                pose.vote(s.source, s.sample, horizon);
            }
        }
        pose.finish(clock, clip.period(), dt, plan.rate());
        choose(gait, feet, dt);
        for (int i = 0; i < n; i++) {
            var s = slot(i);
            samples[i] = s.sampling ? s.sample * clip.period() : Float.NaN;
        }
    }

    /**
     * 若剩余支撑无法等到下一组触地，在原片速率限幅内提前交接。
     * 只约束待走过的相位，不把瞬时髋高当成整圈都要遵守的步幅。
     */
    private void paceHandoff(FootGaitCoordinator gait, List<FootInput> feet) {
        var p = gait.plan;
        if (p.permitsFlight()) return;
        float gap = Float.POSITIVE_INFINITY;
        for (int i = 0; i < feet.size(); i++) {
            var st = gait.state(i);
            if (feet.get(i).available && st.mode == Mode.SWINGING && st.clip == clip && st.track != null) {
                gap = Math.min(gap, st.span * (1f - st.progress));
            }
        }
        if (!(gap > 0f) || !Float.isFinite(gap)) return;
        float horizon = p.seconds(gap);
        float deadline = 0f;
        for (int i = 0; i < feet.size(); i++) {
            var in = feet.get(i);
            var st = gait.state(i);
            if (!in.available || st.mode != Mode.PLANTED) continue;
            deadline = Math.max(deadline, p.deadline(in, st, horizon));
            if (deadline >= horizon) return;
        }
        if (deadline > 0f) p.handoff(gap, deadline);
    }

    /**
     * 起步允许缩短第一次摆动。只比较压缩到最短摆动仍赶不上的支撑缺口，
     * 可按时交接的候选按运动方向开步。选定后再按支撑余时裁剪首步。
     */
    private double openingPhase(FootGaitCoordinator gait, List<FootInput> feet) {
        var p = gait.plan;
        float horizon = p.seconds(1f);
        var path = p.trajectory();
        path.sample(horizon);
        double lateral = -Math.cos(p.yaw) * path.offsetX - Math.sin(p.yaw) * path.offsetZ;
        double forward = -Math.sin(p.yaw) * path.offsetX + Math.cos(p.yaw) * path.offsetZ;
        if (Math.abs(lateral) < 1e-5) lateral = p.turnAhead(horizon);
        double bestSide = Double.NEGATIVE_INFINITY;
        float bestMargin = Float.NEGATIVE_INFINITY;
        float bestShortfall = Float.POSITIVE_INFINITY;
        int bestWindow = 0;
        for (int i = 0; i < feet.size(); i++) {
            var in = feet.get(i);
            slot(i).openingMinimum = 0;
            slot(i).deadline = in.available ? p.deadline(in, gait.state(i), horizon) : Float.POSITIVE_INFINITY;
        }
        for (int i = 0; i < feet.size(); i++) {
            var in = feet.get(i);
            var foot = p.track(in);
            if (!in.available || foot == null || gait.state(i).mode == Mode.SWINGING) continue;
            for (int w = 0; w < foot.contacts().size(); w++) {
                var group = clip.liftGroup(foot, w);
                float span = p.swingSpan(in, foot, w);
                float handoff = p.seconds(Math.min(span, clip.landingInterval(foot, w)));
                float minimum = Math.max(MIN_SWING_SECONDS, p.seconds(span * MIN_SWING_FRACTION));
                float hold = Float.POSITIVE_INFINITY;
                for (int j = 0; j < feet.size(); j++) {
                    if (i != j && feet.get(j).available && !contains(group, feet.get(j).hip)) {
                        hold = Math.min(hold, slot(j).deadline);
                    }
                }
                float shortfall = Math.max(0f, minimum - hold);
                float margin = Math.min(0f, hold - handoff);
                double side = in.restOffsetX * lateral - in.restOffsetZ * forward;
                var candidate = slot(i);
                if (w == 0 || margin > Math.min(0f, candidate.openingHold - candidate.openingTime)) {
                    candidate.openingHold = hold;
                    candidate.openingTime = handoff;
                    candidate.openingMinimum = minimum;
                    candidate.openingSide = side;
                }
                if (chosen < 0 || shortfall < bestShortfall || shortfall == bestShortfall
                        && (side > bestSide || side == bestSide && (margin > bestMargin
                        || margin == bestMargin && prefer(gait, feet, i, chosen)))) {
                    bestShortfall = shortfall;
                    chosen = i;
                    bestWindow = w;
                    bestMargin = margin;
                    bestSide = side;
                }
            }
        }
        if (chosen < 0) return 0;
        var in = feet.get(chosen);
        var foot = p.track(in);
        float span = p.swingSpan(in, foot, bestWindow);
        // 从静立开始时缺少上一个后蹬，第一步最多占一段交接时间。
        float gap = Math.min(span, clip.landingInterval(foot, bestWindow));
        if (bestMargin < 0f) gap = Math.max(span * MIN_SWING_FRACTION,
                p.phaseAdvance(Math.max(0f, p.seconds(gap) + bestMargin)));
        return WalkCycle.wrap(foot.contacts().get(bestWindow).landingPhase()
                + p.landingShift(in, foot, bestWindow) - gap);
    }

    private static boolean contains(WalkCycle.EventGroup group, String hip) {
        if (group == null) return false;
        for (int j = 0; j < group.members().size(); j++) {
            if (group.members().get(j).hip().equals(hip)) return true;
        }
        return false;
    }

    private static boolean prefer(FootGaitCoordinator gait, List<FootInput> feet, int a, int b) {
        if (a == b || a == gait.lastSwungIndex()) return false;
        return b == gait.lastSwungIndex() || feet.get(a).hip.compareTo(feet.get(b).hip) < 0;
    }

    /** 以最早接替的在途腿为换片锚点。同腿多窗时选最接近当前相位的着地事件。 */
    private double transfer(FootGaitCoordinator gait, List<FootInput> feet) {
        var p = gait.plan;
        float first = Float.POSITIVE_INFINITY;
        double seed = clock;
        for (int i = 0; i < feet.size(); i++) {
            var st = gait.state(i);
            var in = feet.get(i);
            var track = p.track(in);
            if (!in.available || track == null || st.mode != Mode.SWINGING || st.remaining() >= first) continue;
            first = st.remaining();
            float gap = p.phaseAdvance(first);
            double best = Double.POSITIVE_INFINITY;
            for (int w = 0; w < track.contacts().size(); w++) {
                double at = track.contacts().get(w).landingPhase() + p.landingShift(in, track, w) - gap;
                double delta = Math.IEEEremainder(at - clock, 1);
                if (Math.abs(delta) < best) {
                    best = Math.abs(delta);
                    seed = clock + delta;
                }
            }
        }
        return WalkCycle.wrap(seed);
    }

    /** 一次裁决一组。离地截止时间只限制当前支点，不减去本腿的摆动时长。 */
    private void choose(FootGaitCoordinator gait, List<FootInput> feet, float dt) {
        var p = gait.plan;
        int best = chosen;
        float first = Float.POSITIVE_INFINITY;
        float elapsed = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < feet.size(); i++) {
            var s = slot(i);
            var st = gait.state(i);
            if (s.foot == null || st.mode == Mode.SWINGING && p.progress(st, dt) < 1f) continue;
            if (opening) continue;
            float left = s.gap - s.span;
            var in = feet.get(i);
            if (st.mode == Mode.PLANTED) {
                s.deadline = p.deadline(in, st, p.seconds(Math.min(s.gap, s.span)));
                if (insideMargin(p, in, st.targetX, st.targetZ) < 0.6f) s.deadline = 0;
            }
            boolean urgent = s.deadline <= dt;
            if (left > 1e-5f && !urgent) continue;
            float priority = urgent ? s.deadline : Float.POSITIVE_INFINITY;
            if (best < 0 || priority < first || priority == first && (-left > elapsed
                    || -left == elapsed && prefer(gait, feet, i, best))) {
                first = priority;
                elapsed = -left;
                best = i;
            }
        }
        if (best < 0) return;
        var group = slot(best).group;
        for (int i = 0; i < feet.size(); i++) {
            var s = slot(i);
            if (s.foot == null || i != best && (group == null || s.group != group
                    || Math.abs((s.landing - s.span) - (slot(best).landing - slot(best).span)) >= 0.5)) continue;
            var st = gait.state(i);
            if (st.mode == Mode.SWINGING && p.progress(st, dt) < 1f) continue;
            s.selected = true;
            s.reason = opening ? Reason.OPEN : s.gap > s.span + 1e-5f ? Reason.LIMIT : Reason.EVENT;
        }
    }
}
