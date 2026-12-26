package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;

/**
 * 单个子树的重力补偿。物理线程先在各自质心处取反向重力，再从叶到根归并。
 * force（N）和 torque（N·m）使用世界轴，归并时力矩参考点为当前节点的刚体质心。
 */
final class GravityLoad {
    final Vec3d center = new Vec3d();
    final Vector3f weight = new Vector3f();
    final Vector3f force = new Vector3f();
    final Vector3f torque = new Vector3f();
    private final Vector3f arm = new Vector3f();

    void reset() {
        force.set(weight).negateLocal();
        torque.zero();
    }

    /** 子树力矩移至本节点质心，附加力矩为（子质心 − 本质心）× 子树补偿合力。 */
    void include(GravityLoad child) {
        force.addLocal(child.force);
        offset(child.center, center);
        torque.addLocal(child.torque).addLocal(arm.cross(child.force, arm));
    }

    /**
     * 归并给上游后，将本节点的结果换到 B 端枢轴。若下游是 A 端，则请求 B 端的反作用。
     * 滑轨伸出时两端枢轴可以分离，换算仍使用 B 端实际作用点。
     */
    void atPivotB(Vec3d centerB, Vector3f pivotOffsetB, boolean fromA) {
        offset(center, centerB).subtractLocal(pivotOffsetB);
        torque.addLocal(arm.cross(force, arm));
        if (!fromA) {
            force.negateLocal();
            torque.negateLocal();
        }
    }

    /** 世界坐标先做双精度差，再与米级力臂相加。 */
    private Vector3f offset(Vec3d a, Vec3d b) {
        return arm.set((float) (a.x - b.x), (float) (a.y - b.y), (float) (a.z - b.z));
    }
}
