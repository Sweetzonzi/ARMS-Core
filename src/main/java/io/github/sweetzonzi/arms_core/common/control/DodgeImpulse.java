package io.github.sweetzonzi.arms_core.common.control;

import java.util.Arrays;

/**
 * 物理线程单次闪避的水平动量求解器。以期望方向为前轴，纠偏侧为侧轴。
 * 同一开区间内点火集合固定，合动量在以合冲量为直径的圆弧上，按解析候选比较。
 */
final class DodgeImpulse {
    private static final double HALF_PI = Math.PI * .5;
    private static final double EPS = 1e-12;
    private static final class Edge implements Comparable<Edge> {
        double angle, forward, side;
        boolean entering;

        @Override public int compareTo(Edge other) { return Double.compare(angle, other.angle); }
    }

    private final Edge[] edges;
    private int count;
    private double dx, dz, ex, ez, initialX, initialY, qx, qy;
    private double bestError, bestForward, lo, hi, phase;
    double ux, uz;

    DodgeImpulse(int capacity) {
        edges = new Edge[2 * capacity];
        Arrays.setAll(edges, i -> new Edge());
    }

    /** 以施加腿部计划后的水平动量（N·s）为起点，包含不点火候选。 */
    void begin(WorldDirection direction, double px, double pz) {
        double length = Math.hypot(direction.x(), direction.z());
        dx = direction.x() / length;
        dz = direction.z() / length;
        double cross = dx * pz - dz * px;
        ex = cross > 0 ? dz : -dz;
        ez = cross > 0 ? -dx : dx;
        initialX = px * dx + pz * dz;
        initialY = -Math.abs(cross);
        bestForward = initialX;
        bestError = error(initialX, initialY);
        ux = uz = qx = qy = 0;
        count = 0;
    }

    /** x、z 是三维单位推力轴的水平分量，保留倾角损失。冲量单位 N·s。 */
    void add(double x, double z, double impulse) {
        double a = dx * x + dz * z, b = ex * x + ez * z;
        double length = Math.hypot(a, b);
        if (length < .5 - EPS || impulse <= 0) return;
        double center = Math.atan2(b, a);
        double radius = Math.acos(Math.min(1, .5 / length));
        double from = Math.max(0, center - radius), to = Math.min(HALF_PI, center + radius);
        if (from > to + EPS) return;
        edge(from, a * impulse, b * impulse, true);
        edge(to, a * impulse, b * impulse, false);
    }

    private void edge(double angle, double x, double y, boolean entering) {
        Edge edge = edges[count++];
        edge.angle = angle;
        edge.forward = x;
        edge.side = y;
        edge.entering = entering;
    }

    /** 先并入入锥设备，再考察等号，最后摘除出锥设备，保证同角边界上的所有喷口同时点火。 */
    boolean solve() {
        Arrays.sort(edges, 0, count);
        for (int i = 0; i < count;) {
            double angle = edges[i].angle;
            int j = i;
            while (j < count && edges[j].angle <= angle + EPS) {
                Edge e = edges[j++];
                if (e.entering) { qx += e.forward; qy += e.side; }
            }
            consider(angle);
            for (; i < j; i++) {
                Edge e = edges[i];
                if (!e.entering) { qx -= e.forward; qy -= e.side; }
            }
            if (j < count) arc(angle, edges[j].angle);
        }
        return ux != 0 || uz != 0;
    }

    boolean selected(double x, double z) { return ux * x + uz * z >= .5 - EPS; }

    private void arc(double start, double end) {
        double r = Math.hypot(qx, qy) * .5;
        if (r < EPS) return;
        double cx = initialX + qx * .5, cy = initialY + qy * .5;
        // 留在开区间内，跨越边界时单台点火产生有限的冲量跳变。
        double inset = Math.min(1e-7, (end - start) * .25);
        lo = start + inset;
        hi = end - inset;
        phase = Math.atan2(qy, qx);
        consider(lo);
        consider(hi);
        if (Math.abs(cy) <= r) {
            double intersection = Math.asin(-cy / r);
            radial(intersection);
            radial(Math.PI - intersection);
        }
        radial(-HALF_PI);
        radial(HALF_PI);
        radial(Math.atan2(-cy, -cx));
        radial(0);
    }

    /** 圆心角为二倍施力角减去合冲量偏角。 */
    private void radial(double angle) {
        double t = (angle + phase) * .5;
        if (t < 0) t += Math.PI;
        if (t >= lo && t <= hi) consider(t);
    }

    private static double error(double x, double y) { return y * y + (x < 0 ? x * x : 0); }

    private void consider(double t) {
        double c = Math.cos(t), s = Math.sin(t);
        double strength = qx * c + qy * s;
        if (strength <= EPS) return;
        double forward = initialX + strength * c;
        double distance = error(forward, initialY + strength * s);
        if (distance > bestError + EPS || distance >= bestError - EPS && forward <= bestForward + EPS) return;
        bestError = distance;
        bestForward = forward;
        ux = c * dx + s * ex;
        uz = c * dz + s * ez;
    }
}
