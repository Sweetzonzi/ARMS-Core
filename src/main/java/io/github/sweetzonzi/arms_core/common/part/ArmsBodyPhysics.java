package io.github.sweetzonzi.arms_core.common.part;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.MechaRootConstraint;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import jme3utilities.math.MyMath;

import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** 服务端身体的物理入世批次。运动学锚点叠加控制器位姿与核心父链动画。 */
public final class ArmsBodyPhysics {
    private final PhysicsRigidBody controller;
    private final List<PhysicsRigidBody> bodies;
    private final List<New6Dof> joints;
    private final SubPart root;
    private final RootBonePose rootPose = new RootBonePose();
    private final MechaRootConstraint rootConstraint;

    public ArmsBodyPhysics(BodyPart core, Collection<AbstractPart<?>> parts, PhysicsRigidBody controller,
                           float coreHeightOffset) {
        this.controller = controller;
        root = core.rootSubPart;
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
        rootConstraint = new MechaRootConstraint(controller, root.body, coreHeightOffset);
    }

    public MechaRootConstraint rootConstraint() {
        return rootConstraint;
    }

    /** 与内部关节驱动共用本子步混合完成的姿态。 */
    public void followControllerStep() {
        rootConstraint.followControllerStep(rootPose.sample(root));
    }

    /** 在一个物理线程任务中先放刚体，再添加去重后的内部与外部关节。 */
    public void enter(PhysicsSpace space) {
        for (var body : bodies) {
            // MM 子刚体能碰撞 PAWN；同一机体必须显式跳过这对接触。
            body.addToIgnoreList(controller);
            space.addCollisionObject(body);
        }
        joints.forEach(space::addJoint);
        rootConstraint.enter(space);
    }

    /** 传送时整体平移，避免约束跨远距离拉拽肢体。 */
    public void warp(Vector3f delta) {
        for (var body : bodies) {
            body.setPhysicsLocation(body.getPhysicsLocation(null).addLocal(delta));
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
        bodies.forEach(body -> body.removeFromIgnoreList(controller));
        joints.forEach(New6Dof::destroy);
        rootConstraint.release();
    }
}
