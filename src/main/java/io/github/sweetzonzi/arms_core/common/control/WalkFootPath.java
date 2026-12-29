package io.github.sweetzonzi.arms_core.common.control;

import static io.github.sweetzonzi.arms_core.common.control.FootGaitCoordinator.*;

/**
 * 一条腿从离开旧支点到锁定新支点的水平轨迹。原片在根坐标系中原地循环，加上逐周期
 * 展开的根行程才能得到相对地面的后蹬和收腿。只变换两端之间的位移，站位由落点规划决定。
 * 生命周期跨过调度器的触地事件，采样和改落点均复用本腿的标量缓存。
 */
final class WalkFootPath {
    private WalkCycle.Foot track;
    private double travelX, travelZ;
    private double sourceX, sourceZ, axisX, axisZ, length;
    private double directionX, directionZ;
    private double tangentX, tangentZ;
    private float phase, phaseSpan, entry, redirect, strideScale;
    private double startX, startZ, endX, endZ;
    double x, z;

    void clear() {
        track = null;
    }

    /** 选腿已提交或摆动途中必须改道时调用。截取本腿实际播放的相位段，允许跨零及一周期多步。 */
    void begin(FootState st) {
        startX = st.startX;
        startZ = st.startZ;
        redirect = st.redirectProgress;
        entry = st.entrySpan;
        phaseSpan = (1 - redirect) * st.sampleSpan;
        phase = st.sampleEnd - phaseSpan;
        strideScale = st.strideScale;
        directionX = directionZ = tangentX = tangentZ = 0;
        track = null;
        if (!st.travel || !(st.contactBlend > 0) || st.track == null || st.track.samples().isEmpty()
                || st.clip == null || !(phaseSpan > 0)) return;
        track = st.track;
        travelX = st.clip.travelX();
        travelZ = st.clip.travelZ();
        // 用本步两端的平均朝向把素材前进轴放回世界系。空中修正落点时不随每帧的髋抖动。
        double yaw = st.plantedYaw + 0.5 * wrapAngle(st.targetYaw - st.plantedYaw);
        if (!orient(yaw)) {
            track = null;
            return;
        }
        tangentX = st.support.exitX * (st.span + entry);
        tangentZ = st.support.exitZ * (st.span + entry);
        source(0);
        sourceX = x;
        sourceZ = z;
        source(phaseSpan + entry);
        length = Math.hypot(x - sourceX, z - sourceZ);
        if (!(length > 0) || !Double.isFinite(length)) {
            track = null;
            return;
        }
        axisX = (x - sourceX) / length;
        axisZ = (z - sourceZ) / length;
    }

    private boolean orient(double yaw) {
        double stride = Math.hypot(travelX, travelZ);
        if (!(stride > 0) || !Double.isFinite(stride) || !Double.isFinite(yaw)) return false;
        double cos = Math.cos(yaw), sin = Math.sin(yaw);
        directionX = (-cos * travelX + sin * travelZ) / stride;
        directionZ = (-sin * travelX - cos * travelZ) / stride;
        return true;
    }

    /** 解锁后旧摆动已经结束。按当前机身朝向剔除由原片后蹬承担的根行程。 */
    void release(double dx, double dz, float yaw) {
        double along = track != null && orient(yaw) ? Math.max(0, dx * directionX + dz * directionZ) : 0;
        x = dx - along * directionX;
        z = dz - along * directionZ;
    }

    private void source(float elapsed) {
        var samples = track.samples();
        int n = samples.size();
        double t = (phase + (double) elapsed) * n;
        int i = (int) Math.floor(t);
        double f = t - i;
        var a = samples.get(Math.floorMod(i, n));
        var b = samples.get(Math.floorMod(i + 1, n));
        x = a.x() + f * (b.x() - a.x()) + elapsed * travelX;
        z = a.z() + f * (b.z() - a.z()) + elapsed * travelZ;
    }

    void swing(FootState st, float progress) {
        endX = st.endX;
        endZ = st.endZ;
        float u = (progress - redirect) / (1 - redirect);
        sample(u * phaseSpan, (progress - redirect) / (1 - redirect + (entry > 0 ? entry / st.span : 0)));
    }

    /** 触地后用同一对支点和步幅走完余程。原片在锁定处未必恰好停住。
     * 对最后一段采样时间做三次 Hermite 插值，接入时倍率为一，锁定时为零。
     * 程序生成的行程已经在终点静止，继续沿用原时钟。 */
    void arrive(float age, float swingSpan) {
        float span = (1 - redirect) * swingSpan;
        float u = entry > 0 ? Math.clamp(age / entry, 0f, 1f) : 1;
        sample(phaseSpan + age * (1 + u * (1 - u)), (span + age) / (span + entry));
    }

    private void sample(float elapsed, float u) {
        if (u <= 0 || u >= 1) {
            x = u <= 0 ? startX : endX;
            z = u <= 0 ? startZ : endZ;
            return;
        }
        double dx = endX - startX, dz = endZ - startZ;
        double distance = Math.hypot(dx, dz);
        double base = smoothstep(u);
        double forward = base * distance, side = 0;
        if (distance > 0 && track != null) {
            source(elapsed);
            double px = x - sourceX, pz = z - sourceZ;
            double along = px * axisX + pz * axisZ;
            // 后蹬和收腿的时序只适用于沿原片方向走过的路程。正交、反向及超长的额外
            // 行程仍按平滑曲线分摊，避免横走时把前进片里的后蹬变成向外劈腿。
            double ratio = Math.max(0, dx * directionX + dz * directionZ) / length;
            forward += Math.min(ratio, strideScale) * (along - base * length);
            side = Math.min(ratio, 1) * (pz * axisX - px * axisZ);
            // 只接续朝向新落点的释放速度。终点切线为零的三次 Hermite 曲线在
            // 初始切线不超过三倍弦长时单调，原片已承担的行程不重复加速。
            double extra = Math.max(0, distance - Math.min(ratio, strideScale) * length);
            double tangent = (dx * tangentX + dz * tangentZ) / distance;
            forward += Math.clamp(tangent, 0, 3 * extra) * u * (1 - u) * (1 - u);
        }
        if (distance > 0) {
            dx /= distance;
            dz /= distance;
        }
        x = startX + dx * forward - dz * side;
        z = startZ + dz * forward + dx * side;
    }
}
