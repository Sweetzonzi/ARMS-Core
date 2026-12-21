package io.github.sweetzonzi.arms_core.common.part;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.animation.model.origin.OUVUnion;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyPartLocomotionTest {
    private static final ModelIndex MODEL = new ModelIndex("part", ResourceLocation.parse("test:locomotion"));

    @BeforeEach void registerModel() {
        var cube = new OCube(Vec3.ZERO, new Vec3(1, 1, 1), Vec3.ZERO, Vec3.ZERO, 0.0,
                new OUVUnion(new Vec2(0, 0), null), false, 16, 16);
        var bones = new LinkedHashMap<String, OBone>();
        bones.put("body", new OBone("body", null, Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(), List.of(cube), null));
        OModel.getORIGINS().put(MODEL, new OModel(16, 16, bones));
    }

    @AfterEach void unregisterModel() {
        OModel.getORIGINS().remove(MODEL);
    }

    private static JsonObject variant() {
        return JsonParser.parseString("""
                {"model":"test:locomotion", "sub_parts":{"body":{
                  "start_bone":"body", "mass":1, "block_collision":"false",
                  "hit_boxes":{"body":{"type":"box"}}
                }}}
                """).getAsJsonObject();
    }

    @Test
    void bothVariantShapesKeepTheirOwnModesThroughTheCodec() {
        var part = new JsonObject();
        var leg = variant();
        part.add("variants", leg);
        part.addProperty("gravity_factor", 2.5);
        var single = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow();
        assertEquals(0, single.locomotionModes("default"));
        assertEquals(2.5f, single.getGravityFactor());
        leg.add("locomotion_modes", JsonParser.parseString("[\"walk\"]"));
        assertEquals(1, BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow().locomotionModes("default"));
        var wheel = variant();
        wheel.add("locomotion_modes", JsonParser.parseString("[\"drive\",\"walk\",\"drive\"]"));
        var variants = new JsonObject();
        variants.add("ordinary", leg);
        variants.add("wheel", wheel);
        part.add("variants", variants);
        var type = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow();
        var encoded = BodyPartType.CODEC.encodeStart(JsonOps.INSTANCE, type).getOrThrow();
        var decoded = BodyPartType.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(1, decoded.locomotionModes("ordinary"));
        assertEquals(300f, decoded.locomotion("ordinary").walk().orElseThrow().leg().liftPower());
        assertEquals(3, decoded.locomotionModes("wheel"));
        assertEquals(2.5f, decoded.getGravityFactor());
        wheel.add("locomotion_modes", JsonParser.parseString("[\"drvie\"]"));
        assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent());
    }

    @Test
    void sharedSupportAndWalkParametersSurviveRoundTrip() {
        var part = new JsonObject();
        var leg = variant();
        part.add("variants", leg);
        leg.add("locomotion", JsonParser.parseString("""
                {"supports":{"foot":{"sub_part":"body","hit_box":"body"}},
                 "walk":{"supports":["foot"],"max_force":215,"brake_assist":0.4,"lift_power":173},
                 "drive":{"supports":["foot"],"max_force":310,"brake_force":440,"jog_speed":9}}
                """));
        var type = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow();
        var encoded = BodyPartType.CODEC.encodeStart(JsonOps.INSTANCE, type).getOrThrow();
        var decoded = BodyPartType.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        var attr = decoded.locomotion("default");
        assertEquals(3, attr.mask());
        assertEquals("body", attr.supports().get("foot").hitBox());
        assertEquals(type.locomotion("default"), attr);
        assertEquals(215f, attr.walk().orElseThrow().leg().maxForce());
        assertEquals(173f, attr.walk().orElseThrow().leg().liftPower());
        assertEquals(0f, attr.drive().orElseThrow().leg().liftPower());
        assertEquals(215f, attr.walk().orElseThrow().leg().brakeForce());
        assertEquals(310f, attr.drive().orElseThrow().leg().maxForce());
        assertEquals(440f, attr.drive().orElseThrow().leg().brakeForce());
        assertEquals(9f, attr.drive().orElseThrow().leg().jogSpeed());
        assertEquals(0.4f, attr.walk().orElseThrow().leg().brakeAssist());
        assertEquals(4.317f, attr.walk().orElseThrow().leg().jogSpeed());
        leg.add("locomotion_modes", JsonParser.parseString("[]"));
        assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent());
    }

    @Test
    void walkDistinguishesOmittedAndZeroLiftPower() {
        var part = new JsonObject();
        var leg = variant();
        part.add("variants", leg);
        leg.add("locomotion", JsonParser.parseString("{\"walk\":{}}"));
        var defaults = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow();
        assertEquals(300f, defaults.locomotion("default").walk().orElseThrow().leg().liftPower());
        leg.add("locomotion", JsonParser.parseString("{\"walk\":{\"lift_power\":0}}"));
        var zero = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow();
        assertEquals(0f, zero.locomotion("default").walk().orElseThrow().leg().liftPower());
    }

    @Test
    void rejectsBadParametersAndAmbiguousSupport() {
        var part = new JsonObject();
        var leg = variant();
        part.add("variants", leg);
        for (var invalid : List.of("""
                {"drive":{"supports":["missing"]}}
                """, """
                {"walk":{},"supports":{"bad":{"sub_part":"body","locator":"foot"}}}
                """, """
                {"walk":{},"supports":{"bad":{"sub_part":"body","locator":"foot","hit_box":"body"}}}
                """, """
                {"drive":{},"supports":{"bad":{"sub_part":"body"}}}
                """, """
                {"walk":{"sprint_speed":0}}
                """, """
                {"walk":{"lift_power":-1}}
                """, """
                {"walk":{"max_force":-1}}
                """, """
                {"walk":{"brake_assist":2}}
                """, """
                {"drive":{"brake_force":-1}}
                """, """
                {"drvie":{}}
                """)) {
            leg.add("locomotion", JsonParser.parseString(invalid));
            assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent(), invalid);
        }
    }
}
