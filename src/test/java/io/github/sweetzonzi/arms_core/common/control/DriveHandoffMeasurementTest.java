package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 隔离轮胎摩擦和动画，测量水平冲量在根和其余质量之间的分配，以及根关节的竖直弹性。 */
@Tag("measurement")
class DriveHandoffMeasurementTest {
    private static final float DT = 0.01f;
    private static final float MASS = 73f;
    private static final float ROOT = 16f;
    private final PhysicsSpace space = new PhysicsSpace(new Vector3f(-100, -100, -100), new Vector3f(100, 100, 100));

    @AfterEach
    void close() {
        space.destroy();
    }

    private PhysicsRigidBody body(float mass) {
        var body = new PhysicsRigidBody(new BoxCollisionShape(0.1f), mass);
        body.setCollideWithGroups(0);
        space.addCollisionObject(body);
        return body;
    }

    @Test
    void equalImpulseAtRest() {
        space.setGravity(Vector3f.ZERO);
        var controller = new MechaCharacter(MechaControlAttr.DEFAULT, space);
        space.addCollisionObject(controller);
        var root = body(ROOT);
        var rest = body(MASS - ROOT);
        var constraint = new MechaRootConstraint(controller, root, 0f);
        root.setPhysicsTransform(constraint.anchor().getTransform(null));
        rest.setPhysicsTransform(root.getTransform(null));
        constraint.enter(space);
        constraint.setPolicy(MechaRootConstraint.Policy.HORIZONTAL_FREE);
        var link = new New6Dof(root, rest, Vector3f.ZERO, Vector3f.ZERO,
                new Matrix3f(), new Matrix3f(), RotationOrder.YXZ);
        for (int axis = 0; axis < 6; axis++) {
            link.set(MotorParam.LowerLimit, axis, 0f);
            link.set(MotorParam.UpperLimit, axis, 0f);
        }
        space.addJoint(link);
        float impulse = MechaControl.DODGE_IMPULSE;
        controller.requestDodgeImpulse(1f, 0f, impulse, 0.4f);
        controller.prePhysicsTick(DT);
        root.applyCentralImpulse(new Vector3f(impulse, 0f, 0f));
        float before = root.getLinearVelocity(null).x;
        constraint.followControllerStep();
        space.update(DT, 0, 0);
        float after = root.getLinearVelocity(null).x;
        float other = rest.getLinearVelocity(null).x;
        float control = controller.getLinearVelocity(null).x;
        System.out.printf("Dodge: controller=%.4f root(before)=%.4f root(after)=%.4f rest=%.4f%n", control, before, after, other);
        assertEquals(impulse / ROOT, before, 0.001f);
        assertEquals(impulse / MASS, after, 0.01f);
        assertEquals(after, other, 0.01f);
        assertEquals(impulse / controller.getMass(), control, 0.01f);
        constraint.leave(space);
        constraint.release();
        space.removeJoint(link);
        link.destroy();
    }

    @Test
    void springPreloadAndLift() {
        space.setGravity(Vector3f.ZERO);
        var root = body(MASS);
        var anchor = new PhysicsRigidBody(new BoxCollisionShape(0.01f), 0f);
        anchor.setKinematic(true);
        anchor.setCollideWithGroups(0);
        space.addCollisionObject(anchor);
        var joint = new New6Dof(anchor, root, Vector3f.ZERO, Vector3f.ZERO,
                new Matrix3f(), new Matrix3f(), RotationOrder.YXZ);
        space.addJoint(joint);
        float omega = 20f;
        float preload = 0.1f * 9.81f / (omega * omega);
        joint.set(MotorParam.LowerLimit, 1, 1f);
        joint.set(MotorParam.UpperLimit, 1, -1f);
        joint.setStiffness(1, MASS * omega * omega, true);
        joint.setDamping(1, 2f * 0.8f * MASS * omega, true);
        joint.setEquilibriumPoint(1, -preload);
        joint.enableSpring(1, true);
        space.update(DT, 0, 0);
        float down = root.getLinearVelocity(null).y / DT;
        root.setPhysicsLocation(Vector3f.ZERO);
        root.setLinearVelocity(Vector3f.ZERO);
        // 同样的目标高度阶跃，分别改变运动学刚体位置和弹簧平衡点。
        anchor.setPhysicsLocation(new Vector3f(0, 0.05f, 0));
        anchor.setLinearVelocity(Vector3f.ZERO);
        space.update(DT, 0, 0);
        float anchorLift = root.getLinearVelocity(null).y / DT;
        root.setPhysicsLocation(Vector3f.ZERO);
        root.setLinearVelocity(Vector3f.ZERO);
        // 锚点保持在 5 cm，平衡点相对它先下调 5 cm，再抬升到同一个世界高度。
        joint.setEquilibriumPoint(1, -0.05f - preload);
        space.update(DT, 0, 0);
        root.setPhysicsLocation(Vector3f.ZERO);
        root.setLinearVelocity(Vector3f.ZERO);
        joint.setEquilibriumPoint(1, -preload);
        anchor.setLinearVelocity(Vector3f.ZERO);
        space.update(DT, 0, 0);
        float up = root.getLinearVelocity(null).y / DT;
        space.setGravity(new Vector3f(0, -9.81f, 0));
        for (int i = 0; i < 150; i++) space.update(DT, 0, 0);
        float sag = 0.05f - root.getPhysicsLocation(null).y;
        System.out.printf("Spring: preload=%.4f anchor=%.4f equilibrium=%.4f sag=%.5f%n", down, anchorLift, up, sag);
        assertEquals(-0.981f, down, 0.01f);
        assertEquals(omega * omega * (0.05f - preload), up, 0.01f);
        assertEquals(preload + 9.81f / (omega * omega), sag, 0.002f);
        space.removeJoint(joint);
        joint.destroy();
    }
}
