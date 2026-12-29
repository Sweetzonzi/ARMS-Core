package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 足底短圆柱查询与高台边缘的承重回归。 */
class MechaGroundSupportTest {
    private static final float DT = 0.01f;
    private static final float H = 1.2f;
    private final PhysicsSpace space = new PhysicsSpace(new Vector3f(-50, -50, -50), new Vector3f(50, 50, 50));
    private VirtualCharacterRig rig;

    @AfterEach
    void close() {
        if (rig != null) rig.space.destroy();
        else space.destroy();
    }

    private static PhysicsRigidBody terrain(PhysicsSpace space, CompoundCollisionShape shape) {
        var body = new PhysicsRigidBody(shape, 0f);
        body.setCollisionGroup(CollisionGroups.TERRAIN);
        space.addCollisionObject(body);
        return body;
    }

    private static CompoundCollisionShape floorAndStep(float floorTop, float stepTop) {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(20f, 0.5f, 20f)),
                new Vector3f(0f, floorTop - 0.5f, 0f));
        float half = (stepTop - floorTop) * 0.5f;
        shape.addChildShape(new BoxCollisionShape(new Vector3f(1f, half, 20f)),
                new Vector3f(1.05f, floorTop + half, 0f));
        return shape;
    }

    @ParameterizedTest
    @ValueSource(floats = {0.125f, 0.5f})
    void footRayAndWheelEnvelopeSelectOnlyAdjacentTreads(float height) {
        terrain(space, floorAndStep(1f, 1f + height));
        var probe = new GroundProbe(MechaControlAttr.DEFAULT);
        assertEquals(1f, probe.footSurface(space, -0.1f, 0, 1f, 0.6f), 0.001f);
        assertEquals(1f + height, probe.footSurface(space, 0.2f, 0, 1f, 0.6f), 0.001f);
        assertEquals(1f + height + 0.15f, probe.wheelSurface(space, -0.1f, 0, 1f, 0.6f,
                0.25f, 1f, 0f), 0.001f);
        assertTrue(Float.isNaN(probe.footSurface(space, 30f, 0, 1f, 0.6f)));
    }

    @Test
    void unsupportedOverhangIsNotAStanceTarget() {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(1, 0.1f, 1)), new Vector3f(0, 1.4f, 0));
        terrain(space, shape);
        var probe = new GroundProbe(MechaControlAttr.DEFAULT);
        assertTrue(Float.isNaN(probe.footSurface(space, 0, 0, 1f, 0.6f)));
    }

    @Test
    void compoundFloorRemainsSelectedBesideStepAboveStartClearance() {
        var attr = new MechaControlAttr(0.4f, 2f * H, 73f, 0.6f, 0.6f, MechaControlAttr.DEFAULT.locomotion());
        var rig = new VirtualCharacterRig(attr, space);
        var floor = terrain(space, floorAndStep(1f, 1.2f));
        var hits = new GroundProbe(attr).query(space, rig, rig.motion, new Vector3f(0f, H, 0f), 1.005f, 0f, H, null);
        assertFalse(hits.isEmpty(), "复合刚体中的地板必须独立返回");
        for (var hit : hits) {
            assertTrue(hit.surfaceY() <= 1.005f + GroundProbe.EPSILON,
                    () -> "高出起点保护距离的台面不能成为足底候选: " + hit.surfaceY());
            assertTrue(hit.surfaceY() < 1.01f);
        }
        assertTrue(hits.stream().anyMatch(hit -> Math.abs(hit.surfaceY() - 1.0f) < 0.001f));
        assertEquals(0f, floor.getMass());
    }

    @Test
    void stepAboveClearanceWithoutFloorProducesNoGroundCandidate() {
        var attr = new MechaControlAttr(0.4f, 2f * H, 73f, 0.6f, 0.6f, MechaControlAttr.DEFAULT.locomotion());
        var rig = new VirtualCharacterRig(attr, space);
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(1f, 0.5f, 20f)), new Vector3f(1.05f, 1.5f, 0f));
        terrain(space, shape);
        var hits = new GroundProbe(attr).query(space, rig, rig.motion, new Vector3f(0f, H, 0f), 1.005f, 0f, H, null);
        assertTrue(hits.isEmpty(), "只有高出足底的侧壁时必须返回空，不得按起点推算地面");
    }

    @ParameterizedTest
    @CsvSource({"true, 14", "true, 40", "false, 14", "false, 40"})
    void lateTerrainReacquiresSupportWithoutTeleportingRoot(boolean driving, int missingSteps) {
        var floor = new CompoundCollisionShape();
        floor.addChildShape(new BoxCollisionShape(20f, 0.5f, 20f), new Vector3f(0f, -0.5f, 0f));
        var ground = terrain(space, floor);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.driving = driving;
        rig.setPhysicsLocation(new Vector3f(0f, H, 0f));
        rig.enter();
        step();
        assertTrue(rig.isSupported());

        space.removeCollisionObject(ground);
        rig.root.setLinearVelocity(new Vector3f(0f, 0f, 14f));
        for (int i = 0; i < missingSteps; i++) {
            step();
            assertFalse(rig.isSupported(), "没有实测地面时必须自由下落");
        }
        assertTrue(rig.getBottomY() < -0.05f);
        float sunkY = rig.root.getPhysicsLocation(null).y;
        space.addCollisionObject(ground);
        step();
        assertTrue(rig.isSupported(), rig.getGroundProbeTrace()::toString);
        assertEquals(0f, rig.getBottomY(), 0.001f);
        assertEquals(sunkY, rig.root.getPhysicsLocation(null).y, 0.01f);
        assertFalse(rig.isSteppedUpThisStep());
        assertTrue(rig.root.getLinearVelocity(null).z > 10f);
        rig.root.setLinearVelocity(Vector3f.ZERO);
        for (int i = 0; i < 90; i++) step();
        assertTrue(rig.isSupported());
        assertEquals(H, rig.root.getPhysicsLocation(null).y, 0.01f);
    }

    @ParameterizedTest
    @CsvSource({"WALK, 0, 0.969, 0.139", "DRIVE, 0, 0.886, 0.157", "HOVER, 2, 0.885, 0.157"})
    void soleAboveRootReacquiresFloorWithoutMovingTheBody(LocomotionMode mode, float floorY,
                                                         float soleHeight, float rootHeight) {
        var floor = new CompoundCollisionShape();
        floor.addChildShape(new BoxCollisionShape(4f, 0.5f, 4f), new Vector3f(0f, floorY - 0.5f, 0f));
        terrain(space, floor);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, floorY + soleHeight + H, 0f));
        rig.enter();
        rig.warp(rig.getPhysicsLocation(null));
        float rootY = floorY + rootHeight;
        rig.root.setPhysicsLocation(new Vector3f(0f, rootY, 0f));

        rig.prePhysicsTick(DT, rig.motion, rig.root, rig.joint, Transform.IDENTITY, 0f, true, true, null,
                mode, ControllerState.ACTIVE);
        assertTrue(rig.isSupported(), rig.getGroundProbeTrace()::toString);
        assertEquals(floorY + soleHeight, rig.getPreProbeBottomY(), 0.001f);
        assertEquals("sole_rebase", rig.getGroundProbeTrace().path());
        assertEquals(floorY, rig.getBottomY(), 0.001f);
        assertEquals(rootY, rig.getLastMinRootY(), 0.001f);
        assertEquals(rootY, rig.root.getPhysicsLocation(null).y, 1e-5f);
        space.update(DT, 0, 0);
        rig.driving = mode == LocomotionMode.DRIVE;
        for (int i = 0; i < 100; i++) step();
        assertTrue(rig.isSupported());
        assertEquals(floorY + H, rig.root.getPhysicsLocation(null).y, 0.01f);
    }

    @ParameterizedTest
    @CsvSource({"false, 0.7", "true, 1.2", "true, 2.1"})
    void fallingWithInvertedSoleLandsBeforeTheTorsoHits(boolean driving, float height) {
        var floor = new CompoundCollisionShape();
        floor.addChildShape(new BoxCollisionShape(4f, 0.5f, 4f), new Vector3f(0f, -0.5f, 0f));
        terrain(space, floor);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.driving = driving;
        rig.setPhysicsLocation(new Vector3f(0f, 4.84f + H, 0f));
        rig.enter();
        rig.warp(rig.getPhysicsLocation(null));
        rig.initializeSupportOffset(height - H);
        rig.root.setPhysicsLocation(new Vector3f(0f, 4f, 0f));
        rig.root.setLinearVelocity(new Vector3f(0f, -8f, 0f));

        step();
        assertFalse(rig.isSupported());
        assertFalse(rig.joint.isSupporting());
        assertEquals(height, rig.root.getPhysicsLocation(null).y - rig.getBottomY(), 1e-5f);
        assertTrue(rig.root.getLinearVelocity(null).y < -8f);
        for (int i = 0; i < 60 && !rig.isSupported(); i++) step();
        assertTrue(rig.isSupported(), rig.getGroundProbeTrace()::toString);
        assertTrue(rig.getLandingSpeed() > 8f);
        assertEquals(0f, rig.getBottomY(), 0.001f);
        assertEquals(height, rig.root.getPhysicsLocation(null).y, 0.15f);
    }

    @ParameterizedTest
    @ValueSource(floats = {0.86f, 1f})
    void embeddedSoleCanRecoverWithoutAnyPriorGroundSample(float depth) {
        var floor = new CompoundCollisionShape();
        floor.addChildShape(new BoxCollisionShape(4f, 0.5f, 4f), new Vector3f(0f, -0.5f, 0f));
        // 下陷整格时，短扫会返回下层表面。上层地形应优先。
        floor.addChildShape(new BoxCollisionShape(4f, 0.5f, 4f), new Vector3f(0f, -1.5f, 0f));
        terrain(space, floor);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, H - depth, 0f));
        rig.enter();
        step();
        assertTrue(rig.isSupported());
        assertEquals(0f, rig.getBottomY(), 0.001f);
    }

    @Test
    void undersideBetweenSoleAndTreadIsNotPenetration() {
        var slab = new CompoundCollisionShape();
        slab.addChildShape(new BoxCollisionShape(4f, 0.25f, 4f), new Vector3f(0f, 0.5f, 0f));
        terrain(space, slab);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, H, 0f));
        rig.enter();
        step();
        assertFalse(rig.isSupported(), "脚底在悬空半砖下方，不能隔空站上顶面");
        assertTrue(rig.getBottomY() < 0f);
    }

    @Test
    void airborneEdgeCollisionDoesNotManufactureSupportOrUpwardSpeed() {
        startNearBlockEdge(false);
        for (int i = 0; i < 30; i++) {
            step();
            assertFalse(rig.isOnGround(), "贴在方块侧面不得变成接地");
            assertTrue(rig.getLinearVelocity(null).y < 0.5f, "无跳跃输入不得被弹起");
            assertFalse(rig.isBoosting());
        }
    }

    @Test
    void heldJumpOnAirborneEdgeOnlyStartsFromRealSupport() {
        startNearBlockEdge(true);
        for (int i = 0; i < 30; i++) {
            step();
            assertFalse(rig.isBoosting(), "假支撑不得开放起跳或助推");
            assertTrue(rig.getLinearVelocity(null).y < 0.5f);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void walkTracksTheSlabAndDriveClimbsWithRealVelocity(boolean driving) {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(20f, 0.5f, 20f)), new Vector3f(0f, -0.5f, 0f));
        shape.addChildShape(new BoxCollisionShape(new Vector3f(20f, 0.25f, 10f)),
                new Vector3f(0f, 0.25f, 10.5f));
        terrain(space, shape);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, H, 0f));
        rig.driving = driving;
        rig.enter();
        step();
        assertTrue(rig.isOnGround());
        // 台架的 DRIVE 没有动力轮。给足越过半砖的初动能，落稳后核对末速。
        float initialSpeed = 4f;
        rig.root.setLinearVelocity(new Vector3f(0f, 0f, initialSpeed));
        rig.setMoveIntent(1f, 0f);
        boolean lifted = false;
        float maxVertical = 0f;
        float lastY = H;
        boolean intermediate = false;
        boolean preview = false;
        for (int i = 0; i < (driving ? 85 : 38); i++) {
            float before = rig.root.getPhysicsLocation(null).y;
            rig.prePhysicsTick(DT);
            float rootY = rig.root.getPhysicsLocation(null).y;
            assertTrue(rootY - lastY < 0.055f, "半砖应分多步抬升，单步高度差 " + (rootY - lastY));
            if (driving) assertEquals(before, rootY, 1e-6f);
            else assertEquals(H + rig.getSmoothGroundY(), rootY, 0.002f);
            assertEquals(rig.getSmoothGroundY() + rig.getMinRootHeight(), rig.getLastMinRootY(), 1e-5f);
            preview |= rig.getGroundY() < 0.001f && rig.getSmoothGroundY() > 0.001f;
            intermediate |= rig.getGroundY() > 0.49f && rootY < H + 0.25f;
            lastY = rootY;
            lifted |= rig.isSteppedUpThisStep();
            var velocity = rig.root.getLinearVelocity(null);
            maxVertical = Math.max(maxVertical, velocity.y);
            space.update(DT, 0, 0);
        }
        assertTrue(lifted, "主动移动应越过半砖");
        assertTrue(preview, "预抬不能提前改写当前支撑");
        assertTrue(intermediate, "逻辑换层时身体仍在过渡");
        assertEquals(H + 0.5f, rig.root.getPhysicsLocation(null).y, 0.002f);
        float exitSpeed = rig.getLinearVelocity(null).z;
        assertTrue(exitSpeed > 2f, "迈步不能直接抹掉前进速度");
        if (driving) {
            float ideal = (float) Math.sqrt(initialSpeed * initialSpeed + rig.root.getGravity(null).y);
            assertTrue(exitSpeed <= ideal + .03f, "非弹性支撑不能凭空增加机械能");
            assertTrue(maxVertical > 1f, "行驶应由真实竖直速度抬升");
        } else {
            assertTrue(maxVertical < 0.5f, "步行不得产生向上速度，实际 " + maxVertical);
        }
    }

    @Test
    void driveDoesNotClimbWithoutInput() {
        terrain(space, floorAndStep(0f, 0.2f));
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.driving = true;
        rig.setPhysicsLocation(new Vector3f(-0.6f, H, 0f));
        rig.enter();
        rig.root.setLinearVelocity(new Vector3f(3f, 0f, 0f));
        for (int i = 0; i < 20; i++) {
            step();
            assertTrue(rig.isSupported());
            assertFalse(rig.isSteppedUpThisStep());
            assertEquals(0f, rig.getGroundY(), 0.001f);
            assertEquals(H, rig.getLastMinRootY(), 0.002f);
        }
        // floorAndStep 的立面在 X=0.05，圆柱前缘不得越界。
        assertTrue(rig.root.getPhysicsLocation(null).x + MechaControlAttr.DEFAULT.radius() <= 0.051f);
        assertEquals(0f, rig.root.getLinearVelocity(null).x, .001f);
    }

    private static CompoundCollisionShape halfSlabStairs() {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(10f, 0.5f, 10f), new Vector3f(13f, -0.5f, -10f));
        for (int layer = 1; layer <= 4; layer++) {
            float edge = 16f - layer;
            shape.addChildShape(new BoxCollisionShape((edge - 11f) / 2f, 0.25f, 1.5f),
                    new Vector3f((edge + 11f) / 2f, layer * 0.5f - 0.25f, -10.5f));
        }
        return shape;
    }

    private void advanceOnStairs(CompoundCollisionShape stairs, float x, float z, float vx, float vz,
                                 float floor, float hip) {
        terrain(space, stairs);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        var start = new Vector3f(x, floor + H, z);
        rig.setPhysicsLocation(start);
        rig.enter();
        rig.warp(start);
        rig.root.setPhysicsLocation(new Vector3f(x, floor + hip, z));
        rig.offset = hip - H;
        rig.setMoveIntent(new WorldDirection(vx, vz));
        rig.setMoveSpeedModifier(0f); // 保持主动迈步意图，隔离行走加速。
        rig.root.setLinearVelocity(new Vector3f(vx, 0f, vz));
        step();
    }

    @ParameterizedTest
    @CsvSource({
            "12.427292, -10.320322, -10.201593,  0.760847, 1.500000, 0.677225",
            "15.417355, -11.351241, -20.290094, -0.030066, 0.000000, 1.207109",
            "15.447098, -10.643679, -12.049945,  0.708581, 0.000000, 1.238819",
            "15.437597,  -9.736789, -16.735985,  0.676701, 0.000000, 1.240054",
            "14.490389, -10.912304, -17.324806,  0.292511, 0.500000, 1.202462",
            "15.405529,  -9.487683,  -7.545232, -0.149375, 0.000000, 1.230738",
            "15.546072, -10.929199, -18.067610,  0.305052, 0.000000, 1.212014",
            "15.453805, -10.557302, -10.758178,  0.774042, 0.000000, 0.611291",
            "14.493563, -10.484981, -10.583947,  0.789363, 0.500000, 0.560081",
            "13.450234, -10.401510, -10.388021,  0.774751, 1.000000, 0.612391",
            "15.419232, -11.285821,  -7.155240,  6.930999, 0.000000, 1.228734"
    })
    void crossingTreadRimOnlyChangesMomentumByStepImpulse(float x, float z, float vx, float vz, float floor, float hip) {
        advanceOnStairs(halfSlabStairs(), x, z, vx, vz, floor, hip);
        assertTrue(rig.isSteppedUpThisStep());
        assertEquals(floor + 0.5f, rig.getBottomY(), 0.001f);
        var v = rig.root.getLinearVelocity(null);
        var force = rig.getLastStepForce();
        assertTrue(force.x >= 0f && force.x <= rig.getControllerMass() * 0.75f * -rig.root.getGravity(null).y);
        assertEquals(vx + force.x * DT / rig.getControllerMass(), v.x, 0.001f);
        assertEquals(vz, v.z, 0.001f);
        var position = rig.root.getPhysicsLocation(null);
        assertEquals(x + v.x * DT, position.x, 0.0001f);
        assertEquals(z + vz * DT, position.z, 0.0001f);
    }

    @ParameterizedTest
    @CsvSource({
            "15.417355, -20.290094, -0.030, true",
            "15.417355, -20.290094,  0.001, true",
            "15.417355, -20.290094,  0.004, false",
            "15.401000,  -0.800000,  0.004, false",
            "15.417355, -50.000000,  0.004, false"
    })
    void raisedCylinderChecksClearanceWithinStep(float x, float vx, float penetration, boolean clears) {
        var stairs = halfSlabStairs();
        // 挡板只覆盖抬升后的头部。正值表示本步终点的圆柱伸进挡板的距离。
        float face = x + vx * DT - MechaControlAttr.DEFAULT.radius() + penetration;
        stairs.addChildShape(new BoxCollisionShape(0.05f, 0.1f, 1.5f), new Vector3f(face - 0.05f, 2.66f, -10.5f));
        advanceOnStairs(stairs, x, -11.351241f, vx, 0f, 0f, H);
        assertEquals(clears, rig.isSteppedUpThisStep());
        assertEquals(clears ? 0.5f : 0f, rig.getBottomY(), 0.001f);
        float dv = rig.getLastStepForce().x * DT / rig.getControllerMass();
        assertEquals(clears ? vx + dv : 0f, rig.root.getLinearVelocity(null).x, 0.001f);
    }

    @ParameterizedTest
    @CsvSource({"0.00012, true", "0.0015, true", "0.004, false"})
    void rimRecheckAllowsOnlySolverTolerance(float shortfall, boolean supported) {
        advanceOnStairs(halfSlabStairs(), 15.416f, -10.5f, -2f, 0f, 0f, H);
        assertTrue(rig.isSteppedUpThisStep());
        // 求解后腹部离上沿稍远。超过容差必须丢掉支撑，不能借用前探距离。
        var center = rig.root.getPhysicsLocation(null);
        center.x = 15f + MechaControlAttr.DEFAULT.radius() + shortfall;
        rig.root.setPhysicsLocation(center);
        step();
        assertEquals(supported, rig.isSupported());
        assertFalse(rig.isSteppedUpThisStep());
        if (supported) assertTrue(rig.getSmoothGroundY() < 0.05f);
    }

    private PhysicsRigidBody approachSlab(float gap, float vx, float vy, float vz, float hip) {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(4, 0.25f, 4)), new Vector3f(14, 0.25f, -10));
        shape.addChildShape(new BoxCollisionShape(new Vector3f(1, 0.25f, 2)), new Vector3f(13, 0.75f, -10));
        var terrain = terrain(space, shape);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        float x = 14.4f + gap;
        var start = new Vector3f(x, H + 0.5f, -9.8f);
        rig.setPhysicsLocation(start);
        rig.enter();
        rig.warp(start);
        rig.root.setPhysicsLocation(new Vector3f(x, hip + 0.5f, start.z));
        rig.offset = hip - H;
        rig.setMoveIntent(new WorldDirection(vx, vz));
        rig.setMoveSpeedModifier(0.4f);
        rig.root.setLinearVelocity(new Vector3f(vx, vy, vz));
        step();
        assertTrue(rig.isSteppedUpThisStep());
        assertEquals(1f, rig.getBottomY(), 0.001f);
        return terrain;
    }

    @ParameterizedTest
    @CsvSource({
            "0.030062, -3.368210, -0.525216, -0.029538, 0.678759",
            "0.014569, -1.589379, -0.424628,  0.045386, 0.564860",
            "0.012969, -1.588513,  0.460143,  0.045424, 0.579570",
            "0.016348, -2.048779, -0.817191,  0.052559, 0.611287",
            "0.036390, -3.748656,  0.211567, -0.276101, 0.564311",
            "0.010000, -1.100000,  0.000000,  4.105000, 0.580000"
    })
    void crouchedStepKeepsSupportFromFirstRimContactToFlatTread(float gap, float vx, float vy, float vz, float hip) {
        approachSlab(gap, vx, vy, vz, hip);
        for (int i = 0; i < 40; i++) {
            step();
            assertTrue(rig.isSupported(), "脚底已跨入踏面，不能丢失承重，步 " + i);
            assertTrue(rig.joint.isSupporting());
            assertEquals(1f, rig.getBottomY(), 0.001f);
            assertFalse(rig.isSteppedUpThisStep(), "同一台阶只能抬升一次");
            assertTrue(rig.root.getLinearVelocity(null).y < 0.5f);
        }
        if (Math.abs(vx) > Math.abs(vz)) {
            assertTrue(rig.root.getPhysicsLocation(null).x < 14f);
        } else {
            // 几乎沿棱横移，跨棱动能不足时允许停在边沿，不能消耗沿棱的速度来爬升。
            assertTrue(rig.root.getPhysicsLocation(null).x < 14.4f);
            assertTrue(rig.root.getPhysicsLocation(null).z > -9f);
        }
    }

    @Test
    void jumpingFromTheRimReleasesStepSupport() {
        approachSlab(0.03639f, -3.75f, 0f, 0f, 0.58f);
        rig.setJumpInput(true, false);
        step();
        assertFalse(rig.isSupported());
        assertTrue(rig.getBottomY() > 1f);
        for (int i = 0; i < 6; i++) {
            step();
            assertFalse(rig.joint.isSupporting());
            assertFalse(rig.isSteppedUpThisStep());
        }
    }

    @Test
    void removedSlabCannotKeepSupportingTheRim() {
        var slab = approachSlab(0.03639f, -3.75f, 0f, 0f, 0.58f);
        space.removeCollisionObject(slab);
        step();
        assertFalse(rig.isSupported());
        assertFalse(rig.joint.isSupporting());
        assertTrue(rig.getBottomY() < 1f);
    }

    @Test
    void stoppingAtTheRimKeepsSupportOnlyUntilTheFootWithdraws() {
        approachSlab(0.03639f, -3.75f, 0f, 0f, 0.58f);
        rig.setMoveIntent(WorldDirection.NONE);
        rig.root.setLinearVelocity(Vector3f.ZERO);
        for (int i = 0; i < 10; i++) {
            step();
            assertTrue(rig.isSupported());
            assertEquals(1f, rig.getBottomY(), 0.001f);
        }
        rig.root.setLinearVelocity(new Vector3f(1f, 0, 0));
        step();
        assertTrue(rig.root.getPhysicsLocation(null).x > 14.4f);
        step();
        assertFalse(rig.isSupported());
        assertFalse(rig.joint.isSupporting());
    }

    @Test
    void assemblyPositionIsMassWeightedRelativeToSharedOrigin() {
        var motion = new AssemblyMotion();
        var light = new PhysicsRigidBody(new BoxCollisionShape(0.1f), 20f);
        var heavy = new PhysicsRigidBody(new BoxCollisionShape(0.1f), 60f);
        light.setPhysicsLocation(new Vector3f(1000000f, 10f, -5f));
        heavy.setPhysicsLocation(new Vector3f(1000000f, 10f, 3f));
        motion.add(light);
        motion.add(heavy);
        var position = motion.position(new Vector3f());
        assertEquals(1000000f, position.x, 0f);
        assertEquals(10f, position.y, 1e-5f);
        assertEquals(1f, position.z, 1e-5f);
    }

    @Test
    void turnCenterUsesConnectedMassAndKeepsSmallWorldOffsets() {
        var motion = new AssemblyMotion();
        var light = new PhysicsRigidBody(new BoxCollisionShape(0.1f), 20f);
        var heavy = new PhysicsRigidBody(new BoxCollisionShape(0.1f), 60f);
        var root = new Vec3d(1_000_000, 10, -1_000_000);
        light.setPhysicsLocationDp(root);
        heavy.setPhysicsLocationDp(new Vec3d(root.x + 0.02, 10, root.z - 1));
        motion.add(light);
        motion.add(heavy);
        var offset = new Vec3d();
        motion.centerOffset(root, offset);
        assertEquals(0.015, offset.x, 1e-7);
        assertEquals(-0.75, offset.z, 1e-7);
        motion.clear();
        motion.add(light);
        motion.centerOffset(root, offset);
        assertEquals(0, offset.x);
        assertEquals(0, offset.z);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void airborneFeetFollowAssemblyDisplacementNotPoseOffset(boolean driving) {
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.driving = driving;
        rig.setPhysicsLocation(new Vector3f(0f, H + 5f, 0f));
        rig.offset = 0.2f;
        rig.enter();
        rig.root.setLinearVelocity(new Vector3f(0f, 3f, 0f));
        step();
        float feet = rig.getBottomY();
        for (int i = 0; i < 5; i++) {
            float before = rig.root.getPhysicsLocation(null).y;
            rig.offset = i % 2 == 0 ? 0.35f : 0.1f;
            rig.prePhysicsTick(DT);
            space.update(DT, 0, 0);
            float moved = rig.root.getPhysicsLocation(null).y - before;
            assertEquals(feet + moved, rig.getBottomY(), 1e-5f, "空中底部只随整机位移，不受站高请求影响");
            feet = rig.getBottomY();
        }
        rig.captureSyncState();
        var state = rig.syncState();
        var root = rig.root.getPhysicsLocation(null);
        var center = state.bottomCenterAt(root, 1.2f);
        assertEquals(root.x, center.x, 0f);
        assertEquals(feet + 1.2f, center.y, 1e-5f, "协议中心由逻辑脚底加固定半高组成，不读目标 offset");
        assertEquals(root.z, center.z, 0f);
    }

    @Test
    void rootAboveServoTargetDoesNotReleaseConfirmedSupport() {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(20f, 0.5f, 20f)), new Vector3f(0f, -0.5f, 0f));
        terrain(space, shape);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, H, 0f));
        rig.enter();
        step();
        assertTrue(rig.joint.isSupporting());
        assertTrue(rig.getLoadHeight() > 1.1f);
        rig.root.setPhysicsLocation(new Vector3f(0f, H + 0.05f, 0f));
        rig.root.setLinearVelocity(new Vector3f(0f, 1f, 0f));
        rig.prePhysicsTick(DT);
        assertTrue(rig.isOnGround(), "根高于下限目标不能把已确认的脚下支撑当成击飞释放");
        assertTrue(rig.joint.isSupporting());
    }

    @Test
    void airborneLowWallClipsOnlyIntoWallHorizontalVelocity() {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(10f, 0.75f, 0.5f)), new Vector3f(0f, 0.75f, 0.8f));
        terrain(space, shape);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, 2.3f, 0f));
        rig.enter();
        rig.root.setLinearVelocity(new Vector3f(0f, 0f, 3f));
        for (int i = 0; i < 10; i++) step();
        assertTrue(rig.root.getPhysicsLocation(null).z < 0.2f, "空中低墙必须拦住，不能穿过");
        assertTrue(rig.getLinearVelocity(null).z < 0.2f, "朝墙分速度应被截掉");
        assertFalse(rig.isOnGround(), "低墙阻挡不得制造接地");
        assertFalse(rig.isSteppedUpThisStep());
    }

    @Test
    void idleWalkBrakesSmallRecoilToRest() {
        var floor = new CompoundCollisionShape();
        floor.addChildShape(new BoxCollisionShape(new Vector3f(20f, 0.5f, 20f)), new Vector3f(0f, -0.5f, 0f));
        terrain(space, floor);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, H, 0f));
        rig.enter();
        step();
        assertTrue(rig.isSupported());

        rig.root.applyCentralImpulse(new Vector3f(0f, 0f, -0.009f * rig.root.getMass()));
        step();
        assertTrue(rig.getLastAppliedForce().z > 0f, "微小后坐也应触发反向制动");
        for (int i = 0; i < 100; i++) step();
        assertEquals(0f, rig.root.getLinearVelocity(null).z, 1e-5f, "接地松键后应消散残余速度");
    }

    @Test
    void disabledControllerStopsDriveAssistanceAndSuspendsRootConstraint() {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(20f, 0.5f, 20f)), new Vector3f(0f, -0.5f, 0f));
        terrain(space, shape);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(0f, H, 0f));
        rig.enter();
        step();

        rig.driving = true;
        rig.root.setPhysicsLocation(new Vector3f(0f, H - 0.1f, 0f));
        rig.prePhysicsTick(DT);
        assertTrue(rig.joint.isSupporting(), "行驶应由根约束承重");
        assertFalse(rig.joint.isSuspended());

        rig.setMoveIntent(1f, 0f);
        rig.setJumpInput(true, false);
        rig.state = ControllerState.DISABLED;
        rig.clearActiveControl();
        rig.prePhysicsTick(DT);
        assertTrue(rig.joint.isSuspended(), "disabled controller must free all root axes");
        assertFalse(rig.isMinRootHeightValid());
        assertEquals(0f, rig.getLastAppliedForce().lengthSquared());
        assertEquals(0, rig.getLastEffectiveLoad());
        assertFalse(rig.isSteppedUpThisStep());
        assertFalse(rig.getMoveIntent().present());
        assertFalse(rig.isJumpHeld());

        rig.state = ControllerState.ACTIVE;
        rig.driving = false;
        rig.setDriveInput(List.of(LocomotionAttr.DEFAULT_LEG, LocomotionAttr.DEFAULT_LEG), new double[]{0, 1, 0});
        rig.setMoveIntent(1f, 0f);
        rig.prePhysicsTick(DT);
        assertFalse(rig.joint.isSuspended(), "reactivation must restore the root constraint and servos");
        assertTrue(rig.getLastAppliedForce().lengthSquared() > 0f,
                "reactivation with current move input must apply walk force again");
    }

    private void startNearBlockEdge(boolean jumpHeld) {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(new Vector3f(20f, 0.5f, 20f)), new Vector3f(0f, -0.5f, 0f));
        shape.addChildShape(new BoxCollisionShape(new Vector3f(1f, 0.5f, 0.5f)),
                new Vector3f(11f, 1.5f, -15.5f));
        terrain(space, shape);
        rig = new VirtualCharacterRig(MechaControlAttr.DEFAULT, space);
        rig.setPhysicsLocation(new Vector3f(12.10f, 2.45f, -15.30f));
        rig.enter();
        rig.root.setLinearVelocity(new Vector3f(-5.99f, 0.09f, 0f));
        rig.setJumpInput(jumpHeld, false);
        rig.setMoveIntent(-1f, 0f);
    }

    private void step() {
        rig.prePhysicsTick(DT);
        rig.root.getPhysicsLocation(null);
        space.update(DT, 0, 0);
    }
}
