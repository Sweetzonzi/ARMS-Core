package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 控制根所在连通分量的平移动量。仅在物理线程使用，成员由关节遍历去重。
 * 按质量分摊主动平移，避免全部推力经轻腹部和髋关节传递。局部碰撞由刚体自行承受。
 */
final class AssemblyMotion {
    private final List<PhysicsRigidBody> bodies = new ArrayList<>();
    private final Vector3f tmp = new Vector3f();
    private final Vec3d location = new Vec3d();
    /** 各连通动态成员所受重力的合力（N）。 */
    private final Vector3f gravitySum = new Vector3f();
    private float mass;

    /** 每次从根重新遍历，断开的部件不能再分到驱动力。 */
    void clear() {
        bodies.clear();
        mass = 0f;
        gravitySum.zero();
    }

    /** 收录有惯性的成员。静态挂点和运动学代理没有可供控制的动量。 */
    void add(PhysicsRigidBody body) {
        add(body, tmp);
    }

    /** 整机运动和关节前馈共用本步采样。weight 写回该成员实际所受的世界空间重力（N）。 */
    void add(PhysicsRigidBody body, Vector3f weight) {
        if (!body.isDynamic()) {
            weight.zero();
            return;
        }
        float bodyMass = body.getMass();
        bodies.add(body);
        mass += bodyMass;
        body.getGravity(weight).multLocal(bodyMass);
        gravitySum.addLocal(weight);
    }

    /** 排除扫掠命中的自身肢体，避免把鞋底误判成甲板。 */
    boolean contains(Object body) { return bodies.contains(body); }

    /** 净空检查与抬升必须遍历同一批刚体。仅供当前物理步内只读遍历。 */
    Iterable<PhysicsRigidBody> members() { return bodies; }

    /** 所有连通动态部件的总质量（kg），包括仍挂在身体上的损坏件。 */
    float mass() { return mass; }

    /**
     * 连通动态成员的质量加权平均重力加速度向量（m/s²）。
     * 成员各自按类型倍率或折减状态写入刚体重力，因此整机有效重力不能直接取物理空间的世界值。
     */
    Vector3f gravity(Vector3f result) {
        return mass > 0f ? result.set(gravitySum).divideLocal(mass) : result.zero();
    }

    /**
     * 同一组成员的质量加权位置。相对首个成员的位置用 double 累加，避免世界大坐标下损失位移精度；
     * 成员在步初、步末必须是同一批刚体，断开的部件不能凭权重变化制造位移。
     */
    Vector3f position(Vector3f result) {
        result.zero();
        if (bodies.isEmpty() || !(mass > 0f)) return result;
        bodies.get(0).getPhysicsLocation(tmp);
        double ox = tmp.x, oy = tmp.y, oz = tmp.z;
        double x = 0d, y = 0d, z = 0d;
        for (var body : bodies) {
            body.getPhysicsLocation(tmp);
            double m = body.getMass();
            x += (tmp.x - ox) * m;
            y += (tmp.y - oy) * m;
            z += (tmp.z - oz) * m;
        }
        result.set((float) (ox + x / mass), (float) (oy + y / mass), (float) (oz + z / mass));
        return result;
    }

    /** 原地转身的力臂。直接在运动参考根附近累加，避免大世界坐标转 float 后丢失站距。 */
    void centerOffset(Vec3d root, Vec3d out) {
        out.set(0, 0, 0);
        if (!(mass > 0f)) return;
        for (var body : bodies) {
            body.getPhysicsLocationDp(location);
            double m = body.getMass();
            out.x += (location.x - root.x) * m;
            out.y += (location.y - root.y) * m;
            out.z += (location.z - root.z) * m;
        }
        out.multLocal(1.0 / mass);
    }

    /** 由各段线动量求质心速度，避免装配成员变化和摆腿被解释为额外位移。 */
    Vector3f velocity(Vector3f result) {
        result.zero();
        for (var body : bodies) result.addLocal(body.getLinearVelocity(tmp).multLocal(body.getMass()));
        return mass > 0f ? result.divideLocal(mass) : result;
    }

    /** 给每个成员相同的速度增量（m/s），保留相对速度和自旋。 */
    void accelerate(float x, float y, float z) {
        if (x == 0f && y == 0f && z == 0f) return;
        for (var body : bodies) {
            body.activate();
            body.applyCentralImpulse(tmp.set(x, y, z).multLocal(body.getMass()));
        }
    }

    /** 沿已验证的静态地形同步平移（m），保留整机动量和各关节的相对位姿。 */
    void translateY(float deltaY) {
        for (var body : bodies) {
            body.setPhysicsLocation(body.getPhysicsLocation(tmp).addLocal(0f, deltaY, 0f));
            body.activate();
        }
    }
}
