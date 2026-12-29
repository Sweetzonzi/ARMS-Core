package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LegPushOffTest {
    private static final float DT = .01f;
    private static final WorldDirection EAST = new WorldDirection(1, 0);
    private final PhysicsSpace space = new PhysicsSpace(new Vector3f(-50, -50, -50), new Vector3f(50, 50, 50));
    private final VirtualCharacterRig rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);

    @AfterEach
    void close() {
        space.destroy();
    }

    private PhysicsRigidBody stand(float deckMass) {
        var deck = new PhysicsRigidBody(new BoxCollisionShape(8f, .5f, 8f), deckMass);
        deck.setCollisionGroup(deckMass > 0f ? CollisionGroups.PHYSICS_BODY : CollisionGroups.TERRAIN);
        deck.setCollideWithGroups(CollisionGroups.PAWN);
        deck.setPhysicsLocation(new Vector3f(0, -.5f, 0));
        space.addCollisionObject(deck);
        rig.setPhysicsLocation(new Vector3f(0, MechaControlAttr.DEFAULT.height() * .5f, 0));
        rig.enter();
        rig.clearDriveInput();
        rig.prePhysicsTick(DT);
        assertTrue(rig.isSupported());
        return deck;
    }

    @Test
    void tapWithinOneInputSampleLaunchesImmediatelyWithNoBoostOrReplay() {
        stand(0);
        var control = new MechaControl(MechaControlAttr.DEFAULT, rig, LocomotionMode.WALK::bit);
        control.postEvent(MechaEvent.JUMP_PRESS);
        control.frameLogic(DT);
        rig.prePhysicsTick(DT);
        assertEquals(365f, rig.getLinearVelocity(null).y * rig.getControllerMass(), .001f);
        assertEquals(List.of(MotionEvent.JUMP), rig.motionEvents());
        assertFalse(rig.isBoosting());
        assertFalse(rig.isSupported());
        space.update(DT, 0, 0);
        control.frameLogic(DT);
        rig.prePhysicsTick(DT);
        assertFalse(rig.isJumpHeld());
        assertTrue(rig.motionEvents().isEmpty());
    }

    @Test
    void pressLaunchesBeforeReleaseAndBoostUsesTheLaunchingLegsUntilRelease() {
        stand(0);
        rig.pushOff.clear();
        rig.pushOff.add(VirtualCharacterRig.LEG);
        var control = new MechaControl(MechaControlAttr.DEFAULT, rig, LocomotionMode.WALK::bit);
        control.applyConditionSnapshot(MechaConditionSnapshot.builder().jumpPressed(true).build());
        control.frameLogic(DT);
        rig.prePhysicsTick(DT);
        assertEquals(List.of(MotionEvent.JUMP), rig.motionEvents());
        assertEquals(182.5f + 250 * DT, rig.getLinearVelocity(null).y * rig.getControllerMass(), .001f);
        assertTrue(rig.isBoosting());
        rig.pushOff.clear();
        space.update(DT, 0, 0);
        float before = rig.root.getLinearVelocity(null).y;
        control.frameLogic(DT);
        rig.prePhysicsTick(DT);
        assertEquals(250 * DT, (rig.getLinearVelocity(null).y - before) * rig.getControllerMass(), .001f);
        space.update(DT, 0, 0);
        before = rig.root.getLinearVelocity(null).y;
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.postEvent(MechaEvent.JUMP_RELEASE);
        control.frameLogic(DT);
        rig.prePhysicsTick(DT);
        assertEquals(before, rig.getLinearVelocity(null).y, .0001f);
        assertFalse(rig.isBoosting());
    }

    @Test
    void verticalOnlyLegCanJumpWithoutBoostOrDodge() {
        stand(0);
        rig.pushOff.clear();
        rig.pushOff.add(new LocomotionAttr.PushOff(0f, 180f, 0f, 0f));
        assertFalse(rig.canDodge());
        rig.setJumpInput(true, false);
        rig.prePhysicsTick(DT);
        assertEquals(180f, rig.getLinearVelocity(null).y * rig.getControllerMass(), .001f);
        assertEquals(List.of(MotionEvent.JUMP), rig.motionEvents());
        assertFalse(rig.isBoosting());
    }

    @Test
    void coyoteTimeOnlyGrantsJumpAndNoLegMeansNoImpulseOrEvent() {
        var floor = stand(0);
        space.removeCollisionObject(floor);
        rig.prePhysicsTick(DT);
        assertTrue(rig.isCoyoteJumpAvailable());
        assertFalse(rig.isSupported());
        assertFalse(rig.canDodge());
        rig.requestDodgeImpulse(EAST);
        rig.pushOff.clear();
        rig.setJumpInput(true, false);
        rig.prePhysicsTick(DT);
        assertFalse(rig.isBoosting());
        assertFalse(rig.isInvulnerable());
        assertTrue(rig.motionEvents().isEmpty());
        assertEquals(0f, rig.getLinearVelocity(null).length(), .0001f);
    }

    @Test
    void dodgeUsesDeckFrameAndReactsOnceWithoutSpendingASecondJumpImpulse() {
        var deck = stand(1000);
        var initial = new Vector3f(0, 0, 9);
        deck.setLinearVelocity(initial);
        rig.root.setLinearVelocity(initial);
        rig.requestDodgeImpulse(EAST);
        rig.setJumpInput(true, false);
        rig.prePhysicsTick(DT);
        assertEquals(840f, rig.getLinearVelocity(null).x * rig.getControllerMass(), .001f);
        assertEquals(-840f, deck.getLinearVelocity(null).x * deck.getMass(), .001f);
        assertEquals(9f, rig.getLinearVelocity(null).z, .0001f);
        assertEquals(0f, rig.getLinearVelocity(null).y, .0001f);
        assertTrue(rig.isInvulnerable());
        assertFalse(rig.isBoosting());
        assertTrue(rig.motionEvents().isEmpty());
        rig.setJumpInput(false, true);
        rig.prePhysicsTick(DT);
        assertEquals(840f, rig.getLinearVelocity(null).x * rig.getControllerMass(), .001f);
    }

    @Test
    void upwardDodgeReleasesFootingWithoutTriggeringJump() {
        stand(0);
        rig.pushOff.clear();
        rig.pushOff.add(new LocomotionAttr.PushOff(400f, 150f, 30f, 200f));
        rig.requestDodgeImpulse(EAST);
        rig.prePhysicsTick(DT);
        var impulse = rig.getLinearVelocity(null).multLocal(rig.getControllerMass());
        assertEquals(200f, impulse.y, .001f);
        assertEquals(400f, impulse.length(), .001f);
        assertFalse(rig.isSupported());
        assertFalse(rig.isCoyoteJumpAvailable());
        assertFalse(rig.isBoosting());
        assertTrue(rig.motionEvents().isEmpty());
    }

    @Test
    void changingDirectionNeverErasesMoreMomentumThanTheLegsCanSupply() {
        var push = new LegPushOff();
        push.add(new LocomotionAttr.PushOff(500f, 0f, 0f, 0f));
        var out = new Vector3f();
        // 同向速度保留。抵消侧向 300 N·s 后沿目标轴最多可施加 400 N·s。
        push.dodge(EAST, 100, 7, 3, out);
        assertEquals(new Vector3f(400, 0, -300), out);
        // 反向和侧向的合动量为 1000 N·s，本次只够消掉一半。
        push.dodge(EAST, 100, -6, 8, out);
        assertEquals(new Vector3f(300, 0, -400), out);
        push.dodge(EAST, 100, -10, 0, out);
        assertEquals(500f, out.x);
        assertEquals(500f, out.length());
    }
}
