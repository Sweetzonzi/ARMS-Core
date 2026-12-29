package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.MultiSphere;
import com.jme3.math.Quaternion;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.ControllerState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 隔离轮胎摩擦和动画，测量水平冲量在根和其余质量之间的分配，以及根关节的竖直支撑。 */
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
    void convexSweepUsesWorldPositionRotationAndPhysicalDropLimit() {
        var floor = new PhysicsRigidBody(new BoxCollisionShape(.5f), 0f);
        floor.setCollisionGroup(CollisionGroups.TERRAIN);
        floor.setPhysicsLocation(new Vector3f(2f, -.5f, 0f));
        space.addCollisionObject(floor);
        var owner = new MechaCharacter(MechaControlAttr.DEFAULT, space);
        var motion = new AssemblyMotion();
        var probe = new GroundProbe(MechaControlAttr.DEFAULT);
        var sphere = new MultiSphere(.1f);
        var hits = probe.queryShape(space, owner, motion, sphere, new Vector3f(2f, .12f, 0f),
                Quaternion.IDENTITY, .02f, .06f, .05f, .1f, null);
        assertEquals(1, hits.size());
        assertEquals(.02f, hits.getFirst().gap(), .003f);
        var box = new BoxCollisionShape(new Vector3f(.3f, .05f, .1f));
        var rotation = new Quaternion(0f, 0f, .70710677f, .70710677f);
        hits = probe.queryShape(space, owner, motion, box, new Vector3f(2f, .32f, 0f),
                rotation, .02f, .06f, .05f, .1f, null);
        assertEquals(1, hits.size());
        assertEquals(0f, hits.getFirst().surfaceY(), .003f);
        assertTrue(probe.queryShape(space, owner, motion, box, new Vector3f(2f, .48f, 0f),
                rotation, .18f, .06f, .05f, .1f, null).isEmpty(), "扫程补足不能放宽接地窗口");
        assertTrue(probe.queryShape(space, owner, motion, sphere, new Vector3f(3f, .12f, 0f),
                Quaternion.IDENTITY, .02f, .06f, .05f, .1f, null).isEmpty(), "驶出台面必须失去支撑");
    }

    @Test
    void equalImpulseAtRest() {
        space.setGravity(Vector3f.ZERO);
        var controller = new MechaCharacter(MechaControlAttr.DEFAULT, space);
        controller.setPhysicsLocation(new Vector3f(0f, MechaControlAttr.DEFAULT.height() * .5f, 0f));
        var floor = new PhysicsRigidBody(new BoxCollisionShape(5f, .5f, 5f), 0f);
        floor.setCollisionGroup(CollisionGroups.TERRAIN);
        floor.setPhysicsLocation(new Vector3f(0f, -.5f, 0f));
        space.addCollisionObject(floor);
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
        var motion = new AssemblyMotion();
        motion.add(root);
        motion.add(rest);
        controller.pushOff.add(VirtualCharacterRig.LEG);
        controller.pushOff.add(VirtualCharacterRig.LEG);
        float impulse = 2 * VirtualCharacterRig.LEG.horizontalImpulse();
        controller.prePhysicsTick(DT, motion, root, constraint, com.jme3.math.Transform.IDENTITY,
                0f, true, true, null, io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode.DRIVE,
                ControllerState.ACTIVE);
        assertTrue(controller.isSupported());
        controller.requestDodgeImpulse(new WorldDirection(1f, 0f));
        controller.prePhysicsTick(DT, motion, root, constraint, com.jme3.math.Transform.IDENTITY,
                0f, true, true, null, io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode.DRIVE,
                ControllerState.ACTIVE);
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
    void driveHoldsHeightWithoutWheelContacts() {
        var floor = new PhysicsRigidBody(new BoxCollisionShape(5f, .5f, 5f), 0f);
        floor.setCollisionGroup(CollisionGroups.TERRAIN);
        floor.setPhysicsLocation(new Vector3f(0f, -.5f, 0f));
        space.addCollisionObject(floor);
        var rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        float height = MechaControlAttr.DEFAULT.height() * .5f;
        rig.setPhysicsLocation(new Vector3f(0f, height, 0f));
        rig.driving = true;
        rig.enter();
        for (int i = 0; i < 200; ++i) {
            rig.prePhysicsTick(DT);
            space.update(DT, 0, 0);
            assertTrue(rig.joint.isSupporting());
            assertEquals(height, rig.root.getPhysicsLocation(null).y, .002f);
        }
    }
}
