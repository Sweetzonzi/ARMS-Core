package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 原生求解器中的支撑边界。每步读取真实躯干，不能靠修改探针位置使测试通过。 */
class VirtualCharacterTest {
    private static final float DT = 0.01f;
    private static final float H = 1.2f;
    private final PhysicsSpace space = new PhysicsSpace(new Vector3f(-50, -50, -50), new Vector3f(50, 50, 50));
    private final VirtualCharacterRig rig = new VirtualCharacterRig(
            new MechaControlAttr(0.4f, 2 * H, 73f, 1.1f, 1.1f, MechaControlAttr.DEFAULT.locomotion()), space);

    @AfterEach
    void close() {
        space.destroy();
    }

    private void box(float y, float z, float halfY, float halfZ) {
        var body = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(10f, halfY, halfZ)), 0f);
        body.setCollisionGroup(CollisionGroups.TERRAIN);
        body.setPhysicsLocation(new Vector3f(0f, y, z));
        space.addCollisionObject(body);
    }

    private void start(float gap) {
        box(-0.5f, 0f, 0.5f, 20f);
        rig.setPhysicsLocation(new Vector3f(0f, H + gap, 0f));
        rig.enter();
    }

    private void step() {
        rig.prePhysicsTick(DT);
        space.update(DT, 0, 0);
    }

    /** 模拟主线程拿到根位姿后，物理线程已开始下一轮运动和变姿。 */
    @Test
    void hostKeepsThePublishedRootAndHeightWhilePhysicsAdvances() {
        start(2f);
        rig.offset = 0.25f;
        rig.setBodyYaw(30f);
        rig.root.setLinearVelocity(new Vector3f(3f, 0f, 5f));
        step();
        rig.captureSyncState();
        Vector3f publishedRoot = rig.root.getPhysicsLocation(null);
        Vector3f center = rig.getPhysicsLocation(null);
        Vector3f velocity = rig.getLinearVelocity(null);

        rig.offset = -0.2f;
        rig.setBodyYaw(90f);
        for (int i = 0; i < 5; i++) step();
        assertTrue(rig.root.getPhysicsLocation(null).distance(publishedRoot) > 0.1f);
        var state = rig.syncState();
        assertEquals(0.25f, state.offsetY(), 1e-5f);
        assertEquals(center, state.centerAt(publishedRoot));
        assertEquals(center.y, state.bottomY() + H, 1e-5f);
        assertEquals(publishedRoot.y, center.y, 1e-5f, "悬空时改变站高请求不能移动脚底");
        assertEquals(velocity, state.velocity());
        assertEquals(Math.toRadians(30), state.yaw(), 1e-5);
    }

    @Test
    void landingWaitsForImpactAndReportsIncomingSpeedOnce() {
        start(0.2f);
        rig.root.setLinearVelocity(new Vector3f(0f, -8f, 0f));
        step();
        assertFalse(rig.joint.isSupporting());
        assertTrue(rig.getLinearVelocity(null).y < -8f);
        int landings = 0;
        for (int i = 0; i < 100; i++) {
            step();
            if (rig.getLandingSpeed() > 0f) {
                landings++;
                assertTrue(rig.getLandingSpeed() > 8f);
            }
        }
        assertEquals(1, landings);
        assertEquals(H, rig.getPhysicsLocation(null).y, 0.001f);
        assertEquals(0f, rig.getLinearVelocity(null).y, 0.001f);
    }

    @Test
    void suddenExtensionIsSmoothedAndDoesNotTriggerTakeoff() {
        start(0f);
        step();
        rig.offset = 0.2f;
        for (int i = 0; i < 60; i++) {
            step();
            assertTrue(rig.isOnGround(), "伸腿时误判离地 " + i + " " + rig.getPhysicsLocation(null));
            assertTrue(rig.getLinearVelocity(null).y < 1.5f);
        }
        assertEquals(H + 0.2f, rig.root.getPhysicsLocation(null).y, 0.001f);
        assertEquals(H, rig.getPhysicsLocation(null).y, 0.001f);
    }

    @Test
    void walkDriveWalkKeepsMomentumAndFloor() {
        start(0f);
        step();
        assertTrue(rig.joint.isSupporting());
        rig.driving = true;
        rig.root.setLinearVelocity(new Vector3f(3f, 0f, 0f));
        rig.setMoveIntent(1f, 0f);
        step();
        assertTrue(rig.joint.isSupporting());
        assertEquals(3f, rig.getLinearVelocity(null).x, 1e-4f);
        assertEquals(0f, rig.getLinearVelocity(null).z, 1e-4f);
        assertEquals(0f, rig.getLinearVelocity(null).y, 0.01f);
        step();
        assertEquals(H, rig.getLastMinRootY(), 0.002f);
        rig.driving = false;
        step();
        assertTrue(rig.joint.isSupporting());
        assertTrue(rig.getLinearVelocity(null).x > 2f);
        assertTrue(rig.getLinearVelocity(null).z > 0f);
        assertFalse(rig.isInWorld());
    }

    @Test
    void knockbackCannotStepUpWithoutInput() {
        start(0f);
        box(0.25f, 1f, 0.25f, 0.5f);
        rig.root.setLinearVelocity(new Vector3f(0f, 0f, 10f));
        for (int i = 0; i < 10; i++) {
            step();
            assertFalse(rig.isSteppedUpThisStep());
            assertTrue(rig.getPhysicsLocation(null).z <= 0.11f);
        }
    }

    @Test
    void wholeBlockLiftNeitherLaunchesNorAddsHorizontalTravel() {
        start(0f);
        box(0.5f, 6f, 0.5f, 5f);
        rig.setMoveIntent(1f, 0f);
        int lifts = 0;
        for (int i = 0; i < 100; i++) {
            float z = rig.root.getPhysicsLocation(null).z;
            step();
            if (rig.isSteppedUpThisStep()) lifts++;
            assertEquals(z + DT * rig.getLinearVelocity(null).z, rig.getPhysicsLocation(null).z, 0.0001f);
            assertEquals(0f, rig.getLinearVelocity(null).y, 0.01f, i + " " + rig.getPhysicsLocation(null) + " gap=" + rig.getGroundGap());
        }
        assertEquals(1, lifts);
        assertEquals(H + 1f, rig.getPhysicsLocation(null).y, 0.001f);
    }

    @Test
    void lowCeilingCancelsTheEntireLift() {
        start(0f);
        box(0.5f, 6f, 0.5f, 5f);
        box(3f, 0f, 0.1f, 5f);
        rig.setMoveIntent(1f, 0f);
        for (int i = 0; i < 100; i++) {
            step();
            assertFalse(rig.isSteppedUpThisStep());
        }
        assertTrue(rig.getPhysicsLocation(null).z < 0.61f);
        assertEquals(H, rig.getPhysicsLocation(null).y, 0.001f);
    }
}
