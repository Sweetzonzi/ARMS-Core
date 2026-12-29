package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.PhysicsTickListener;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;

import java.util.List;

/** 用单个动态躯干代替装配体，复用正式的扫掠、根关节和求解后采样顺序。 */
class VirtualCharacterRig extends MechaCharacter {
    static final LocomotionAttr.PushOff LEG = new LocomotionAttr.PushOff(420f, 182.5f, 0f, 250f);
    final PhysicsSpace space;
    final AssemblyMotion motion = new AssemblyMotion();
    final PhysicsRigidBody root;
    MechaRootConstraint joint;
    boolean driving;
    ControllerState state = ControllerState.ACTIVE;
    float offset;

    VirtualCharacterRig(CollisionShape shape, PhysicsSpace space) {
        super(shape, space);
        this.space = space;
        root = newRoot();
    }

    VirtualCharacterRig(MechaControlAttr attr, PhysicsSpace space) {
        super(attr, space);
        this.space = space;
        root = newRoot();
    }

    private PhysicsRigidBody newRoot() {
        pushOff.add(LEG);
        pushOff.add(LEG);
        setDriveInput(List.of(LocomotionAttr.DEFAULT_LEG, LocomotionAttr.DEFAULT_LEG), new double[]{0, 1, 0});
        return new PhysicsRigidBody(new BoxCollisionShape(0.1f), getMass());
    }

    /** 只让真实躯干和无接触锚点入世，探针仅提供初始位置。 */
    void enter() {
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(getTransform(null), 0f));
        space.addCollisionObject(root);
        motion.add(root);
        joint = new MechaRootConstraint(this, root);
        joint.enter(space);
        space.addTickListener(new PhysicsTickListener() {
            @Override public void prePhysicsTick(PhysicsSpace space, float dt) {}
            @Override public void physicsTick(PhysicsSpace space, float dt) { sampleBody(motion, root); }
        });
    }

    /** 模拟宿主传送，清除上一段运动的竖直速度。 */
    @Override public void warp(Vector3f location) {
        var delta = location.subtract(getPhysicsLocation(null));
        joint.warp(delta);
        root.setPhysicsLocation(root.getPhysicsLocation(null).addLocal(delta));
        var v = root.getLinearVelocity(null);
        v.y = 0f;
        root.setLinearVelocity(v);
        super.warp(location);
    }

    void prePhysicsTick(float dt) {
        prePhysicsTick(dt, motion, root, joint, Transform.IDENTITY, offset, true, true, null,
                driving ? LocomotionMode.DRIVE : LocomotionMode.WALK, state);
    }
}
