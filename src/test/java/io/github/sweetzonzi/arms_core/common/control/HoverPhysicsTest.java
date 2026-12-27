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
import io.github.sweetzonzi.arms_core.common.control.attr.SkimDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实 Bullet {@link PhysicsSpace} 上的 {@code skim} 与部件版 {@code hover} 集成测试：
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
    void skimFloatsAboveTerrainFloorAndAcceleratesHorizontally() {
        var space = createFlatFloorSpace(20f, 20f);
        var rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        float halfH = MechaControlAttr.DEFAULT.height() * 0.5f;
        rig.setPhysicsLocation(new Vector3f(0f, halfH + 0.3f, 0f));
        rig.enter();

        var skim = new SkimDriveAttr(1100f, 0.6f, 1.8f, true, 0f,
                new HoverHorizontalAttr(400f, 0f, 3f, 10f, 18f, Float.NaN, 0.3f, 10f));
        var parts = List.of(new LocomotionAssembly.SkimPart(null, skim));

        // 悬停稳定 2.5 秒：应浮在约 0.6 m 高度而非压在地板上。
        for (int i = 0; i < 250; i++) {
            rig.setSkimInput(parts, JOG, false, 1.8f, true);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.SKIM, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        assertTrue(rig.isSupported(), "地效范围内应判定为有支撑");
        float clearance = rig.getHoverClearance();
        assertTrue(Float.isFinite(clearance) && clearance > 0.45f && clearance < 0.75f,
                "应稳定浮在标称 0.6m 附近，实际 clearance=" + clearance);

        // 向前加速 1 秒：应平滑提速至接近巡航速度且保持悬浮。
        rig.setBodyYaw(0f);
        rig.setMoveIntent(1f, 0f);
        for (int i = 0; i < 100; i++) {
            rig.setSkimInput(parts, JOG, false, 1.8f, true);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.SKIM, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        assertTrue(rig.getLinearVelocity(null).z > 4.0f, "skim 应向前明显加速");
        assertTrue(rig.isSupported(), "平地加速过程应保持地效支撑");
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
    void underwaterSkimDisablesAirCushionButAllowsHydroSkimAboveSeabed() {
        var space = createFlatFloorSpace(20f, 20f);
        var rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        float halfH = MechaControlAttr.DEFAULT.height() * 0.5f;
        rig.setPhysicsLocation(new Vector3f(0f, halfH + 0.5f, 0f));
        rig.enter();

        // 常规气垫（underwater_efficiency = 0）浸水后应关闭地效托举并回落到水底地形。
        var airSkim = new SkimDriveAttr(1100f, 0.6f, 1.8f, true, 0f,
                new HoverHorizontalAttr(400f, 0f, 3f, 10f, 18f, Float.NaN, 0.3f, 0f));
        var airParts = List.of(new LocomotionAssembly.SkimPart(null, airSkim));
        for (int i = 0; i < 150; i++) {
            rig.setSkimInput(airParts, JOG, false, 1.8f, true, true, false);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.SKIM, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        assertEquals(0f, rig.getLastAppliedForce().length(), 1e-4f, "水下空气气垫不应输出推力");
        assertTrue(rig.getPhysicsLocation(null).y - halfH < 0.15f, "空气气垫浸水后应沉落到水底");

        // 水下贴底机构（underwater_efficiency = 0.8）应能从水底重新浮起并稳定贴底悬浮。
        var hydroSkim = new SkimDriveAttr(1400f, 0.6f, 1.8f, true, 0.8f,
                new HoverHorizontalAttr(400f, 0f, 3f, 10f, 18f, Float.NaN, 0.3f, 0f));
        var hydroParts = List.of(new LocomotionAssembly.SkimPart(null, hydroSkim));
        for (int i = 0; i < 250; i++) {
            rig.setSkimInput(hydroParts, JOG, false, 1.8f, true, true, true);
            rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f,
                    true, true, null, LocomotionMode.SKIM, ControllerState.ACTIVE);
            space.update(DT, 0);
        }
        float clearance = rig.getHoverClearance();
        assertTrue(rig.isSupported() && Float.isFinite(clearance) && clearance > 0.45f && clearance < 0.75f,
                "水下贴底机构应稳定浮在水底 0.6m 附近，实际 clearance=" + clearance);
    }
}
