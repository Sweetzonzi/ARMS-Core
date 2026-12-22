package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.jme3.bullet.collision.PhysicsSweepTestResult;
import com.jme3.bullet.collision.shapes.ConvexShape;
import com.jme3.bullet.collision.shapes.CylinderCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 步行与行驶共用足底短圆柱。它只判断脚底附近可站立的表面，不兼任上半身净空。
 * 扫掠起点在名义鞋底上方 {@code a}，把额外的长度放在下方以满足引擎的最短扫程；
 * 起点已经重叠的几何只会给出 {@code gap = -a}，落在有效窗口外。
 */
final class GroundProbe {
    /** 地形几何容差 (m)，与迈步高度无关。 */
    static final float EPSILON = 0.010f;
    /** 起点保护距离 (m)，必须严格大于 {@link #EPSILON}。 */
    static final float START_CLEARANCE = 0.020f;
    /** Bullet 的最短扫程为 0.4 m，给浮点取整留出余量。 */
    static final float MIN_SWEEP = 0.401f;
    private static final float NORMAL_THRESHOLD = 0.35f;
    private static final float PROBE_HEIGHT = 0.16f;
    private static final float PROBE_HALF = PROBE_HEIGHT * 0.5f;
    private static final Quaternion IDENTITY = new Quaternion();

    private final CylinderCollisionShape shape;
    private final List<PhysicsSweepTestResult> results = new ArrayList<>();
    private final List<PhysicsRayTestResult> rimHits = new ArrayList<>();
    private final List<PhysicsRayTestResult> undersideHits = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private Diagnostics lastDiagnostics = new Diagnostics(Float.NaN, Float.NaN, 0, 0, 0, 0, 0, 0, 0);

    GroundProbe(MechaControlAttr attr) {
        this.shape = new CylinderCollisionShape(attr.radius(), PROBE_HEIGHT, PhysicsSpace.AXIS_Y);
    }

    record Hit(float gap, float surfaceY, Vector3f normal, @Nullable PhysicsRigidBody deck,
               Vector3f deckVelocity) {}

    record Diagnostics(float startY, float endY, int rawResults, int rejectedOwner,
                       int rejectedContact, int rejectedGroup, int rejectedNormal,
                       int rejectedRange, int accepted) {}

    Diagnostics lastDiagnostics() {
        return lastDiagnostics;
    }

    private final List<PhysicsRayTestResult> footHits = new ArrayList<>();
    private final Vector3f footStart = new Vector3f();
    private final Vector3f footEnd = new Vector3f();
    private final Vector3f footNormal = new Vector3f();

    /** 单脚只认可中央支撑面邻近的静态踏面。射线遇到不合格的首个地形面时不能穿透取下一层。 */
    float footSurface(PhysicsSpace space, float x, float z, float ground, float range) {
        return footSurface(space, x, z, ground, range, ground);
    }

    /**
     * 在给定参考高程 {@code ground} 附近探测单脚静态踏面，并用 {@code ceilingBaseY} 复核上方遮挡底面，
     * 使上楼梯预测高踏面时仍能拒收角色头顶的低矮天花板或悬空平台。
     */
    float footSurface(PhysicsSpace space, float x, float z, float ground, float range, float ceilingBaseY) {
        float top = ground + range + START_CLEARANCE;
        float length = Math.max(MIN_SWEEP, 2f * (range + START_CLEARANCE));
        footStart.set(x, top, z);
        footEnd.set(x, top - length, z);
        float underBase = Math.min(ground, ceilingBaseY);
        for (var hit : space.rayTest(footStart, footEnd, footHits)) {
            var body = hit.getCollisionObject();
            if (body.getCollisionGroup() != CollisionGroups.TERRAIN || !body.isContactResponse()) continue;
            float surface = top - hit.getHitFraction() * length;
            if (!(hit.getHitNormalLocal(footNormal).y >= NORMAL_THRESHOLD)
                    || !(Math.abs(surface - ground) <= range + EPSILON)) return Float.NaN;
            if (surface > underBase + EPSILON && hasUnderside(space, footEnd.set(x, underBase, z), underBase, surface)) {
                return Float.NaN;
            }
            return surface;
        }
        return Float.NaN;
    }

    /** 以行进方向两侧的轮缘采样近似圆轮包络。返回值已包含轮心离地高度。 */
    float wheelSurface(PhysicsSpace space, float x, float z, float ground, float range,
                       float radius, float dx, float dz) {
        float best = footSurface(space, x, z, ground, range) + radius;
        float s = 0.8f * radius;
        for (int sign = -1; sign <= 1; sign += 2) {
            float y = footSurface(space, x + sign * dx * s, z + sign * dz * s, ground, range);
            float candidate = y + 0.6f * radius;
            if (Float.isFinite(candidate) && (!Float.isFinite(best) || candidate > best)) best = candidate;
        }
        return best;
    }

    /**
     * 沿足底前后方向以中心、前缘、后缘三点采样踏面，用多数覆盖抑制台阶棱边处的单点跳变。
     * 返回纯静态地形表面高度 Y（不含轮半径或鞋底倾角补偿）。
     */
    float footPatchSurface(PhysicsSpace space, float x, float z, float ground, float range,
                           float reach, float dx, float dz) {
        return footPatchSurface(space, x, z, ground, range, ground, reach, dx, dz);
    }

    float footPatchSurface(PhysicsSpace space, float x, float z, float ground, float range,
                           float ceilingBaseY, float reach, float dx, float dz) {
        float center = footSurface(space, x, z, ground, range, ceilingBaseY);
        if (!(reach > EPSILON) || !(dx * dx + dz * dz > 1e-6f)) return center;
        float front = footSurface(space, x + dx * reach, z + dz * reach, ground, range, ceilingBaseY);
        float back = footSurface(space, x - dx * reach, z - dz * reach, ground, range, ceilingBaseY);
        return selectPatchSurface(center, front, back);
    }

    /**
     * 三点足底覆盖表决：三点均有效时取中位数（多数覆盖面，平地与斜坡精确取中心），
     * 仅两点有效时以中心优先、中心落缝时取两端较高面，孤立单侧边缘不造踏面。
     */
    static float selectPatchSurface(float center, float front, float back) {
        boolean hasCenter = Float.isFinite(center);
        boolean hasFront = Float.isFinite(front);
        boolean hasBack = Float.isFinite(back);
        if (hasCenter && hasFront && hasBack) {
            float lo = Math.min(front, back);
            float hi = Math.max(front, back);
            return Math.clamp(center, lo, hi);
        }
        if (hasCenter) return center;
        if (hasFront && hasBack) return Math.max(front, back);
        return Float.NaN;
    }

    /**
     * 刚跨过立面时，圆柱与方块的碰撞边距会把棱边扫成圆角。沿足底迎向立面的边缘
     * 复核已获准的静态踏面。采样点随实际位置移动，不能借用前探距离或授权新的抬升。
     */
    boolean coversTread(PhysicsSpace space, Vector3f center, Vector3f rim, float top) {
        var from = new Vector3f(center.x + rim.x, top + START_CLEARANCE, center.z + rim.z);
        for (var result : space.rayTest(from, from.add(0f, -MIN_SWEEP, 0f), rimHits)) {
            var body = result.getCollisionObject();
            if (body.getCollisionGroup() != CollisionGroups.TERRAIN || !body.isContactResponse()) continue;
            float gap = result.getHitFraction() * MIN_SWEEP - START_CLEARANCE;
            if (Math.abs(gap) <= EPSILON && result.getHitNormalLocal(null).y >= NORMAL_THRESHOLD) return true;
        }
        return false;
    }

    /**
     * 从名义鞋底高度 {@code soleY} 向下核验一段路径。
     *
     * @param maxDrop 本步需要核验的最大向下距离 (m)，不得为负
     * @param recoveryTopY 脚底穿入静态地形时的复核上界 (m)，传入鞋底高度即可禁用
     */
    List<Hit> query(PhysicsSpace space, PhysicsRigidBody owner, AssemblyMotion motion,
                    Vector3f center, float soleY, float maxDrop, float recoveryTopY, @Nullable IPartAssembly riding) {
        queryShape(space, owner, motion, shape, new Vector3f(center.x, soleY + PROBE_HALF, center.z),
                IDENTITY, soleY, START_CLEARANCE, EPSILON, maxDrop, riding);
        // 重新接地时，短扫即使命中了下层，起点也可能已在上层方块里。
        // 只沿脚底中心复核，足缘擦到高台不能授予支撑。连续承重时保留短扫快路径。
        if (hits.isEmpty() || recoveryTopY > soleY + EPSILON) {
            float startY = Math.max(soleY + START_CLEARANCE, recoveryTopY);
            float length = Math.max(MIN_SWEEP, startY - soleY + maxDrop + 2f * EPSILON);
            var from = new Vector3f(center.x, startY, center.z);
            for (var hit : space.rayTest(from, from.add(0f, -length, 0f), rimHits)) {
                var body = hit.getCollisionObject();
                if (body.getCollisionGroup() != CollisionGroups.TERRAIN || !body.isContactResponse()) continue;
                var normal = hit.getHitNormalLocal(new Vector3f());
                float surfaceY = startY - hit.getHitFraction() * length;
                float gap = soleY - surfaceY;
                // 斜面上的圆柱可能仅上坡侧重叠。平顶只在脚底中心已穿入时允许恢复。
                boolean slope = hits.isEmpty() && normal.y < 0.99999f
                        && gap >= -EPSILON && gap <= maxDrop + EPSILON;
                boolean embedded = gap < -EPSILON && surfaceY < recoveryTopY
                        && !hasUnderside(space, center, soleY, surfaceY);
                if (normal.y >= NORMAL_THRESHOLD && (slope || embedded)) {
                    hits.add(surface(gap, soleY - gap, normal, null, center.x, center.z));
                    var d = lastDiagnostics;
                    lastDiagnostics = new Diagnostics(d.startY, d.endY, d.rawResults + 1, d.rejectedOwner,
                            d.rejectedContact, d.rejectedGroup, d.rejectedNormal, d.rejectedRange, hits.size());
                }
                break;
            }
        }
        return hits;
    }

    /** 从脚底反查。如果先碰到悬空台面的底面，脚底在台面下方的空隙里。 */
    private boolean hasUnderside(PhysicsSpace space, Vector3f center, float soleY, float topY) {
        var from = new Vector3f(center.x, soleY, center.z);
        var to = new Vector3f(center.x, topY, center.z);
        for (var hit : space.rayTest(from, to, undersideHits)) {
            var body = hit.getCollisionObject();
            if (body.getCollisionGroup() == CollisionGroups.TERRAIN && body.isContactResponse()
                    && hit.getHitNormalLocal(null).y < 0f) return true;
        }
        return false;
    }

    /**
     * 脚底坐标倒置时，从根向下重扫到布放脚底。地面可能位于这两点之间，
     * 因此允许负间隙，但根上方的面和起点重叠都不能承重。
     */
    List<Hit> queryFromRoot(PhysicsSpace space, PhysicsRigidBody owner, AssemblyMotion motion,
                            Vector3f center, float soleY, float rootHeight, float maxDrop) {
        return queryShape(space, owner, motion, shape, new Vector3f(center.x, soleY + PROBE_HALF, center.z),
                IDENTITY, soleY, rootHeight + START_CLEARANCE, rootHeight - EPSILON, maxDrop, null);
    }

    /** 对实际支撑几何保持世界旋转，扫程补足量不计入允许接地距离。 */
    List<Hit> queryShape(PhysicsSpace space, PhysicsRigidBody owner, AssemblyMotion motion,
                         ConvexShape convex, Vector3f center, Quaternion rotation, float soleY,
                         float clearance, float penetration, float maxDrop, @Nullable IPartAssembly riding) {
        float drop = Math.max(0f, maxDrop);
        float length = Math.max(MIN_SWEEP, clearance + drop + 2f * EPSILON);
        Vector3f from = center.add(0f, clearance, 0f);
        Vector3f to = from.add(0f, -length, 0f);
        results.clear();
        hits.clear();
        space.sweepTest(convex, new Transform(from, rotation, Vector3f.UNIT_XYZ),
                new Transform(to, rotation, Vector3f.UNIT_XYZ), results, 0f);

        int rejectedOwner = 0;
        int rejectedContact = 0;
        int rejectedGroup = 0;
        int rejectedNormal = 0;
        int rejectedRange = 0;
        for (var result : results) {
            var hit = result.getCollisionObject();
            if (hit == null || hit == owner || motion.contains(hit)) {
                rejectedOwner++;
                continue;
            }
            if (!hit.isContactResponse()) {
                rejectedContact++;
                continue;
            }
            if (!validSurface(owner, hit, riding)) {
                rejectedGroup++;
                continue;
            }
            PhysicsRigidBody deck = hit.getCollisionGroup() == CollisionGroups.TERRAIN ? null : (PhysicsRigidBody) hit;
            Vector3f normal = result.getHitNormalLocal(new Vector3f());
            if (!Float.isFinite(normal.y) || normal.y < NORMAL_THRESHOLD) {
                rejectedNormal++;
                continue;
            }
            float fraction = result.getHitFraction();
            if (!Float.isFinite(fraction) || fraction < 0f || fraction > 1f) {
                rejectedRange++;
                continue;
            }
            float gap = fraction * length - clearance;
            if (gap < -penetration || gap > drop + EPSILON) {
                rejectedRange++;
                continue;
            }
            float surfaceY = soleY - gap;
            hits.add(surface(gap, surfaceY, normal, deck, center.x, center.z));
        }
        lastDiagnostics = new Diagnostics(from.y, to.y, results.size(), rejectedOwner, rejectedContact,
                rejectedGroup, rejectedNormal, rejectedRange, hits.size());
        return hits;
    }

    private static boolean validSurface(PhysicsRigidBody owner, PhysicsCollisionObject hit, IPartAssembly riding) {
        if (hit.getCollisionGroup() == CollisionGroups.TERRAIN) return true;
        return hit instanceof PhysicsRigidBody rigid && hit.getCollisionGroup() == CollisionGroups.PHYSICS_BODY
                && !owner.ignores(rigid) && !rigid.ignores(owner)
                && (hit.getCollideWithGroups() & CollisionGroups.PAWN) != 0
                && !(riding != null && hit.getUserObject() instanceof SubPart part && part.part.assembly == riding);
    }

    private static Hit surface(float gap, float y, Vector3f normal, PhysicsRigidBody deck, float x, float z) {
        var velocity = new Vector3f();
        if (deck != null && deck.isDynamic()) {
            Vector3f arm = deck.getPhysicsLocation(new Vector3f()).negateLocal().addLocal(x, y, z);
            deck.getAngularVelocity(velocity).crossLocal(arm.x, arm.y, arm.z)
                    .addLocal(deck.getLinearVelocity(new Vector3f()));
        }
        return new Hit(gap, y, normal, deck, velocity);
    }
}
