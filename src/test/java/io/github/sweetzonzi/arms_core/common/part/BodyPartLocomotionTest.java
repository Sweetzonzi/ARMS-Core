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
    void sharedSupportAndOmittedVsZeroLiftPower() {
        var part = new JsonObject();
        var leg = variant();
        part.add("variants", leg);
        leg.add("locomotion", JsonParser.parseString("""
                {"supports":{"foot":{"sub_part":"body","hit_box":"body"}},
                 "walk":{"supports":["foot"],"max_force":215},
                 "drive":{"supports":["foot"],"max_force":310,"brake_force":440}}
                """));
        var attr = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow().locomotion("default");
        assertEquals(3, attr.mask());
        assertEquals(215f, attr.walk().orElseThrow().leg().brakeForce(), "未写 brake_force 继承 max_force");
        assertEquals(300f, attr.walk().orElseThrow().leg().liftPower(), "walk 缺省 lift_power 为 300");
        assertEquals(0f, attr.drive().orElseThrow().leg().liftPower(), "drive 缺省 lift_power 为 0");

        leg.add("locomotion", JsonParser.parseString("{\"walk\":{\"lift_power\":0}}"));
        assertEquals(0f, BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow()
                .locomotion("default").walk().orElseThrow().leg().liftPower(), "显式 0 不被缺省覆盖");

        leg.add("locomotion_modes", JsonParser.parseString("[]"));
        assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent(), "locomotion 与 locomotion_modes 互斥");
    }

    @Test
    void rejectsDanglingOrAmbiguousSupportsAndUnknownModes() {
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
                {"drvie":{}}
                """)) {
            leg.add("locomotion", JsonParser.parseString(invalid));
            assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent(), invalid);
        }
    }
}
