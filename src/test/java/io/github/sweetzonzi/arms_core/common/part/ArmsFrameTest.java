package io.github.sweetzonzi.arms_core.common.part;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** 素体解码约束：允许闭环、拒绝占点冲突与不可达成员、旧字段剥离与度/弧度换算。 */
class ArmsFrameTest {
    @Test
    void descentAssistUsesAPositiveTargetAndRoundTrips() {
        var codec = ArmsFrame.Locomotion.CODEC;
        var json = JsonParser.parseString("{}").getAsJsonObject();
        assertEquals(4f, codec.parse(JsonOps.INSTANCE, json).getOrThrow().descentAssistSpeed());
        json.addProperty("descent_assist_speed", 2.5f);
        var custom = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(2.5f, custom.descentAssistSpeed());
        assertEquals(json, codec.encodeStart(JsonOps.INSTANCE, custom).getOrThrow());
        for (float speed : new float[]{0, -1, Float.POSITIVE_INFINITY, Float.NaN}) {
            json.addProperty("descent_assist_speed", speed);
            assertTrue(codec.parse(JsonOps.INSTANCE, json).isError());
        }
    }

    @Test
    void eyeRejectsBlankOrIncompletePair() {
        var json = JsonParser.parseString("""
                {"eye":{"sub_part":"head","locator":"viewpoint"}}
                """).getAsJsonObject();
        var camera = ArmsFrame.Camera.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(0f, camera.firstPersonOffsetY());
        assertEquals(0f, camera.thirdPersonOffsetY());
        assertEquals(new ArmsFrame.Eye("head", "viewpoint"), camera.eye().orElseThrow());
        assertTrue(camera.eye().orElseThrow().hideSubPart());
        for (String field : new String[]{"sub_part", "locator"}) {
            var invalid = json.deepCopy();
            invalid.getAsJsonObject("eye").addProperty(field, " ");
            assertTrue(ArmsFrame.Camera.CODEC.parse(JsonOps.INSTANCE, invalid).isError());
        }
    }

    @Test
    void transitionsKeepRepeatedTargetsAndRejectUnusableEdges() {
        var json = JsonParser.parseString("""
                {"walk":{"transitions":[{"drive":"event.sprint"},{"drive":"q.ground_speed > 2"}]},
                 "slide":{"transitions":[{"hover":"event.launch"}]},
                 "hover":{"transitions":[{"walk":"q.is_on_ground"}]}}
                """);
        var codec = ArmsFrame.Locomotion.CODEC;
        var decoded = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(2, decoded.walk().transitions().size());
        assertEquals(json, codec.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow());
        for (String edge : new String[]{"{\"walk\":\"event.sprint\"}", "{\"drive\":\"event.\"}", "{\"typo\":\"1\"}"}) {
            var invalid = JsonParser.parseString("{\"walk\":{\"transitions\":[" + edge + "]}}");
            assertTrue(codec.parse(JsonOps.INSTANCE, invalid).isError(), edge);
        }
    }

    @Test
    void openCockpitKeepsThePartThatCarriesItsViewpoint() throws IOException {
        String path = "/spark_modules/arms_core.builtin/arms_core/arms_frames/m18_exosuit.json";
        try (var stream = ArmsFrameTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, path);
            var json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            var frame = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
            var eye = frame.camera().eye().orElseThrow();
            assertEquals(new ArmsFrame.Eye("core", "viewpoint", false), eye);
            var encoded = ArmsFrame.Camera.CODEC.encodeStart(JsonOps.INSTANCE, frame.camera()).getOrThrow();
            assertEquals(frame.camera(), ArmsFrame.Camera.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());
        }
    }

    @Test
    void preservesCyclesStripsLegacyOffsetConvertsUnitsAndRejectsConflicts() {
        var json = JsonParser.parseString("""
                {
                  "core": "torso",
                  "parts": {
                    "torso": {"part": "arms_core:allbody_torso"},
                    "leg": {"part": "arms_core:allbody_thigh", "variant": "left"},
                    "brace": {"part": "machine_max:brace"}
                  },
                  "connections": [
                    {"a":{"member":"torso","sub_part":"body","connector":"hip"},
                     "b":{"member":"leg","sub_part":"body","connector":"hip"}},
                    {"a":{"member":"leg","sub_part":"body","connector":"knee"},
                     "b":{"member":"brace","sub_part":"body","connector":"lower"}},
                    {"a":{"member":"torso","sub_part":"body","connector":"back"},
                     "b":{"member":"brace","sub_part":"body","connector":"upper"}},
                    {"a":{"member":"torso","sub_part":"body","connector":"side"},
                     "b":{"member":"brace","sub_part":"body","connector":"side"}}
                  ]
                }
                """).getAsJsonObject();
        var decoded = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(4, decoded.connections().size());

        // 解码忽略 core_height_offset，编码结果中也应没有该字段。
        json.addProperty("core_height_offset", -0.25f);
        var offsetFrame = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(decoded, offsetFrame);
        assertFalse(ArmsFrame.CODEC.encodeStart(JsonOps.INSTANCE, offsetFrame).getOrThrow()
                .getAsJsonObject().has("core_height_offset"));
        json.remove("core_height_offset");

        // steering_speed 在 JSON 度/秒与内存弧度/秒之间双向换算，并验证侧向 g 限速公式
        json.add("locomotion", JsonParser.parseString("""
                {"walk":{"steering_torque":42,"steering_speed":90,"step_height":0.45},
                 "drive":{"steering_torque":84,"steering_speed":180,"max_lateral_g":2,"lateral_assist":0.5,"step_height":1.2}}
                """));
        var locomotionFrame = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(Math.toRadians(90f), locomotionFrame.locomotion().walk().steeringSpeed(), 1e-6);
        assertEquals(2f * 9.80665f / 10f, locomotionFrame.locomotion().drive().steeringSpeedAt(10f), 1e-5f);
        var control = MechaControlAttr.forCharacter(locomotionFrame.locomotion());
        assertEquals(0.45f, control.stepHeight(false));
        assertEquals(1.2f, control.stepHeight(true));
        var encodedLocomotion = ArmsFrame.CODEC.encodeStart(JsonOps.INSTANCE, locomotionFrame).getOrThrow()
                .getAsJsonObject().getAsJsonObject("locomotion");
        assertEquals(90f, encodedLocomotion.getAsJsonObject("walk").get("steering_speed").getAsFloat(), 1e-4f);
        json.remove("locomotion");

        // 同一部件可有多条边，但端点不能被再次占用，且不可达成员被拒绝
        var edges = json.getAsJsonArray("connections");
        edges.add(edges.get(0).deepCopy());
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
        edges.asList().clear();
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
    }
}
