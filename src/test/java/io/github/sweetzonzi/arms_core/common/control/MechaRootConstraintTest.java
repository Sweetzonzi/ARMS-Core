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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MechaRootConstraintTest {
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
        solver.compose(start, joint, null, true, other);
        solver.compose(other, joint, null, false, restored);
        assertFalse(start.equals(other, 1e-5f));
        assertTrue(start.equals(restored, 1e-5f));
        joint.setRotationOrder(RotationOrder.XYZ);
        var updated = new org.joml.Matrix4f();
        solver.compose(start, joint, null, true, updated);
        assertFalse(other.equals(updated, 1e-5f), "驱动切换轴序后必须重新绑定安装帧");
        solver.compose(updated, joint, null, false, restored);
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
        var attr = new MechaControlAttr(0.7f, 3.6f, 180f, 0.8f, 0.8f, MechaControlAttr.DEFAULT.locomotion());
        var body = new MechaCharacter(attr, space);
        var shape = assertInstanceOf(CylinderCollisionShape.class, body.getCollisionShape());
        assertEquals(new Vector3f(0.7f, 1.8f, 0.7f), shape.getHalfExtents(null));
        assertEquals(180f, body.getMass());
        assertThrows(IllegalArgumentException.class, () ->
                new MechaControlAttr(0.4f, 0, 1, 0, 0, MechaControlAttr.DEFAULT.locomotion()));
        assertThrows(IllegalArgumentException.class, () ->
                new MechaControlAttr(0.4f, 2, 1, Float.NaN, Float.NaN, MechaControlAttr.DEFAULT.locomotion()));
    }

    @Test
    void releaseOnlyRemovesOwnedObjects() {
        space.addCollisionObject(controller);
        space.addCollisionObject(root);
        var constraint = new MechaRootConstraint(controller, root);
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
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0f));
        var locomotion = new ArmsFrame.Locomotion(
                new ArmsFrame.Mode(42f, (float) Math.toRadians(90f)),
                new ArmsFrame.Mode(84f, (float) Math.toRadians(180f)));
        var constraint = new MechaRootConstraint(controller, root, locomotion);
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
    void driveSteeringSpeedIsCappedByConfiguredLateralOverload() {
        var locomotion = new ArmsFrame.Locomotion(ArmsFrame.Mode.DEFAULT,
                new ArmsFrame.DriveMode(84f, (float) Math.toRadians(360f), 2f, 0.5f));
        var constraint = new MechaRootConstraint(controller, root, locomotion);
        constraint.followControllerStep(Transform.IDENTITY, Float.NaN, 0f, LocomotionMode.DRIVE, 10f);
        var joint = assertInstanceOf(New6Dof.class, root.listJoints()[0]);
        float expected = 2f * 9.80665f / 10f;
        assertEquals(expected, joint.getRotationMotor(1).get(MotorParam.TargetVelocity), 1e-5f);
        assertEquals(84f, joint.getRotationMotor(1).get(MotorParam.MaxMotorForce));
        constraint.release();
    }

    @Test
    void steeringServoDoesNotTurnAnimatedPitchIntoRootRoll() {
        space.setGravity(Vector3f.ZERO);
        var pose = new Transform(Vector3f.ZERO,
                new Quaternion().fromAngles((float) Math.toRadians(30f), 0f, 0f));
        root.setPhysicsRotation(new Quaternion(0f, 1f, 0f, 0f).mult(pose.getRotation()));
        space.addCollisionObject(root);
        var locomotion = new ArmsFrame.Locomotion(
                ArmsFrame.Mode.DEFAULT, new ArmsFrame.Mode(120f, (float) Math.toRadians(360f)));
        var constraint = new MechaRootConstraint(controller, root, locomotion);
        constraint.enter(space);

        float peakRoll = 0f;
        for (int tick = -50; tick < 200; tick++) {
            if (tick == 0) {
                controller.setPhysicsRotation(new Quaternion().fromAngles(
                        0f, (float) Math.toRadians(-90f), 0f));
            }
            constraint.followControllerStep(pose, Float.NaN, 0f, LocomotionMode.DRIVE);
            space.update(0.01f, 0);
            if (tick >= 0) {
                var rotation = root.getPhysicsRotationMatrix(new Matrix3f());
                float roll = (float) Math.toDegrees(Math.asin(
                        Math.min(1f, Math.abs(rotation.get(1, 0)))));
                peakRoll = Math.max(peakRoll, roll);
            }
        }

        assertTrue(peakRoll < 1f, "yaw steering introduced " + peakRoll + " degrees of root roll");
        constraint.leave(space);
        constraint.release();
    }


    @Test
    void unilateralFloorLetsImpactsLiftAndTranslateTheRoot() {
        space.setGravity(Vector3f.ZERO);
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0f));
        space.addCollisionObject(root);
        var constraint = new MechaRootConstraint(controller, root);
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
        var constraint = new MechaRootConstraint(controller, root);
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
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0.1f));
        var constraint = new MechaRootConstraint(controller, root);
        var base = constraint.anchor().getTransform(null);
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

    @Test
    void suspendFreesAllSixDegreesAndDisablesSteeringUntilResumed() {
        controller.setPhysicsRotation(new Quaternion().fromAngles(0f, 0.3f, 0f));
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0f));
        var constraint = new MechaRootConstraint(controller, root);
        constraint.followControllerStep(Transform.IDENTITY, 0f, 0f);
        var joint = assertInstanceOf(New6Dof.class, root.listJoints()[0]);
        var motor = joint.getRotationMotor(1);
        assertFalse(constraint.isSuspended());
        assertTrue(motor.isMotorEnabled() && motor.isServoEnabled());

        constraint.suspend();
        assertTrue(constraint.isSuspended());
        assertFalse(constraint.isSupporting());
        for (int axis = 0; axis < 6; axis++) {
            assertTrue(joint.get(MotorParam.LowerLimit, axis) > joint.get(MotorParam.UpperLimit, axis),
                    "axis " + axis + " should be free");
        }
        assertFalse(motor.isMotorEnabled());
        assertFalse(motor.isServoEnabled());
        assertEquals(0f, motor.get(MotorParam.MaxMotorForce));
        assertEquals(Vector3f.ZERO, constraint.anchorLinearVelocity(null));
        assertEquals(Vector3f.ZERO, constraint.anchorAngularVelocity(null));

        constraint.followControllerStep(Transform.IDENTITY, 0f, 0f, LocomotionMode.DRIVE);
        assertFalse(constraint.isSuspended());
        assertTrue(constraint.isSupporting());
        assertTrue(motor.isMotorEnabled() && motor.isServoEnabled());
        assertTrue(motor.get(MotorParam.MaxMotorForce) > 0f);
        assertTrue(joint.get(MotorParam.LowerLimit, 0) > joint.get(MotorParam.UpperLimit, 0));
        assertEquals(0f, joint.get(MotorParam.LowerLimit, 1));
        assertTrue(joint.get(MotorParam.UpperLimit, 1) > 0f);
        assertTrue(joint.get(MotorParam.LowerLimit, 4) > joint.get(MotorParam.UpperLimit, 4));
        constraint.release();
    }

    @Test
    void suspendedRootMovesAndTurnsFreelyWithoutAnchorResponse() {
        space.setGravity(Vector3f.ZERO);
        root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0f));
        space.addCollisionObject(root);
        var constraint = new MechaRootConstraint(controller, root);
        constraint.enter(space);
        controller.setPhysicsRotation(new Quaternion().fromAngles(0f, 1.2f, 0f));
        constraint.followControllerStep(Transform.IDENTITY, Float.NaN, 0f);
        constraint.suspend();
        root.setLinearVelocity(new Vector3f(1f, 0f, 0f));
        root.setAngularVelocity(new Vector3f(0f, 2f, 0f));
        root.activate();
        for (int i = 0; i < 10; i++) space.update(0.01f, 0);

        assertTrue(root.getPhysicsLocation(null).x > 0.09f, "free translation must keep moving the root");
        assertEquals(1f, root.getLinearVelocity(null).x, 0.01f);
        assertEquals(2f, root.getAngularVelocity(null).y, 0.05f,
                "disabled yaw servo and free rotation must leave angular velocity unchanged");
        constraint.leave(space);
        constraint.release();
    }

    private static void assertRotation(Quaternion expected, Quaternion actual) {
        var difference = expected.clone().inverse().mult(actual);
        assertEquals(1f, Math.abs(difference.getW()), 5e-4f, () -> expected + " vs " + actual);
    }

    /** 物理线程验证转向使用世界 Y 轴，单向喷口可出力，根电机保留完整基础力矩。 */
    @Test
    void oneSidedYawKeepsBaseSpeedAndFullServoTorque() {
        var mode = new ArmsFrame.Mode(40, 2);
        var constraint = new MechaRootConstraint(controller, root, new ArmsFrame.Locomotion(mode, mode));
        var pose = new Transform(Vector3f.ZERO, new Quaternion().fromAngles(.5f, 0, -.25f));
        var local = new Quaternion(0, 1, 0, 0).mult(pose.getRotation());
        root.setPhysicsRotation(local);
        var walk = LocomotionMode.WALK;
        assertEquals(0, constraint.yawDemand(pose, walk, 0, 1, .01f, 40, 0), .001);
        controller.setPhysicsRotation(new Quaternion().fromAngles(0, .8f, 0));
        assertEquals(40, constraint.yawDemand(pose, walk, 0, 1, .01f, 40, 0), .001);
        assertEquals(0, constraint.yawDemand(pose, walk, 0, 0, .01f, 40, 40));
        root.setAngularVelocity(new Vector3f(0, 2, 0));
        assertEquals(0, constraint.yawDemand(pose, walk, 0, 1, .01f, 40, 0), .001);
        root.setAngularVelocity(new Vector3f(0, 2.1f, 0));
        assertEquals(0, constraint.yawDemand(pose, walk, 0, 1, .01f, 40, 0), .001);
        assertEquals(-10, constraint.yawDemand(pose, walk, 0, 1, .01f, 0, 40), .001);
        constraint.followControllerStep(pose, Float.NaN, 0, walk, 0);
        var motor = assertInstanceOf(New6Dof.class, root.listJoints()[0]).getRotationMotor(1);
        assertEquals(40, motor.get(MotorParam.MaxMotorForce));
        assertEquals(2, motor.get(MotorParam.TargetVelocity));
        constraint.followControllerStep(pose, Float.NaN, 0, walk, 0);
        assertEquals(40, motor.get(MotorParam.MaxMotorForce));
        constraint.release();
    }

    /** 双向能力由弱侧限制。伺服只放行实际达到的同向角速度，并且只在本步生效。 */
    @Test
    void boostFollowsWeakerDirectionAndOnlyReleasesActualYaw() {
        var mode = new ArmsFrame.Mode(40, 2);
        var constraint = new MechaRootConstraint(controller, root, new ArmsFrame.Locomotion(mode, mode));
        var motor = assertInstanceOf(New6Dof.class, root.listJoints()[0]).getRotationMotor(1);
        var hover = LocomotionMode.HOVER;
        var pose = Transform.IDENTITY;
        root.setPhysicsRotation(new Quaternion(0, 1, 0, 0));
        for (int sign : new int[]{1, -1}) {
            controller.setPhysicsRotation(new Quaternion().fromAngles(0, sign, 0));
            root.setAngularVelocity(Vector3f.ZERO);
            double positive = sign > 0 ? 160 : 120;
            double negative = sign > 0 ? 120 : 160;
            assertEquals(sign * 160, constraint.yawDemand(pose, hover, 0, 1, .01, positive, negative), 1e-6);
            constraint.followControllerStep(pose, Float.NaN, 0, hover, 0);
            assertEquals(2, motor.get(MotorParam.TargetVelocity));
            root.setAngularVelocity(new Vector3f(0, 3 * sign, 0));
            assertEquals(sign * 100, constraint.yawDemand(pose, hover, 0, 1, .01, positive, negative), 1e-6);
            constraint.followControllerStep(pose, Float.NaN, 0, hover, 0);
            assertEquals(3, motor.get(MotorParam.TargetVelocity));
            assertEquals(40, motor.get(MotorParam.MaxMotorForce));
            constraint.followControllerStep(pose, Float.NaN, 0, hover, 0);
            assertEquals(2, motor.get(MotorParam.TargetVelocity));

            root.setAngularVelocity(new Vector3f(0, 5 * sign, 0));
            assertEquals(-sign * 100, constraint.yawDemand(pose, hover, 0, 1, .01, positive, negative), 1e-6);
            constraint.followControllerStep(pose, Float.NaN, 0, hover, 0);
            assertEquals(4, motor.get(MotorParam.TargetVelocity));
            root.setAngularVelocity(new Vector3f(0, -5 * sign, 0));
            constraint.yawDemand(pose, hover, 0, 1, .01, positive, negative);
            constraint.followControllerStep(pose, Float.NaN, 0, hover, 0);
            assertEquals(2, motor.get(MotorParam.TargetVelocity));
        }
        constraint.release();
    }

    /** 基础力矩为零时喷口独立驱动，零转速禁止主动转向，轮履的侧向过载上限始终生效。 */
    @Test
    void zeroBaseTorqueAndDriveOverloadStayBounded() {
        var walk = new ArmsFrame.Mode(0, 2);
        var drive = new ArmsFrame.DriveMode(40, 2, 1, .5f);
        var slide = new ArmsFrame.Mode(40, 0);
        var modes = new ArmsFrame.Locomotion(walk, drive, slide, java.util.List.of(), java.util.List.of(), 0);
        var constraint = new MechaRootConstraint(controller, root, modes);
        var motor = assertInstanceOf(New6Dof.class, root.listJoints()[0]).getRotationMotor(1);
        root.setPhysicsRotation(new Quaternion(0, 1, 0, 0));
        controller.setPhysicsRotation(new Quaternion().fromAngles(0, 1, 0));
        var pose = Transform.IDENTITY;
        assertEquals(50, constraint.yawDemand(pose, LocomotionMode.WALK, 0, 1, .01, 50, 50));
        constraint.followControllerStep(pose, Float.NaN, 0, LocomotionMode.WALK, 0);
        assertEquals(0, motor.get(MotorParam.MaxMotorForce));
        root.setAngularVelocity(new Vector3f(0, 2, 0));
        assertEquals(0, constraint.yawDemand(pose, LocomotionMode.WALK, 0, 1, .01, 50, 50));
        assertEquals(0, constraint.yawDemand(pose, LocomotionMode.SLIDE, 0, 1, .01, 50, 50));
        assertEquals(0, constraint.yawDemand(pose, LocomotionMode.DRIVE, 0, 1, .01, 0, 0));
        double cap = 9.80665 / 4;
        assertEquals((cap - 2) * 100, constraint.yawDemand(pose, LocomotionMode.DRIVE, 4, 1, .01, 120, 120), 1e-4);
        root.setAngularVelocity(new Vector3f(0, 4, 0));
        constraint.followControllerStep(pose, Float.NaN, 0, LocomotionMode.DRIVE, 10);
        assertEquals(9.80665 / 10, motor.get(MotorParam.TargetVelocity), 1e-5);
        constraint.release();
    }

    /** 物理线程验证跨越正负半周边界时取短弧。 */
    @Test
    void yawCrossesHalfTurnOnShortestArc() {
        var constraint = new MechaRootConstraint(controller, root);
        root.setPhysicsRotation(new Quaternion().fromAngles(0, -.1f, 0));
        controller.setPhysicsRotation(new Quaternion().fromAngles(0, (float) -Math.PI + .1f, 0));
        assertTrue(constraint.yawDemand(Transform.IDENTITY, LocomotionMode.WALK, 0, 1, .01f, 10, 10) > 0);
        constraint.release();
    }
}
