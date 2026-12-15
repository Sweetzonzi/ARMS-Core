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
        assertEquals(0, BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow().locomotionModes("default"));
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
        assertEquals(3, decoded.locomotionModes("wheel"));
        wheel.add("locomotion_modes", JsonParser.parseString("[\"drvie\"]"));
        assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent());
    }
}
