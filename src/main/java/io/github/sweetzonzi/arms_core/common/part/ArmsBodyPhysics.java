package io.github.sweetzonzi.arms_core.common.part;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.MechaRootConstraint;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame.Locomotion;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import jme3utilities.math.MyMath;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** 服务端身体的物理入世批次。运动学锚点叠加控制器位姿与核心父链动画。 */
public final class ArmsBodyPhysics {
    private final List<PhysicsRigidBody> bodies;
    private final List<New6Dof> joints;
    private final MechaRootConstraint rootConstraint;

    public ArmsBodyPhysics(BodyPart core, Collection<AbstractPart<?>> parts, PhysicsRigidBody controller,
                           float coreHeightOffset, Locomotion locomotion) {
        var root = core.rootSubPart;
        var children = parts.stream().flatMap(part -> part.subParts.values().stream()).toList();
        bodies = children.stream().map(child -> child.body).toList();
        joints = children.stream().flatMap(child -> child.connectors.values().stream())
                .map(connector -> connector.joint).filter(Objects::nonNull).distinct().toList();

        // 以核心根对齐出生位姿，保留身体各关节当前的相对姿态。
        var target = MechaRootConstraint.bodyTarget(controller.getTransform(null), coreHeightOffset);
        var fromRoot = root.body.getTransform(null).invert();
        for (var part : parts) {
            var relative = MyMath.combine(part.rootSubPart.body.getTransform(null), fromRoot, new Transform());
            part.setTransform(MyMath.combine(relative, target, new Transform()));
            part.applyGravity();
        }
        rootConstraint = new MechaRootConstraint(controller, root.body, coreHeightOffset, locomotion);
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
