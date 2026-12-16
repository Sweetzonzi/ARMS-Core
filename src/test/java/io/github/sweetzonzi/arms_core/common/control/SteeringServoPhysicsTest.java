package io.github.sweetzonzi.arms_core.common.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Measures commanded yaw, braking, and external torque response in a real physics space. */
@Tag("measurement")
class SteeringServoPhysicsTest {
    private static final float STEP = 0.01f;

    @Test
    void measureHoldingAgainstExternalTorques() {
        for (float driveTorque : new float[]{-4f, 0f, 4f}) {
            measureYawDrive(driveTorque);
        }
    }

    @Test
    void measureNinetyDegreeTurnAtDifferentSpeedCaps() {
        for (float maxSpeed : new float[]{0.5f, 1f, 2f, 4f, 1000f}) {
            measureTurn(500f, (float) Math.toDegrees(maxSpeed), 0.9f, 0f);
        }
    }

    @Test
    void measureExternalTorqueDuringCommandedTurn() {
        for (float driveTorque : new float[]{-0.4f, 0f, 0.4f}) {
            measureTurn(0.5f, (float) Math.toDegrees(1000f), 0.9f, driveTorque);
        }
    }

    /** Speed is in degrees per second. The extra torque acts only during the first half second. */
    private static void measureTurn(float maxTorque, float maxSpeed, float erp, float driveTorque) {
        var profile = new ArmsFrame.Mode(maxTorque, maxSpeed);
        try (YawRig rig = new YawRig(new ArmsFrame.Locomotion(profile, profile))) {
            var joint = (New6Dof) rig.root.listJoints()[0];
            joint.set(MotorParam.MotorErp, 4, erp);
            var commandedPose = new Transform(Vector3f.ZERO,
                    new Quaternion().fromAngles(0f, (float) Math.PI / 2f, 0f));
            var target = MechaRootConstraint.bodyTarget(commandedPose.clone(), 0f)
                    .getRotation().toRotationMatrix().mult(Vector3f.UNIT_Z, new Vector3f());
            float targetYaw = (float) Math.atan2(target.x, target.z);
            float firstCrossing = Float.NaN, maxOvershoot = 0f, tailError = 0f, tailSpeed = 0f;
            int crossings = 0;
            float previousError = -(float) Math.PI / 2f;
            for (int tick = 1; tick <= 1000; tick++) {
                rig.constraint.followControllerStep(commandedPose, Float.NaN, 0f);
                if (tick <= 50) rig.root.applyTorque(new Vector3f(0f, driveTorque, 0f));
                rig.space.update(STEP, 0);
                var forward = rig.root.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z, new Vector3f());
                float difference = (float) Math.atan2(forward.x, forward.z) - targetYaw;
                float error = (float) Math.atan2(Math.sin(difference), Math.cos(difference));
                if (previousError * error < 0f) {
                    crossings++;
                    if (Float.isNaN(firstCrossing)) firstCrossing = tick * STEP;
                }
                previousError = error;
                maxOvershoot = Math.max(maxOvershoot, error);
                if (tick >= 801) {
                    tailError = Math.max(tailError, Math.abs(error));
                    tailSpeed = Math.max(tailSpeed, Math.abs(rig.root.getAngularVelocity(null).y));
                }
                if (tick == 50 || tick == 100 || tick == 500 || tick == 1000) {
                    System.out.printf("TURN torque=%.1f speed=%.1fdeg/s ERP=%.3f external=%+.1f t=%.2fs error=%+.3fdeg rate=%+.4frad/s%n",
                            maxTorque, maxSpeed, erp, driveTorque, tick * STEP, Math.toDegrees(error),
                            rig.root.getAngularVelocity(null).y);
                }
            }
            System.out.printf("TURN_SUMMARY torque=%.1f speed=%.1fdeg/s ERP=%.3f external=%+.1f firstCrossing=%.2fs overshoot=%.3fdeg crossings=%d tailError=%.3fdeg tailSpeed=%.4frad/s%n",
                    maxTorque, maxSpeed, erp, driveTorque, firstCrossing, Math.toDegrees(maxOvershoot), crossings,
                    Math.toDegrees(tailError), tailSpeed);
        }
    }

    private static void measureYawDrive(float driveTorque) {
        try (YawRig rig = new YawRig()) {
            for (int tick = 1; tick <= 50; tick++) {
                rig.constraint.followControllerStep(Transform.IDENTITY, Float.NaN, 0f);
                rig.root.applyTorque(new Vector3f(0f, driveTorque, 0f));
                rig.space.update(STEP, 0);
                if (tick == 1 || tick == 10 || tick == 50) {
                    System.out.printf("Drive torque=%+.1f Nm, t=%d ms, root yaw rate=%+.6f rad/s, root yaw=%+.6f rad%n",
                            driveTorque, tick * 10, rig.root.getAngularVelocity(null).y,
                            rig.yaw());
                }
            }
        }
    }

    private static final class YawRig implements AutoCloseable {
        private final PhysicsSpace space = new PhysicsSpace(
                new Vector3f(-10f, -10f, -10f), new Vector3f(10f, 10f, 10f));
        private final PhysicsRigidBody controller = new PhysicsRigidBody(new BoxCollisionShape(0.2f), 10f);
        private final PhysicsRigidBody root = new PhysicsRigidBody(
                new BoxCollisionShape(new Vector3f(0.5f, 0.3f, 0.2f)), 20f);
        private final MechaRootConstraint constraint;
        private final Matrix3f rotation = new Matrix3f();
        private final Vector3f euler = new Vector3f();

        private YawRig() {
            this(ArmsFrame.Locomotion.DEFAULT);
        }

        private YawRig(ArmsFrame.Locomotion locomotion) {
            space.setGravity(Vector3f.ZERO);
            root.setPhysicsTransform(MechaRootConstraint.bodyTarget(controller.getTransform(null), 0f));
            space.addCollisionObject(root);
            constraint = new MechaRootConstraint(controller, root, 0f, locomotion);
            constraint.enter(space);
        }

        private float yaw() {
            root.getPhysicsRotation(null).toRotationMatrix(rotation);
            RotationOrder.YXZ.matrixToEuler(rotation, euler);
            return euler.y;
        }

        @Override
        public void close() {
            constraint.leave(space);
            constraint.release();
            space.removeCollisionObject(root);
            space.destroy();
        }
    }
}
