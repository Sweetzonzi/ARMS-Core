package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.jme3.math.Vector3f;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 静态台阶的局部剖面。立面法线指向低处，离棱线的有符号距离只随实际位置变化。
 * 每条棱只贡献平滑曲线与离散换层的差，因此多级楼梯可以重叠，折返时无需反播计时器。
 * 此处的射线只验证几何。是否能承重仍由足底查询决定。
 */
final class StepProfile {
    private static final float TOLERANCE = GroundProbe.EPSILON;
    private final PhysicsSpace space;
    private final float radius;
    private final float reach;
    private final float inset;
    private final List<Edge> edges = new ArrayList<>(3);
    private final List<PhysicsRayTestResult> rays = new ArrayList<>();
    private final Vector3f from = new Vector3f();
    private final Vector3f to = new Vector3f();
    private final Vector3f normal = new Vector3f();

    /** 下阶所需和可用的悬挂伸展量（m）在进入这一级时确定，避免在过渡中反复切换。 */
    record Edge(float x, float z, float nx, float nz, float lowY, float highY,
                float requiredExtension, float suspensionTravel) {
        float distance(Vector3f center) {
            return (x - center.x) * nx + (z - center.z) * nz;
        }

        float rise() { return highY - lowY; }

        boolean outOfReach() { return requiredExtension > suspensionTravel; }
    }

    StepProfile(PhysicsSpace space, float radius) {
        this.space = space;
        this.radius = radius;
        // 在足底进入立面前留四分之一半径的预抬区。
        this.reach = 1.25f * radius;
        this.inset = Math.min(0.05f, radius * 0.25f);
    }

    float lookAhead() {
        return reach - radius;
    }

    void clear() { edges.clear(); }

    boolean active() { return !edges.isEmpty(); }

    /** 接近立面的距离由中央圆柱的外缘量起，斜向前进只取法线分量。 */
    boolean observeRise(Vector3f center, Vector3f face, float dx, float dz, float gap,
                        float lowY, float highY) {
        float x = center.x + gap * dx - radius * face.x;
        float z = center.z + gap * dz - radius * face.z;
        return remember(center, x, z, face.x, face.z, lowY, highY, Float.NaN, Float.NaN);
    }

    private boolean remember(Vector3f center, float x, float z, float nx, float nz,
                             float lowY, float highY, float requiredExtension, float suspensionTravel) {
        for (var edge : edges) {
            // 相邻采样在同一立面上时沿用棱线，避免位置漂移。
            if (Math.abs(edge.highY - highY) <= TOLERANCE && edge.nx * nx + edge.nz * nz > 0.98f
                    && Math.abs((x - edge.x) * nx + (z - edge.z) * nz) < 0.05f) return true;
        }
        var edge = new Edge(x, z, nx, nz, lowY, highY, requiredExtension, suspensionTravel);
        if (!covered(edge, center, edge.distance(center))) return false;
        edges.add(edge);
        return true;
    }

    /**
     * 从低侧回看实心立面，核实紧邻棱线的两个踏面。远处的坑底或对岸不能连接两层。
     * @param suspensionTravel 行驶可用的向下伸展量（m），步行时传 NaN
     */
    void observeDrop(Vector3f center, Vector3f velocity, float speed, float highY, float stepHeight,
                     float gravity, float suspensionTravel) {
        float dx = velocity.x / speed, dz = velocity.z / speed;
        // 圆柱后缘仍压着上一级时，前方可能已经出现另一条棱。沿已知相邻面继续预览。
        for (var edge : edges) {
            float along = dx * edge.nx + dz * edge.nz;
            if (Math.abs(highY - edge.highY) <= TOLERANCE && along > 0f) {
                if (edge.distance(center) >= reach * along) {
                    // 按轴预览已覆盖这一层，斜向行程尚未到棱线。转向时也不重复登记相邻立面。
                    if (Float.isFinite(suspensionTravel)) return;
                    continue;
                }
                if (edge.outOfReach()) return;
                highY = edge.lowY;
            }
        }
        // 斜着驶下方块时，按速度方向前探会缩短法线方向的预览距离，机身就来不及自然下落。
        // 优先探测速度较大的轴。方块角点的两个立面共用同一高踏面，只能计一次落差。
        if (Float.isFinite(suspensionTravel) && Math.abs(dx) > TOLERANCE && Math.abs(dz) > TOLERANCE) {
            boolean xFirst = Math.abs(dx) >= Math.abs(dz);
            float x = Math.signum(dx), z = Math.signum(dz);
            if (probeDrop(center, velocity, xFirst ? x : 0f, xFirst ? 0f : z,
                    highY, stepHeight, gravity, suspensionTravel)) return;
            dx = xFirst ? 0f : x;
            dz = xFirst ? z : 0f;
        }
        probeDrop(center, velocity, dx, dz, highY, stepHeight, gravity, suspensionTravel);
    }

    private boolean probeDrop(Vector3f center, Vector3f velocity, float dx, float dz, float highY, float stepHeight,
                              float gravity, float suspensionTravel) {
        float wallY = highY - Math.min(stepHeight * 0.5f, 0.04f);
        from.set(center.x + dx * reach, wallY, center.z + dz * reach);
        to.set(center.x - dx * reach, wallY, center.z - dz * reach);
        var hit = firstTerrain();
        if (hit == null) return false;
        hit.getHitNormalLocal(normal);
        if (Math.abs(normal.y) > 0.3f || normal.x * dx + normal.z * dz <= 0f) return false;
        normal.y = 0f;
        normal.divideLocal(normal.length());
        float nx = normal.x, nz = normal.z;
        float distance = reach * (1f - 2f * hit.getHitFraction());
        float x = center.x + dx * distance;
        float z = center.z + dz * distance;
        // 大机体的前探点可能已越过多级。只采紧贴这条棱的低侧，逐级验证落差。
        float lowY = surfaceY(x + inset * nx, z + inset * nz, highY, highY - stepHeight);
        float drop = highY - lowY;
        if (drop > TOLERANCE && drop <= stepHeight + 0.001f) {
            // 按穿过整个平滑区的时间估算自由落差。沿棱速度、躯干起伏都不参与。
            // WALK 不限制向下跟随。DRIVE 允许轮腿再向下伸展一段，但不扩大步高或探针窗口。
            float required = Float.NaN;
            if (Float.isFinite(suspensionTravel)) {
                float across = velocity.x * nx + velocity.z * nz;
                if (across <= 0f) return false;
                float time = 2f * reach / across;
                required = Math.max(0f, drop - 0.5f * gravity * time * time);
            }
            return remember(center, x, z, nx, nz, lowY, highY, required, suspensionTravel);
        }
        return false;
    }

    /** 沿棱横移时重查当前横截面。两端均须仍然存在，不能凭记忆对已经拆掉的踏面施力。 */
    void validate(Vector3f center, float stepHeight, @Nullable Vector3f driveVelocity) {
        for (int i = edges.size() - 1; i >= 0; i--) {
            var edge = edges.get(i);
            float d = edge.distance(center);
            // 在上沿停住、折返或退出行驶后，下一次接近时重新评估。
            boolean cancelled = edge.outOfReach() && (driveVelocity == null
                    || driveVelocity.x * edge.nx + driveVelocity.z * edge.nz <= 0f);
            if (cancelled || edge.rise() > stepHeight + 0.001f || d < -reach
                    || d > reach || !covered(edge, center, d)) edges.remove(i);
        }
    }

    private boolean covered(Edge edge, Vector3f center, float d) {
        float x = center.x + d * edge.nx;
        float z = center.z + d * edge.nz;
        float high = surfaceY(x - inset * edge.nx, z - inset * edge.nz, edge.highY, edge.lowY);
        if (!(Math.abs(high - edge.highY) <= TOLERANCE)) return false;
        // 相邻碰撞盒的接缝也有立面。若低侧实际是更高的方块，从它内部下射会直达地基，
        // 把同一条棱同时记成上阶和下阶。先从已核实的高踏面上方横穿棱线，确认低侧敞开。
        float clearY = edge.highY + GroundProbe.START_CLEARANCE;
        from.set(x - inset * edge.nx, clearY, z - inset * edge.nz);
        to.set(x + inset * edge.nx, clearY, z + inset * edge.nz);
        if (firstTerrain() != null) return false;
        float low = surfaceY(x + inset * edge.nx, z + inset * edge.nz, edge.highY, edge.lowY);
        return Math.abs(low - edge.lowY) <= TOLERANCE;
    }

    /** 选择从当前踏面向低侧移动所经过的棱。越过棱线后才能向下延伸足底查询。 */
    @Nullable Edge descent(Vector3f velocity, float highY) {
        for (var edge : edges) {
            if (Math.abs(edge.highY - highY) > TOLERANCE
                    || velocity.x * edge.nx + velocity.z * edge.nz <= 0f) continue;
            // 低侧踏面刚在 validate 中复核过。足底宽于踏面时，圆心可能已在更低一级，
            // 是否落到相邻面由整个足底扫掠在该高度的实际命中决定。
            return edge;
        }
        return null;
    }

    /**
     * 同步求平滑面高度和负梯度。棱线法线指向低侧，三次权重对有符号距离的导数
     * 为 3t(1-t)/reach。只对空间曲线求导，离散支撑换层和动画都不产生坡度。
     */
    float referenceY(Vector3f center, float groundY, Vector3f downhill) {
        downhill.zero();
        float y = groundY;
        for (var edge : edges) {
            // 悬挂够不到低踏面时不预降身体，也不把这段势能兑换为水平动能。
            if (edge.outOfReach()) continue;
            float d = edge.distance(center);
            float t = Math.clamp(0.5f + d / (2f * reach), 0f, 1f);
            float weight = t * t * (3f - 2f * t);
            float slope = edge.rise() * 3f * t * (1f - t) / reach;
            downhill.addLocal(edge.nx * slope, 0f, edge.nz * slope);
            y += edge.rise() * weight - Math.clamp(groundY - edge.lowY, 0f, edge.rise());
        }
        return y;
    }

    private float surfaceY(float x, float z, float highY, float lowY) {
        float startY = highY + GroundProbe.START_CLEARANCE;
        float length = Math.max(GroundProbe.MIN_SWEEP, startY - lowY + 2f * TOLERANCE);
        from.set(x, startY, z);
        to.set(x, startY - length, z);
        var hit = firstTerrain();
        if (hit == null || hit.getHitNormalLocal(normal).y < 0.9f) return Float.NaN;
        return startY - length * hit.getHitFraction();
    }

    private PhysicsRayTestResult firstTerrain() {
        for (var hit : space.rayTest(from, to, rays)) {
            var body = hit.getCollisionObject();
            if (body.getCollisionGroup() == CollisionGroups.TERRAIN && body.isContactResponse()) return hit;
        }
        return null;
    }
}
