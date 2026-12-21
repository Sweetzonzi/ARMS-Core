package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

/** 用真实的足底扫掠、关节和 Bullet 积分验证身体轨迹。固定水平输入，竖直速度由求解器决定。 */
class MechaStepProfileTest {
    private static final float DT = 0.01f;
    private static final float H = 1.2f;
    private final PhysicsSpace space = new PhysicsSpace(new Vector3f(-50, -50, -50), new Vector3f(50, 50, 50));
    private VirtualCharacterRig rig;

    @AfterEach void close() {
        space.destroy();
    }

    private PhysicsRigidBody slab(float x0, float x1, float y0, float y1) {
        var body = new PhysicsRigidBody(new BoxCollisionShape((x1 - x0) / 2f, (y1 - y0) / 2f, 5f), 0f);
        body.setCollisionGroup(CollisionGroups.TERRAIN);
        body.setPhysicsLocation(new Vector3f((x1 + x0) / 2f, (y1 + y0) / 2f, 0f));
        space.addCollisionObject(body);
        return body;
    }

    private void stairs(int count, float width, float height) {
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(8f, 0.5f, 5f), new Vector3f(0f, -0.5f, 0f));
        for (int i = 0; i < count; i++) {
            float x = i * width;
            shape.addChildShape(new BoxCollisionShape((8f - x) * 0.5f, height * 0.5f, 5f),
                    new Vector3f((8f + x) * 0.5f, height * (i + 0.5f), 0f));
        }
        var body = new PhysicsRigidBody(shape, 0f);
        body.setCollisionGroup(CollisionGroups.TERRAIN);
        space.addCollisionObject(body);
    }

    private void start(float x, float y) {
        start(x, y, MechaControlAttr.DEFAULT);
    }

    private void start(float x, float y, MechaControlAttr attr) {
        rig = new VirtualCharacterRig(attr, space);
        rig.setPhysicsLocation(new Vector3f(x, H + y, 0f));
        rig.enter();
        rig.setMoveSpeedModifier(0f);
        tick(0f, 0f);
        assertTrue(rig.isSupported());
    }

    private void tick(float vx, float vz) {
        rig.setMoveIntent(new WorldDirection(vx, vz));
        rig.root.setLinearVelocity(new Vector3f(vx, rig.root.getLinearVelocity(null).y, vz));
        advance();
    }

    private void advance() {
        rig.prePhysicsTick(DT);
        space.update(DT, 0, 0);
    }

    private String sample() {
        return "root=" + rig.root.getPhysicsLocation(null) + " vy=" + rig.root.getLinearVelocity(null).y
                + " ground=" + rig.getGroundY() + " smooth=" + rig.getSmoothGroundY()
                + " " + rig.getGroundProbeTrace().toCsv();
    }

    @ParameterizedTest
    @CsvSource({"1.0, 3, 0", "1.0, -3, 0", "0.5, 4, 0", "0.5, -4, 0", "1.0, 3, 1", "1.0, -3, 1"})
    void followsContinuousStairs(float width, float vx, float vz) {
        stairs(4, width, 0.5f);
        boolean up = vx > 0f;
        start(up ? -0.8f : 3f * width + 0.8f, up ? 0f : 2f);
        float previous = rig.getSmoothGroundY();
        float lastX = rig.root.getPhysicsLocation(null).x;
        int changes = 0;
        for (int i = 0; i < (3f * width + 1.6f) / (Math.abs(vx) * DT); i++) {
            float before = rig.getGroundY();
            float x = rig.root.getPhysicsLocation(null).x;
            tick(vx, vz);
            if (Math.abs(before - rig.getGroundY()) > 0.25f) changes++;
            assertTrue(rig.isSupported(), this::sample);
            assertTrue(rig.joint.isSupporting(), this::sample);
            float delta = rig.getSmoothGroundY() - previous;
            // 半格宽时两条三次曲线重叠，最大斜率为 1.125。下行受重力加速，按实际位移检查。
            float maxDelta = Math.abs(x - lastX) * (width == .5f ? 1.125f : .75f);
            lastX = x;
            assertTrue(Math.abs(delta) <= maxDelta + .001f && (up ? delta : -delta) >= -0.002f,
                    () -> "dy=" + delta + " " + sample());
            assertEquals(rig.getSmoothGroundY() + H, rig.root.getPhysicsLocation(null).y, 0.004f, this::sample);
            assertEquals(0f, rig.root.getLinearVelocity(null).y, 0.05f, this::sample);
            var stepForce = rig.getLastStepForce();
            assertTrue(stepForce.x <= 0f, this::sample);
            assertEquals(vx + stepForce.x * DT / rig.getControllerMass(), rig.root.getLinearVelocity(null).x, 0.002f, this::sample);
            assertEquals(0f, stepForce.z, 0.002f);
            previous = rig.getSmoothGroundY();
        }
        assertEquals(4, changes, this::sample);
        assertEquals(up ? 2f : 0f, previous, 0.003f, this::sample);
    }

    /** 只给一次初速度，持续给定通行方向，台架禁用主动加速。检查真实动能变化。 */
    @ParameterizedTest
    @CsvSource({"false, 5", "false, -5", "true, 5", "true, -4"})
    void stepExchangesHorizontalKineticAndPotentialEnergy(boolean driving, float vx) {
        stairs(1, 1f, .5f);
        boolean up = vx > 0f;
        start(up ? -1f : 1f, up ? 0f : .5f);
        rig.driving = driving;
        rig.setMoveIntent(new WorldDirection(vx, 0f));
        rig.root.setLinearVelocity(new Vector3f(vx, 0f, 0f));
        float g = -rig.root.getGravity(null).y;
        for (int i = 0; i < 55; i++) {
            advance();
            assertTrue(rig.isSupported(), this::sample);
        }
        float v = rig.root.getLinearVelocity(null).x;
        assertEquals(up ? .5f : 0f, rig.getSmoothGroundY(), .002f, this::sample);
        assertEquals(up ? -.5f * g : .5f * g, .5f * (v * v - vx * vx), .05f, this::sample);
        assertEquals(0f, rig.root.getLinearVelocity(null).y, .01f, this::sample);
        assertEquals(0f, rig.getLastStepForce().length(), .001f, this::sample);
    }

    @Test void insufficientMomentumStallsWithoutRollingBack() {
        stairs(1, 1f, .5f);
        start(-.8f, 0f);
        rig.setMoveIntent(new WorldDirection(1f, 0f));
        rig.root.setLinearVelocity(new Vector3f(1.8f, 0f, 0f));
        for (int i = 0; i < 150; ++i) {
            advance();
            assertTrue(rig.isSupported(), this::sample);
            assertTrue(rig.root.getLinearVelocity(null).x >= -.0001f, this::sample);
        }
        assertEquals(0f, rig.root.getLinearVelocity(null).x, .001f, this::sample);
        assertTrue(rig.getSmoothGroundY() > .1f && rig.getSmoothGroundY() < .25f, this::sample);
        float y = rig.getSmoothGroundY();
        rig.setMoveIntent(WorldDirection.NONE);
        for (int i = 0; i < 30; ++i) advance();
        assertEquals(y, rig.getSmoothGroundY(), .001f, this::sample);
    }

    /** 相邻踏面是并排的独立碰撞盒，竖直接缝下另有一整层地基。 */
    @ParameterizedTest
    @CsvSource({"0.5, 4.25", "0.5, -4.25", "0.125, 4.25", "0.125, -4.25"})
    void adjacentColumnsCannotCreateAReverseStep(float rise, float speed) {
        int count = rise == 0.5f ? 8 : 7;
        var shape = new CompoundCollisionShape();
        shape.addChildShape(new BoxCollisionShape(10f, 0.5f, 5f), new Vector3f(2f, -0.5f, 0f));
        for (int i = 0; i < count; i++) {
            float half = (i + 1) * rise * 0.5f;
            float width = i == count - 1 ? 3f : 1f;
            shape.addChildShape(new BoxCollisionShape(width * 0.5f, half, 5f),
                    new Vector3f(i + width * 0.5f, half, 0f));
        }
        var body = new PhysicsRigidBody(shape, 0f);
        body.setCollisionGroup(CollisionGroups.TERRAIN);
        space.addCollisionObject(body);

        boolean up = speed > 0f;
        start(up ? -1f : count, up ? 0f : count * rise);
        for (int i = 0; i < (count + 1) / (Math.abs(speed) * DT); i++) {
            float x = rig.root.getPhysicsLocation(null).x;
            float before = rig.getSmoothGroundY();
            tick(speed, 0f);
            float y = rig.getSmoothGroundY();
            assertTrue(rig.isSupported(), this::sample);
            assertTrue((up ? y - before : before - y) >= -0.001f, this::sample);
            // 一格宽踏面在棱线附近应走完一半落差，三次平滑与直坡最大偏差约为一级的 9.6%。
            float ramp = Math.clamp(x + 0.5f, 0f, (float) count) * rise;
            assertEquals(ramp, y, rise * 0.13f, () -> "x=" + x + " " + sample());
            assertEquals(y + H, rig.root.getPhysicsLocation(null).y, 0.004f, this::sample);
        }
        assertEquals(up ? count * rise : 0f, rig.getSmoothGroundY(), 0.002f);
    }

    /** 松键或反按时，制动距离足以让脚底后缘离开已经探明的上一级。 */
    @ParameterizedTest
    @CsvSource({"0", "1"})
    void brakingOnAKnownDropFollowsActualTravel(float intent) {
        stairs(1, 1f, 0.5f);
        start(0.8f, 0.5f);
        for (int i = 0; i < 20; i++) tick(-4f, 0f);
        float previous = rig.getSmoothGroundY();
        assertEquals(0.25f, previous, 0.04f, this::sample);
        rig.setMoveIntent(new WorldDirection(intent, 0f));
        for (int i = 0; i <= 40; i++) {
            rig.root.setLinearVelocity(new Vector3f(-4f + i * 0.1f, rig.root.getLinearVelocity(null).y, 0f));
            advance();
            float y = rig.getSmoothGroundY();
            assertTrue(rig.isSupported(), this::sample);
            assertTrue(y <= previous + 0.001f && previous - y < 0.04f, this::sample);
            assertEquals(y + H, rig.root.getPhysicsLocation(null).y, 0.004f, this::sample);
            previous = y;
        }
        assertEquals(0f, previous, 0.002f, this::sample);
    }

    @ParameterizedTest
    @CsvSource({"false, 0", "false, 1", "true, 0", "true, 1"})
    void brakingCanSpanSuccessiveDrops(boolean driving, float intent) {
        float rise = driving ? .25f : .5f;
        stairs(4, 1f, rise);
        start(3.8f, 4f * rise);
        rig.driving = driving;
        for (int i = 0; i < 10; ++i) tick(-8f, 0f);
        rig.setMoveIntent(new WorldDirection(intent, 0f));
        // 松键或反按后仍有足够的制动距离跨过后续台阶。
        for (int i = 0; i <= 100; ++i) {
            rig.root.setLinearVelocity(new Vector3f(-8f + .08f * i, rig.root.getLinearVelocity(null).y, 0f));
            advance();
            assertTrue(rig.isSupported(), this::sample);
            assertTrue(rig.joint.isSupporting(), this::sample);
        }
        assertEquals(0f, rig.getSmoothGroundY(), .002f, this::sample);
    }

    @Test void stoppingTurningStrafingAndBackingOutUseTheSameEdge() {
        stairs(1, 1f, 0.5f);
        start(-0.75f, 0f);
        for (int i = 0; i < 25; i++) tick(3f, 0f);
        tick(0f, 0f);
        float paused = rig.getSmoothGroundY();
        assertEquals(0.25f, paused, 0.015f, this::sample);
        rig.setBodyYaw(180f);
        for (int i = 0; i < 30; i++) {
            tick(0f, i < 10 ? 0f : 2f);
            assertEquals(paused, rig.getSmoothGroundY(), 0.002f, this::sample);
            assertEquals(0f, rig.getLastStepForce().length(), .001f, this::sample);
        }
        for (int i = 0; i < 25; i++) {
            tick(-3f, 0f);
            assertTrue(rig.isSupported(), this::sample);
            assertTrue(rig.getSmoothGroundY() <= paused + 0.001f, this::sample);
            paused = rig.getSmoothGroundY();
        }
        assertEquals(0f, paused, 0.002f);
    }

    @ParameterizedTest
    @CsvSource({"1.0, 0", "0.5, 0.3"})
    void excessiveDropOrAGapNeverPullsTheBodyDown(float drop, float gap) {
        slab(-6f, 0f, -1f, drop);
        slab(gap, 6f, -1f, 0f);
        start(-0.75f, drop);
        for (int i = 0; i < 55; i++) {
            tick(3f, 0f);
            if (!rig.isSupported()) {
                assertTrue(Float.isNaN(rig.getSmoothGroundY()));
                assertFalse(rig.joint.isSupporting());
                return;
            }
            assertEquals(drop, rig.root.getPhysicsLocation(null).y - H, 0.01f, this::sample);
        }
        fail("应当真实离地");
    }

    @Test void tallAssemblyCanWalkAFullBlockWithItsOwnStepHeight() {
        stairs(1, 1f, 1f);
        start(-1f, 0f, new MechaControlAttr(0.6f, H * 2, 90f, 1.2f));
        for (int i = 0; i < 50; i++) {
            float y = rig.root.getPhysicsLocation(null).y;
            tick(4f, 0f);
            assertTrue(Math.abs(y - rig.root.getPhysicsLocation(null).y) < 0.085f, this::sample);
        }
        assertEquals(H + 1f, rig.root.getPhysicsLocation(null).y, 0.005f, this::sample);
    }

    @Test void wideControllerDoesNotSkipShortTreadsOnDescent() {
        stairs(4, 0.5f, 0.5f);
        start(2.6f, 2f, new MechaControlAttr(0.65f, H * 2, 90f, 1.2f));
        for (int i = 0; i < 122; i++) {
            float before = rig.getGroundY();
            float previous = rig.getSmoothGroundY();
            tick(-3f, 0f);
            assertTrue(rig.isSupported(), this::sample);
            assertTrue(before - rig.getGroundY() < 0.51f, this::sample);
            assertEquals(previous, rig.getSmoothGroundY(), 0.05f, this::sample);
        }
        assertEquals(0f, rig.getSmoothGroundY(), 0.003f);
    }

    @Test void changingModeAtTheRimCannotLaunchTheBody() {
        stairs(1, 1f, 0.5f);
        start(-0.75f, 0f);
        for (int i = 0; i < 25; i++) tick(3f, 0f);
        for (int i = 0; i < 12; i++) {
            float y = rig.root.getPhysicsLocation(null).y;
            float previous = rig.getSmoothGroundY();
            rig.driving = (i % 2 == 0);
            tick(0f, 0f);
            assertTrue(rig.isSupported(), this::sample);
            assertEquals(previous, rig.getSmoothGroundY(), 0.03f, this::sample);
            assertEquals(y, rig.root.getPhysicsLocation(null).y, 0.03f, this::sample);
        }
        assertEquals(H + 0.25f, rig.root.getPhysicsLocation(null).y, 0.03f, this::sample);
    }

    @ParameterizedTest
    @CsvSource({"0.5, 7", "0.5, -4", "0.125, 7", "0.125, -7", "1.0, 4", "1.0, -2.4"})
    void driveKeepsSupportAcrossStairs(float height, float speed) {
        stairs(4, 1f, height);
        boolean up = speed > 0;
        start(up ? -0.8f : 3.8f, up ? 0f : 4f * height);
        rig.driving = true;
        float previous = rig.getSmoothGroundY();
        int rises = 0;
        for (int i = 0; i < 4.6f / (Math.abs(speed) * DT); i++) {
            tick(speed, 0f);
            assertTrue(rig.isSupported() && rig.joint.isSupporting(), this::sample);
            assertEquals(rig.getSmoothGroundY() + H, rig.root.getPhysicsLocation(null).y, .004f, this::sample);
            assertEquals(0f, rig.root.getLinearVelocity(null).y, .05f, this::sample);
            float dy = rig.getSmoothGroundY() - previous;
            assertTrue(Math.abs(dy) < .1f && (up ? dy : -dy) >= -.002f, this::sample);
            if (rig.isSteppedUpThisStep()) rises++;
            previous += dy;
        }
        assertEquals(up ? 4 : 0, rises);
        assertEquals(up ? 4 * height : 0f, previous, .003f, this::sample);
    }

    @ParameterizedTest
    @CsvSource({"false, 0.5", "true, 0.35", "true, 0.125"})
    void extendingLegsCanStillTransferToTheNextTread(boolean driving, float rise) {
        stairs(2, 1f, rise);
        start(1.8f, 2 * rise);
        rig.driving = driving;
        boolean extendingAtDrop = false;
        for (int i = 0; i < 46; ++i) {
            if (i == 13) rig.offset = 0.2f;
            float ground = rig.getGroundY();
            float vy = rig.root.getLinearVelocity(null).y;
            tick(-6f, 0f);
            assertTrue(rig.isSupported() && rig.joint.isSupporting(), this::sample);
            extendingAtDrop |= ground - rig.getGroundY() > rise * 0.5f && vy > 0.5f;
        }
        assertTrue(extendingAtDrop, this::sample);
        assertEquals(0f, rig.getSmoothGroundY(), 0.002f);
    }

    /** 高速下阶要先驶出上沿，再由 Bullet 处理自由落体。落地前不得获得坡向助力。 */
    @ParameterizedTest
    @CsvSource({"0.5, 7", "1.0, 5", "0.5, 5"})
    void fastDriveLeavesUpperTreadAndLandsOnce(float rise, float speed) {
        stairs(1, 1f, rise);
        start(1f, rise);
        rig.driving = true;
        rig.setMoveIntent(new WorldDirection(-1f, 0f));
        rig.root.setLinearVelocity(new Vector3f(-speed, 0f, 0f));
        float gravity = -rig.root.getGravity(null).y;
        boolean predicted = false, confirmed = false, landed = false;
        int airborneSteps = 0;
        for (int i = 0; i < 85; ++i) {
            float x = rig.root.getPhysicsLocation(null).x;
            advance();
            assertEquals(0f, rig.getLastStepForce().length(), .001f, this::sample);
            assertEquals(-speed, rig.root.getLinearVelocity(null).x, .002f, this::sample);
            if (!rig.isSupported()) {
                assertFalse(landed, this::sample);
                assertTrue(x < -.37f, this::sample);
                assertFalse(rig.joint.isSupporting());
                assertFalse(rig.isMinRootHeightValid());
                assertTrue(Float.isNaN(rig.getSmoothGroundY()), this::sample);
                assertEquals(-gravity * DT * ++airborneSteps, rig.root.getLinearVelocity(null).y, .01f, this::sample);
                confirmed |= rig.isAirConfirmed();
            } else if (airborneSteps == 0) {
                predicted |= rig.getRequiredDropExtension() > rig.getDropSuspensionTravel();
                assertEquals(rise, rig.getSmoothGroundY(), .003f, this::sample);
                assertEquals(H + rise, rig.root.getPhysicsLocation(null).y, .004f, this::sample);
            } else {
                if (!landed) assertTrue(rig.getLandingSpeed() > 2f, this::sample);
                landed = true;
                assertTrue(rig.joint.isSupporting());
                assertEquals(0f, rig.getSmoothGroundY(), .003f, this::sample);
            }
        }
        assertTrue(predicted && confirmed && landed, this::sample);
        assertEquals(Math.sqrt(2f * rise / gravity), airborneSteps * DT, .025, this::sample);
    }

    @Test void suspensionBridgesTheDeficitAndIgnoresTangentialSpeed() {
        stairs(1, 1f, .5f);
        start(.8f, .5f);
        rig.driving = true;
        boolean extended = false;
        for (int i = 0; i < 40; ++i) {
            tick(-4f, 7f);
            assertTrue(rig.isSupported(), this::sample);
            if (Float.isFinite(rig.getRequiredDropExtension())) {
                assertEquals(.5f - 9.81f / 32f, rig.getRequiredDropExtension(), .003f);
                assertEquals(.24f, rig.getDropSuspensionTravel(), .001f);
                extended = true;
            }
        }
        assertTrue(extended);
        assertEquals(0f, rig.getSmoothGroundY(), .002f);
    }

    @ParameterizedTest
    @CsvSource({"0, false", "-0.4, true"})
    void availableTravelScalesWithEntryStance(float offset, boolean expectAir) {
        stairs(1, 1f, .5f);
        start(.8f, .5f);
        rig.driving = true;
        rig.offset = offset;
        for (int i = 0; i < 60; i++) tick(0f, 0f);
        boolean airborne = false;
        for (int i = 0; i < 36; i++) {
            tick(-4f, 0f);
            airborne |= !rig.isSupported();
            // 入阶后改变站高，已选择的这一阶不能切换轨迹。
            if (i == 12) rig.offset = -.4f - offset;
            if (Float.isFinite(rig.getDropSuspensionTravel())) {
                assertEquals((H + offset) * .2f, rig.getDropSuspensionTravel(), .001f);
            }
        }
        assertEquals(expectAir, airborne, this::sample);
    }

    @Test void switchingToWalkBeforeTheDropRestoresTracking() {
        stairs(1, 1f, .5f);
        start(.8f, .5f);
        rig.driving = true;
        for (int i = 0; i < 6; ++i) tick(-7f, 0f);
        assertTrue(rig.getRequiredDropExtension() > rig.getDropSuspensionTravel());
        rig.driving = false;
        for (int i = 0; i < 24; ++i) {
            tick(-7f, 0f);
            assertTrue(rig.isSupported(), this::sample);
            assertTrue(Float.isNaN(rig.getDropSuspensionTravel()));
        }
        assertEquals(0f, rig.getSmoothGroundY(), .002f);
    }

    @Test void stoppingBeforeRimCancelsFastDeparture() {
        stairs(1, 1f, .5f);
        start(.8f, .5f);
        rig.driving = true;
        for (int i = 0; i < 7; ++i) tick(-8f, 0f);
        assertTrue(rig.getRequiredDropExtension() > rig.getDropSuspensionTravel());
        for (int i = 0; i < 20; ++i) tick(0f, 0f);
        assertEquals(.5f, rig.getSmoothGroundY(), .002f);
        for (int i = 0; i < 60; ++i) {
            tick(-2f, 0f);
            assertTrue(rig.isSupported(), this::sample);
        }
        assertEquals(0f, rig.getSmoothGroundY(), .002f);
    }

    @Test void jumpInterruptsTheTransitionBeforeAnyExtraDisplacement() {
        stairs(1, 1f, 0.5f);
        start(-0.75f, 0f);
        for (int i = 0; i < 22; i++) tick(3f, 0f);
        var before = rig.root.getPhysicsLocation(null);
        rig.setJumpInput(true, false);
        rig.prePhysicsTick(DT);
        assertFalse(rig.isSupported());
        assertFalse(rig.joint.isSupporting());
        assertTrue(Float.isNaN(rig.getSmoothGroundY()));
        assertEquals(before.y, rig.root.getPhysicsLocation(null).y, 1e-6f);
        assertTrue(rig.root.getLinearVelocity(null).y > 0f);
    }

    @Test void externalLaunchImmediatelyLeavesTheStep() {
        stairs(1, 1f, 0.5f);
        start(-0.75f, 0f);
        for (int i = 0; i < 22; i++) tick(3f, 0f);
        assertTrue(rig.isSupported());
        float y = rig.root.getPhysicsLocation(null).y;
        rig.root.setLinearVelocity(new Vector3f(3f, 6f, 0f));
        rig.prePhysicsTick(DT);
        assertFalse(rig.isSupported(), this::sample);
        assertFalse(rig.joint.isSupporting());
        assertTrue(Float.isNaN(rig.getSmoothGroundY()));
        assertEquals(y, rig.root.getPhysicsLocation(null).y);
        assertEquals(6f, rig.root.getLinearVelocity(null).y);
    }

    @Test void knockbackWithoutInputCannotAcquireALowerTread() {
        stairs(1, 1f, 0.5f);
        start(0.8f, 0.5f);
        for (int i = 0; i < 50; i++) {
            rig.root.setLinearVelocity(new Vector3f(-3f, 0f, 0f));
            advance();
            if (!rig.isSupported()) {
                assertTrue(Float.isNaN(rig.getSmoothGroundY()));
                assertTrue(rig.root.getPhysicsLocation(null).y > H + 0.45f);
                return;
            }
        }
        fail("被动移出平台应当离地");
    }

    @Test void blockedHeadroomDoesNotAuthorizePreLift() {
        stairs(1, 1f, 0.5f);
        slab(-3f, 3f, 2.65f, 3f);
        start(-0.85f, 0f);
        for (int i = 0; i < 35; i++) {
            tick(3f, 0f);
            assertFalse(rig.isSteppedUpThisStep());
            assertEquals(0f, rig.getSmoothGroundY(), 0.001f, this::sample);
            assertEquals(H, rig.root.getPhysicsLocation(null).y, 0.002f);
        }
        assertTrue(rig.root.getPhysicsLocation(null).x <= -0.39f);
    }

    @Test void removalAndWarpCancelTheProfile() {
        slab(-5f, 5f, -1f, 0f);
        var top = slab(0f, 5f, 0f, 0.5f);
        start(-0.75f, 0f);
        for (int i = 0; i < 22; i++) tick(3f, 0f);
        assertEquals(0.5f, rig.getGroundY(), 0.002f);
        space.removeCollisionObject(top);
        tick(3f, 0f);
        assertFalse(rig.isSupported());
        assertTrue(Float.isNaN(rig.getSmoothGroundY()));
        rig.warp(new Vector3f(-2f, H, 0f));
        tick(0f, 0f);
        assertEquals(0f, rig.getSmoothGroundY(), 0.001f);
    }
}
