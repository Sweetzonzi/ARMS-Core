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
        var root = body(ROOT);
        var rest = body(MASS - ROOT);
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0f));
        var constraint = new MechaRootConstraint(controller, root);
        rest.setPhysicsTransform(root.getTransform(null));
        constraint.enter(space);
        var link = new New6Dof(root, rest, Vector3f.ZERO, Vector3f.ZERO,
                new Matrix3f(), new Matrix3f(), RotationOrder.YXZ);
        for (int axis = 0; axis < 6; axis++) {
            link.set(MotorParam.LowerLimit, axis, 0f);
            link.set(MotorParam.UpperLimit, axis, 0f);
        }
        space.addJoint(link);
        float impulse = MechaControl.DODGE_IMPULSE;
        controller.requestDodgeImpulse(1f, 0f, impulse, 0.4f);
        var motion = new AssemblyMotion();
        motion.add(root);
        motion.add(rest);
        controller.prePhysicsTick(DT, motion, root, constraint, com.jme3.math.Transform.IDENTITY,
                0f, true, true, true, null, io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode.DRIVE);
        float before = root.getLinearVelocity(null).x;
        space.update(DT, 0, 0);
        controller.sampleBody(motion, root);
        float after = root.getLinearVelocity(null).x;
        float other = rest.getLinearVelocity(null).x;
        float control = controller.getLinearVelocity(null).x;
        System.out.printf("Dodge: controller=%.4f root(before)=%.4f root(after)=%.4f rest=%.4f%n", control, before, after, other);
        assertEquals(impulse / MASS, before, 0.001f);
        assertEquals(impulse / MASS, after, 0.01f);
        assertEquals(after, other, 0.01f);
        assertEquals(impulse / MASS, control, 0.01f);
        constraint.leave(space);
        constraint.release();
        space.removeJoint(link);
        link.destroy();
    }

    @Test
    void springPreloadAndLift() {
        float g = 9.81f;
        assertEquals(0f, MechaCharacter.hipForce(MASS, 0f, 0f, g));
        assertEquals(MASS * 0.5f * g, MechaCharacter.hipForce(MASS, 1f, 0f, g), 1e-4f);
        assertEquals(-MASS * 0.25f * g, MechaCharacter.hipForce(MASS, -1f, -5f, g), 1e-4f);
        assertEquals(0f, MechaCharacter.hipForce(MASS, 0.25f, -1f, g));
    }
}
