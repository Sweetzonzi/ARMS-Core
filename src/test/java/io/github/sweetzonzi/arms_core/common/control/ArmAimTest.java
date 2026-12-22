package io.github.sweetzonzi.arms_core.common.control;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ArmAimTest {
    @Test
    void reachSelectsElbowFlexionIndependentOfModelScale() {
        assertEquals(0, ArmAimPose.preferredBend(.3f, .4f, 1), .001f);
        assertEquals(Math.PI / 2, ArmAimPose.preferredBend(3, 4, 5f / 7), 1e-5);
        assertEquals(Math.PI / 2, ArmAimPose.preferredBend(.3f, .4f, 5f / 7), 1e-5);
        assertEquals(Math.PI, ArmAimPose.preferredBend(1, 3, .1f), 1e-5);
    }

    @Test
    void preservesNearHitAndLimitsAlongShoulderRay() {
        var pivot = new Vector3f(.3f, .2f, .1f);
        var near = new Vector3f(0, .25f, -.1f);
        var original = new Vector3f(near);
        assertTrue(ArmAim.limitReach(near, pivot, .5f));
        assertTrue(original.equals(near, 1e-6f));
        var far = new Vector3f(-3, 4, 0).add(pivot);
        assertTrue(ArmAim.limitReach(far, pivot, .5f));
        assertTrue(new Vector3f(-.3f, .4f, 0).add(pivot).equals(far, 1e-6f));
        assertFalse(ArmAim.limitReach(new Vector3f(pivot), pivot, .5f));
        assertFalse(ArmAim.limitReach(new Vector3f(Float.NaN), pivot, .5f));
    }

    @Test
    void frameRequiresConnectedShoulderAndValidReach() {
        var frame = JsonParser.parseString("""
                {"core":"base","parts":{"base":{"part":"test:a"},"arm":{"part":"test:b"}},
                 "connections":[{"a":{"member":"base","sub_part":"body","connector":"socket"},
                                 "b":{"member":"arm","sub_part":"upper","connector":"plug"}}]}
                """).getAsJsonObject();
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, frame).getOrThrow().aimArm().isEmpty());
        var arm = JsonParser.parseString("""
                {"sub_part":"body","connector":"socket","hand_bone":"tip","reach":0.8}
                """).getAsJsonObject();
        frame.add("aim_arm", arm);
        var point = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, frame).getOrThrow().aimArm().orElseThrow();
        assertEquals(.8f, point.reach());
        assertTrue(point.muzzleLocator().isEmpty());
        arm.addProperty("muzzle_locator", " ");
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, frame).isError());
        arm.addProperty("muzzle_locator", "barrel");
        var pose = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, frame).getOrThrow().aimArm().orElseThrow();
        assertEquals("barrel", pose.muzzleLocator().orElseThrow());
        arm.addProperty("reach", 1.2f);
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, frame).isError());
        arm.addProperty("reach", .8f);
        arm.addProperty("connector", "missing");
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, frame).isError());
    }
}
