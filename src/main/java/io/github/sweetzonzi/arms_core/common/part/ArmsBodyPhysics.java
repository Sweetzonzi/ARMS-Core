package io.github.sweetzonzi.arms_core.common.part;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.MechaRootConstraint;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame.Locomotion;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import jme3utilities.math.MyMath;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** 服务端身体的物理入世批次。运动学锚点叠加控制器位姿与运动参考根父链动画。 */
public final class ArmsBodyPhysics {
    private final List<PhysicsRigidBody> bodies;
    private final List<New6Dof> joints;
    private final MechaRootConstraint rootConstraint;

    /**
     * 以显式传入的运动参考根 C 布放整机。每件的布放根 B 按自身相对 C 的实际变换一起移动到
     * 目标位置，C 的目标位姿由控制器中心加本次求得的初始站高偏移得到。
     *
     * @param reference      运动参考根 C
     * @param parts          装配体全部成员
     * @param controller     控制器探针刚体，已定位到出生中心
     * @param initialOffsetY 根相对控制器中心的初始竖直偏移（m）
     * @param locomotion     根关节偏航伺服参数
     */
    public ArmsBodyPhysics(SubPart reference, Collection<AbstractPart<?>> parts, PhysicsRigidBody controller,
                           float initialOffsetY, Locomotion locomotion) {
        var root = Objects.requireNonNull(reference, "reference");
        var children = parts.stream().flatMap(part -> part.subParts.values().stream()).toList();
        bodies = children.stream().map(child -> child.body).toList();
        joints = children.stream().flatMap(child -> child.connectors.values().stream())
                .map(connector -> connector.joint).filter(Objects::nonNull).distinct().toList();

        // 公共变换 Δ = T_C_target · inverse(T_C)：先一次拍下各件相对 C 的位姿，再逐件移动，避免处理顺序影响结果。
        var target = MechaRootConstraint.bodyTarget(controller.getTransform(null), initialOffsetY);
        var fromReference = root.body.getTransform(null).invert();
        var relative = new Transform[parts.size()];
        int index = 0;
        for (var part : parts) {
            relative[index++] = MyMath.combine(part.rootSubPart.body.getTransform(null), fromReference, new Transform());
        }
        index = 0;
        for (var part : parts) {
            part.setTransform(MyMath.combine(relative[index++], target, new Transform()));
            part.applyGravity();
        }
        rootConstraint = new MechaRootConstraint(controller, root.body, locomotion);
    }

    public MechaRootConstraint rootConstraint() {
        return rootConstraint;
    }

    /** 在一个物理线程任务中先放刚体，再添加去重后的内部与外部关节。 */
    public void enter(PhysicsSpace space) {
        for (var body : bodies) {
            space.addCollisionObject(body);
        }
        joints.forEach(space::addJoint);
        rootConstraint.enter(space);
    }

    /** 传送时整体平移，避免约束跨远距离拉拽肢体。 */
    public void warp(Vector3f delta) {
        for (var body : bodies) {
            body.setPhysicsLocation(body.getPhysicsLocation(null).addLocal(delta));
            // 跨地点不带入旧的坠落速度，水平动量和转动保持不变。
            Vector3f velocity = body.getLinearVelocity(null);
            velocity.y = 0f;
            body.setLinearVelocity(velocity);
            body.activate();
        }
        rootConstraint.warp(delta);
    }

    /** 在物理线程移除已加入的对象，也可回滚只完成一部分的入世。 */
    public void leave(PhysicsSpace space) {
        rootConstraint.leave(space);
        for (var joint : joints) {
            if (joint.getPhysicsSpace() == space) space.removeJoint(joint);
        }
        for (var body : bodies) {
            if (body.isInWorld()) space.removeCollisionObject(body);
        }
    }

    /** 移除后解除刚体上的本地引用；维度关闭时物理空间已负责移除对象。 */
    public void release() {
        joints.forEach(New6Dof::destroy);
        rootConstraint.release();
    }
}
