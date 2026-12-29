package io.github.sweetzonzi.arms_core.common.control;

import org.jetbrains.annotations.Nullable;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;

/**
 * 物理线程每个装配一份。原片提供接触事件和净空，实际速度决定步幅，转向驱动限制可预见的转角。
 * 所有腿使用同一根运动预测，局部站位随预测朝向旋转，因而弯道的内外脚有不同的步长和落向。
 */
final class WalkStepPlan {
    private static final float FOLLOW_SECONDS = 0.12f;
    private @Nullable WalkCycle cycle;
    // 按装配延迟分配。预览只读实时计划的同一条世界轨迹。
    private WalkTrajectory path;

    private float originTime, originX, originZ;
    private float phase, rate;
    // 按物理步独立观测实速方向和机身朝向。身体追赶目标角度时可以保持直行。
    private float courseRate, headingRate, observedSeconds;
    double landingHipX, landingHipZ;
    float landingVx, landingVz;
    private float turnLimit, requestedYaw = Float.NaN;
    private float followTime, followDirection;
    private boolean sustainedTurn;
    private float maxStrideScale = WalkCycle.MAX_STRIDE_SCALE;
    private boolean moving, running, sampled;
    double rootX, rootZ;
    // 平移来自整机质心。根、髋和站位都绕它转，原片的站位仍相对根定义。
    private double pivotX, pivotZ;
    private double localOffsetX, localOffsetZ;
    float yaw, vx, vz, omega, stepSeconds;
    double goalX, goalZ;
    float goalYaw;

    WalkTrajectory trajectory() {
        if (path == null) path = new WalkTrajectory();
        return path;
    }

    void clear() {
        cycle = null;
        if (path != null) path.reset();
        phase = Float.NaN;
        moving = running = sampled = false;
        followTime = headingRate = observedSeconds = courseRate = 0f;
        requestedYaw = Float.NaN;
        sustainedTurn = false;
        maxStrideScale = WalkCycle.MAX_STRIDE_SCALE;
    }

    void motion(double x, double z, float heading, float dx, float dz, float angular,
                float requested, float steeringSpeed) {
        pivotX = rootX = x;
        pivotZ = rootZ = z;
        localOffsetX = localOffsetZ = 0;
        float previousX = vx, previousZ = vz, previousYaw = yaw;
        yaw = Float.isFinite(heading) ? heading : 0f;
        vx = Float.isFinite(dx) ? dx : 0f;
        vz = Float.isFinite(dz) ? dz : 0f;
        omega = Float.isFinite(angular) ? angular : 0f;
        turnLimit = Float.isFinite(steeringSpeed) ? Math.max(0f, steeringSpeed) : Math.abs(omega);
        float nextYaw = Float.isFinite(requested) ? requested : yaw;
        float change = Float.isFinite(requestedYaw) ? wrapAngle(nextYaw - requestedYaw) : 0f;
        if (moving && stepSeconds > 0 && previousX * vx + previousZ * vz > 0) {
            // 在同一跟随时间窗内按实耗时合并转角。输入到达间隔和幅度不参与转速估计。
            float angle = (float) Math.atan2(previousX * vz - previousZ * vx, previousX * vx + previousZ * vz);
            float seconds = observedSeconds + stepSeconds;
            headingRate = (headingRate * observedSeconds + wrapAngle(yaw - previousYaw)) / seconds;
            courseRate = (courseRate * observedSeconds + angle) / seconds;
            observedSeconds = Math.min(FOLLOW_SECONDS, seconds);
        } else {
            observedSeconds = courseRate = headingRate = 0;
        }
        if (Math.abs(change) > 1e-4f) {
            // 连续跟随的输入通常每游戏刻更新一次。大幅跳转给的是终点，不能再沿惯性外推。
            sustainedTurn = followTime > 0f && followDirection * change > 0f;
            followTime = Math.abs(change) <= 0.10f * turnLimit ? FOLLOW_SECONDS : 0f;
            followDirection = change;
        }
        requestedYaw = nextYaw;
    }

    /** 世界系下从根到转心的水平向量。将它转回当前朝向，后续可直接和各腿的局部站位一起旋转。 */
    void pivotOffset(double x, double z) {
        pivotX = rootX + x;
        pivotZ = rootZ + z;
        double cos = Math.cos(yaw), sin = Math.sin(yaw);
        localOffsetX = cos * x + sin * z;
        localOffsetZ = cos * z - sin * x;
    }

    /** 片段只提供节奏与事件。显式相位用于从已知取样点接续，普通起步由调度器选相。 */
    void rhythm(@Nullable WalkCycle clip, @Nullable WalkCycle fallback, float seed,
                float playback, float slope, boolean travel, boolean flight, float dt) {
        stepSeconds = dt;
        followTime = Math.max(0f, followTime - dt);
        moving = travel;
        running = travel && flight;
        sampled = travel && clip != null;
        cycle = sampled ? clip : fallback;
        phase = Float.isFinite(seed) ? WalkCycle.wrap(seed) : Float.NaN;
        rate = 1f;
        if (sampled) {
            rate = Float.isFinite(playback) ? Math.max(WalkCycle.MIN_RATE, playback) : 1f;
        } else if (travel && cycle != null) {
            double speed = Math.hypot(vx, vz) * (Float.isFinite(slope) ? Math.max(1f, slope) : 1f);
            rate = cycle.playbackRate(speed);
        }
        originTime = originX = originZ = 0f;
        float course = moving && followTime > 0 && sustainedTurn && followDirection * courseRate > 0 ? courseRate : 0;
        trajectory().start(vx, vz, course, slope, cycle == null ? 0f : rate / cycle.period());
    }

    /** 只用当前参与调度的腿在原片接触两端可增加的行程限制放大倍率。 */
    void measureStride(java.util.List<FootInput> inputs) {
        maxStrideScale = WalkCycle.MAX_STRIDE_SCALE;
        if (!moving || cycle == null) return;
        for (int i = 0; i < inputs.size(); i++) {
            var in = inputs.get(i);
            var foot = in.available ? track(in) : null;
            if (foot != null) maxStrideScale = Math.min(maxStrideScale, foot.maxStrideScale());
        }
    }

    boolean travelling() { return moving; }
    boolean permitsFlight() { return running && cycle != null; }
    boolean follows(@Nullable WalkCycle clip) { return sampled && clip == cycle; }
    @Nullable WalkCycle cycle() { return cycle; }

    float turnError() {
        return wrapAngle(requestedYaw - yaw);
    }

    private boolean followingTurn() {
        // 连续行进转弯时，机体可以始终滞后于输入。方向突变或输入停止仍按有限目标处理。
        if (moving) return followTime > 0f && sustainedTurn && followDirection * headingRate > 0f;
        float pending = turnError();
        return followTime > 0f && followDirection * omega > 0f && Math.abs(pending) < Math.toRadians(12)
                && (omega * pending >= 0f || Math.abs(pending) <= Math.toRadians(2));
    }

    /** 控制目标可以瞬变，提前量限定在驱动能实际转过的角度内。 */
    float turnAhead(float seconds) {
        float pending = turnError();
        float limit = turnLimit * seconds;
        // 连续跟随时，输入每个游戏刻跳变一次，不能把正常跟随滞后误认为即将停转。
        // 行进时按最近实测的机身转速外推，避免跟着支撑腿的瞬时受力来回摆动。
        float rate = moving ? headingRate : omega;
        float lead = followingTurn() ? rate * seconds : pending;
        return Math.clamp(lead, -limit, limit);
    }

    /** 预览只复制计划状态，沿本步轨迹查询未来的根、速度和相位。 */
    void projectInto(WalkStepPlan out, float seconds) {
        // 一次小幅输入只能证明有一个新朝向。至少再观测到一次同向更新才外推连续转身。
        boolean following = sustainedTurn && followingTurn();
        float limit = turnLimit * seconds;
        float turn = following ? turnAhead(seconds) : Math.clamp(turnError(), -limit, limit);
        out.path = path;
        out.originTime = originTime + seconds;
        path.sample(out.originTime);
        out.originX = path.offsetX;
        out.originZ = path.offsetZ;
        out.yaw = wrapAngle(yaw + turn);
        out.pivotX = pivotX + (out.originX - originX);
        out.pivotZ = pivotZ + (out.originZ - originZ);
        out.localOffsetX = localOffsetX;
        out.localOffsetZ = localOffsetZ;
        double cos = Math.cos(out.yaw), sin = Math.sin(out.yaw);
        out.rootX = out.pivotX - cos * localOffsetX + sin * localOffsetZ;
        out.rootZ = out.pivotZ - sin * localOffsetX - cos * localOffsetZ;
        out.vx = path.velocityX;
        out.vz = path.velocityZ;
        out.turnLimit = turnLimit;
        out.followTime = following ? followTime : 0f;
        out.followDirection = followDirection;
        out.headingRate = headingRate;
        out.sustainedTurn = following;
        // 行进预览只推进实测运动，保留最后收到的目标。原地连续转步沿用跟随误差。
        out.requestedYaw = !moving && following ? wrapAngle(requestedYaw + turn) : requestedYaw;
        out.omega = seconds == 0f || following ? omega
                : Math.abs(out.turnError()) > 1e-4f ? Math.copySign(turnLimit, out.turnError()) : 0f;
        out.moving = moving;
        out.running = running;
        out.sampled = sampled;
        out.cycle = cycle;
        out.phase = phase;
        if (moving && cycle != null) {
            out.phase = (phase + phaseAdvance(seconds)) % 1f;
        }
        out.rate = rate;
    }

    /** 水平位移与实际落点规划共用本物理步的轨迹，单位 m。 */
    void appendForecast(StringBuilder out) {
        if (path == null || !path.started()) return;
        out.append("|walk_origin=").append(rootX).append('/').append(rootZ);
        for (int ms = 100; ms <= 400; ms *= 2) {
            float time = ms / 1000f;
            path.sample(time);
            double angle = yaw + turnAhead(time);
            double cos = Math.cos(angle), sin = Math.sin(angle);
            double dx = pivotX - rootX - cos * localOffsetX + sin * localOffsetZ;
            double dz = pivotZ - rootZ - sin * localOffsetX - cos * localOffsetZ;
            out.append("|walk_forecast_").append(ms).append('=').append((float) (path.offsetX + dx))
                    .append('/').append((float) (path.offsetZ + dz));
        }
    }

    /** 原地连续转向转过两侧触发界限后，当前支撑脚必已超出容差。有限转向只推到目标角。 */
    float pivotWindow() {
        if (!(turnLimit > 0f)) return 0f;
        if (!followingTurn()) return Math.abs(turnError()) / turnLimit;
        return Math.abs(omega) > TURNING_RATE ? 2f * STEP_TRIGGER_YAW / Math.min(turnLimit, Math.abs(omega)) : 0f;
    }

    @Nullable WalkCycle.Foot track(FootInput in) {
        return cycle != null && in.hip != null ? cycle.foot(in.hip) : null;
    }

    float rate() { return rate; }

    float phase() { return phase; }
    void phase(double value) { phase = WalkCycle.wrap(value); }
    float tickPhase(float dt) { return cycle == null ? 0f : dt * rate / cycle.period(); }

    /** 接替决定脚贴地多久。每腿能锁定的部分由触地时的轨迹和可达范围另行计算。 */
    float support(WalkCycle.Foot track, int window) {
        return track.interval(window) - swingSpan(track, track.next(window));
    }

    float swingSpan(WalkCycle.Foot track) {
        return swingSpan(track, track.contacts().indexOf(track.stance()));
    }

    float swingSpan(WalkCycle.Foot track, int window) {
        float swing = track.swing(window);
        if (running) return swing;
        // 其他支撑窗覆盖起摆时允许多组交叠，否则等待前组落地。
        float lift = track.contacts().get(track.previous(window)).liftOffPhase();
        for (int i = 0; i < cycle.feet().size(); i++) {
            var other = cycle.feet().get(i);
            if (other == track) continue;
            for (int j = 0; j < other.contacts().size(); j++) {
                var stance = other.contacts().get(j);
                if (WalkCycle.wrap(lift - stance.landingPhase()) < stance.fraction()) return swing;
            }
        }
        return Math.min(swing, cycle.landingInterval(track, window));
    }

    float untilLanding(WalkCycle.Foot track) {
        float gap = 1f;
        for (int w = 0; w < track.contacts().size(); w++) {
            float left = WalkCycle.wrap(track.contacts().get(w).landingPhase() - phase);
            if (left > 0f) gap = Math.min(gap, left);
        }
        return gap;
    }

    /** 触地后按本腿站位的预计行程折算无滑移时间。只裁剪锁定，不移动接触事件。 */
    float lockSpan(FootState st, float span) {
        return lockSpan(st, span, 0);
    }

    float lockSpan(FootState st, float span, float arrival) {
        var track = st.track;
        float authored = track.contacts().get(st.window).fraction();
        if (track.supportTravel().isEmpty()) return Math.min(authored, span);
        float at = originTime + arrival;
        float end = path.timeAt(path.phaseAt(at) + span);
        path.sample(at);
        double x0 = path.offsetX, z0 = path.offsetZ;
        float d0 = path.distance;
        path.sample(end);
        float distance = path.distance - d0;
        // 同一条弧线上，内外脚扫过的路程不同。以站位相对质心的转动补偿弧长。
        float from = turnAhead(arrival);
        float turn = turnAhead(end - originTime) - from;
        if (turn != 0) {
            double x = -Math.cos(yaw + from) * (st.centerX + localOffsetX) + Math.sin(yaw + from) * (st.centerZ + localOffsetZ);
            double z = -Math.sin(yaw + from) * (st.centerX + localOffsetX) - Math.cos(yaw + from) * (st.centerZ + localOffsetZ);
            double dx = path.offsetX - x0, dz = path.offsetZ - z0;
            double chord = Math.hypot(dx, dz);
            double sweep = Math.hypot(dx + (Math.cos(turn) - 1) * x - Math.sin(turn) * z,
                    dz + Math.sin(turn) * x + (Math.cos(turn) - 1) * z);
            // 保留累计路程中不能由首尾弦表示的部分。折返使弦长趋零时仍连续。
            distance = (float) (Math.max(0, distance - chord) + sweep);
        }
        float travel = track.supportTravel().get(st.window);
        return Math.min(authored, distance > travel ? span * travel / distance : span);
    }

    /** 预测固定支点因伸展或扭转越界的时刻，查询只读本步的根轨迹。 */
    float deadline(FootInput in, FootState st, float horizon) {
        if (st.mode != Mode.PLANTED || !in.hasRestOffset || !Float.isFinite(horizon)) return Float.POSITIVE_INFINITY;
        // 接触两端允许沿踏面退让。只因横向越界或扭转提前起摆，避免拿固定支点的期限抢拍。
        double budget = st.support.canYield(this) ? in.chainLength * in.chainLength : horizontalBudget(in, st);
        float lo = 0f;
        for (int i = 1; i <= 4; i++) {
            float hi = horizon * i / 4;
            if (canHold(in, st, hi, budget)) {
                lo = hi;
                continue;
            }
            while (hi - lo > Math.max(stepSeconds, 0.001f)) {
                float mid = (lo + hi) * 0.5f;
                if (canHold(in, st, mid, budget)) lo = mid;
                else hi = mid;
            }
            return hi;
        }
        return Float.POSITIVE_INFINITY;
    }

    private static double horizontalBudget(FootInput in, FootState st) {
        double reach = in.chainLength * WalkSwingPlanner.MAX_REACH_RATIO;
        double height = Math.max(0.0, in.hipY - st.targetTipY);
        double tolerance = SETTLE_DEADZONE_RATIO * in.chainLength;
        return Math.max(reach * reach - height * height, tolerance * tolerance);
    }

    /** 按交接时的髋位置计算伸展缺口。脚掌按落向反算踝点，球足直接检查球心。 */
    double supportExcess(FootInput in, FootState st, float time) {
        float turn = turnAhead(time);
        trajectory().sample(originTime + time);
        double x = in.hipX - pivotX, z = in.hipZ - pivotZ;
        double dx = pivotX + Math.cos(turn)*x - Math.sin(turn)*z + path.offsetX - originX - st.targetX;
        double dz = pivotZ + Math.sin(turn)*x + Math.cos(turn)*z + path.offsetZ - originZ - st.targetZ;
        return extension(in, dx, in.hipY - st.targetTipY, dz, st.plantedYaw);
    }

    static double extension(FootInput in, double dx, double dy, double dz, float heading) {
        double reach = in.chainLength;
        if (in.proximalReach > 0 && Float.isFinite(heading)) {
            double cos = Math.cos(heading), sin = Math.sin(heading);
            dx += cos * in.ankleX - sin * in.ankleZ;
            dy -= in.ankleY;
            dz += sin * in.ankleX + cos * in.ankleZ;
            reach = in.proximalReach;
        }
        return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - reach - GroundProbe.EPSILON);
    }

    private boolean canHold(FootInput in, FootState st, float time, double budget) {
        float turn = turnAhead(time);
        if (Math.abs(wrapAngle(yaw + turn - st.plantedYaw)) > STEP_TRIGGER_YAW) return false;
        double sin = Math.sin(turn), cos = Math.cos(turn);
        path.sample(originTime + time);
        double x = in.hipX - pivotX, z = in.hipZ - pivotZ;
        double dx = pivotX + cos * x - sin * z + path.offsetX - originX - st.targetX;
        double dz = pivotZ + sin * x + cos * z + path.offsetZ - originZ - st.targetZ;
        return dx * dx + dz * dz <= budget && (in.proximalReach <= 0 ||
                extension(in, dx, in.hipY - st.targetTipY, dz, st.plantedYaw) <= 0);
    }

    void prepareTiming() {
        if (moving && cycle != null) rate = path.timing(cycle, maxStrideScale);
    }

    float strideScale(float span, float duration) {
        if (cycle == null || !(span > 0f && duration > 0f)) return 1f;
        float distance = path.distanceBetween(originTime, originTime + duration);
        return cycle.strideAtRate(distance / duration, span * cycle.period() / duration);
    }

    /** 仅缩放围绕原站位的纵向分量，摆动和接触过渡使用相同的自由足姿。 */
    double strideAdjustment(FootInput in, float x, float z, float scale) {
        double speed2 = vx * vx + vz * vz;
        if (!(speed2 > 0)) return 0;
        double sin = Math.sin(yaw), cos = Math.cos(yaw);
        double centerX = rootX - cos * x + sin * z;
        double centerZ = rootZ - sin * x - cos * z;
        double along = ((in.animX - centerX) * vx + (in.animZ - centerZ) * vz) / speed2;
        return along * (scale - 1);
    }

    float phaseAdvance(float seconds) {
        return path.phaseAt(originTime + seconds) - path.phaseAt(originTime);
    }

    float seconds(float gap) {
        return gap > 0f ? path.timeAt(path.phaseAt(originTime) + gap) - originTime : 0f;
    }

    /** 只用实际播放量推进本步。以轨迹上的剩余时间交接换片，避免把低速瞬时倍率冻结到落地。 */
    float progress(FootState st, float dt) {
        float duration = st.travel && moving && cycle == st.clip && st.track != null
                ? Math.max(0.08f, st.span * cycle.period() / rate) : st.duration;
        return duration > 0f ? Math.min(1f, st.progress + dt / duration) : 1f;
    }

    float advance(FootState st, float dt) {
        float progress = progress(st, dt);
        if (st.travel && moving && cycle == st.clip && st.track != null) {
            float left = 1f - progress;
            if (left > 0f) st.duration = Math.max(0.08f, seconds(st.span * left) / left);
            return progress;
        }
        return progress;
    }

    /**
     * 选取承重中段的根位置作为下一站位。对行走按原片支撑长度外推，收步沿制动轨迹预测。
     * 仅在升脚前及摆动前段更新，落地后锚点固定在世界坐标系内。
     */
    void predict(FootInput in, FootState st, float remaining) {
        goalX = in.restX;
        goalZ = in.restZ;
        goalYaw = yaw;
        landingHipX = in.hipX;
        landingHipZ = in.hipZ;
        landingVx = vx;
        landingVz = vz;
        if (!Double.isFinite(rootX) || !Double.isFinite(rootZ)) return;
        boolean travel = st.travel && moving;
        float landingTime = originTime + remaining;
        float lead = remaining;
        if (travel && st.track != null && st.clip == cycle) {
            float center = path.phaseAt(landingTime) + 0.5f * support(st.track, st.window);
            lead = path.timeAt(center) - originTime;
        }
        float arrival = turnAhead(remaining);
        trajectory().sample(landingTime);
        float rootDx = path.offsetX - originX, rootDz = path.offsetZ - originZ;
        double hx = in.hipX - pivotX, hz = in.hipZ - pivotZ;
        landingHipX = pivotX + rootDx + Math.cos(arrival) * hx - Math.sin(arrival) * hz;
        landingHipZ = pivotZ + rootDz + Math.sin(arrival) * hx + Math.cos(arrival) * hz;
        landingVx = path.velocityX;
        landingVz = path.velocityZ;
        if (!in.hasRestOffset) return;
        float speed = (float) Math.hypot(landingVx, landingVz);
        boolean authored = travel && st.track != null && st.clip == cycle;
        float x = authored ? st.centerX : in.restOffsetX;
        float z = authored ? st.centerZ : in.restOffsetZ;
        // 限制足部相对根的预转行程，给宽站姿留出伸展余量。
        float radius = (float) Math.hypot(x, z);
        float arcLimit = 0.25f * in.chainLength / Math.max(radius, 1e-4f);
        // 连续转步瞄准下一段支撑的中点。若终点已落入本脚能覆盖的弧段，允许在
        // 下一次换脚前直接对齐终点，避免短转身结束后再抬起同一只脚。
        boolean canFinish = !followingTurn() && Math.abs(turnError() - arrival) <= arcLimit;
        float targetTurn = travel ? turnAhead(lead) : turnAhead(remaining + (canFinish ? st.duration : 0.5f * st.duration));
        float turn = arrival + Math.clamp(targetTurn - arrival, -arcLimit, arcLimit);
        goalYaw = wrapAngle(yaw + turn);
        path.sample(originTime + lead);
        float sine = (float) Math.sin(goalYaw), cosine = (float) Math.cos(goalYaw);
        double offsetX = path.offsetX - originX - cosine * (x + localOffsetX) + sine * (z + localOffsetZ);
        double offsetZ = path.offsetZ - originZ - sine * (x + localOffsetX) - cosine * (z + localOffsetZ);
        if (travel && speed > 1e-4f) {
            // 预测脚在着地瞬间相对于根的横向距离，内侧脚应给转弯留出余量。
            float landingYaw = yaw + arrival;
            float sin = (float) Math.sin(landingYaw), cos = (float) Math.cos(landingYaw);
            double lateral = -cos * (offsetX - rootDx) - sin * (offsetZ - rootDz) - localOffsetX;
            float side = Math.signum(in.restOffsetX);
            double correction = side * Math.max(0f, st.stanceWidth(in) - side * lateral);
            offsetX -= cos * correction;
            offsetZ -= sin * correction;
        }
        goalX = pivotX + offsetX;
        goalZ = pivotZ + offsetZ;
        if (!travel && in.proximalReach > 0) {
            // 只调整未锁定的候选落点。先消耗预转量，再让低优先级足掌姿态退让。
            double height = in.hipY - (st.startGroundY + in.tipAboveSole);
            if (extension(in, landingHipX - goalX, height, landingHipZ - goalZ, goalYaw) > 0) {
                float lo = 0, hi = 1;
                for (int i = 0; i < 10; i++) {
                    float mid = (lo + hi) * .5f;
                    float angle = yaw + arrival + mid * (turn - arrival);
                    double cx = pivotX + rootDx - Math.cos(angle)*(x + localOffsetX) + Math.sin(angle)*(z + localOffsetZ);
                    double cz = pivotZ + rootDz - Math.sin(angle)*(x + localOffsetX) - Math.cos(angle)*(z + localOffsetZ);
                    if (extension(in, landingHipX - cx, height, landingHipZ - cz, angle) > 0) hi = mid;
                    else lo = mid;
                }
                goalYaw = wrapAngle(yaw + arrival + lo * (turn - arrival));
                goalX = pivotX + rootDx - Math.cos(goalYaw)*(x + localOffsetX) + Math.sin(goalYaw)*(z + localOffsetZ);
                goalZ = pivotZ + rootDz - Math.sin(goalYaw)*(x + localOffsetX) - Math.cos(goalYaw)*(z + localOffsetZ);
            }
        }
        if (authored && speed > 1e-4f) {
            // 固定锚点只需在承重开始时可达，滚入期间保留完整的根行程。
            // 只缩短纵向前伸，保留触地前整个根位移，踏面由协调器随后复核。
            double ux = landingVx / speed, uz = landingVz / speed;
            float span = support(st.track, st.window);
            float entry = (span - lockSpan(st, span, remaining)) * 0.5f;
            float at = path.timeAt(path.phaseAt(landingTime) + entry);
            path.sample(at);
            float angle = turnAhead(at - originTime);
            double dx = goalX - (pivotX + path.offsetX - originX + Math.cos(angle) * hx - Math.sin(angle) * hz);
            double dz = goalZ - (pivotZ + path.offsetZ - originZ + Math.sin(angle) * hx + Math.cos(angle) * hz);
            double lateral = dx * uz - dz * ux;
            // 预测期间以原片接触时的相对高度计算，不把当前抬升的根高度一直外推到落地。
            double tipY = Float.isFinite(st.landingY) && Double.isFinite(in.rootY)
                    ? in.rootY + st.landingY : st.startGroundY + in.tipAboveSole;
            double height = Math.max(0, in.hipY - tipY);
            double reach = Math.min(st.track.poseReach(), in.chainLength * WalkSwingPlanner.MAX_REACH_RATIO);
            double budget = reach * reach - height * height - lateral * lateral;
            if (budget > 0) {
                double margin = Math.sqrt(budget);
                double along = dx * ux + dz * uz;
                double excess = along - Math.clamp(along, -margin, margin);
                goalX -= ux * excess;
                goalZ -= uz * excess;
            }
        }
    }
}
