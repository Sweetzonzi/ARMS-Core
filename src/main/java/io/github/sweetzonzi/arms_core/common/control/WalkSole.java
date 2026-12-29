package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.ConvexShape;
import com.jme3.bullet.collision.shapes.CylinderCollisionShape;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyQuaternion;
import org.joml.Quaternionf;

/** 单个 WALK 末端的接触形状。所有查询位置均指平放时的足底，半径只在形状变换时计算。 */
final class WalkSole {
    final ConvexShape shape;
    final float halfHeight;
    final float halfWidth, halfDepth;
    final float rimClearance;
    private final float rimRadius;
    String hip;
    private final Quaternion leveled = new Quaternion();
    final Quaternion rotation = new Quaternion();
    float restX, restZ, restY, length;
    float tread = Float.NaN;
    float anchorY = Float.NaN;
    final Vector3f normal = new Vector3f(), anchorNormal = new Vector3f();
    boolean fixed, blocked, passive;
    float gap, x, z;
    float anchorX, anchorZ, heading;
    float preview, crossingTime = Float.NaN, crossingY;
    PhysicsRigidBody deck;
    final Vector3f wall = new Vector3f();
    private final Vector3f edge = new Vector3f();

    WalkSole(LocomotionAssembly.SupportShape geometry, Quaternionf flat) {
        var p = geometry.points();
        float radius = geometry.radius();
        if (p.length == 8) {
            var x = p[1].subtract(p[0]);
            var y = p[2].subtract(p[0]);
            var z = p[4].subtract(p[0]);
            var extents = new Vector3f(x.length(), y.length(), z.length()).multLocal(.5f);
            shape = new BoxCollisionShape(extents);
            leveled.set(flat.x, flat.y, flat.z, flat.w);
            leveled.multLocal(new Quaternion().fromAxes(x.normalize(), y.normalize(), z.normalize()));
            MyQuaternion.rotate(leveled, x.set(extents.x, 0, 0), x);
            MyQuaternion.rotate(leveled, y.set(0, extents.y, 0), y);
            MyQuaternion.rotate(leveled, z.set(0, 0, extents.z), z);
            halfHeight = Math.abs(x.y) + Math.abs(y.y) + Math.abs(z.y);
            halfDepth = Math.abs(x.z) + Math.abs(y.z) + Math.abs(z.z);
            halfWidth = Math.abs(x.x) + Math.abs(y.x) + Math.abs(z.x);
        } else if (geometry.wheelAxis() != null && geometry.treadWidth() > 0f) {
            shape = new CylinderCollisionShape(radius, geometry.treadWidth(), PhysicsSpace.AXIS_X);
            halfWidth = geometry.treadWidth() * .5f;
            halfDepth = halfHeight = radius;
        } else {
            shape = new SphereCollisionShape(radius);
            halfDepth = halfWidth = halfHeight = radius;
        }
        rimRadius = radius > 0 ? radius : shape.getMargin();
        rimClearance = GroundProbe.rimClearance(rimRadius);
    }

    void orient(float yaw) {
        rotation.fromAngleNormalAxis((float) Math.PI - yaw, Vector3f.UNIT_Y);
        rotation.multLocal(leveled);
    }

    /** 只有存在中间踏面才可跨过多级阶差。每次从低处沿脚掌扫到超过单步高度的首个立面。 */
    boolean reachable(LegIk.Frame frame, float tx, float y, float tz, float yaw) {
        if (!Float.isFinite(y)) return false;
        float limit = frame.range + GroundProbe.EPSILON;
        // 足印落空时没有可接续的阶梯。只接受仍在承重的支点或现有站高附近的踏面。
        if (!Float.isFinite(tread)) {
            return fixed && Math.abs(anchorY - y) <= GroundProbe.EPSILON
                    || Math.abs(frame.ground + gap - y) <= limit;
        }
        if (Math.abs(tread - y) <= limit) return true;
        boolean ascending = tread < y;
        float ax = ascending ? x : tx, az = ascending ? z : tz;
        float bx = ascending ? tx : x, bz = ascending ? tz : z;
        float high = Math.max(y, tread), low = Math.min(y, tread);
        while (high - low > limit) {
            float dx = bx - ax, dz = bz - az;
            float dist = (float) Math.hypot(dx, dz);
            float d = frame.probe.sweepSole(frame.space, this, ax, low + limit, az, yaw, dx, dz, edge);
            if (!(d > GroundProbe.EPSILON && d <= dist)) return false;
            // 立面前的最后一个完整足印必须确实落在相邻踏面上。
            float t = (d - GroundProbe.EPSILON) / dist;
            ax += dx * t;
            az += dz * t;
            float mid = frame.probe.sole(frame.space, this, ax, az, yaw, low, length, length, null);
            if (!(mid > low + GroundProbe.EPSILON && mid <= low + limit)) return false;
            low = mid;
        }
        return true;
    }

    /** 预测一次越棱。按剩余水平行程反推最晚开始跟阶的位置，预测点不参与接地判定。 */
    void forecast(LegIk.Frame frame, WalkStepPlan projected, float seconds) {
        if (blocked || deck != null || !Float.isFinite(tread)) return;
        float c = (float) Math.cos(projected.yaw), s = (float) Math.sin(projected.yaw);
        float tx = (float) (projected.rootX - c * restX + s * restZ);
        float tz = (float) (projected.rootZ - s * restX - c * restZ);
        float dx = tx - x, dz = tz - z;
        float dist = (float) Math.hypot(dx, dz);
        if (dist <= GroundProbe.EPSILON) return;
        float limit = frame.range + GroundProbe.EPSILON;
        float near = 0, far = dist, at = dist;
        // 远端可能跨过数级踏面，也可能恰好与另一条棱相切。反扫起点已接触时，向本脚收窄搜索区间。
        while (far - near > GroundProbe.EPSILON) {
            float fraction = at / dist;
            tx = x + dx * fraction;
            tz = z + dz * fraction;
            float y = frame.probe.sole(frame.space, this, tx, tz, projected.yaw, tread, length, length, null);
            float rise = y - tread;
            if (Math.abs(rise) <= GroundProbe.EPSILON) {
                near = at;
            } else if (!(Math.abs(rise) <= limit)) {
                far = at;
            } else {
                float hit = rise > 0
                        ? frame.probe.sweepSole(frame.space, this, x, tread + GroundProbe.EPSILON, z,
                                frame.rootYaw, dx * fraction, dz * fraction, edge)
                        : frame.probe.sweepSole(frame.space, this, tx, y + GroundProbe.EPSILON, tz,
                                projected.yaw, -dx * fraction, -dz * fraction, edge);
                float distance = rise > 0 ? hit : at - hit;
                boolean isolated = hit <= at && (rise > 0 || hit > GroundProbe.EPSILON);
                // 上行扫到第一道立面，下行反扫却先碰到最后一道。到棱的高侧再探一次，
                // 跨过形状圆角再量踏面。存在中间层就缩短线段重扫，不能把远端高度配给近棱。
                float inside = distance + Math.copySign(rimRadius + GroundProbe.EPSILON, rise);
                if (isolated && inside > near + GroundProbe.EPSILON && inside < at - GroundProbe.EPSILON) {
                    float t = inside / dist;
                    float mid = frame.probe.sole(frame.space, this, x + dx * t, z + dz * t,
                            projected.yaw, tread, length, length, null);
                    if (mid > Math.min(tread, y) + GroundProbe.EPSILON
                            && mid < Math.max(tread, y) - GroundProbe.EPSILON) {
                        far = at;
                        at = inside;
                        continue;
                    }
                }
                if (isolated) {
                    crossingY = y;
                    crossingTime = seconds * distance / dist;
                    float travel = distance * MechaCharacter.MAX_WALK_SLOPE_GRADE;
                    preview = Math.clamp(tread, y - travel, y + travel);
                    return;
                }
                far = at;
            }
            float next = near + (far - near) * .5f;
            if (next == near || next == far) break;
            at = next;
        }
    }

    void clear() {
        tread = anchorY = preview = crossingTime = Float.NaN;
        fixed = blocked = false;
        deck = null;
    }
}
