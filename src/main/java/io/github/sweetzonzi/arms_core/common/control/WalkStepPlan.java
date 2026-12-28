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
    // 站位前后各预留三成腿长。步行限制整步行程，允许腾空时只限制锁脚段。
    private static final float SUPPORT_TRAVEL = 0.60f;
    private float strideLimit = Float.POSITIVE_INFINITY;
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
        strideLimit = Float.POSITIVE_INFINITY;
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

    /** 片段混入时其时间可能冻结，沿上一份有效节奏推进，脚的在途计划不跟片段一起重置。 */
    void rhythm(@Nullable WalkCycle clip, @Nullable WalkCycle fallback, float clipPhase,
                float playback, float slope, boolean travel, boolean flight, float dt) {
        stepSeconds = dt;
        sampleTime += dt;
        followTime = Math.max(0f, followTime - dt);
        if (followTime == 0f) courseRate = 0f;
        moving = travel;
        running = travel && flight;
        sampled = travel && clip != null && Float.isFinite(clipPhase);
        if (!travel) {
            cycle = fallback;
            phase = Float.NaN;
            rate = 1f;
        } else if (sampled) {
            cycle = clip;
            phase = clipPhase - (float) Math.floor(clipPhase);
            rate = Float.isFinite(playback) ? Math.max(WalkCycle.MIN_RATE, playback) : 1f;
        } else {
            if (cycle == null) cycle = fallback;
            if (cycle != null) {
                double speed = Math.hypot(vx, vz) * (Float.isFinite(slope) ? Math.max(1f, slope) : 1f);
                rate = running ? cycle.flightRate(speed) : cycle.playbackRate(speed);
                phase = Float.isFinite(phase) ? (phase + dt * rate / cycle.period()) % 1f : 0f;
            }
        }
        originTime = originX = originZ = 0f;
        trajectory().start(vx, vz, courseRate, slope, cycle == null ? 0f : rate / cycle.period());
    }

    /**
     * 支撑脚在髋前后各留约三成腿长的行程。由原片承重相位（步行至少衔接到下一组脚）
     * 换算整周期的行程上限。把限制反馈给同一个动画时钟，摆臂和腿不会逐渐错相。
     */
    void measureStride(java.util.List<FootInput> inputs) {
        strideLimit = Float.POSITIVE_INFINITY;
        if (!moving || running || cycle == null) return;
        for (int i = 0; i < inputs.size(); i++) {
            var in = inputs.get(i);
            if (!in.available || !(in.chainLength > 0f)) continue;
            var foot = track(in);
            if (foot == null) continue;
            float support = 1f - swingSpan(foot);
            if (support > 0f) strideLimit = Math.min(strideLimit, SUPPORT_TRAVEL * in.chainLength / support);
        }
    }

    float fitRate(WalkCycle clip, double speed, float base) {
        if (clip != cycle || !moving || !(speed > 0.0)) return base;
        if (running) return clip.flightRate(speed);
        float minimum = (float) (speed * clip.period() / strideLimit);
        return Math.max(base, Math.min(minimum, WalkCycle.MAX_RATE));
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

    /** 低位回撤给出候选支撑窗。步行需等前一组脚落地，奔跑才允许保留原片的腾空段。 */
    float swingSpan(WalkCycle.Foot track) {
        float swing = 1f - track.stance().fraction();
        return running ? swing : Math.min(swing, cycle.landingInterval(track));
    }

    /** 腾空步态保留原片承重中心，跨距超出锁脚行程时对称缩短支撑窗。 */
    private float support(FootInput in, WalkCycle.Foot track) {
        float duration = track.stance().fraction();
        if (!running) return duration;
        double travel = Math.hypot(vx, vz) * seconds(1f);
        if (!(travel > 0)) return duration;
        return (float) Math.min(duration, SUPPORT_TRAVEL * in.chainLength / travel);
    }

    float swingSpan(FootInput in, WalkCycle.Foot track) {
        return running ? 1f - support(in, track) : swingSpan(track);
    }

    float untilLanding(FootInput in, WalkCycle.Foot track) {
        var stance = track.stance();
        float landing = stance.landingPhase() + 0.5f * (stance.fraction() - support(in, track));
        float gap = landing - (float) Math.floor(landing) - phase;
        return gap > 0f ? gap : gap + 1f;
    }

    void prepareTiming() {
        if (moving && cycle != null) path.timing(cycle, running, strideLimit);
    }

    float strideScale(float span, float duration) {
        if (cycle == null || !(span > 0f && duration > 0f)) return 1f;
        path.sample(originTime);
        float start = path.distance;
        path.sample(originTime + duration);
        return cycle.strideAtRate((path.distance - start) / duration, span * cycle.period() / duration);
    }

    float phaseAdvance(float seconds) {
        return path.phaseAt(originTime + seconds) - path.phaseAt(originTime);
    }

    float seconds(float gap) {
        return gap > 0f ? path.timeAt(path.phaseAt(originTime) + gap) - originTime : 0f;
    }

    /** 只用实际播放量推进本步。以轨迹上的剩余时间交接换片，避免把低速瞬时倍率冻结到落地。 */
    float advance(FootState st, float dt) {
        if (st.travel && moving && cycle == st.clip && st.track != null) {
            float currentDuration = Math.max(0.08f, st.span * cycle.period() / rate);
            float progress = Math.min(1f, st.progress + dt / currentDuration);
            float left = 1f - progress;
            if (left > 0f) st.duration = Math.max(0.08f, seconds(st.span * left) / left);
            return progress;
        }
        return Math.min(1f, st.progress + dt / st.duration);
    }

    /**
     * 选取承重中段的根位置作为下一站位。对行走按原片支撑长度外推，收步沿制动轨迹预测。
     * 仅在升脚前及摆动前段更新，落地后世界锚点不再跟随根。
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
            float center = path.phaseAt(landingTime) + 0.5f * support(in, st.track);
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
        // 站位前伸受腿长限制，只截取支撑的后续行程，不截短控制器到触地时的位移。
        float speed = (float) Math.hypot(landingVx, landingVz);
        if (travel && speed > 1e-4f) lead = Math.min(lead, remaining + 0.36f * in.chainLength / speed);
        float x = in.restOffsetX, z = in.restOffsetZ;
        // 质心离两足很远时，同样的转角会产生更大的扫掠。限制落地后的预转行程，
        // 避免用窄站姿的提前量把宽站姿的脚甩到支撑域之外。
        float targetTurn = travel ? turnAhead(lead) : turnAhead(remaining + st.duration);
        float radius = (float) Math.hypot(x, z);
        float arcLimit = 0.25f * in.chainLength / Math.max(radius, 1e-4f);
        float turn = arrival + Math.clamp(targetTurn - arrival, -arcLimit, arcLimit);
        goalYaw = wrapAngle(yaw + turn);
        if (travel && speed > 1e-4f && st.track != null && st.clip == cycle) {
            // 沿实际行进方向，前伸从髋下算起，避免叠加静立时的脚尖偏移。
            float sin = (float) Math.sin(yaw), cos = (float) Math.cos(yaw);
            float hipX = (float) hx, hipZ = (float) hz;
            float dx = (-cos * landingVx - sin * landingVz) / speed;
            float dz = (sin * landingVx - cos * landingVz) / speed;
            float bias = (x + cos * hipX + sin * hipZ) * dx + (z - sin * hipX + cos * hipZ) * dz;
            x -= dx * bias;
            z -= dz * bias;
        }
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
            float correction = side * Math.max(0f, Math.abs(in.restOffsetX) - side * lateral);
            offsetX -= cos * correction;
            offsetZ -= sin * correction;
        }
        goalX = rootX + offsetX;
        goalZ = rootZ + offsetZ;
    }
}
