package io.github.sweetzonzi.arms_core.common.control;

import org.jetbrains.annotations.Nullable;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;

/**
 * 物理线程每个装配一份。原片提供接触事件和净空，实际速度决定步幅，转向驱动限制可预见的转角。
 * 所有腿使用同一根运动预测，局部站位随预测朝向旋转，因而弯道的内外脚有不同的步长和落向。
 */
final class WalkStepPlan {
    private @Nullable WalkCycle cycle;
    // 按装配延迟分配。预览只读实时计划的同一条世界轨迹。
    private WalkTrajectory path;

    private float originTime, originX, originZ;
    private float phase, rate;
    // 两次转向输入之间，控制器实际行进方向的变化。身体追赶目标角度时可以保持直行。
    private float courseRate, sampleTime, sampleVx, sampleVz;
    double landingHipX, landingHipZ;
    float landingVx, landingVz;
    private float turnLimit, requestedYaw = Float.NaN;
    private float followTime, followDirection;
    private boolean sustainedTurn;
    private float maxStrideScale = WalkCycle.MAX_STRIDE_SCALE;
    private boolean moving, running, sampled;
    double rootX, rootZ;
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
        followTime = courseRate = sampleTime = sampleVx = sampleVz = 0f;
        requestedYaw = Float.NaN;
        sustainedTurn = false;
        maxStrideScale = WalkCycle.MAX_STRIDE_SCALE;
    }

    void motion(double x, double z, float heading, float dx, float dz, float angular,
                float requested, float steeringSpeed) {
        rootX = x;
        rootZ = z;
        yaw = Float.isFinite(heading) ? heading : 0f;
        vx = Float.isFinite(dx) ? dx : 0f;
        vz = Float.isFinite(dz) ? dz : 0f;
        omega = Float.isFinite(angular) ? angular : 0f;
        turnLimit = Float.isFinite(steeringSpeed) ? Math.max(0f, steeringSpeed) : Math.abs(omega);
        float nextYaw = Float.isFinite(requested) ? requested : yaw;
        float change = Float.isFinite(requestedYaw) ? wrapAngle(nextYaw - requestedYaw) : 0f;
        if ((vx == 0f && vz == 0f) || !Float.isFinite(requestedYaw)) {
            sampleVx = vx;
            sampleVz = vz;
            sampleTime = courseRate = 0f;
        }
        if (Math.abs(change) > 1e-4f) {
            // 连续跟随的输入通常每游戏刻更新一次。大幅跳转给的是终点，不能再沿惯性外推。
            sustainedTurn = followTime > 0f && followDirection * change > 0f;
            followTime = Math.abs(change) <= 0.10f * turnLimit ? 0.12f : 0f;
            followDirection = change;
            float angle = (float) Math.atan2(sampleVx * vz - sampleVz * vx, sampleVx * vx + sampleVz * vz);
            courseRate = sustainedTurn && sampleTime > 0f && angle * change > 0f && followTime > 0f
                    ? Math.copySign(Math.min(Math.abs(angle), Math.abs(change)) / sampleTime, angle) : 0f;
            sampleVx = vx;
            sampleVz = vz;
            sampleTime = 0f;
        }
        requestedYaw = nextYaw;
    }

    /** 片段只提供节奏与事件。显式相位用于从已知取样点接续，普通起步由调度器选相。 */
    void rhythm(@Nullable WalkCycle clip, @Nullable WalkCycle fallback, float seed,
                float playback, float slope, boolean travel, boolean flight, float dt) {
        stepSeconds = dt;
        sampleTime += dt;
        followTime = Math.max(0f, followTime - dt);
        if (followTime == 0f) courseRate = 0f;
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
        trajectory().start(vx, vz, courseRate, slope, cycle == null ? 0f : rate / cycle.period());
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

    void limitStride(float scale) {
        maxStrideScale = Math.min(maxStrideScale, scale);
    }

    /**
     * 在原片站位两侧，取实际髋高下可达球沿行进方向的截线。若触地最多前伸 F，
     * 承重经过相位 p 时最多后伸 B，则整周期行程 D 必须满足 p·D ≤ F+B。
     * 两端可不对称，整段取交集，避免某个瞬时髋高约束整圈。
     */
    void observeSupport(FootInput in, FootState st, double elapsed) {
        double speed = Math.hypot(vx, vz);
        if (!(speed > 0)) return;
        double sin = Math.sin(yaw), cos = Math.cos(yaw);
        double x = rootX - in.hipX - cos * st.centerX + sin * st.centerZ;
        double z = rootZ - in.hipZ - sin * st.centerX - cos * st.centerZ;
        double h = in.hipY - st.targetTipY;
        double reach = in.chainLength;
        if (in.proximalReach > 0 && Float.isFinite(st.plantedYaw)) {
            double a = Math.cos(st.plantedYaw), b = Math.sin(st.plantedYaw);
            x += a * in.ankleX - b * in.ankleZ;
            z += b * in.ankleX + a * in.ankleZ;
            h -= in.ankleY;
            reach = in.proximalReach;
        }
        reach *= WalkSwingPlanner.MAX_REACH_RATIO;
        double side = (x * vz - z * vx) / speed;
        double square = reach * reach - h * h - side * side;
        if (!(square > 0)) return;
        double along = (x * vx + z * vz) / speed;
        double radius = Math.sqrt(square);
        if (st.contact != 0) {
            st.frontReach = Math.max(0, radius - along);
            // 首次触地还没有完整的实测支撑段，先按当前高度的整条可达弦预估。
            if (!Float.isFinite(st.measuredScale) && st.frontReach > 0) {
                double demand = support(in, st.track, st.window) * cycle.stride();
                if (demand > 0) st.measuredScale = (float) (2 * radius / demand);
            }
            return;
        }
        double travel = st.frontReach + radius + along;
        if (travel > 0 && elapsed > 0 && st.frontReach > 0) {
            // 离地事件在物理步边界提交，给相位跨过交接点的那一步留出行程。
            double phase = elapsed + tickPhase(stepSeconds);
            st.supportScale = Math.min(st.supportScale, (float) (travel / (phase * cycle.stride())));
        }
    }

    /** 离地时提交整段测量。不同接触窗的站位不互相平移。 */
    void finishSupport(FootInput in, FootState st, int nextWindow) {
        st.measuredScale = st.supportScale;
        st.rearReach = st.window == nextWindow && Float.isFinite(st.measuredScale)
                ? st.measuredScale * cycle.stride() * support(in, st.track, st.window) - st.frontReach
                : Double.POSITIVE_INFINITY;
        st.plantedPhase = Double.NaN;
    }

    boolean travelling() { return moving; }
    boolean permitsFlight() { return running && cycle != null; }
    boolean follows(@Nullable WalkCycle clip) { return running && sampled && clip == cycle; }
    @Nullable WalkCycle cycle() { return cycle; }

    float turnError() {
        return wrapAngle(requestedYaw - yaw);
    }

    private boolean followingTurn() {
        float pending = turnError();
        return followTime > 0f && followDirection * omega > 0f && Math.abs(pending) < Math.toRadians(12)
                && (omega * pending >= 0f || Math.abs(pending) <= Math.toRadians(2));
    }

    /** 控制目标可以瞬变，提前量限定在驱动能实际转过的角度内。 */
    float turnAhead(float seconds) {
        float pending = turnError();
        float limit = turnLimit * seconds;
        // 连续跟随时，输入每个游戏刻跳变一次，不能把正常跟随滞后误认为即将停转。
        float lead = followingTurn() ? omega * seconds : pending;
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
        out.rootX = rootX + (out.originX - originX);
        out.rootZ = rootZ + (out.originZ - originZ);
        out.yaw = wrapAngle(yaw + turn);
        out.vx = path.velocityX;
        out.vz = path.velocityZ;
        out.turnLimit = turnLimit;
        out.followTime = following ? followTime : 0f;
        out.followDirection = followDirection;
        out.sustainedTurn = following;
        out.requestedYaw = following ? wrapAngle(requestedYaw + turn) : requestedYaw;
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
            path.sample(ms / 1000f);
            out.append("|walk_forecast_").append(ms).append('=').append(path.offsetX).append('/').append(path.offsetZ);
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

    /** 按同一支撑中心对称收短长行程中的接触窗。 */
    float support(FootInput in, WalkCycle.Foot track, int window) {
        float duration = track.contacts().get(window).fraction();
        // 步行接替会延长短支撑窗。落点必须覆盖实际锁定区间的中点。
        if (!running) return track.interval(window) - swingSpan(in, track, track.next(window));
        // 腾空片只在预测行程超出此支撑窗能回撤的距离时才缩短锁脚，保持原支撑中心。
        var contact = track.contacts().get(window);
        float travel = path.distanceBetween(originTime, originTime + seconds(duration));
        float available = contact.naturalSpeed() * cycle.period() * duration * track.maxStrideScale();
        if (!track.supportTravel().isEmpty() && track.supportTravel().get(window) > 0) {
            available = Math.min(available, track.supportTravel().get(window));
        }
        return travel > available && available > 0f ? duration * available / travel : duration;
    }

    float landingShift(FootInput in, WalkCycle.Foot track, int window) {
        return running ? 0.5f * (track.contacts().get(window).fraction() - support(in, track, window)) : 0f;
    }

    float swingSpan(WalkCycle.Foot track) {
        return swingSpan(null, track, track.contacts().indexOf(track.stance()));
    }

    float swingSpan(FootInput in, WalkCycle.Foot track) {
        return swingSpan(in, track, track.contacts().indexOf(track.stance()));
    }

    float swingSpan(@Nullable FootInput in, WalkCycle.Foot track, int window) {
        float swing = track.swing(window);
        if (running) return in == null ? swing : swing + landingShift(in, track, window)
                + landingShift(in, track, track.previous(window));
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

    float untilLanding(FootInput in, WalkCycle.Foot track) {
        float gap = 1f;
        for (int w = 0; w < track.contacts().size(); w++) {
            float left = WalkCycle.wrap(landingPhase(in, track, w) - phase);
            if (left > 0f) gap = Math.min(gap, left);
        }
        return gap;
    }

    /** 原片触地相位加上本腿接触窗的偏移。 */
    float landingPhase(FootInput in, WalkCycle.Foot track, int window) {
        return track.contacts().get(window).landingPhase() + landingShift(in, track, window);
    }

    /** 预测固定支点因伸展或扭转越界的时刻，查询只读本步的根轨迹。 */
    float deadline(FootInput in, FootState st, float horizon) {
        if (st.mode != Mode.PLANTED || !in.hasRestOffset || !Float.isFinite(horizon)) return Float.POSITIVE_INFINITY;
        double budget = horizontalBudget(in, st);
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
        double x = in.hipX - rootX, z = in.hipZ - rootZ;
        double dx = rootX + Math.cos(turn)*x - Math.sin(turn)*z + path.offsetX - originX - st.targetX;
        double dz = rootZ + Math.sin(turn)*x + Math.cos(turn)*z + path.offsetZ - originZ - st.targetZ;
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
        double x = in.hipX - rootX, z = in.hipZ - rootZ;
        double dx = rootX + cos * x - sin * z + path.offsetX - originX - st.targetX;
        double dz = rootZ + sin * x + cos * z + path.offsetZ - originZ - st.targetZ;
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
            float center = path.phaseAt(landingTime) + 0.5f * support(in, st.track, st.window);
            lead = path.timeAt(center) - originTime;
        }
        float arrival = turnAhead(remaining);
        trajectory().sample(landingTime);
        float rootDx = path.offsetX - originX, rootDz = path.offsetZ - originZ;
        double hx = in.hipX - rootX, hz = in.hipZ - rootZ;
        landingHipX = rootX + rootDx + Math.cos(arrival) * hx - Math.sin(arrival) * hz;
        landingHipZ = rootZ + rootDz + Math.sin(arrival) * hx + Math.cos(arrival) * hz;
        landingVx = path.velocityX;
        landingVz = path.velocityZ;
        if (!in.hasRestOffset) return;
        float speed = (float) Math.hypot(landingVx, landingVz);
        boolean authored = travel && st.track != null && st.clip == cycle;
        float x = authored ? st.centerX : in.restOffsetX;
        float z = authored ? st.centerZ : in.restOffsetZ;
        // 质心离两足很远时，同样的转角会产生更大的扫掠。限制落地后的预转行程，
        // 避免用窄站姿的提前量把宽站姿的脚甩到支撑域之外。
        float targetTurn = travel ? turnAhead(lead) : turnAhead(remaining + st.duration);
        float radius = (float) Math.hypot(x, z);
        float arcLimit = 0.25f * in.chainLength / Math.max(radius, 1e-4f);
        float turn = arrival + Math.clamp(targetTurn - arrival, -arcLimit, arcLimit);
        goalYaw = wrapAngle(yaw + turn);
        path.sample(originTime + lead);
        float sine = (float) Math.sin(goalYaw), cosine = (float) Math.cos(goalYaw);
        float offsetX = path.offsetX - originX - cosine * x + sine * z;
        float offsetZ = path.offsetZ - originZ - sine * x - cosine * z;
        if (travel && speed > 1e-4f) {
            // 预测脚在着地瞬间相对于根的横向距离，内侧脚应给转弯留出余量。
            float landingYaw = yaw + arrival;
            float sin = (float) Math.sin(landingYaw), cos = (float) Math.cos(landingYaw);
            float lateral = -cos * (offsetX - rootDx) - sin * (offsetZ - rootDz);
            float side = Math.signum(in.restOffsetX);
            float correction = side * Math.max(0f, st.stanceWidth(in) - side * lateral);
            offsetX -= cos * correction;
            offsetZ -= sin * correction;
        }
        goalX = rootX + offsetX;
        goalZ = rootZ + offsetZ;
        if (!travel && in.proximalReach > 0) {
            // 只调整未锁定的候选落点。先消耗预转量，再让低优先级足掌姿态退让。
            double height = in.hipY - (st.startGroundY + in.tipAboveSole);
            if (extension(in, landingHipX - goalX, height, landingHipZ - goalZ, goalYaw) > 0) {
                float lo = 0, hi = 1;
                for (int i = 0; i < 10; i++) {
                    float mid = (lo + hi) * .5f;
                    float angle = yaw + arrival + mid * (turn - arrival);
                    double cx = rootX + rootDx - Math.cos(angle)*x + Math.sin(angle)*z;
                    double cz = rootZ + rootDz - Math.sin(angle)*x - Math.cos(angle)*z;
                    if (extension(in, landingHipX - cx, height, landingHipZ - cz, angle) > 0) hi = mid;
                    else lo = mid;
                }
                goalYaw = wrapAngle(yaw + arrival + lo * (turn - arrival));
                goalX = rootX + rootDx - Math.cos(goalYaw)*x + Math.sin(goalYaw)*z;
                goalZ = rootZ + rootDz - Math.sin(goalYaw)*x - Math.cos(goalYaw)*z;
            }
        }
        if (authored && speed > 1e-4f) {
            // 在预计触地髋位的可达球内，为支撑高度和横向站距留出行程。
            // 只缩短纵向前伸，保留触地前整个根位移，踏面由协调器随后复核。
            double ux = landingVx / speed, uz = landingVz / speed;
            if (!running && Double.isFinite(st.rearReach)) {
                // 原片站位在支撑中点。仅当后半程超出实测后伸余量时，借用前伸余量。
                double half = (path.offsetX - originX - rootDx) * ux + (path.offsetZ - originZ - rootDz) * uz;
                double shift = Math.max(0, Math.min(st.frontReach - half, half - st.rearReach));
                goalX += ux * shift;
                goalZ += uz * shift;
            }
            double dx = goalX - landingHipX, dz = goalZ - landingHipZ;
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
