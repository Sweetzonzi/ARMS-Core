package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverHorizontalAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实 Bullet {@link PhysicsSpace} 上的地效升力与自由升力集成测试，
 * 验证 {@link MechaCharacter}、{@link GroundProbe} 与 {@link MechaRootConstraint} 联调行为。
 */
class HoverPhysicsTest {

    private static final float DT = 0.01f;
    private static final double[] JOG = {0.0, 1.0, 0.0};

    private static PhysicsSpace createFlatFloorSpace(float halfX, float halfZ) {
        var space = new PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT);
        space.setGravity(new Vector3f(0f, -9.81f, 0f));
        var floor = new PhysicsRigidBody(new BoxCollisionShape(halfX, 0.5f, halfZ), 0f);
        floor.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
        floor.setCollisionGroup(CollisionGroups.TERRAIN);
        floor.setCollideWithGroups(CollisionGroups.PAWN | CollisionGroups.PHYSICS_BODY);
        space.addCollisionObject(floor);
        return space;
    }

    @Test
    void pureGroundEffectClimbsHoldsAndAcceleratesAboveTheFloor() {
        var space = createFlatFloorSpace(20f, 20f);
        var rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        float halfH = MechaControlAttr.DEFAULT.height() * 0.5f;
        rig.setPhysicsLocation(new Vector3f(0f, halfH + 0.3f, 0f));
        rig.enter();

        var cushion = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 2000f, 2f, 0f,
                new HoverHorizontalAttr(400f, 0f, 3f, 10f, 18f, Float.NaN, 0.3f, 10f));
        var parts = List.of(new LocomotionAssembly.HoverPart(null, cushion));

        // 短按上升，松开后依靠地效抵消重力。
        for (int i = 0; i < 250; i++) {
            rig.setHoverInput(i < 12, false, false);
            rig.setHoverDriveInput(parts, JOG, 2f, false);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.HOVER, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        assertFalse(rig.isSupported(), "地效托举不提供地面接触");
        float clearance = rig.getHoverClearance();
        assertTrue(Float.isFinite(clearance) && clearance > 0.45f && clearance < 0.75f,
                "松开上升应保持低空悬停，实际 clearance=" + clearance);

        // 向前加速 1 秒：应平滑提速至接近巡航速度且保持悬浮。
        rig.setBodyYaw(0f);
        rig.setMoveIntent(1f, 0f);
        for (int i = 0; i < 100; i++) {
            rig.setHoverDriveInput(parts, JOG, 2f, false);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.HOVER, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        assertTrue(rig.getLinearVelocity(null).z > 4.0f, "纯地效机体应向前明显加速");
        assertFalse(rig.isSupported());
        assertEquals(clearance, rig.getHoverClearance(), 0.05f, "平地加速过程中应保持悬浮");
    }

    @Test
    void pureGroundEffectFallsWithoutAReachableSurfaceEvenWithClimbHeld() {
        var space = createFlatFloorSpace(20f, 20f);
        var rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, MechaControlAttr.DEFAULT.height() * 0.5f + 5f, 0f));
        rig.enter();
        var cushion = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 2000f, 2f, 0f, HoverHorizontalAttr.DEFAULT_HOVER);
        var parts = List.of(new LocomotionAssembly.HoverPart(null, cushion));
        rig.setHoverInput(true, false, false);
        for (int i = 0; i < 30; i++) {
            rig.setHoverDriveInput(parts, JOG, 2f, false);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.HOVER, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        assertTrue(Float.isNaN(rig.getHoverClearance()));
        assertTrue(rig.getLinearVelocity(null).y < -2.5f);
        assertEquals(0f, rig.getLastAppliedForce().y, 1e-4f);
    }

    @Test
    void componentHoverClimbsAndRespectsAglCeilingWhileTiltedRotorMovesForward() {
        var space = createFlatFloorSpace(20f, 20f);
        var rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        float halfH = MechaControlAttr.DEFAULT.height() * 0.5f;
        rig.setPhysicsLocation(new Vector3f(0f, halfH + 1.0f, 0f));
        rig.enter();

        // 仅靠垂直推力偏转（maxForce = 0, maxTiltAngle = 30°），AGL 升限 4.0 m。
        var rotor = new HoverDriveAttr(1300f, 0f, 6f, 6f, 4.0f, HoverDriveAttr.CeilingMode.AGL,
                0f, 0f, 0f, new HoverHorizontalAttr(0f, 0f, 4f, 12f, 20f, Float.NaN, 0.8f, 30f));
        var parts = List.of(new LocomotionAssembly.HoverPart(null, rotor));

        // 持续按住上升 2 秒：应升高但被 AGL 升限 4.0m 拦住，不得无限爬升。
        rig.setHoverInput(true, false, false);
        for (int i = 0; i < 200; i++) {
            rig.setHoverDriveInput(parts, JOG, 4.0f, false);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.HOVER, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        float bottomY = rig.getPhysicsLocation(null).y - halfH;
        assertTrue(bottomY > 2.2f && bottomY < 4.3f, "应受 AGL 4m 升限约束，实际 bottomY=" + bottomY);

        // 松开上升键并向前推：纯靠垂直推力偏转仍应产生明显前向速度。
        rig.setBodyYaw(0f);
        rig.setHoverInput(false, false, false);
        rig.setMoveIntent(1f, 0f);
        for (int i = 0; i < 100; i++) {
            rig.setHoverDriveInput(parts, JOG, 4.0f, false);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.HOVER, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        assertTrue(rig.getLinearVelocity(null).z > 3.0f, "旋翼推力偏转应驱动机身明显前移");
    }

    @Test
    void underwaterEfficiencyGatesGroundEffectAboveSeabed() {
        var space = createFlatFloorSpace(20f, 20f);
        var rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        float halfH = MechaControlAttr.DEFAULT.height() * 0.5f;
        rig.setPhysicsLocation(new Vector3f(0f, halfH + 0.5f, 0f));
        rig.enter();

        // 常规气垫（underwater_efficiency = 0）浸水后应关闭地效托举并回落到水底地形。
        var air = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 2000f, 2f, 0f,
                new HoverHorizontalAttr(400f, 0f, 3f, 10f, 18f, Float.NaN, 0.3f, 0f));
        var airParts = List.of(new LocomotionAssembly.HoverPart(null, air));
        rig.setHoverInput(true, false, false);
        for (int i = 0; i < 150; i++) {
            rig.setHoverDriveInput(airParts, JOG, 2f, false, true);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.HOVER, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        assertEquals(0f, rig.getLastAppliedForce().length(), 1e-4f, "水下空气气垫不应输出推力");
        assertTrue(rig.getPhysicsLocation(null).y - halfH < 0.15f, "空气气垫浸水后应沉落到水底");

        // 水下贴底机构（underwater_efficiency = 0.8）应能从水底重新浮起并稳定贴底悬浮。
        var hydro = new HoverDriveAttr(0f, 0f, 6f, 6f, Float.POSITIVE_INFINITY,
                HoverDriveAttr.CeilingMode.ALTITUDE, 2500f, 2f, 0.8f,
                new HoverHorizontalAttr(400f, 0f, 3f, 10f, 18f, Float.NaN, 0.3f, 0f));
        var hydroParts = List.of(new LocomotionAssembly.HoverPart(null, hydro));
        for (int i = 0; i < 250; i++) {
            rig.setHoverInput(i < 15, false, false);
            rig.setHoverDriveInput(hydroParts, JOG, 2f, false, true);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.HOVER, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        float clearance = rig.getHoverClearance();
        assertTrue(!rig.isSupported() && Float.isFinite(clearance) && clearance > 0.45f && clearance < 0.75f,
                "水下贴底机构应稳定浮在水底 0.6m 附近，实际 clearance=" + clearance);
    }
}
