package io.github.sweetzonzi.arms_core.common.part;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 素体解码约束：允许闭环，拒绝占点冲突和不可达成员。 */
class ArmsFrameTest {
    @Test
    void firstPersonOffsetIsOptionalAndSigned() {
        var json = JsonParser.parseString("""
                {"core":"torso","parts":{"torso":{"part":"arms_core:regular_torso"}},"connections":[]}
                """).getAsJsonObject();
        assertEquals(0.58f, ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().camera().firstPersonOffsetY());
        var camera = new JsonObject();
        json.add("camera", camera);
        assertEquals(ArmsFrame.Camera.DEFAULT, ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow().camera());
        for (float offset : new float[] {-0.25f, 0f, 1.75f}) {
            camera.addProperty("first_person_offset_y", offset);
            var frame = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
            assertEquals(offset, frame.camera().firstPersonOffsetY());
            var encoded = ArmsFrame.CODEC.encodeStart(JsonOps.INSTANCE, frame).getOrThrow();
            assertEquals(frame, ArmsFrame.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow());
        }
    }

    @Test
    void eyeRequiresBothCoreSubPartAndLocatorWithoutChangingCameraHeight() {
        var json = JsonParser.parseString("""
                {"eye":{"sub_part":"head","locator":"viewpoint"}}
                """).getAsJsonObject();
        var camera = ArmsFrame.Camera.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(0.58f, camera.firstPersonOffsetY());
        assertEquals(new ArmsFrame.Eye("head", "viewpoint"), camera.eye().orElseThrow());
        assertEquals(json, ArmsFrame.Camera.CODEC.encodeStart(JsonOps.INSTANCE, camera).getOrThrow());
        assertTrue(ArmsFrame.Camera.DEFAULT.eye().isEmpty());
        for (String field : new String[]{"sub_part", "locator"}) {
            var invalid = json.deepCopy();
            var eye = invalid.getAsJsonObject("eye");
            eye.remove(field);
            assertTrue(ArmsFrame.Camera.CODEC.parse(JsonOps.INSTANCE, invalid).isError());
            eye.addProperty(field, " ");
            assertTrue(ArmsFrame.Camera.CODEC.parse(JsonOps.INSTANCE, invalid).isError());
        }
    }

    @Test
    void rejectsInvalidCameraOffsets() {
        var json = JsonParser.parseString("""
                {"first_person_offset_y":"high"}
                """).getAsJsonObject();
        assertTrue(ArmsFrame.Camera.CODEC.parse(JsonOps.INSTANCE, json).isError());
        for (float offset : new float[] {Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.MAX_VALUE}) {
            json.addProperty("first_person_offset_y", offset);
            assertTrue(ArmsFrame.Camera.CODEC.parse(JsonOps.INSTANCE, json).isError());
        }
    }

    @Test
    void preservesCyclesAndParallelEdges() {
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
        assertEquals("default", decoded.parts().get("torso").variant());
        assertEquals("left", decoded.parts().get("leg").variant());
        assertEquals(500f, decoded.locomotion().walk().steeringTorque());
        assertEquals(Math.toRadians(360f), decoded.locomotion().walk().steeringSpeed(), 1e-5);
        assertEquals(0.6f, decoded.locomotion().walk().stepHeight());
        assertEquals(500f, decoded.locomotion().drive().steeringTorque());
        assertEquals(1.2f, decoded.locomotion().drive().stepHeight());
        var defaultControl = MechaControlAttr.forCharacter(decoded.locomotion());
        assertEquals(0.6f, defaultControl.stepHeight(false));
        assertEquals(1.2f, defaultControl.stepHeight(true));
        var encodedDefault = ArmsFrame.CODEC.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow();
        assertEquals(decoded, ArmsFrame.CODEC.parse(JsonOps.INSTANCE, encodedDefault).getOrThrow());

        json.addProperty("core_height_offset", -0.25f);
        var offsetFrame = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(decoded, offsetFrame, "旧素体残留的静态站高字段不参与解码，也不改变控制参数");
        var reencoded = ArmsFrame.CODEC.encodeStart(JsonOps.INSTANCE, offsetFrame).getOrThrow().getAsJsonObject();
        assertFalse(reencoded.has("core_height_offset"), "重新编码不再写出已删除的静态站高字段");
        json.remove("core_height_offset");

        json.add("locomotion", JsonParser.parseString("""
                {"walk":{"steering_torque":42,"steering_speed":90,"step_height":0.45},
                 "drive":{"steering_torque":84,"steering_speed":180,"step_height":1.2}}
                """));
        var locomotionFrame = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(42f, locomotionFrame.locomotion().walk().steeringTorque());
        assertEquals(Math.toRadians(90f), locomotionFrame.locomotion().walk().steeringSpeed(), 1e-6);
        assertEquals(0.45f, locomotionFrame.locomotion().walk().stepHeight());
        assertEquals(84f, locomotionFrame.locomotion().drive().steeringTorque());
        assertEquals(Math.toRadians(180f), locomotionFrame.locomotion().drive().steeringSpeed(), 1e-6);
        assertEquals(1.2f, locomotionFrame.locomotion().drive().stepHeight());
        var configuredControl = MechaControlAttr.forCharacter(locomotionFrame.locomotion());
        assertEquals(0.45f, configuredControl.stepHeight(false));
        assertEquals(1.2f, configuredControl.stepHeight(true));
        var encodedLocomotion = ArmsFrame.CODEC.encodeStart(JsonOps.INSTANCE, locomotionFrame).getOrThrow()
                .getAsJsonObject().getAsJsonObject("locomotion");
        assertEquals(90f, encodedLocomotion.getAsJsonObject("walk")
                .get("steering_speed").getAsFloat(), 1e-4f, "内容包编码继续使用度每秒");
        json.add("locomotion", JsonParser.parseString("""
                {"walk":{"steering_torque":42,"steering_speed":90},
                 "drive":{"steering_torque":84,"steering_speed":180,
                           "max_lateral_g":2,"lateral_assist":0.5,"step_height":1.2}}
                """));
        locomotionFrame = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
        assertEquals(42f, locomotionFrame.locomotion().walk().steeringTorque());
        assertEquals(Math.toRadians(90f), locomotionFrame.locomotion().walk().steeringSpeed(), 1e-6);
        assertEquals(84f, locomotionFrame.locomotion().drive().steeringTorque());
        assertEquals(Math.toRadians(180f), locomotionFrame.locomotion().drive().steeringSpeed(), 1e-6);
        assertEquals(2f, locomotionFrame.locomotion().drive().maxLateralG());
        assertEquals(0.5f, locomotionFrame.locomotion().drive().lateralAssist());
        assertEquals(1.2f, locomotionFrame.locomotion().drive().stepHeight());
        assertEquals(2f * 9.80665f / 10f,
                locomotionFrame.locomotion().drive().steeringSpeedAt(10f), 1e-5f);
        json.add("locomotion", JsonParser.parseString("""
                {"drive":{"max_lateral_g":2,"lateral_assist":1.1}}
                """));
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
        json.add("locomotion", JsonParser.parseString("{\"walk\":{\"steering_torque\":-1}}"));
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
        json.add("locomotion", JsonParser.parseString("{\"walk\":{\"steering_speed\":-0.1}}"));
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
        json.add("locomotion", JsonParser.parseString("{\"drive\":{\"step_height\":-0.1}}"));
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
        json.remove("locomotion");

        // 同一部件可有多条边，但端点不能被再次占用。
        var edges = json.getAsJsonArray("connections");
        edges.add(edges.get(0).deepCopy());
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
        edges.asList().clear();
        assertTrue(ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).error().isPresent());
    }
}
