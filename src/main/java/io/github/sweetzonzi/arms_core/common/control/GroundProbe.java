package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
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
    private static final float FLAT_NORMAL_Y = 0.99999f;

    /** 圆弧与台阶棱相切但法线不足以承重时，到圆弧外缘的最大水平距离。 */
    static float rimClearance(float radius) {
        return EPSILON + radius * (1f - (float) Math.sqrt(1f - NORMAL_THRESHOLD * NORMAL_THRESHOLD));
    }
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

    /** 悬浮模式探测到的下方有效支撑面（固体地形、物理甲板或流体液面）。 */
    record HoverSurface(float clearance, float surfaceY, Vector3f normal, boolean water,
                        @Nullable PhysicsRigidBody deck, Vector3f deckVelocity) {}

    record Diagnostics(float startY, float endY, int rawResults, int rejectedOwner,
                       int rejectedContact, int rejectedGroup, int rejectedNormal,
                       int rejectedRange, int accepted) {}

    Diagnostics lastDiagnostics() {
        return lastDiagnostics;
    }

    private final List<PhysicsRayTestResult> footHits = new ArrayList<>();
    private final Vector3f footStart = new Vector3f();
    private final Vector3f footEnd = new Vector3f();
    // PhysicsRayTestResult.normal 按 physics-space 返回，方法名里的 Local 不表示物体局部坐标。
    private final Vector3f footNormal = new Vector3f();
    private final Vector3f centerNormal = new Vector3f(), frontNormal = new Vector3f();
    private final Vector3f rollingNormal = new Vector3f();
    private final Transform footFrom = new Transform(), footTo = new Transform();
    private final Vector3f sweepNormal = new Vector3f();

    /** 只查询静态地形，供摆动轨迹和落点候选使用。 */
    float sole(PhysicsSpace space, WalkSole sole, float x, float z, float yaw,
               float base, float above, float below, Surface output) {
        return sole(space, sole, x, z, yaw, base, above, below, output, null, null);
    }

    /** 从高处落下整个足印。首次碰到的遮挡不可站立时，拒绝下层命中。 */
    float sole(PhysicsSpace space, WalkSole sole, float x, float z, float yaw,
               float base, float above, float below, Surface output,
               @Nullable PhysicsRigidBody owner, @Nullable AssemblyMotion motion) {
        sole.orient(yaw);
        float top = base + above + START_CLEARANCE;
        float length = Math.max(MIN_SWEEP, above + below + 2 * START_CLEARANCE);
        footFrom.setRotation(sole.rotation);
        footFrom.getTranslation().set(x, top + sole.halfHeight, z);
        footTo.setRotation(sole.rotation);
        footTo.getTranslation().set(x, top + sole.halfHeight - length, z);
        results.clear();
        space.sweepTest(sole.shape, footFrom, footTo, results, 0f);
        float best = Float.POSITIVE_INFINITY;
        PhysicsRigidBody deck = null;
        footNormal.zero();
        for (int i = 0; i < results.size(); i++) {
            var hit = results.get(i);
            var body = hit.getCollisionObject();
            if (!body.isContactResponse()) continue;
            boolean terrain = body.getCollisionGroup() == CollisionGroups.TERRAIN;
            if (!terrain && (owner == null || body == owner || motion.contains(body)
                    || !validSurface(owner, body, null))) continue;
            float f = hit.getHitFraction();
            if (!(f >= 0 && f <= best)) continue;
            hit.getHitNormalLocal(sweepNormal);
            if (f == best && sweepNormal.y <= footNormal.y) continue;
            best = f;
            deck = terrain ? null : (PhysicsRigidBody) body;
            footNormal.set(sweepNormal);
        }
        float floor = top - best * length;
        if (output != null) {
            output.rimX = footNormal.x;
            output.rimZ = footNormal.z;
        }
        if (floor > base + EPSILON || best == 0f || !(footNormal.y >= NORMAL_THRESHOLD)) {
            float roof = underside(space, x, z, base, top + 2f * sole.halfHeight);
            if (Float.isFinite(roof)) {
                // 长腿的探测起点可能高于顶板。把整个形状放回板底以下，保持下方查询范围。
                float available = roof - base - 2f * sole.halfHeight - START_CLEARANCE - EPSILON;
                if (available >= 0f && available < above) {
                    return sole(space, sole, x, z, yaw, base, available, below, output, owner, motion);
                }
                floor = Float.NaN;
            }
        }
        if (!(footNormal.y >= NORMAL_THRESHOLD) || floor < base - below - EPSILON || floor > base + above + EPSILON) {
            floor = Float.NaN;
        }
        if (output != null) {
            output.set(x, floor, z, footNormal);
            output.deck = deck;
        }
        return floor;
    }

    /** 沿水平线段扫过足部，返回到首个迎面立面的距离。延长短扫程只为物理引擎，超出端点的命中无效。 */
    float sweepSole(PhysicsSpace space, WalkSole sole, float x, float y, float z, float yaw,
                    float dx, float dz, Vector3f normal) {
        float distance = (float) Math.hypot(dx, dz);
        if (!(distance > 0)) return Float.POSITIVE_INFINITY;
        float length = Math.max(distance, MIN_SWEEP);
        sole.orient(yaw);
        footFrom.setRotation(sole.rotation);
        footTo.setRotation(sole.rotation);
        footFrom.getTranslation().set(x, y + sole.halfHeight, z);
        footTo.getTranslation().set(x + dx * length / distance, y + sole.halfHeight, z + dz * length / distance);
        results.clear();
        space.sweepTest(sole.shape, footFrom, footTo, results, 0f);
        float best = Float.POSITIVE_INFINITY;
        for (int i = 0; i < results.size(); i++) {
            var hit = results.get(i);
            var body = hit.getCollisionObject();
            float d = hit.getHitFraction() * length;
            if (body.getCollisionGroup() != CollisionGroups.TERRAIN || !body.isContactResponse()
                    || !(d >= 0f && d < best && d <= distance)) continue;
            hit.getHitNormalLocal(sweepNormal);
            if (sweepNormal.x * dx + sweepNormal.z * dz >= 0f) continue;
            best = d;
            normal.set(sweepNormal.x, 0, sweepNormal.z);
        }
        if (Float.isFinite(best)) normal.divideLocal(normal.length());
        return best;
    }

    /** 同一个采样点的高程、外法线和有效性。每条腿持有一份，后续探测不会覆盖它。 */
    static final class Surface {
        double x, z;
        float rimX, rimZ;
        PhysicsRigidBody deck;
        float y = Float.NaN;
        final org.joml.Vector3f normal = new org.joml.Vector3f();

        void set(double x, float y, double z, Vector3f n) {
            deck = null;
            this.x = x;
            this.y = y;
            this.z = z;
            if (Float.isFinite(y) && n.y >= NORMAL_THRESHOLD) normal.set(n.x, n.y, n.z).normalize();
            else normal.zero();
        }
        boolean valid() { return Float.isFinite(y) && normal.y > 0; }
    }

    void snapshot(Surface out, double x, float height, double z) {
        out.set(x, height, z, footNormal);
    }

    /**
     * 物理线程为地面力查询踏面法线。足印扫掠在台阶棱边给出鞋底圆角的接触法线，
     * 由足印中心的竖直射线区分水平踏面和真实斜坡。保留扫掠高程用于跟阶和 IK。
     * @param space 当前物理空间
     * @param hit 有效的足印命中
     * @param range 可跟随的最大阶差，单位米
     * @param out 世界单位法线，甲板或射线无有效踏面时采用扫掠法线
     */
    void treadNormal(PhysicsSpace space, Surface hit, float range, Vector3f out) {
        out.set(hit.normal.x, hit.normal.y, hit.normal.z);
        if (hit.deck == null && out.y < FLAT_NORMAL_Y
                && Float.isFinite(footSurface(space, (float) hit.x, (float) hit.z, hit.y, range))) {
            out.set(footNormal).divideLocal(footNormal.length());
        }
    }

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
        rollingNormal.set(footNormal);
        float s = 0.8f * radius;
        for (int sign = -1; sign <= 1; sign += 2) {
            float y = footSurface(space, x + sign * dx * s, z + sign * dz * s, ground, range);
            float candidate = y + 0.6f * radius;
            if (Float.isFinite(candidate) && (!Float.isFinite(best) || candidate > best)) {
                best = candidate;
                rollingNormal.set(footNormal);
            }
        }
        footNormal.set(rollingNormal);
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
        centerNormal.set(footNormal);
        float front = footSurface(space, x + dx * reach, z + dz * reach, ground, range, ceilingBaseY);
        frontNormal.set(footNormal);
        float back = footSurface(space, x - dx * reach, z - dz * reach, ground, range, ceilingBaseY);
        float selected = selectPatchSurface(center, front, back);
        if (selected == center) footNormal.set(centerNormal);
        else if (selected == front) footNormal.set(frontNormal);
        return selected;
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
                boolean slope = hits.isEmpty() && normal.y < FLAT_NORMAL_Y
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

    /**
     * 悬浮模式（{@code skim} 与 {@code hover}）的下方支撑面探测：同时核验固体地形／物理甲板与可选的 Spark-Core
     * 物理线程流体液面，返回允许射程内最高且法线合格的表面。
     *
     * @param maxRange     向下最大探测距离（m），须为正
     * @param includeWater 是否把流体液面视为有效支撑面（使用 {@link PhysicsLevel#sampleFluid}，物理线程安全）
     */
    @Nullable
    HoverSurface probeHoverSurface(PhysicsSpace space, @Nullable PhysicsLevel physicsLevel,
                                   PhysicsRigidBody owner, AssemblyMotion motion,
                                   Vector3f center, float soleY, float maxRange,
                                   boolean includeWater, @Nullable IPartAssembly riding) {
        if (!(maxRange > 0f)) return null;
        var solidHits = query(space, owner, motion, center, soleY, maxRange, soleY, riding);
        Hit bestSolid = null;
        for (var hit : solidHits) {
            if (bestSolid == null || hit.surfaceY > bestSolid.surfaceY) bestSolid = hit;
        }
        float waterY = includeWater && physicsLevel != null
                ? sampleWaterSurfaceY(physicsLevel, center.x, center.z, soleY, maxRange)
                : Float.NaN;
        if (Float.isFinite(waterY) && (bestSolid == null || waterY > bestSolid.surfaceY)) {
            return new HoverSurface(Math.max(0f, soleY - waterY), waterY, new Vector3f(Vector3f.UNIT_Y),
                    true, null, new Vector3f());
        }
        if (bestSolid != null) {
            return new HoverSurface(Math.max(0f, bestSolid.gap), bestSolid.surfaceY, bestSolid.normal,
                    false, bestSolid.deck, bestSolid.deckVelocity);
        }
        return null;
    }

    /**
     * 沿推力反方向（斜向射流）做一次短射线探测，用于斜坡／崖边精确获取地效斜距。
     *
     * @param dirX 射流单位方向 X
     * @param dirY 射流单位方向 Y（向下，须为负）
     * @param dirZ 射流单位方向 Z
     * @return 命中的斜距（m），未命中返回 {@link Float#NaN}
     */
    float probeObliqueDistance(PhysicsSpace space, @Nullable PhysicsLevel physicsLevel,
                               PhysicsRigidBody owner, AssemblyMotion motion,
                               float x, float soleY, float z,
                               float dirX, float dirY, float dirZ,
                               float maxDistance, boolean includeWater, @Nullable IPartAssembly riding) {
        if (!(maxDistance > 0f) || !(dirY < -1e-4f)) return Float.NaN;
        float length = maxDistance + START_CLEARANCE;
        var from = new Vector3f(x - dirX * START_CLEARANCE, soleY - dirY * START_CLEARANCE, z - dirZ * START_CLEARANCE);
        var to = new Vector3f(x + dirX * maxDistance, soleY + dirY * maxDistance, z + dirZ * maxDistance);
        float best = Float.NaN;
        for (var hit : space.rayTest(from, to, rimHits)) {
            var body = hit.getCollisionObject();
            if (body == null || body == owner || motion.contains(body)) continue;
            if (!body.isContactResponse() || !validSurface(owner, body, riding)) continue;
            float dist = hit.getHitFraction() * length - START_CLEARANCE;
            if (dist < 0f || dist > maxDistance) continue;
            if (!Float.isFinite(best) || dist < best) best = dist;
        }
        if (includeWater && physicsLevel != null) {
            float maxVertical = -dirY * maxDistance;
            float waterY = sampleWaterSurfaceY(physicsLevel, x, z, soleY, maxVertical);
            if (Float.isFinite(waterY) && waterY <= soleY + START_CLEARANCE) {
                float waterDist = (soleY - waterY) / (-dirY);
                if (waterDist >= 0f && waterDist <= maxDistance && (!Float.isFinite(best) || waterDist < best)) {
                    best = waterDist;
                }
            }
        }
        return best;
    }

    /**
     * 通过 Spark-Core 物理线程流体索引自上而下查找指定竖直柱内最高的流体液面 Y。
     * 先按 {@code SectionFluidIndex#hasColumn} 跳过干燥区段，避免无水地形上的额外采样开销。
     */
    static float sampleWaterSurfaceY(PhysicsLevel physicsLevel, double x, double z, float soleY, float maxRange) {
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        int topLayer = (int) Math.floor(soleY + START_CLEARANCE);
        int bottomLayer = (int) Math.floor(soleY - maxRange);
        int col = (bx & 15) + ((bz & 15) << 4);
        int lastSy = Integer.MIN_VALUE;
        cn.solarmoon.spark_core.physics.terrain.SectionFluidIndex fluidIndex = null;
        float bestY = Float.NaN;
        for (int layer = topLayer; layer >= bottomLayer; layer--) {
            int sy = layer >> 4;
            if (sy != lastSy) {
                lastSy = sy;
                var section = physicsLevel.getTerrainManager().getSectionByCoords(bx >> 4, bz >> 4, sy);
                fluidIndex = section == null ? null : section.getFluidIndex();
            }
            if (fluidIndex == null || !fluidIndex.hasColumn(col)) continue;
            var sample = physicsLevel.sampleFluid(x, layer + 0.05, z);
            if (sample == null) continue;
            float surfaceY = sample.getSurfaceY();
            if (surfaceY <= soleY + START_CLEARANCE && soleY - surfaceY <= maxRange + EPSILON) {
                if (!Float.isFinite(bestY) || surfaceY > bestY) {
                    bestY = surfaceY;
                }
                break;
            }
        }
        return bestY;
    }

    /** 从脚底反查。如果先碰到悬空台面的底面，脚底在台面下方的空隙里。 */
    private boolean hasUnderside(PhysicsSpace space, Vector3f center, float soleY, float topY) {
        return Float.isFinite(underside(space, center.x, center.z, soleY, topY));
    }

    private final Vector3f roofFrom = new Vector3f(), roofTo = new Vector3f();

    private float underside(PhysicsSpace space, float x, float z, float soleY, float topY) {
        roofFrom.set(x, soleY, z);
        roofTo.set(x, topY, z);
        for (var hit : space.rayTest(roofFrom, roofTo, undersideHits)) {
            var body = hit.getCollisionObject();
            if (body.getCollisionGroup() == CollisionGroups.TERRAIN && body.isContactResponse()
                    && hit.getHitNormalLocal(sweepNormal).y < 0f) {
                return soleY + hit.getHitFraction() * (topY - soleY);
            }
        }
        return Float.NaN;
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
        if (deck != null) deckVelocity(deck, x, y, z, velocity, new Vector3f());
        return new Hit(gap, y, normal, deck, velocity);
    }

    static void deckVelocity(PhysicsRigidBody deck, float x, float y, float z, Vector3f velocity, Vector3f tmp) {
        velocity.zero();
        if (!deck.isDynamic() && !deck.isKinematic()) return;
        deck.getPhysicsLocation(tmp).negateLocal().addLocal(x, y, z);
        deck.getAngularVelocity(velocity).crossLocal(tmp.x, tmp.y, tmp.z).addLocal(deck.getLinearVelocity(tmp));
    }
}
