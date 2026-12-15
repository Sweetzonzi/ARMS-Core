package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.PhysicsTickListener;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.collision.shapes.CylinderCollisionShape;
import com.jme3.bullet.collision.shapes.MultiSphere;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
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
    void targetPoseCanTraverseBothDirectionsAcrossAnOffsetMount() {
        var mountA = new Quaternion().fromAngles(0.2f, -0.4f, 0.3f).toRotationMatrix();
        var mountB = new Quaternion().fromAngles(-0.3f, 0.1f, 0.6f).toRotationMatrix();
        var joint = new New6Dof(controller, root, new Vector3f(1, 0, 0), new Vector3f(0, -1, 0),
                mountA, mountB, RotationOrder.YXZ);
        for (int axis = 0; axis < 6; axis++) {
            joint.set(MotorParam.LowerLimit, axis, 0.04f * axis);
            joint.set(MotorParam.UpperLimit, axis, 0.04f * axis);
        }
        var solver = new JointTargetPose();
        var start = new org.joml.Matrix4f().translation(2f, 3f, 4f).rotateZ(0.42f);
        var other = new org.joml.Matrix4f();
        var restored = new org.joml.Matrix4f();
        solver.compose(start, joint, true, other);
        solver.compose(other, joint, false, restored);
        assertFalse(start.equals(other, 1e-5f));
        assertTrue(start.equals(restored, 1e-5f));
    }

    @Test
    void supportShapesUseOnlySubPartPoseAndChildTransform() {
        var shape = new CompoundCollisionShape(2);
        shape.addChildShape(new MultiSphere(0.1f), new Vector3f(0f, -0.4f, 0.2f));
        shape.addChildShape(new BoxCollisionShape(new Vector3f(0.3f, 0.1f, 0.2f)),
                new Vector3f(0f, -0.5f, 0f), new Quaternion().fromAngles(0, 0, (float) Math.PI / 2).toRotationMatrix());
        var children = shape.listChildren();
        var heel = LocomotionAssembly.SupportShape.from(children[0], 0f);
        var box = LocomotionAssembly.SupportShape.from(children[1], 0f);
        var pose = new org.joml.Matrix4f().translation(0f, -0.5f, 0f);
        assertEquals(-1f, heel.lowestY(pose), 1e-5f);
        assertEquals(-1.3f, box.lowestY(pose), 1e-5f);
        pose.rotateX((float) Math.PI / 2);
        assertEquals(-0.8f, heel.lowestY(pose), 1e-5f);
        assertEquals(-0.7f, box.lowestY(pose), 1e-5f);
    }

    @Test
    void walkSupportReplacesOnlyVerticalAnimation() {
        var constraint = new MechaRootConstraint(controller, root, 0.3f);
        var pose = new Transform(new Vector3f(0.1f, -0.3f, 0.2f), new Quaternion());
        constraint.followControllerStep(pose, -0.2f);
        var target = constraint.anchor().getPhysicsLocation(null);
        assertEquals(-0.2f, target.y, 1e-5f);
        assertEquals(-0.1f, target.x, 1e-5f);
        assertEquals(-0.2f, target.z, 1e-5f);
        constraint.release();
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

    @Test
    void stepLiftChangesSpringCompressionWithoutInventingDampingVelocity() {
        space.setGravity(Vector3f.ZERO);
        var constraint = new MechaRootConstraint(controller, root, 0f);
        root.setPhysicsTransform(constraint.anchor().getTransform(null));
        space.addCollisionObject(root);
        constraint.enter(space);
        constraint.setPolicy(MechaRootConstraint.Policy.HORIZONTAL_FREE_Y_SPRING);
        // 与游戏相同，必须在 Bullet 内部的 Pre 回调里写速度。每次 update 前写会被差分覆盖。
        space.addTickListener(new PhysicsTickListener() {
            @Override public void prePhysicsTick(PhysicsSpace physicsSpace, float dt) { constraint.followControllerStep(); }
            @Override public void physicsTick(PhysicsSpace physicsSpace, float dt) {}
        });
        assertEquals(-0.981f, accelerationAtHeight(0f), 0.002f);
        assertEquals(19.019f, accelerationAtHeight(0.05f), 0.002f);
        assertEquals(19.019f, accelerationAtHeight(0.05f), 0.002f);
        assertEquals(29.019f, accelerationAtHeight(1f), 0.002f);
        controller.setLinearVelocity(new Vector3f(0f, 0.25f, 0f));
        assertEquals(7.019f, accelerationAtHeight(0f), 0.002f);
        controller.setLinearVelocity(Vector3f.ZERO);
        constraint.setPolicy(MechaRootConstraint.Policy.HORIZONTAL_FREE_Y_SPRING, 2f * root.getMass());
        assertEquals(-1.962f, accelerationAtHeight(0f), 0.002f);
        constraint.relock(Transform.IDENTITY);
        assertLimits((New6Dof) root.listJoints()[0], false);
        assertEquals(0f, accelerationAtHeight(0f), 0.002f);
        constraint.leave(space);
        constraint.release();
    }

    private float accelerationAtHeight(float height) {
        controller.setPhysicsLocation(new Vector3f(0f, height, 0f));
        root.setPhysicsLocation(Vector3f.ZERO);
        root.setLinearVelocity(Vector3f.ZERO);
        space.update(0.01f, 0, false, true, false, true);
        return root.getLinearVelocity(null).y / 0.01f;
    }

    @Test
    void springSupportsAHeavyAssemblyOnALightRoot() {
        space.setGravity(Vector3f.ZERO);
        root.setMass(16f);
        var rest = new PhysicsRigidBody(new BoxCollisionShape(0.1f), 57f);
        var constraint = new MechaRootConstraint(controller, root, 0f);
        root.setPhysicsTransform(constraint.anchor().getTransform(null));
        rest.setPhysicsTransform(root.getTransform(null));
        root.addToIgnoreList(rest);
        space.addCollisionObject(root);
        space.addCollisionObject(rest);
        constraint.enter(space);
        constraint.setPolicy(MechaRootConstraint.Policy.HORIZONTAL_FREE_Y_SPRING, 73f);
        var link = new New6Dof(root, rest, Vector3f.ZERO, Vector3f.ZERO,
                new Matrix3f(), new Matrix3f(), RotationOrder.YXZ);
        space.addJoint(link);
        space.addTickListener(new PhysicsTickListener() {
            @Override public void prePhysicsTick(PhysicsSpace physicsSpace, float dt) { constraint.followControllerStep(); }
            @Override public void physicsTick(PhysicsSpace physicsSpace, float dt) {}
        });
        space.update(0.01f, 0, false, true, false, true);
        float acceleration = (16f * root.getLinearVelocity(null).y + 57f * rest.getLinearVelocity(null).y) / 0.73f;
        assertEquals(-0.981f, acceleration, 0.002f);
        space.setGravity(new Vector3f(0f, -9.81f, 0f));
        for (int i = 0; i < 180; i++) space.update(0.01f, 0, false, true, false, true);
        assertEquals(-0.02698f, root.getPhysicsLocation(null).y, 0.002f);
        assertEquals(0f, root.getLinearVelocity(null).y, 0.002f);
        space.removeJoint(link);
        link.destroy();
        constraint.leave(space);
        constraint.release();
    }

    @Test
    void horizontalHandoffPreservesHeightAndAccountsForAnimationOnRelock() {
        controller.setPhysicsLocation(new Vector3f(1, 2, 3));
        controller.setLinearVelocity(new Vector3f(0, 4, 0));
        var constraint = new MechaRootConstraint(controller, root, 0f);
        constraint.setPolicy(MechaRootConstraint.Policy.HORIZONTAL_FREE_Y_SPRING);
        root.setPhysicsLocation(new Vector3f(8, 1, -3));
        root.setLinearVelocity(new Vector3f(2, -1, 5));
        constraint.followRootHorizontal();
        assertEquals(new Vector3f(8, 2, -3), controller.getPhysicsLocation(null));
        assertEquals(new Vector3f(2, 4, 5), controller.getLinearVelocity(null));
        var pose = new Transform(new Vector3f(0.5f, 0f, 0.25f), new Quaternion());
        constraint.relock(pose);
        constraint.followControllerStep(pose);
        assertEquals(new Vector3f(8, 2, -3), constraint.anchor().getPhysicsLocation(null));
        constraint.followRootHorizontal();
        assertEquals(new Vector3f(8.5f, 2, -2.75f), controller.getPhysicsLocation(null));
        constraint.release();
    }

    @Test
    void driveSkipsWalkForcesAndSharesDodgeImpulseOnce() {
        var character = new MechaCharacter(MechaControlAttr.DEFAULT, space);
        space.addCollisionObject(character);
        character.setMoveIntent(1f, 0f);
        character.requestDodgeImpulse(1f, 0f, 100f, 0.4f);
        character.prePhysicsTick(0.01f, root);
        assertEquals(100f / root.getMass(), root.getLinearVelocity(null).x, 1e-5f);
        assertEquals(100f / character.getMass(), character.getLinearVelocity(null).x, 1e-5f);
        assertEquals(Vector3f.ZERO, character.getLastAppliedForce());
        character.prePhysicsTick(0.01f, root);
        assertEquals(100f / root.getMass(), root.getLinearVelocity(null).x, 1e-5f);
        character.prePhysicsTick(0.01f);
        assertTrue(character.getLastAppliedForce().length() > 0f);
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
