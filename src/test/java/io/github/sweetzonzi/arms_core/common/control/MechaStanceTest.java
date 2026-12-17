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

/** 蹲起、迈步和整体平移共用逻辑脚底，真实根可以滞后于姿态请求。 */
class MechaStanceTest {
    private static final float DT = 0.01f;
    private static final float HALF = 1.2f;
    private final PhysicsSpace space = new PhysicsSpace(new Vector3f(-100, -250, -100), new Vector3f(100, 250, 100));
    private final VirtualCharacterRig rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);

    @AfterEach
    void close() {
        space.destroy();
    }

    private void floor(float x) {
        var box = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(8, 0.5f, 20)), 0f);
        box.setPhysicsLocation(new Vector3f(x, -0.5f, 0));
        box.setCollisionGroup(CollisionGroups.TERRAIN);
        space.addCollisionObject(box);
    }

    private void start(float x, float height) {
        rig.setPhysicsLocation(new Vector3f(x, HALF, 0));
        rig.enter();
        rig.warp(new Vector3f(x, HALF, 0));
        rig.root.setPhysicsLocation(new Vector3f(x, height, 0));
    }

    private void step(float height) {
        rig.offset = height - HALF;
        rig.prePhysicsTick(DT);
        space.update(DT, 0, 0);
    }

    private float rootY() {
        return rig.root.getPhysicsLocation(null).y;
    }

    @Test
    void spawnAfterPreDoesNotIntegrateWorldHeight() {
        rig.setPhysicsLocation(new Vector3f(0, 180, 0));
        rig.enter();
        rig.warp(new Vector3f(0, 180, 0));
        space.update(DT, 0, 0);
        assertEquals(180 - HALF, rig.getBottomY(), 1e-4f);
        step(HALF);
        assertTrue(rig.getBottomY() < 180 - HALF);
        assertEquals(rootY(), rig.getPhysicsLocation(null).y, 0.002f);
    }

    @Test
    void movingStandUpPreservesFeetAcrossHorizontalWarps() {
        floor(0);
        start(0, 0.719330f);
        for (float[] sample : new float[][]{{0.719330f, 0.725144f}, {0.792532f, 0.713200f}}) {
            rig.root.setPhysicsLocation(new Vector3f(0, sample[0], 0));
            rig.root.setLinearVelocity(new Vector3f(-3.14f, 0, 0.37f));
            step(sample[1]);
            float before = rootY();
            rig.warp(new Vector3f(0.1f, HALF, 0));
            assertEquals(before, rootY(), 1e-5f);
            assertTrue(rig.root.getLinearVelocity(null).x < -2f);
            for (int i = 0; i < 120; i++) {
                step(1.23f);
                assertTrue(rig.isSupported());
                assertEquals(0f, rig.getBottomY(), 0.001f);
            }
            assertEquals(1.23f, rootY(), 0.001f);
        }
    }

    @Test
    void verticalWarpIsIntegratedExactlyOnce() {
        floor(0);
        start(0, 0.79f);
        step(0.71f);
        float before = rootY();
        rig.warp(new Vector3f(0, HALF + 1f, 0));
        step(1.23f);
        assertFalse(rig.isSupported());
        assertEquals(1f, rig.getBottomY(), 0.002f);
        assertEquals(before + rig.getBottomY(), rootY(), 1e-5f);
    }

    @Test
    void flatSeamIsNotAStepDuringExtension() {
        floor(-8);
        floor(8);
        start(0.395f, 1.003893f);
        step(1.003893f);
        rig.setBodyYaw(102.52f);
        rig.setMoveIntent(1f, 0f);
        rig.root.setLinearVelocity(new Vector3f(-3.17f, 0.6f, -0.7f));
        for (int i = 0; i < 25; i++) {
            step(1.245103f);
            assertFalse(rig.isSteppedUpThisStep());
            assertTrue(rig.isSupported());
            assertEquals(0f, rig.getBottomY(), 0.001f);
            if (i == 0) assertTrue(rootY() < 1.02f);
        }
        assertTrue(rig.root.getPhysicsLocation(null).x < 0f);
    }

    @Test
    void hipsTrackRepeatedCrouchAndStandWithoutLaunching() {
        floor(0);
        start(0, 1.24f);
        step(1.24f);
        for (int cycle = 0; cycle < 3; cycle++) {
            for (float target : new float[]{0.72f, 1.24f}) {
                for (int i = 1; i <= 65; i++) {
                    step(target);
                    assertTrue(rig.isSupported());
                    assertEquals(HALF, rig.getPhysicsLocation(null).y, 0.001f);
                    assertTrue(rootY() < 1.26f);
                    assertTrue(rig.root.getLinearVelocity(null).y < 3.01f);
                    if (i == 40) assertEquals(target, rootY(), 0.05f);
                }
                assertEquals(target, rootY(), 0.002f);
            }
        }
    }

    @Test
    void movingReversalsDoNotLoseSupportOrStopWalking() {
        floor(0);
        start(0, 1.24f);
        step(1.24f);
        rig.setMoveIntent(1f, 0f);
        for (int i = 0; i < 160; i++) {
            step((i / 16) % 2 == 0 ? 0.72f : 1.24f);
            assertTrue(rig.isSupported());
            assertEquals(0f, rig.getBottomY(), 0.001f);
            assertFalse(rig.isSteppedUpThisStep());
            assertTrue(rootY() >= 0.70f && rootY() <= 1.27f);
        }
        assertTrue(rig.root.getPhysicsLocation(null).z > 1f);
    }

    @Test
    void blockedExtensionCannotStoreUnboundedCorrection() {
        floor(0);
        start(0, 0.72f);
        step(0.72f);
        var ceiling = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(2, 0.1f, 2)), 0f);
        ceiling.setPhysicsLocation(new Vector3f(0, 0.95f, 0));
        space.addCollisionObject(ceiling);
        for (int i = 0; i < 75; i++) step(1.24f);
        assertTrue(rootY() < 0.80f);
        space.removeCollisionObject(ceiling);
        for (int i = 0; i < 70; i++) {
            step(1.24f);
            assertTrue(rig.root.getLinearVelocity(null).y < 3.01f);
            assertTrue(rootY() < 1.27f);
        }
        assertEquals(1.24f, rootY(), 0.002f);
    }
}
