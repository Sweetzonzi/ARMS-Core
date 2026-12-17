package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.jme3.bullet.collision.PhysicsSweepTestResult;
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
 * 独立的足底短圆柱查询。它只判断脚底附近可站立的表面，不兼任上半身净空。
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

    GroundProbe(MechaControlAttr attr) {
        this.shape = new CylinderCollisionShape(attr.radius(), PROBE_HEIGHT, PhysicsSpace.AXIS_Y);
    }

    record Hit(float gap, float surfaceY, Vector3f normal, @Nullable PhysicsRigidBody deck,
               Vector3f deckVelocity) {}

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
        float drop = Math.max(0f, maxDrop);
        float length = Math.max(MIN_SWEEP, START_CLEARANCE + drop + 2f * EPSILON);
        float startBottom = soleY + START_CLEARANCE;
        Vector3f from = new Vector3f(center.x, startBottom + PROBE_HALF, center.z);
        Vector3f to = new Vector3f(center.x, startBottom + PROBE_HALF - length, center.z);
        results.clear();
        hits.clear();
        space.sweepTest(shape, new Transform(from, IDENTITY, Vector3f.UNIT_XYZ),
                new Transform(to, IDENTITY, Vector3f.UNIT_XYZ), results, 0f);

        for (var result : results) {
            var hit = result.getCollisionObject();
            if (hit == null || hit == owner || motion.contains(hit) || !hit.isContactResponse()) continue;
            PhysicsRigidBody deck = null;
            if (hit.getCollisionGroup() != CollisionGroups.TERRAIN) {
                if (!(hit instanceof PhysicsRigidBody rigid) || hit.getCollisionGroup() != CollisionGroups.PHYSICS_BODY
                        || owner.ignores(rigid) || rigid.ignores(owner)
                        || (hit.getCollideWithGroups() & CollisionGroups.PAWN) == 0
                        || riding != null && hit.getUserObject() instanceof SubPart part && part.part.assembly == riding) continue;
                deck = rigid;
            }
            Vector3f normal = result.getHitNormalLocal(new Vector3f());
            if (!Float.isFinite(normal.y) || normal.y < NORMAL_THRESHOLD) continue;
            float fraction = result.getHitFraction();
            if (!Float.isFinite(fraction) || fraction < 0f || fraction > 1f) continue;
            float gap = fraction * length - START_CLEARANCE;
            if (gap < -EPSILON || gap > drop + EPSILON) continue;
            float surfaceY = soleY - gap;
            var deckVelocity = new Vector3f();
            if (deck != null && deck.isDynamic()) {
                Vector3f arm = deck.getPhysicsLocation(new Vector3f()).negateLocal().addLocal(center.x, surfaceY, center.z);
                deck.getAngularVelocity(deckVelocity).crossLocal(arm.x, arm.y, arm.z)
                        .addLocal(deck.getLinearVelocity(new Vector3f()));
            }
            hits.add(new Hit(gap, surfaceY, normal, deck, deckVelocity));
        }
        return hits;
    }

}
