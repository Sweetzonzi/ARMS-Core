package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;

import java.util.ArrayList;

/**
 * WALK 的当步支撑证据。每条腿最多贡献一个局部地面，动画腾空和预定落脚都不改变接地许可。
 * 在动画采样前探测，提交前按本步是否起摆复核固定支点。坐标为世界坐标，单位 m。
 */
final class WalkSupport {
    private final ArrayList<WalkSole> feet = new ArrayList<>();
    private final GroundProbe.Surface surface = new GroundProbe.Surface();
    final Vector3f normal = new Vector3f();
    final WalkHeightPlan heights = new WalkHeightPlan();
    private final WalkStepPlan projected = new WalkStepPlan();
    private LegIk.Frame frame;
    private float soleY, reachDown, maxRise, cos, sin;
    private boolean continuous, capture, powered;
    private boolean supportedTread;
    int fixed, count;
    float ground, terrain, low, high;
    private PhysicsRigidBody owner;
    private AssemblyMotion motion;
    PhysicsRigidBody deck;
    float deckX, deckZ;
    final Vector3f wall = new Vector3f();

    void reset() {
        feet.clear();
        supportedTread = false;
        ground = terrain = Float.NaN;
        heights.reset();
        count = fixed = 0;
        wall.zero();
        deck = null;
    }

    boolean enabled() { return !feet.isEmpty(); }

    void leave() {
        for (int i = 0; i < feet.size(); i++) feet.get(i).clear();
        reset();
    }

    /** 本步确认离面时，中央圆柱也没有接地权限。 */
    void separate() {
        for (int i = 0; i < feet.size(); i++) feet.get(i).clear();
        heights.reset();
        count = fixed = 0;
    }

    void begin(LegIk.Frame frame, PhysicsRigidBody owner, AssemblyMotion motion,
               float soleY, float down, boolean continuous,
               boolean capture, boolean powered, float stepHeight) {
        reset();
        this.frame = frame;
        frame.support = this;
        this.owner = owner;
        this.motion = motion;
        this.soleY = soleY;
        this.reachDown = down;
        this.continuous = continuous;
        this.capture = capture;
        this.powered = powered;
        this.maxRise = stepHeight;
        cos = (float) Math.cos(frame.rootYaw);
        sin = (float) Math.sin(frame.rootYaw);
    }

    static boolean accepts(float previous, float hit, float down, float up) {
        return Float.isFinite(hit) && hit >= previous - down - GroundProbe.EPSILON
                && hit <= previous + up + GroundProbe.EPSILON;
    }

    void probe(WalkSole foot, boolean canMove, float physicalX, float physicalY, float physicalZ,
               boolean planted, float yaw, float restGap) {
        feet.add(foot);
        if (!continuous) foot.clear();
        float x = (float) (frame.root.x - cos * foot.restX + sin * foot.restZ);
        float z = (float) (frame.root.z - sin * foot.restX - cos * foot.restZ);
        float base = soleY + restGap;
        boolean follow = continuous && Float.isFinite(foot.tread);
        float previous = follow ? foot.tread : base;
        float range = Math.max(maxRise, foot.length);
        foot.passive = !canMove;
        foot.blocked = false;
        if (follow && foot.deck == null) {
            // 整脚越过允许的台阶高度后还会撞到立面，沿墙投影并在墙前重新验地。
            float dx = x - foot.x, dz = z - foot.z;
            float distance = (float) Math.hypot(dx, dz);
            float hit = frame.probe.sweepSole(frame.space, foot, foot.x, previous + maxRise + GroundProbe.EPSILON,
                    foot.z, frame.rootYaw, dx, dz, foot.wall);
            if (hit <= distance) {
                float penetration = -(foot.wall.x * dx + foot.wall.z * dz) * (1f - hit / distance);
                x += (penetration + GroundProbe.EPSILON) * foot.wall.x;
                z += (penetration + GroundProbe.EPSILON) * foot.wall.z;
                foot.blocked = true;
            }
        }
        float y = frame.probe.sole(frame.space, foot, x, z, frame.rootYaw, previous,
                range, Math.max(range, reachDown), surface, owner, motion);
        if (follow && !Float.isFinite(y)) {
            // 擦棱时首个接触法线可能近水平。在容差内把脚沿接触法线向外让开，完整复测下一个足印。
            float ax = x + surface.rimX * foot.rimClearance;
            float az = z + surface.rimZ * foot.rimClearance;
            if (ax != x || az != z) {
                y = frame.probe.sole(frame.space, foot, ax, az, frame.rootYaw, previous,
                        range, Math.max(range, reachDown), surface, owner, motion);
                if (Float.isFinite(y)) {
                    x = ax;
                    z = az;
                }
            }
        }
        if (!Float.isFinite(y) || y > previous + maxRise + GroundProbe.EPSILON) {
            // 高处存在悬台时，在已知脚底上方的短窗口内独立复核净空和下层表面。
            y = frame.probe.sole(frame.space, foot, x, z, frame.rootYaw, previous,
                    GroundProbe.EPSILON, Math.max(range, reachDown), surface, owner, motion);
        }
        float up = follow && powered ? maxRise : GroundProbe.EPSILON;
        float down = follow ? Math.max(maxRise, reachDown) : reachDown;
        foot.gap = restGap;
        boolean contact = accepts(previous, y, down, up);
        // 持续承重时，踏面缺失的动力腿可向下探到一步之内。待全部脚取样后再确认承重依据。
        boolean lower = continuous && powered && !follow && surface.deck == null
                && accepts(previous, y, maxRise, 0f);
        if (canMove && (follow || capture) && (contact || lower)) {
            foot.x = x;
            foot.z = z;
            foot.tread = y;
            foot.deck = surface.deck;
            supportedTread |= contact && foot.deck == null;
            frame.probe.treadNormal(frame.space, surface, maxRise, foot.normal);
        } else {
            foot.tread = Float.NaN;
            foot.deck = null;
        }
        foot.preview = foot.tread;
        foot.crossingTime = Float.NaN;

        // 滑行时动力腿按当前足印承重。被动腿仍靠实体接触，固定支点须逐步复核。
        foot.fixed = false;
        if (!planted || (canMove && frame.driftWithoutSteps) || (!continuous && !capture)) {
            foot.anchorY = Float.NaN;
            return;
        }
        boolean known = Float.isFinite(foot.anchorY);
        float ax = known ? foot.anchorX : physicalX;
        float az = known ? foot.anchorZ : physicalZ;
        float floor = frame.probe.sole(frame.space, foot, ax, az, yaw,
                physicalY, maxRise, maxRise, surface);
        float dx = physicalX - ax, dz = physicalZ - az;
        if (Math.abs(physicalY - floor) <= GroundProbe.EPSILON
                && (!known || Math.abs(floor - foot.anchorY) <= GroundProbe.EPSILON)
                && dx * dx + dz * dz <= GroundProbe.EPSILON * GroundProbe.EPSILON) {
            foot.anchorX = ax;
            foot.anchorZ = az;
            foot.heading = yaw;
            foot.anchorY = floor;
            foot.fixed = true;
            frame.probe.treadNormal(frame.space, surface, maxRise, foot.anchorNormal);
        } else foot.anchorY = Float.NaN;
    }

    /** 物理线程在步态规划前确认下探结果。同一步必须有脚在常规接地窗口内，避免悬空时互相授予支撑。 */
    void finishProbes() {
        if (supportedTread || !continuous || !powered) return;
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            if (foot.deck == null) foot.tread = foot.preview = Float.NaN;
        }
    }

    /** 地形参考取静立足印。只有该处缺失时才由远处锁定脚接续，换脚不产生台阶速度。 */
    void resolve() {
        normal.zero();
        deck = null;
        wall.zero();
        float approach = Float.POSITIVE_INFINITY;
        count = fixed = 0;
        low = Float.POSITIVE_INFINITY;
        high = Float.NEGATIVE_INFINITY;
        double sum = 0, preview = 0;
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            if (foot.blocked && foot.wall.dot(frame.walkVelocity) < approach) {
                approach = foot.wall.dot(frame.walkVelocity);
                wall.set(foot.wall);
            }
            if (foot.fixed) fixed++;
            boolean local = Float.isFinite(foot.tread);
            if (!local && !foot.fixed) continue;
            if (foot.deck != null && deck == null) {
                deck = foot.deck;
                deckX = foot.x;
                deckZ = foot.z;
                normal.zero();
                count = 0;
                sum = preview = 0;
            }
            if (foot.deck != deck) continue;
            float y = (local ? foot.tread : foot.anchorY) - foot.gap;
            normal.addLocal(local ? foot.normal : foot.anchorNormal);
            sum += y;
            preview += local ? foot.preview - foot.gap : y;
            low = Math.min(low, y);
            high = Math.max(high, y);
            count++;
        }
        ground = count == 0 ? Float.NaN : (float) (sum / count);
        terrain = count == 0 ? Float.NaN : (float) (preview / count);
        if (count != 0 && normal.lengthSquared() > 0f) normal.divideLocal(normal.length());
    }

    /** 中央圆柱在坡上的首次接触发生在边缘。以已知水平坐标重新测量平面，避免半径引入高度偏差。 */
    boolean commonPlane(PhysicsSpace space, GroundProbe probe, Vector3f center, float gap,
                        float base, Vector3f n) {
        if (!Float.isFinite(gap) || !(n.y > 0)) return false;
        if (Math.abs(base - gap - low) <= GroundProbe.EPSILON
                && Math.abs(base - gap - high) <= GroundProbe.EPSILON) return true;
        if (n.x == 0 && n.z == 0) return false;
        float atRoot = probe.footSurface(space, center.x, center.z, base, Math.max(maxRise, reachDown));
        if (!Float.isFinite(atRoot)) return false;
        for (int i = 0; i < feet.size(); i++) {
            var f = feet.get(i);
            boolean local = Float.isFinite(f.tread);
            if (!local && !f.fixed) continue;
            float x = local ? f.x : f.anchorX, z = local ? f.z : f.anchorZ;
            float reach = (float) Math.hypot(x - center.x, z - center.z) + f.halfDepth + f.halfWidth;
            if (Math.abs((local ? f.tread : f.anchorY) - atRoot) * n.y
                    > Math.hypot(n.x, n.z) * reach + GroundProbe.EPSILON) return false;
            float y = probe.footSurface(space, x, z, local ? f.tread : f.anchorY, maxRise);
            float distance = n.x * (x - center.x) + n.y * (y - atRoot) + n.z * (z - center.z);
            if (!(Math.abs(distance) <= GroundProbe.EPSILON)) return false;
        }
        terrain += atRoot - ground;
        ground = atRoot;
        return true;
    }

    /**
     * 物理线程沿实速方向预判足底跨越的踏面。超速滑行保留驱动轨迹，松键时只预判到刹停点。
     *
     * @param plan 已写入本步实速和腿部驱动的步态计划
     */
    void forecast(WalkStepPlan plan) {
        float speed = (float) Math.hypot(plan.vx, plan.vz);
        if (!continuous || !powered || !(speed > 0 && maxRise > 0)) return;
        float distance = maxRise / MechaCharacter.MAX_WALK_SLOPE_GRADE;
        var path = plan.trajectory();
        boolean advancing = plan.travelling() || path.driven();
        float seconds = advancing ? distance / speed : path.brakingTime(distance);
        if (!(seconds > 0)) return;
        plan.projectInto(projected, seconds);
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            foot.forecast(frame, projected, seconds);
            if (!advancing && Float.isFinite(foot.crossingTime)) {
                // 足印扫掠给出路程比例。制动不匀速，需在积分轨迹上反查越棱时间。
                float fraction = foot.crossingTime / seconds;
                float travel = (float) Math.hypot(projected.rootX - plan.rootX, projected.rootZ - plan.rootZ);
                foot.crossingTime = path.brakingTime(fraction * travel);
            }
        }
    }

    /** 只用本步采样的髋偏移和既有水平预测。试算不写回姿态，也不推进动画。 */
    void constrain(WalkSole foot, WalkStepPlan plan, FootGaitCoordinator.FootInput leg,
                   FootGaitCoordinator.FootState state) {
        if (!leg.available || foot.deck != null) return;
        if (foot.fixed) {
            if (!heights.at(0f).reach(leg, leg.hipX - foot.anchorX, leg.hipZ - foot.anchorZ,
                    foot.anchorY, foot.heading)) foot.fixed = false;
        }
        if (Float.isFinite(foot.crossingTime)) {
            plan.projectInto(projected, foot.crossingTime);
            float turn = projected.yaw - plan.yaw;
            double dx = leg.hipX - leg.restX, dz = leg.hipZ - leg.restZ;
            heights.at(foot.crossingTime).reach(leg, Math.cos(turn) * dx - Math.sin(turn) * dz,
                    Math.sin(turn) * dx + Math.cos(turn) * dz, foot.crossingY, projected.yaw);
        }
        if (state.mode != FootGaitCoordinator.Mode.SWINGING || !(state.remaining() > 0)) return;
        // 同一踏面上的未落地目标由步幅、朝向和支撑窗口调节，不能当作已踩实的脚压低机身。
        if (Math.abs(state.endGroundY - foot.tread) <= GroundProbe.EPSILON) return;
        float t = state.remaining();
        plan.projectInto(projected, t);
        double dx = leg.hipX - plan.rootX, dz = leg.hipZ - plan.rootZ;
        double c = Math.cos(projected.yaw - plan.yaw), s = Math.sin(projected.yaw - plan.yaw);
        var landing = heights.at(t);
        if (!landing.reach(leg, projected.rootX + c * dx - s * dz - state.endX,
                projected.rootZ + s * dx + c * dz - state.endZ, state.endGroundY, state.targetYaw)) {
            landing.clip(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY);
        }
    }

    String trace(float delta) {
        var out = new StringBuilder().append("|walk_supports=").append(count)
                .append("|walk_anchors=").append(fixed)
                .append("|walk_terrain_y=").append(terrain).append("|walk_terrain_dy=").append(delta)
                .append("|walk_height_y=").append(heights.target).append("|walk_height_feasible=").append(heights.feasible);
        for (int i = 0; i < feet.size(); i++) {
            var f = feet.get(i);
            out.append("|walk_sole_").append(f.hip).append('=').append(f.x).append('/').append(f.tread)
                    .append('/').append(f.z).append('/').append(f.fixed).append('/').append(f.blocked)
                    .append('/').append(f.preview).append('/').append(f.crossingTime);
        }
        return out.toString();
    }
}
