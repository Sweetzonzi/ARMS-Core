package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaJumpAttr;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 真实物理空间中的土狼起跳宽限：离地后可用、超时失效、普通起跳消耗、传送清除。 */
class MechaCoyoteTimeTest {

    private static final float DT = 0.01f;
    private static final float H = 1.2f;

    private final PhysicsSpace space = new PhysicsSpace(new Vector3f(-50, -50, -50), new Vector3f(50, 50, 50));
    private final VirtualCharacterRig rig =
            new VirtualCharacterRig(
                    new MechaControlAttr(0.4f, 2 * H, 73f, 1.1f, 1.1f, MechaControlAttr.DEFAULT.locomotion()), space);
    private PhysicsRigidBody floor;

    @AfterEach
    void close() {
        space.destroy();
    }

    private void startOnFloor() {
        floor = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(10f, 0.5f, 20f)), 0f);
        floor.setCollisionGroup(CollisionGroups.TERRAIN);
        floor.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
        space.addCollisionObject(floor);
        rig.setPhysicsLocation(new Vector3f(0f, H, 0f));
        rig.enter();
        for (int i = 0; i < 10; i++) step();
    }

    private void step() {
        rig.prePhysicsTick(DT);
        space.update(DT, 0, 0);
    }

    @Test
    void coyoteWindowAllowsJumpAfterLeavingFloorAndIsConsumedByJump() {
        startOnFloor();
        assertTrue(rig.isCoyoteJumpAvailable(), "站在地板上宽限应处于充满状态");
        space.removeCollisionObject(floor);
        for (int i = 0; i < 15; i++) step();
        assertTrue(rig.isCoyoteJumpAvailable(), "离开支撑后宽限内应仍可起跳");

        rig.setJumpInput(true, false);
        float before = rig.getLinearVelocity(null).y;
        step();

        assertTrue(rig.isBoosting(), "宽限内按住跳跃应触发起跳");
        assertTrue(rig.getLinearVelocity(null).y > before + 1f, "起跳应获得向上速度");
        assertFalse(rig.isCoyoteJumpAvailable(), "起跳当步必须消耗宽限");
    }

    @Test
    void coyoteWindowExpiresAfterConfiguredTime() {
        startOnFloor();
        space.removeCollisionObject(floor);
        int expiredSteps = Math.round(MechaJumpAttr.COYOTE_TIME / DT) + 2;
        for (int i = 0; i < expiredSteps; i++) step();
        assertFalse(rig.isCoyoteJumpAvailable(), "宽限超时后应关闭");

        rig.setJumpInput(true, false);
        float before = rig.getLinearVelocity(null).y;
        step();

        assertFalse(rig.isBoosting(), "宽限超时后按下跳跃不得再起跳");
        assertTrue(rig.getLinearVelocity(null).y <= before, "超时后不得获得起跳向上速度");
    }

    @Test
    void ordinaryJumpConsumesCoyoteWindow() {
        startOnFloor();
        rig.setJumpInput(true, false);
        step();
        assertTrue(rig.isBoosting(), "平地按跳应正常起跳");
        assertFalse(rig.isCoyoteJumpAvailable(), "普通起跳也必须消耗宽限");

        rig.setJumpInput(false, true);
        step();
        assertFalse(rig.isBoosting(), "松键应结束助推");
        rig.setJumpInput(true, false);
        step();
        assertFalse(rig.isBoosting(), "普通起跳消耗宽限后不得在空中再次起跳");
    }

    @Test
    void warpClearsCoyoteWindow() {
        startOnFloor();
        assertTrue(rig.isCoyoteJumpAvailable());
        rig.warp(new Vector3f(0f, H + 4f, 0f));
        assertFalse(rig.isCoyoteJumpAvailable(), "传送必须清除宽限");
        rig.setJumpInput(true, false);
        step();
        assertFalse(rig.isBoosting(), "传送后的空中按住不得借用旧宽限起跳");
    }
}
