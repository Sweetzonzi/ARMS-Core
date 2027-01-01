package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import io.github.sweetzonzi.arms_core.util.control.GearResponse;
import io.github.sweetzonzi.arms_core.util.control.GroundDrive;

import java.util.List;

/**
 * 每套装配的短时运动预测。以施力前实速为起点，复制本步已响应的档位权重。
 * 只按需向前积分，每个子步最多计算一次。读取顺序、腿数和诊断采样不影响结果。
 */
final class WalkTrajectory {
    // 限制一次预测的计算和内存。驱动已知的时段结束后，按末速和观测航向变化率延伸。
    private static final int MAX_STEPS = 128;
    private final float[] x = new float[MAX_STEPS + 1], z = new float[MAX_STEPS + 1];
    private final float[] vx = new float[MAX_STEPS + 1], vz = new float[MAX_STEPS + 1];
    private final float[] path = new float[MAX_STEPS + 1];
    private final double[] weights = GearResponse.zeroWeights();
    private final Vector3f force = new Vector3f();
    private List<LegDriveAttr> legs = List.of();
    private boolean moving;
    private int target, count;
    // 按当前驱动指令积分速度。只有写入世界轨迹的速度才沿实测弧线转动。
    private float driveVx, driveVz, turnCos, turnSin;
    private double alpha;
    private float dt, mass, friction, gravity, load, scale, slope, dx, dz, slideX, slideZ, wallX, wallZ;
    private float sin, cos, courseRate, phaseRate;
    private float previousX, previousZ, requestedDeltaV, driveFraction;
    private double observedChange, requestedChange;
    private boolean started, hasPrevious;
    private final float[] phase = new float[MAX_STEPS + 1];
    private WalkCycle cycle;
    private int phaseCount;
    private float stepPeriod, maxStrideScale;
    // 最近一次查询，均在相对于本步起点的世界轴系。
    float offsetX, offsetZ, velocityX, velocityZ, distance;

    /** 只复制本物理步的驱动输入。施力与制动仍由控制器独立执行。 */
    void drive(List<LegDriveAttr> legs, double[] current, int target, boolean moving, float dx, float dz,
               float slope, float scale, float dt, float mass, float friction, float load,
               float gravity, float slideX, float slideZ, float wallX, float wallZ) {
        alpha = GearResponse.alpha(dt, MechaWalkingAttr.RESPONSE_TAU);
        hasPrevious &= moving && this.moving && this.target == target && this.dt == dt
                && previousX * dx + previousZ * dz > 0f;
        this.legs = legs;
        System.arraycopy(current, 0, weights, 0, weights.length);
        this.target = target;
        this.moving = moving;
        this.dx = dx;
        this.dz = dz;
        this.slope = slope;
        this.scale = scale;
        this.dt = dt;
        this.mass = mass;
        this.friction = friction;
        this.load = load;
        this.gravity = gravity;
        this.slideX = slideX;
        this.slideZ = slideZ;
        this.wallX = wallX;
        this.wallZ = wallZ;
    }

    void reset() {
        started = hasPrevious = false;
        count = 0;
        cycle = null;
        legs = List.of();
        vx[0] = vz[0] = courseRate = phaseRate = 0f;
    }

    boolean started() { return started; }

    /** @return 物理线程的预测轨迹是否带有腿部驱动输入，滑行时也可带输入 */
    boolean driven() { return started && !legs.isEmpty() && moving; }

    /** 收步时调度器已停止行走时钟，驱动预测仍可提供制动位移。 */
    private boolean braking() { return started && !legs.isEmpty() && !moving; }

    /**
     * 从当前物理步开始沿制动轨迹走完给定水平距离所需的时间。
     * 到达停止位置或耗尽积分预算就截断，不把最后的残速无限外推。
     */
    float brakingTime(float horizontalDistance) {
        if (!braking() || !(horizontalDistance > 0)) return 0;
        float goal = horizontalDistance * slope;
        for (int i = 1; i <= MAX_STEPS; i++) {
            if (i > count) advance();
            float travel = path[i] - path[i - 1];
            if (!(travel > 0)) return (i - 1) * dt;
            if (path[i] >= goal) return (i - 1 + (goal - path[i - 1]) / travel) * dt;
        }
        return MAX_STEPS * dt;
    }

    /** 用实测世界速度起算。实速方向变化率只影响路径，机体偏航另用于旋转站位。 */
    void start(float speedX, float speedZ, float rate, float pathScale, float playbackPerSecond) {
        count = 0;
        cycle = null;
        started = true;
        courseRate = rate;
        phaseRate = playbackPerSecond;
        phaseCount = 0;
        // 用同一档位响应时间平滑沿输入方向的速变。只修正推进量，保留侧向力、制动和滑坡。
        // 分母取上一步未经修正的请求量。否则顶墙时会把零预测当成驱动恢复的证据。
        if (hasPrevious) {
            double change = (speedX - vx[0]) * previousX + (speedZ - vz[0]) * previousZ;
            observedChange += alpha * (change - observedChange);
            requestedChange += alpha * (requestedDeltaV - requestedChange);
        } else {
            observedChange = requestedChange = 0.0;
        }
        driveFraction = requestedChange > 0.0
                ? (float) Math.clamp(observedChange / requestedChange, 0.0, 1.0) : 1f;
        driveVx = vx[0] = speedX;
        driveVz = vz[0] = speedZ;
        if (legs.isEmpty()) {
            slope = Float.isFinite(pathScale) ? Math.max(1f, pathScale) : 1f;
            return;
        }
        turnCos = 1;
        turnSin = 0;
        float change = rate * dt;
        sin = (float) Math.sin(change);
        cos = (float) Math.cos(change);
        previousX = dx;
        previousZ = dz;
        // 总是推进首步。远期足印或录制查询不能影响下一物理步的反馈。
        advance();
        hasPrevious = true;
    }

    /**
     * 当前步和未来落点共用同一条展开相位曲线。窗口取原片的一次组间步时，
     * 不随本次计算出的播放倍率改变，避免用步频反过来定义测速窗口。
     */
    float timing(WalkCycle cycle, float maxStrideScale) {
        this.cycle = cycle;
        this.maxStrideScale = maxStrideScale;
        stepPeriod = cycle.stepPeriod();
        phaseCount = 0;
        if (count == 0) return phaseRate * cycle.period();
        return advancePhase();
    }

    /**
     * 路程由实速起算，目标档位通过驱动力和可实现的加速度影响未来速度。
     * 受阻时预测随观测回到实速。位置和相位分开缓存，预读路程不会递归推进相位。
     */
    private float advancePhase() {
        int i = phaseCount;
        float duration = Math.max(dt, stepPeriod);
        float end = i + duration / dt;
        int last = (int) Math.min(MAX_STEPS, Math.ceil(end));
        while (count < last) advance();
        float distance = path[last] - path[i];
        if (end > last) distance += (end - last) * dt * (float) Math.hypot(vx[last], vz[last]) * slope;
        else distance -= (last - end) * (path[last] - path[last - 1]);
        float rate = cycle.playbackRate(distance / duration, true, maxStrideScale);
        phase[++phaseCount] = phase[i] + dt * rate / cycle.period();
        return rate;
    }

    /** 候选到达时间用累计相位反查，超过积分预算才用末段速率。 */
    float timeAt(float goal) {
        if (!(goal > 0f) || !Float.isFinite(goal)) return 0f;
        if (count == 0 || cycle == null) return phaseRate > 0f ? goal / phaseRate : 0f;
        while (phaseCount < MAX_STEPS && phase[phaseCount] < goal) advancePhase();
        int low = 0, high = phaseCount;
        while (high - low > 1) {
            int mid = (low + high) >>> 1;
            if (phase[mid] < goal) low = mid;
            else high = mid;
        }
        return (low + (goal - phase[low]) / (phase[high] - phase[low])) * dt;
    }

    float phaseAt(float seconds) {
        if (!(seconds > 0f) || !Float.isFinite(seconds)) return 0f;
        if (count == 0 || cycle == null) return seconds * phaseRate;
        float step = seconds / dt;
        int i = (int) Math.min(MAX_STEPS, Math.ceil(step));
        while (phaseCount < i) advancePhase();
        return phase[i - 1] + (step - i + 1f) * (phase[i] - phase[i - 1]);
    }

    private void advance() {
        int i = count;
        if (i > 0 && target >= 0) GearResponse.stepInto(weights, alpha, target, weights);
        GroundDrive.driveForce(legs, weights, moving, dx, dz, driveVx, driveVz, slope, scale, dt, mass, friction, load, gravity, force);
        float along = force.x * dx + force.z * dz;
        if (i == 0) requestedDeltaV = along * dt / mass;
        if (moving && along > 0f && driveFraction < 1f) {
            float loss = (1f - driveFraction) * along;
            force.x -= loss * dx;
            force.z -= loss * dz;
        }
        float u = driveVx + force.x * dt / mass, v = driveVz + force.z * dt / mass;
        if (!moving && u * driveVx + v * driveVz <= 0f) u = v = 0f;
        // 第一步保留控制器当前实际施力，后续只延续已经观测到的航向变化。
        if (i > 0 && courseRate != 0) {
            float next = turnCos * cos - turnSin * sin;
            turnSin = turnCos * sin + turnSin * cos;
            turnCos = next;
        }
        driveVx = u;
        driveVz = v;
        u = turnCos * driveVx - turnSin * driveVz + slideX * dt / mass;
        v = turnSin * driveVx + turnCos * driveVz + slideZ * dt / mass;
        float into = Math.min(0f, u * wallX + v * wallZ);
        u -= into * wallX;
        v -= into * wallZ;
        // 坡面滑移和墙面裁剪在世界坐标系生效，并传给下一步驱动预测。
        if (into != 0 || slideX != 0 || slideZ != 0) {
            driveVx = turnCos * u + turnSin * v;
            driveVz = turnCos * v - turnSin * u;
        }
        count++;
        vx[count] = u;
        vz[count] = v;
        x[count] = x[i] + u * dt;
        z[count] = z[i] + v * dt;
        path[count] = path[i] + (float) Math.hypot(u, v) * dt * slope;
    }

    float distanceBetween(float from, float to) {
        sample(from);
        float start = distance;
        sample(to);
        return distance - start;
    }

    /** 先更新速度再积分位移，分数步在两端位置间插值。路程独立累计，反向不抵消。 */
    void sample(float seconds) {
        float t = Float.isFinite(seconds) ? Math.max(0f, seconds) : 0f;
        float step = count == 0 ? 0f : t / dt;
        int end = (int) Math.min(MAX_STEPS, Math.ceil(step));
        while (count < end) advance();
        int start = Math.max(0, end - 1);
        float fraction = Math.min(1f, step - start);
        velocityX = vx[start] + fraction * (vx[end] - vx[start]);
        velocityZ = vz[start] + fraction * (vz[end] - vz[start]);
        offsetX = x[start] + fraction * (x[end] - x[start]);
        offsetZ = z[start] + fraction * (z[end] - z[start]);
        distance = path[start] + fraction * (path[end] - path[start]);
        // 缺少驱动数据或查询超出积分预算时，从最后一个已知状态沿测得的航向延伸。
        float extra = count == 0 ? t : t - end * dt;
        if (!(extra > 0f)) return;
        float u = velocityX, v = velocityZ;
        double angle = courseRate * extra;
        double sine = Math.sin(angle), cosine = Math.cos(angle);
        double a = angle == 0 ? extra : sine / courseRate;
        double b = angle == 0 ? 0 : (1.0 - cosine) / courseRate;
        offsetX += (float) (a * u - b * v);
        offsetZ += (float) (b * u + a * v);
        velocityX = (float) (u * cosine - v * sine);
        velocityZ = (float) (u * sine + v * cosine);
        distance += extra * (float) Math.hypot(u, v) * slope;
    }
}
