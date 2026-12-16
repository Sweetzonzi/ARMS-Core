package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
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
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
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
    void steeringServoTracksControllerYawWhileAnchorStaysFixed() {
        controller.setPhysicsRotation(new Quaternion().fromAngles(0f, 0.3f, 0f));
        var locomotion = new ArmsFrame.Locomotion(
                new ArmsFrame.Mode(42f, 90f), new ArmsFrame.Mode(84f, 180f));
        var constraint = new MechaRootConstraint(controller, root, 0f, locomotion);
        var fixedAnchorRotation = constraint.anchor().getPhysicsRotation(null);
        constraint.followControllerStep(Transform.IDENTITY, Float.NaN, 0f);

        var joint = assertInstanceOf(New6Dof.class, root.listJoints()[0]);
        var yawMotor = joint.getRotationMotor(1);
        assertTrue(yawMotor.isMotorEnabled());
        assertTrue(yawMotor.isServoEnabled());
        assertEquals((float) Math.PI / 2f, yawMotor.get(MotorParam.TargetVelocity), 1e-6f);
        assertEquals(42f, yawMotor.get(MotorParam.MaxMotorForce));
        assertEquals(-0.3f, joint.get(MotorParam.ServoTarget, 4), 1e-5f);
        constraint.followControllerStep(Transform.IDENTITY, Float.NaN, 0f, LocomotionMode.DRIVE);
        assertEquals((float) Math.PI, yawMotor.get(MotorParam.TargetVelocity), 1e-6f);
        assertEquals(84f, yawMotor.get(MotorParam.MaxMotorForce));
        constraint.followControllerStep(Transform.IDENTITY, Float.NaN, 0f, LocomotionMode.WALK);
        assertEquals((float) Math.PI / 2f, yawMotor.get(MotorParam.TargetVelocity), 1e-6f);
        assertEquals(42f, yawMotor.get(MotorParam.MaxMotorForce));
        assertRotation(fixedAnchorRotation, constraint.anchor().getPhysicsRotation(null));
        constraint.release();
    }


    @Test
    void unilateralFloorLetsImpactsLiftAndTranslateTheRoot() {
        space.setGravity(Vector3f.ZERO);
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0f));
        space.addCollisionObject(root);
        var constraint = new MechaRootConstraint(controller, root, 0f);
        constraint.enter(space);
        var pose = new Transform(new Vector3f(), new Quaternion().fromAngles(-0.4f, 0f, 0.3f));
        root.setLinearVelocity(new Vector3f(2f, 3f, -4f));
        for (int i = 0; i < 10; i++) {
            constraint.followControllerStep(pose, 0f, 0f);
            space.update(0.01f, 0, 0);
        }
        assertEquals(0f, root.getPhysicsLocation(null).distance(new Vector3f(0.2f, 0.3f, -0.4f)), 1e-4f);
        assertTrue(constraint.isSupporting());
        constraint.followControllerStep(pose, Float.NaN, 0f);
        assertFalse(constraint.isSupporting());
        constraint.leave(space);
        constraint.release();
    }

    @Test
    void warpMovesOnlyAnchorAndDropsStaleSupport() {
        var constraint = new MechaRootConstraint(controller, root, 0f);
        constraint.followControllerStep(Transform.IDENTITY, 3f, 2f);
        assertEquals(2f, constraint.anchorLinearVelocity(null).y);
        constraint.warp(new Vector3f(10, 2, -1));
        assertFalse(constraint.isSupporting());
        assertEquals(new Vector3f(10, 5, -1), constraint.anchor().getPhysicsLocation(null));
        assertEquals(Vector3f.ZERO, constraint.anchorLinearVelocity(null));
        assertEquals(Vector3f.ZERO, root.getPhysicsLocation(null));
        constraint.release();
    }

    @Test
    void supportedRootConvergesToAnimatedPoseAndReturnsToRestUnderGravity() {
        var constraint = new MechaRootConstraint(controller, root, 0.1f);
        var base = constraint.anchor().getTransform(null);
        root.setPhysicsTransform(base);
        space.addCollisionObject(root);
        constraint.enter(space);
        var pose = new Transform(new Vector3f(0.07f, -0.08f, 0.03f), new Quaternion().fromAngles(-0.56f, -0.15f, -0.08f));
        for (var target : new Transform[]{pose, Transform.IDENTITY}) {
            for (int i = 0; i < 500; i++) {
                constraint.followControllerStep(target, 0.1f, 0f);
                space.update(0.01f, 0, 0);
            }
            assertEquals(0f, root.getPhysicsLocation(null).distance(constraint.anchor().getPhysicsLocation(null)), 1e-4f);
            var expected = new Quaternion(base.getRotation()).multLocal(target.getRotation());
            assertRotation(expected, root.getPhysicsRotation(null));
        }
        constraint.leave(space);
        constraint.release();
    }

    private static void assertRotation(Quaternion expected, Quaternion actual) {
        var difference = expected.inverse().mult(actual);
        assertEquals(1f, Math.abs(difference.getW()), 5e-4f, () -> expected + " vs " + actual);
    }
}
