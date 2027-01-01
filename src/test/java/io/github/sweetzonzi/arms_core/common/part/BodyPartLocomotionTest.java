package io.github.sweetzonzi.arms_core.common.part;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.animation.model.origin.OUVUnion;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        assertEquals(LocomotionAttr.DEFAULT_LEG, decoded.locomotion("ordinary").walk().orElseThrow().leg());
        assertEquals(3, decoded.locomotionModes("wheel"));
        assertEquals(Gait.ALL_GEARS, decoded.locomotion("wheel").drive().orElseThrow().leg().gaitMask());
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
                 "walk":{"supports":["foot"],"max_force":215,"walk_speed":2},
                 "drive":{"supports":["foot"],"max_force":310,"brake_force":440,"jog_speed":8}}
                """));
        var attr = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow().locomotion("default");
        assertEquals(3, attr.mask());
        assertEquals(215f, attr.walk().orElseThrow().leg().brakeForce(), "未写 brake_force 继承 max_force");
        assertEquals(300f, attr.walk().orElseThrow().leg().liftPower(), "walk 缺省 lift_power 为 300");
        assertEquals(0f, attr.drive().orElseThrow().leg().liftPower(), "drive 缺省 lift_power 为 0");

        leg.add("locomotion", JsonParser.parseString("{\"walk\":{\"jog_speed\":4,\"lift_power\":0}}"));
        assertEquals(0f, BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow()
                .locomotion("default").walk().orElseThrow().leg().liftPower(), "显式 0 不被缺省覆盖");

        leg.add("locomotion_modes", JsonParser.parseString("[]"));
        assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent(), "locomotion 与 locomotion_modes 互斥");
    }

    /** 单测线程验证各腿变体独立配置足音，未配置的动作保持静音，非法资源名拒绝加载。 */
    @Test
    void walkSoundsBelongToTheirLegVariant() {
        var part = new JsonObject();
        var variants = new JsonObject();
        part.add("variants", variants);
        var left = variant();
        left.add("locomotion", JsonParser.parseString("""
                {"walk":{"walk_speed":2,"sounds":{"step":"test:sole","land":"test:touch","heavy_land":"test:drop"}}}
                """));
        var right = variant();
        right.add("locomotion", JsonParser.parseString("{\"walk\":{\"walk_speed\":2}}"));
        variants.add("left", left);
        variants.add("right", right);
        var decoded = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow();
        var encoded = BodyPartType.CODEC.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow();
        var roundTrip = BodyPartType.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        var sounds = roundTrip.locomotion("left").walk().orElseThrow().sounds();
        assertEquals("test:sole", sounds.sound(MotionEvent.Kind.STEP).orElseThrow().getLocation().toString());
        assertEquals("test:touch", sounds.land().orElseThrow().getLocation().toString());
        assertEquals("test:drop", sounds.heavyLand().orElseThrow().getLocation().toString());
        assertTrue(sounds.sound(MotionEvent.Kind.JUMP).isEmpty());
        assertTrue(roundTrip.locomotion("right").walk().orElseThrow().sounds().step().isEmpty());
        left.getAsJsonObject("locomotion").getAsJsonObject("walk").getAsJsonObject("sounds")
                .addProperty("step", "test:invalid name");
        assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent());
    }

    @Test
    void pushOffIsSharedAcrossGroundModesAndRejectsUnusableForces() {
        var codec = LocomotionAttr.FIELDS.codec();
        var config = JsonParser.parseString("""
                {"locomotion":{"walk":{"jog_speed":4},"drive":{"jog_speed":10}}}
                """).getAsJsonObject();
        var modes = config.getAsJsonObject("locomotion");
        var plain = codec.parse(JsonOps.INSTANCE, config).getOrThrow();
        assertEquals(LocomotionAttr.PushOff.NONE, plain.pushOff());
        modes.add("push_off", JsonParser.parseString("""
                {"horizontal_impulse":400,"vertical_impulse":180,"dodge_angle":12,"boost_force":225}
                """));
        var attr = codec.parse(JsonOps.INSTANCE, config).getOrThrow();
        assertEquals(new LocomotionAttr.PushOff(400, 180, 12, 225), attr.pushOff());
        assertEquals(plain.mask(), attr.mask());
        assertEquals(attr, codec.parse(JsonOps.INSTANCE, codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow()).getOrThrow());
        for (String invalid : List.of("{\"vertical_impulse\":-1}", "{\"horizontal_impulse\":-1}",
                "{\"vertical_impulse\":1,\"boost_force\":-1}", "{\"boost_force\":10}",
                "{\"horizontal_impulse\":1,\"dodge_angle\":90}", "{\"dodge_angle\":15}")) {
            modes.add("push_off", JsonParser.parseString(invalid));
            assertTrue(codec.parse(JsonOps.INSTANCE, config).isError(), invalid);
        }
        modes.remove("walk");
        modes.remove("drive");
        modes.add("hover", JsonParser.parseString("{\"ground_effect_force\":300,\"ground_effect_height\":2}"));
        modes.add("push_off", JsonParser.parseString("{\"vertical_impulse\":5}"));
        assertTrue(codec.parse(JsonOps.INSTANCE, config).isError());
    }

    @Test
    void groundModesKeepExactlyTheirDeclaredGearsEvenAtDefaultSpeeds() {
        var codec = LocomotionAttr.FIELDS.codec();
        for (int mask = 1; mask <= Gait.ALL_GEARS; mask++) {
            var config = new JsonObject();
            var modes = new JsonObject();
            config.add("locomotion", modes);
            int driveMask = Gait.ALL_GEARS + 1 - mask;
            modes.add("walk", speeds(mask, 1.6f, 4.317f, 5.612f));
            modes.add("drive", speeds(driveMask, 3f, 10f, 20f));
            var attr = codec.parse(JsonOps.INSTANCE, config).getOrThrow();
            assertEquals(mask, attr.walk().orElseThrow().leg().gaitMask());
            assertEquals(driveMask, attr.drive().orElseThrow().leg().gaitMask());
            var encoded = codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow();
            assertEquals(config, encoded);
            assertEquals(attr, codec.parse(JsonOps.INSTANCE, encoded).getOrThrow());
        }
    }

    private static JsonObject speeds(int mask, float creep, float jog, float sprint) {
        var fields = new JsonObject();
        if ((mask & 1) != 0) fields.addProperty("walk_speed", creep);
        if ((mask & 2) != 0) fields.addProperty("jog_speed", jog);
        if ((mask & 4) != 0) fields.addProperty("sprint_speed", sprint);
        return fields;
    }

    @Test
    void groundModesRequireAtLeastOneGearAndFinitePositiveSpeeds() {
        var codec = LocomotionAttr.FIELDS.codec();
        for (var name : List.of("walk", "drive")) {
            var config = new JsonObject();
            var modes = new JsonObject();
            config.add("locomotion", modes);
            var fields = new JsonObject();
            modes.add(name, fields);
            assertTrue(codec.parse(JsonOps.INSTANCE, config).isError());
            fields.addProperty("max_force", 350f);
            assertTrue(codec.parse(JsonOps.INSTANCE, config).isError());
            for (var field : List.of("walk_speed", "jog_speed", "sprint_speed")) {
                fields.addProperty("jog_speed", 5f);
                for (float value : new float[]{0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
                    fields.addProperty(field, value);
                    assertTrue(codec.parse(JsonOps.INSTANCE, config).isError(), config::toString);
                }
                fields.remove(field);
            }
        }
    }

    /** 测试线程校验同一命中框在各模式下的倍率、缺省值、显式零和编解码边界。 */
    @Test
    void supportFrictionScalesRoundTripAcrossModes() {
        var codec = LocomotionAttr.FIELDS.codec();
        var input = JsonParser.parseString("""
                {"locomotion":{
                  "supports":{
                    "step":{"sub_part":"shin","hit_box":"base","friction_scale":2.5},
                    "tire":{"sub_part":"shin","hit_box":"base","friction_scale":0.75},
                    "skid":{"sub_part":"shin","hit_box":"base","friction_scale":0},
                    "probe":{"sub_part":"shin","hit_box":"base"}},
                  "walk":{"supports":["step"],"jog_speed":3},
                  "drive":{"supports":["tire"],"jog_speed":5},
                  "slide":{"supports":["skid","probe"]}}}
                """).getAsJsonObject();
        var attr = codec.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertEquals(2.5f, attr.supports().get("step").frictionScale());
        assertEquals(0.75f, attr.supports().get("tire").frictionScale());
        assertEquals(0f, attr.supports().get("skid").frictionScale());
        assertEquals(1f, attr.supports().get("probe").frictionScale());
        var encoded = codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow();
        assertEquals(attr, codec.parse(JsonOps.INSTANCE, encoded).getOrThrow());

        var step = input.getAsJsonObject("locomotion").getAsJsonObject("supports").getAsJsonObject("step");
        for (var invalid : List.of("-1", "1e100", "true", "\"bad\"")) {
            step.add("friction_scale", JsonParser.parseString(invalid));
            assertTrue(codec.parse(JsonOps.INSTANCE, input).isError(), invalid);
        }
    }

    @Test
    void rejectsDanglingOrAmbiguousSupportsAndUnknownModes() {
        var part = new JsonObject();
        var leg = variant();
        part.add("variants", leg);
        for (var invalid : List.of("""
                {"drive":{"supports":["missing"],"jog_speed":10}}
                """, """
                {"slide":{"supports":["missing"]}}
                """, """
                {"hover":{"ground_effect_force":300,"ground_effect_height":0}}
                """, """
                {"hover":{"ground_effect_force":300,"ground_effect_height":2,"over_water":2}}
                """, """
                {"hover":{"lift_force":0,"max_force":0}}
                """, """
                {"hover":{"lift_force":900,"ground_effect_force":200}}
                """, """
                {"hover":{"lift_force":900,"ceiling":0,"ceiling_mode":"agl"}}
                """, """
                {"walk":{"jog_speed":4},"supports":{"bad":{"sub_part":"body","locator":"foot"}}}
                """, """
                {"walk":{"jog_speed":4},"supports":{"bad":{"sub_part":"body","locator":"foot","hit_box":"body"}}}
                """, """
                {"drive":{"jog_speed":10},"supports":{"bad":{"sub_part":"body"}}}
                """, """
                {"drvie":{}}
                """)) {
            leg.add("locomotion", JsonParser.parseString(invalid));
            assertTrue(BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).error().isPresent(), invalid);
        }
    }

    @Test
    void pureGroundEffectUnlocksHoverAndKeepsItsSurfaceAndDriveSettings() {
        var part = new JsonObject();
        var variant = variant();
        part.add("variants", variant);
        variant.add("locomotion", JsonParser.parseString("""
                {
                  "hover":{
                    "ground_effect_force":900,
                    "ground_effect_height":1.4,
                    "over_water":false,
                    "max_force":420,
                    "jog_speed":12.0,
                    "sprint_speed":22.0,
                    "brake_force":160,
                    "brake_assist":0.2,
                    "max_tilt_angle":12,
                    "underwater_efficiency":0.35
                  }
                }
                """));
        var parsed = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow();
        var encoded = BodyPartType.CODEC.encodeStart(JsonOps.INSTANCE, parsed).getOrThrow();
        var decoded = BodyPartType.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        var attr = decoded.locomotion("default");
        assertEquals(LocomotionMode.HOVER.bit(), attr.mask());
        var cushion = attr.hover().orElseThrow().hover();
        assertEquals(0f, cushion.liftForce());
        assertEquals(900f, cushion.groundEffectForce());
        assertEquals(1.4f, cushion.groundEffectHeight());
        assertFalse(cushion.overWater());
        assertEquals(0.35f, cushion.underwaterEfficiency());
        assertEquals(0f, cushion.horizontal().dragLimit());
        assertEquals(160f, cushion.horizontal().brakeForce());
        assertEquals(12f, cushion.horizontal().maxTiltAngle());

        variant.add("locomotion", JsonParser.parseString("""
                {"hover":{"ground_effect_force":900,"ground_effect_height":1.4}}
                """));
        var verticalOnly = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow().locomotion("default");
        assertEquals(LocomotionMode.HOVER.bit(), verticalOnly.mask());
        assertTrue(verticalOnly.hover().orElseThrow().hover().overWater());
    }

    @Test
    void mixedHoverCodecRoundTripsAndHorizontalBoosterDoesNotUnlockModeAlone() {
        var part = new JsonObject();
        var variant = variant();
        part.add("variants", variant);
        variant.add("locomotion", JsonParser.parseString("""
                {
                  "hover":{
                    "lift_force":1250,
                    "climb_speed":6.0,
                    "descent_speed":8.0,
                    "ceiling":180.0,
                    "ceiling_mode":"altitude",
                    "ground_effect_force":220,
                    "ground_effect_height":2.5,
                    "max_tilt_angle":30,
                    "underwater_efficiency":0.6,
                    "jog_speed":14.0,
                    "sprint_speed":24.0
                  }
                }
                """));
        var parsed = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow();
        var encoded = BodyPartType.CODEC.encodeStart(JsonOps.INSTANCE, parsed).getOrThrow();
        var decoded = BodyPartType.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        var attr = decoded.locomotion("default");
        assertEquals(LocomotionMode.HOVER.bit(), attr.mask());
        var hover = attr.hover().orElseThrow().hover();
        assertEquals(1250f, hover.liftForce());
        assertEquals(8.0f, hover.descentSpeed());
        assertEquals(180f, hover.ceiling());
        assertEquals(220f, hover.groundEffectForce());
        assertEquals(0.6f, hover.underwaterEfficiency());
        assertTrue(Float.isNaN(hover.horizontal().brakeForce()), "省略 brake_force 应保留 NaN 自动模式");

        // 纯水平推进挂件（lift_force = 0, max_force > 0）：合法但不单独授予悬浮能力位，且 underwater_efficiency 默认 0。
        variant.add("locomotion", JsonParser.parseString("""
                {"hover":{"max_force":500,"sprint_speed":30}}
                """));
        var booster = BodyPartType.CODEC.parse(JsonOps.INSTANCE, part).getOrThrow().locomotion("default");
        assertEquals(0, booster.mask());
        assertTrue(booster.hover().isPresent());
        assertEquals(0f, booster.hover().get().hover().underwaterEfficiency());
    }
}
