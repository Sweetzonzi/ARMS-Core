package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CylinderCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MechaRootConstraintTest {
    /** 编译期验证持有者接口与 MM 子系统的属性访问器能共存。 */
    private abstract static class SubsystemHolder extends BasicSubsystem implements MechaControlHolder {
        SubsystemHolder(ISubsystemHost owner, BasicSubsystemDynamicAttr attr) {
            super(owner, "test", attr);
        }
    }

    private final PhysicsSpace space = new PhysicsSpace(new Vector3f(-100, -100, -100), new Vector3f(100, 100, 100));
    private final PhysicsRigidBody controller = new PhysicsRigidBody(new BoxCollisionShape(0.2f), 10f);
    private final PhysicsRigidBody root = new PhysicsRigidBody(new BoxCollisionShape(0.3f), 20f);

    @AfterEach
    void closeSpace() {
        space.destroy();
    }

    @Test
    void controllerUsesHolderDimensionsAndMass() {
        var attr = new MechaControlAttr(0.7f, 3.6f, 180f, 0.8f, -0.2f);
        var body = new MechaCharacter(attr, space);
        var shape = assertInstanceOf(CylinderCollisionShape.class, body.getCollisionShape());
        assertEquals(new Vector3f(0.7f, 1.8f, 0.7f), shape.getHalfExtents(null));
        assertEquals(180f, body.getMass());
        assertThrows(IllegalArgumentException.class, () -> new MechaControlAttr(0.4f, 0, 1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new MechaControlAttr(0.4f, 2, 1, Float.NaN, 0));
    }

    @Test
    void releaseOnlyRemovesOwnedObjects() {
        space.addCollisionObject(controller);
        space.addCollisionObject(root);
        var constraint = new MechaRootConstraint(controller, root, 0.5f);
        constraint.enter(space);
        assertEquals(3, space.countRigidBodies());
        assertEquals(1, space.countJoints());
        constraint.leave(space);
        constraint.release();
        assertTrue(space.contains(root));
        assertTrue(space.contains(controller));
        assertEquals(2, space.countRigidBodies());
        assertEquals(0, space.countJoints());
        assertEquals(0, root.countJoints());
        assertEquals(0, constraint.anchor().countJoints());
    }

    @Test
    void switchingPolicyOnlyReleasesHorizontalTranslation() {
        space.setGravity(Vector3f.ZERO);
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0f));
        space.addCollisionObject(root);
        var constraint = new MechaRootConstraint(controller, root, 0f);
        constraint.enter(space);
        var joint = (New6Dof) root.listJoints()[0];
        assertLimits(joint, false);
        constraint.setPolicy(MechaRootConstraint.Policy.HORIZONTAL_FREE);
        assertLimits(joint, true);
        root.setLinearVelocity(new Vector3f(2f, 3f, -4f));
        for (int i = 0; i < 10; i++) {
            constraint.followControllerStep();
            space.update(0.01f, 0, 0);
        }
        var position = root.getPhysicsLocation(null);
        assertEquals(0.2f, position.x, 1e-4f);
        assertEquals(0f, position.y, 1e-4f);
        assertEquals(-0.4f, position.z, 1e-4f);
        controller.setPhysicsLocation(position);
        constraint.setPolicy(MechaRootConstraint.Policy.LOCKED);
        assertLimits(joint, false);
        constraint.followControllerStep();
        space.update(0.01f, 0, 0);
        assertEquals(0f, root.getLinearVelocity(null).length(), 1e-4f);
        constraint.leave(space);
        constraint.release();
    }

    @Test
    void localAnimationFollowsHeadingWithoutMovingControllerOrAccumulating() {
        controller.setPhysicsLocation(new Vector3f(3, 4, 5));
        controller.setPhysicsRotation(new Quaternion().fromAngles(0f, (float) Math.PI / 2, 0f));
        var constraint = new MechaRootConstraint(controller, root, 0.5f);
        var base = constraint.anchor().getTransform(null);
        root.setPhysicsTransform(base);
        var pose = new Transform(new Vector3f(0.2f, -0.3f, 0.4f), new Quaternion().fromAngles(-0.6f, 0.1f, 0.2f));
        for (int i = 0; i < 10; i++) constraint.followControllerStep(pose);
        var anchor = constraint.anchor().getTransform(null);
        assertEquals(0f, anchor.getTranslation().distance(new Vector3f(2.6f, 4.2f, 5.2f)), 1e-5f);
        assertRotation(base.getRotation().mult(pose.getRotation()), anchor.getRotation());
        assertEquals(new Vector3f(3, 4, 5), controller.getPhysicsLocation(null));
        var velocity = constraint.anchorAngularVelocity(null);
        assertTrue(velocity.z < -10f && velocity.length() <= 40f);
        constraint.followControllerStep();
        assertEquals(base.getTranslation(), constraint.anchor().getPhysicsLocation(null));
        assertRotation(base.getRotation(), constraint.anchor().getPhysicsRotation(null));
        constraint.release();
    }

    @Test
    void lockedRootConvergesToAnimatedPoseAndReturnsToRestUnderGravity() {
        var constraint = new MechaRootConstraint(controller, root, 0.1f);
        var base = constraint.anchor().getTransform(null);
        root.setPhysicsTransform(base);
        space.addCollisionObject(root);
        constraint.enter(space);
        var pose = new Transform(new Vector3f(0.07f, -0.08f, 0.03f), new Quaternion().fromAngles(-0.56f, -0.15f, -0.08f));
        for (var target : new Transform[]{pose, Transform.IDENTITY}) {
            for (int i = 0; i < 80; i++) {
                constraint.followControllerStep(target);
                space.update(0.01f, 0, 0);
            }
            assertEquals(0f, root.getPhysicsLocation(null).distance(constraint.anchor().getPhysicsLocation(null)), 1e-4f);
            assertRotation(base.getRotation().mult(target.getRotation()), root.getPhysicsRotation(null));
        }
        constraint.leave(space);
        constraint.release();
    }

    @Test
    void tiltedBodySlidesAlongWorldHorizontalPlane() {
        space.setGravity(Vector3f.ZERO);
        controller.setPhysicsRotation(new Quaternion().fromAngles(0f, 0.7f, 0f));
        var constraint = new MechaRootConstraint(controller, root, 0f);
        var base = constraint.anchor().getTransform(null);
        root.setPhysicsTransform(base);
        space.addCollisionObject(root);
        constraint.enter(space);
        constraint.setPolicy(MechaRootConstraint.Policy.HORIZONTAL_FREE);
        var pose = new Transform(new Vector3f(3f, -0.2f, -2f), new Quaternion().fromAngles(-0.6f, 0.2f, 0.1f));
        root.setLinearVelocity(new Vector3f(2f, 0f, -4f));
        for (int i = 0; i < 80; i++) {
            constraint.followControllerStep(pose);
            space.update(0.01f, 0, 0);
        }
        assertEquals(0f, root.getPhysicsLocation(null).distance(new Vector3f(1.6f, -0.2f, -3.2f)), 1e-4f);
        assertRotation(base.getRotation().mult(pose.getRotation()), root.getPhysicsRotation(null));
        constraint.setPolicy(MechaRootConstraint.Policy.LOCKED);
        assertLimits((New6Dof) root.listJoints()[0], false);
        constraint.leave(space);
        constraint.release();
    }

    private static void assertRotation(Quaternion expected, Quaternion actual) {
        var difference = expected.inverse().mult(actual);
        assertEquals(1f, Math.abs(difference.getW()), 1e-6f, () -> expected + " vs " + actual);
    }

    private static void assertLimits(New6Dof joint, boolean horizontalFree) {
        for (int axis = 0; axis < 6; axis++) {
            float lower = joint.get(MotorParam.LowerLimit, axis);
            float upper = joint.get(MotorParam.UpperLimit, axis);
            if (horizontalFree && (axis == 0 || axis == 2)) assertTrue(lower > upper);
            else {
                assertEquals(0f, lower, 1e-6f);
                assertEquals(0f, upper, 1e-6f);
            }
        }
    }

    @Test
    void anchorPreservesFacingHeightCompensationAndWarp() {
        controller.setPhysicsLocation(new Vector3f(3, 4, 5));
        controller.setLinearVelocity(new Vector3f(1, 2, 3));
        var constraint = new MechaRootConstraint(controller, root, -0.5f);
        var anchor = constraint.anchor();
        assertEquals(new Vector3f(3, 3.5f, 5), anchor.getPhysicsLocation(null));
        assertEquals(-1f, anchor.getPhysicsRotationMatrix(null).get(2, 2), 1e-6f);
        root.setPhysicsTransform(anchor.getTransform(null));
        root.setPhysicsLocation(new Vector3f(-20, 3.4f, 5));
        constraint.followControllerStep();
        assertEquals(6f, constraint.anchorLinearVelocity(null).subtractLocal(1, 2, 3).length(), 1e-5f);
        constraint.setPolicy(MechaRootConstraint.Policy.HORIZONTAL_FREE);
        constraint.followControllerStep();
        assertEquals(4.5f, constraint.anchorLinearVelocity(null).y, 1e-5f);
        assertEquals(1f, constraint.anchorLinearVelocity(null).x, 1e-5f);
        constraint.warp(new Vector3f(10, 2, -1));
        assertEquals(new Vector3f(13, 5.5f, 4), anchor.getPhysicsLocation(null));
        assertEquals(controller.getLinearVelocity(null), constraint.anchorLinearVelocity(null));
        assertEquals(new Vector3f(-20, 3.4f, 5), root.getPhysicsLocation(null));
        constraint.leave(space);
        constraint.release();
    }
}
