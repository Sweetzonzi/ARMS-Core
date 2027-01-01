package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import org.joml.Quaternionf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WalkSupportTest {
    private final LegIk.Frame frame = new LegIk.Frame();
    private final WalkSupport support = new WalkSupport();

    @BeforeEach
    void start() {
        frame.space = new PhysicsSpace(new Vector3f(-20, -20, -20), new Vector3f(20, 20, 20));
        frame.probe = new GroundProbe(MechaControlAttr.DEFAULT);
        frame.dt = .01f;
        frame.range = .6f;
        frame.root.set(0, 1, 0);
    }

    @AfterEach
    void close() { frame.space.destroy(); }

    private void box(float x, float top, float z, float w, float h, float d) {
        var body = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(w, h, d)), 0);
        body.setPhysicsLocation(new Vector3f(x, top - h, z));
        body.setCollisionGroup(CollisionGroups.TERRAIN);
        frame.space.addCollisionObject(body);
    }

    private WalkSole sole(float restX, float radius, float width) {
        var axis = width > 0 ? new org.joml.Vector3f(1, 0, 0) : null;
        var s = new WalkSole(new LocomotionAssembly.SupportShape(new Vector3f[]{new Vector3f()},
                radius, axis, width), new Quaternionf());
        s.restX = restX;
        s.length = 1.5f;
        return s;
    }

    private WalkSole plate() {
        var p = new Vector3f[8];
        for (int i = 0; i < p.length; i++) p[i] = new Vector3f(
                (i & 1) == 0 ? -.25f : .25f, (i & 2) == 0 ? 0 : .2f, (i & 4) == 0 ? -.4f : .4f);
        var s = new WalkSole(new LocomotionAssembly.SupportShape(p, 0), new Quaternionf());
        s.length = 2;
        return s;
    }

    private void sample(boolean continuous, float bottom, WalkSole... soles) {
        support.begin(frame, null, null, bottom, .01f, continuous, true, true, frame.range);
        for (var sole : soles) support.probe(sole, true, 0, 2, 0, false, 0, 0);
        support.finishProbes();
        support.resolve();
    }

    @Test
    void lowerFootCanJoinAnEstablishedStanceInEitherProbeOrder() {
        box(-1, .125f, 0, .4f, 1, 1);
        box(1, 0, 0, .4f, 1, 1);
        for (boolean reverse : new boolean[]{false, true}) {
            var high = sole(1, .1f, 0);
            var low = sole(-1, .1f, 0);
            sample(false, .125f, high, low);
            assertEquals(1, support.count);
            sample(true, .125f, reverse ? low : high, reverse ? high : low);
            assertEquals(2, support.count);
            assertEquals(.0625f, support.ground, GroundProbe.EPSILON);
            assertEquals(0, low.tread, GroundProbe.EPSILON);
        }
    }

    @Test
    void twoMissingFeetCannotCaptureAReachableLowerSurfaceTogether() {
        box(0, 0, 0, 2, .5f, 2);
        sample(true, .4f, sole(1, .1f, 0), sole(-1, .1f, 0));
        assertEquals(0, support.count);
        assertTrue(Float.isNaN(support.ground));
    }

    @Test
    void edgeContactKeepsItsHeightWithoutAddingDownhillGravity() {
        box(0, 0, 0, 2, .5f, 2);
        box(0, .5f, 1, 2, .25f, 1);
        var foot = sole(0, .1f, 0);
        frame.root.z = -.2;
        sample(false, 0, foot);
        frame.root.z = -.08;
        sample(true, 0, foot);
        assertTrue(foot.tread > .4f && foot.tread < .49f);
        assertEquals(1, support.normal.y, 1e-5f);
        assertEquals(0, support.normal.z, 1e-5f);
    }

    @Test
    void slopedTerrainKeepsItsDownhillNormal() {
        var ramp = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(2, .5f, 2)), 0);
        var rotation = new com.jme3.math.Quaternion().fromAngleNormalAxis(.4f, Vector3f.UNIT_X);
        ramp.setPhysicsRotation(rotation);
        var normal = rotation.toRotationMatrix().mult(Vector3f.UNIT_Y, new Vector3f());
        ramp.setPhysicsLocation(normal.mult(-.5f));
        ramp.setCollisionGroup(CollisionGroups.TERRAIN);
        frame.space.addCollisionObject(ramp);
        sample(false, .01f, sole(0, .1f, 0));
        assertEquals(1, support.count);
        assertTrue(normal.distance(support.normal) < 1e-4f);
    }

    @Test
    void centralPillarCannotSupplyTractionOrJumpButTwoBanksCan() {
        var a = sole(1, .1f, 0);
        var b = sole(-1, .1f, 0);
        box(0, 0, 0, .3f, 1, 1);
        sample(false, 0, a, b);
        assertEquals(0, support.count);
        assertTrue(Float.isNaN(support.ground));
        box(-1, 0, 0, .3f, 1, 1);
        box(1, 0, 0, .3f, 1, 1);
        sample(false, 0, b, a);
        assertEquals(2, support.count);
        assertEquals(0, support.fixed);
        assertEquals(0, support.ground, GroundProbe.EPSILON);
        frame.root.z = 3;
        sample(true, 0, b, a);
        assertEquals(0, support.count);
    }

    @Test
    void missingTreadCanRecoverOnTheBankButNotOnTheFloorOfTheRavine() {
        var a = sole(1, .1f, 0);
        var b = sole(-1, .1f, 0);
        box(-1, 0, 0, .3f, 1, 1);
        box(1, -1, 0, .3f, 1, 1);
        sample(false, 0, a, b);
        assertEquals(1, support.count);
        assertTrue(Float.isNaN(b.tread));
        assertFalse(b.reachable(frame, 1, -1, 0, 0));
        assertTrue(b.reachable(frame, -1, 0, 0, 0));
        assertEquals(1, support.count, "候选点不能提前承重");
    }

    @Test
    void actualContactCanBridgeAMissingLocalSurfaceButPreviewCannot() {
        var foot = sole(0, .1f, 0);
        box(.7f, 0, 0, .2f, 1, 1);
        support.begin(frame, null, null, 0, .01f, true, true, true, frame.range);
        support.probe(foot, true, .7f, 0, 0, true, 0, 0);
        support.resolve();
        assertEquals(1, support.fixed);
        assertEquals(1, support.count);
        foot.fixed = false;
        foot.preview = 0;
        support.resolve();
        assertEquals(0, support.count);
        support.begin(frame, null, null, 0, .01f, true, true, true, frame.range);
        support.probe(foot, false, .7f, .2f, 0, true, 0, 0);
        support.resolve();
        assertEquals(0, support.count);
    }

    @Test
    void captureNeedsActualDescentIntoWindow() {
        var foot = sole(0, .1f, 0);
        box(0, 0, 0, 1, 1, 1);
        sample(false, .4f, foot);
        assertEquals(0, support.count);
        sample(false, .01f, foot);
        assertEquals(1, support.count);
        support.begin(frame, null, null, 0, .01f, false, false, true, frame.range);
        support.probe(foot, true, 0, 0, 0, true, 0, 0);
        support.resolve();
        assertEquals(0, support.count);
    }

    @Test
    void fullPlateFindsInteriorBumpAndSweepFindsObstructionBetweenTwoClearEndpoints() {
        var foot = plate();
        box(0, 0, 0, 4, .5f, 4);
        box(.14f, .3f, .17f, .05f, .15f, .05f);
        float y = frame.probe.sole(frame.space, foot, 0, 0, 0, 0, 1, 1, null);
        assertEquals(.3f, y, GroundProbe.EPSILON);
        assertTrue(Float.isFinite(frame.probe.sweepSole(frame.space, foot, 0, .1f, -1, 0, 0, 2, new Vector3f())));
    }

    @Test
    void eachShapeCanTraverseBothSidesOfTheEdgeWithoutDroppingSupport() {
        box(0, 0, 0, 4, .5f, 4);
        box(0, .5f, 1, 2, .25f, 1);
        for (var s : new WalkSole[]{sole(0, .1f, 0), sole(0, .15f, .1f), plate()}) {
            frame.root.z = -1;
            sample(false, 0, s);
            for (int n = 0; n <= 400; n++) {
                frame.root.z = 1 - Math.abs(n - 200) * .01;
                sample(true, support.ground, s);
                assertEquals(1, support.count, s.shape + " z=" + frame.root.z + " n=" + n);
                if (n == 200) assertEquals(.5f, support.ground, GroundProbe.EPSILON);
            }
            assertEquals(0, support.ground, GroundProbe.EPSILON);
        }
    }

    @Test
    void driftReleasesThePhysicalAnchorWhileTheTreadStillCarriesWeight() {
        var foot = sole(0, .1f, 0);
        box(0, 0, 0, 2, 1, 2);
        for (boolean drifting : new boolean[]{false, true, false}) {
            frame.driftWithoutSteps = drifting;
            support.begin(frame, null, null, 0, .01f, true, true, true, frame.range);
            support.probe(foot, true, 0, 0, 0, true, 0, 0);
            support.resolve();
            assertEquals(1, support.count);
            assertEquals(drifting ? 0 : 1, support.fixed);
            assertEquals(drifting, Float.isNaN(foot.anchorY));
        }
    }

    @Test
    void takeoffRevokesBothKindsOfEvidenceEvenIfTheCenterIsStillOverGround() {
        var foot = sole(0, .1f, 0);
        box(0, 0, 0, 2, 1, 2);
        support.begin(frame, null, null, 0, .01f, true, true, true, frame.range);
        support.probe(foot, true, 0, 0, 0, true, 0, 0);
        support.resolve();
        assertEquals(1, support.count);
        assertEquals(1, support.fixed);
        support.separate();
        support.resolve();
        assertTrue(support.enabled());
        assertEquals(0, support.count);
        assertEquals(0, support.fixed);
        support.leave();
        assertFalse(support.enabled());
    }

    @Test
    void predictedRiseChangesTerrainPlanBeforeItChangesSupport() {
        var foot = plate();
        frame.root.z = -.6;
        box(0, 0, 0, 4, .5f, 4);
        box(0, .5f, 1, 2, .25f, 1);
        sample(false, 0, foot);
        sample(true, 0, foot);
        var plan = new WalkStepPlan();
        plan.motion(0, frame.root.z, 0, 0, 1, 0, 0, 0);
        plan.rhythm(null, null, Float.NaN, 1, 1, true, false, frame.dt);
        support.forecast(plan);
        support.resolve();
        assertEquals(0, support.ground, GroundProbe.EPSILON);
        assertTrue(support.terrain > 0 && support.terrain < .5f);
        assertTrue(foot.crossingTime > 0);
        assertEquals(0, support.fixed);
    }

    @Test
    void poweredDriftSeesTheStepAheadWithoutRestartingFootsteps() {
        var foot = plate();
        frame.driftWithoutSteps = true;
        frame.root.z = -.6;
        box(0, 0, 0, 4, .5f, 4);
        box(0, .5f, 1, 2, .25f, 1);
        sample(false, 0, foot);
        sample(true, 0, foot);
        var plan = new WalkStepPlan();
        var legs = List.of(new LegDriveAttr(900, 900, 2, 4, 8, 1, 500, 0));
        plan.trajectory().drive(legs, new double[]{0, 1, 0}, 1, true, 0, 1, 1, 1,
                frame.dt, 100, 1, 981, 9.81f, 0, 0, 0, 0);
        plan.motion(0, frame.root.z, 0, 0, 6f, 0, 0, 0);
        plan.rhythm(null, null, Float.NaN, 1, 1, false, false, frame.dt);
        support.forecast(plan);
        support.resolve();
        assertFalse(plan.travelling());
        assertEquals(0, support.fixed);
        assertEquals(0, support.ground, GroundProbe.EPSILON);
        assertTrue(foot.crossingTime > 0);
        assertTrue(support.terrain > 0);
    }

    @Test
    void brakingSeesOnlyEdgesReachedBeforeRestWithoutStartingTheGaitClock() {
        var foot = plate();
        box(0, 0, 0, 4, .5f, 4);
        box(0, .5f, 1, 2, .25f, 1);
        frame.root.z = -.6;
        sample(false, 0, foot);
        var plan = new WalkStepPlan();
        var legs = List.of(new LegDriveAttr(900, 900, 2, 4, 8, 1, 500, 0));
        for (float speed : new float[]{3f, .1f}) {
            sample(true, 0, foot);
            plan.trajectory().drive(legs, new double[]{0, 1, 0}, -1, false, 0, 0, 1, 1,
                    frame.dt, 100, 1, 981, 9.81f, 0, 0, 0, 0);
            plan.motion(0, frame.root.z, 0, 0, speed, 0, 0, 0);
            plan.rhythm(null, null, Float.NaN, 1, 1, false, false, frame.dt);
            support.forecast(plan);
            support.resolve();
            assertFalse(plan.travelling());
            assertEquals(0, support.ground, GroundProbe.EPSILON);
            assertEquals(speed > 1, Float.isFinite(foot.crossingTime));
            if (speed > 1) {
                plan.trajectory().sample(foot.crossingTime);
                assertEquals(.2f, plan.trajectory().offsetZ, GroundProbe.EPSILON);
                assertTrue(support.terrain > 0);
            } else assertEquals(support.ground, support.terrain);
        }
    }

    @Test
    void withdrawingPreviewBrakesInBothDirectionsBeforeReturningToTheTread() {
        for (float sign : new float[]{-1, 1}) {
            float gap = sign * .4f, previous = -sign * .01f;
            for (int i = 0; i < 100; i++) {
                float delta = SupportHeight.settleDelta(gap, previous, 10f, .01f);
                assertTrue(Math.abs(delta - previous) <= .001001f);
                if (i == 0) assertTrue(delta * previous > 0);
                gap -= delta;
                previous = delta;
            }
            assertEquals(0, gap, 1e-5f);
            assertEquals(0, previous, 1e-5f);
        }
    }

    @Test
    void previewFindsFirstTreadWhenEndpointIsTwoRisersAway() {
        var foot = sole(0, .1f, 0);
        frame.root.z = -.25;
        box(0, 0, 0, 3, .5f, 4);
        box(0, .5f, .25f, 1, .25f, .25f);
        box(0, 1, 1, 1, .5f, .5f);
        sample(false, 0, foot);
        var future = new WalkStepPlan();
        future.rootZ = .8;
        foot.forecast(frame, future, 1);
        assertEquals(.5f, foot.crossingY, GroundProbe.EPSILON);
        assertTrue(foot.preview > 0 && foot.preview < .5f);
        assertEquals(0, foot.tread, GroundProbe.EPSILON);
    }

    @Test
    void twoLegalRisersInsideOneForecastUseTheFirstEdgeInBothDirections() {
        var foot = plate();
        frame.range = 1.2f;
        box(0, 0, 0, 4, .5f, 4);
        box(0, .5f, .25f, 1, .25f, .25f);
        box(0, 1, 1.5f, 1, .5f, 1);
        var future = new WalkStepPlan();
        frame.root.z = -.6;
        sample(false, 0, foot);
        future.rootZ = .3;
        foot.forecast(frame, future, .9f);
        assertEquals(.5f, foot.crossingY, GroundProbe.EPSILON);
        assertEquals(.2f, foot.crossingTime, GroundProbe.EPSILON);
        assertEquals(.25f, foot.preview, GroundProbe.EPSILON);

        frame.root.z = .3;
        sample(false, 1, foot);
        future.rootZ = -.6;
        foot.forecast(frame, future, .9f);
        assertEquals(.5f, foot.crossingY, GroundProbe.EPSILON);
        assertEquals(.2f, foot.crossingTime, GroundProbe.EPSILON);
        assertEquals(.75f, foot.preview, GroundProbe.EPSILON);
    }

    @Test
    void descendingForecastMeasuresDepartureFromThisTreadEvenIfEndpointGrazesTheNextRim() {
        var foot = sole(0, .1f, 0);
        box(0, 0, 0, 3, .5f, 4);
        box(0, .5f, .25f, 1, .25f, .25f);
        box(0, 1, -.5f, 1, .5f, .5f);
        frame.root.z = -.04;
        sample(false, 1, foot);
        assertEquals(1, foot.tread, GroundProbe.EPSILON);
        var future = new WalkStepPlan();
        for (int i = 0; i <= 24; i++) {
            future.rootZ = .47 + i * .01;
            foot.crossingTime = Float.NaN;
            foot.forecast(frame, future, 1);
            assertTrue(foot.crossingTime > 0 && foot.crossingTime < .4, "z=" + future.rootZ);
            assertTrue(foot.preview < 1 && foot.preview >= .5f, "z=" + future.rootZ);
        }
    }

    @Test
    void remoteBanksNeedNoCentralFloorAndCarryTheirOwnTreads() {
        var a = sole(-1, .1f, 0);
        var b = sole(1, .1f, 0);
        box(-1, 0, 0, .35f, .5f, 3);
        box(1, 0, 0, .35f, .5f, 3);
        box(1, .5f, 1, .35f, .25f, 1);
        frame.root.z = -1;
        sample(false, 0, a, b);
        frame.root.z = .5;
        sample(true, 0, b, a);
        assertEquals(.25f, support.ground, GroundProbe.EPSILON);
        assertFalse(support.commonPlane(frame.space, frame.probe, new Vector3f(), Float.POSITIVE_INFINITY,
                0, Vector3f.UNIT_Y));
        sample(true, .25f, a, b);
        assertEquals(2, support.count);
        assertEquals(.25f, support.ground, GroundProbe.EPSILON);
    }

    @Test
    void overheadSlabLeavesTheFloorAvailableOnlyWithEnoughSpaceForTheWholePlate() {
        var foot = plate();
        box(0, 0, 0, 4, .5f, 4);
        box(-1, 1.5f, 0, .5f, .25f, 1);
        box(1, .6f, 0, .5f, .25f, 1);
        assertEquals(0, frame.probe.sole(frame.space, foot, -1, 0, 0, 0, 2, 2, null), GroundProbe.EPSILON);
        assertTrue(Float.isNaN(frame.probe.sole(frame.space, foot, 1, 0, 0, 0, 2, 2, null)));
    }

    @Test
    void stepCapabilityAppliesSeparatelyToEachRiser() {
        var foot = sole(0, .1f, 0);
        box(0, 0, 0, 4, .5f, 4);
        box(-1, 1, 1, .5f, .5f, 1);
        box(1, .5f, .5f, .5f, .25f, .5f);
        box(1, 1, 1.5f, .5f, .5f, .5f);
        foot.tread = 0;
        foot.z = -.5f;
        foot.x = -1;
        assertFalse(foot.reachable(frame, -1, 1, 1.5f, 0));
        foot.x = 1;
        assertTrue(foot.reachable(frame, 1, 1, 1.5f, 0));
    }
}
