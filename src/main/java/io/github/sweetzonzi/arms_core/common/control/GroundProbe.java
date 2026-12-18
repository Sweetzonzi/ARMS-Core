package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent;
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
import io.github.sweetzonzi.machine_max.common.mech.vehicle.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 步行使用足底短圆柱，行驶使用支撑件的实际凸形。它只判断脚底附近可站立的表面，不兼任上半身净空。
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
    private final List<Hit> hits = new ArrayList<>();
    private Diagnostics lastDiagnostics = new Diagnostics(Float.NaN, Float.NaN, 0, 0, 0, 0, 0, 0, 0);

    GroundProbe(MechaControlAttr attr) {
        this.shape = new CylinderCollisionShape(attr.radius(), PROBE_HEIGHT, PhysicsSpace.AXIS_Y);
    }

    record Hit(float gap, float surfaceY, Vector3f normal, @Nullable PhysicsRigidBody deck,
               Vector3f deckVelocity) {}

    record Contact(PhysicsCollisionObject other, Vector3f point, Vector3f normal, float distance) {}

    static Contact contact(PhysicsBodyEvent.Collide.Processed event, Contact previous) {
        float distance = event.getO1Point().getDistance();
        if (!Float.isFinite(distance) || distance > EPSILON || !event.getO2().isContactResponse()
                || previous != null && distance >= previous.distance()) return previous;
        var normal = event.getO2Point().getNormalWorld(new Vector3f());
        if (!(normal.y >= NORMAL_THRESHOLD)) return previous;
        return new Contact(event.getO2(), event.getO2Point().getPositionWorld(new Vector3f()), normal, distance);
    }

    record Diagnostics(float startY, float endY, int rawResults, int rejectedOwner,
                       int rejectedContact, int rejectedGroup, int rejectedNormal,
                       int rejectedRange, int accepted) {}

    Diagnostics lastDiagnostics() {
        return lastDiagnostics;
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
     */
    List<Hit> query(PhysicsSpace space, PhysicsRigidBody owner, AssemblyMotion motion,
                    Vector3f center, float soleY, float maxDrop, @Nullable IPartAssembly riding) {
        return queryShape(space, owner, motion, shape, new Vector3f(center.x, soleY + PROBE_HALF, center.z),
                IDENTITY, soleY, START_CLEARANCE, EPSILON, maxDrop, riding);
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

    /** 上一步窄相支撑仅供本步使用，重新核对平台和乘坐关系。 */
    static @Nullable Hit confirmed(Contact contact, PhysicsRigidBody owner, AssemblyMotion motion, IPartAssembly riding) {
        var other = contact.other();
        if (!other.isInWorld() || other == owner || motion.contains(other) || !other.isContactResponse()
                || !validSurface(owner, other, riding)) return null;
        PhysicsRigidBody deck = other.getCollisionGroup() == CollisionGroups.TERRAIN ? null : (PhysicsRigidBody) other;
        var point = contact.point();
        return surface(contact.distance(), point.y, contact.normal(), deck, point.x, point.z);
    }
}
