package io.github.sweetzonzi.arms_core.common.part;

import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.ConnectionData;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ArmsBodyDataTest {
    private static BodyPartData part(UUID uuid) {
        return new BodyPartData(ResourceLocation.parse("arms_core:minimal_body"), "body", uuid.toString(),
                "default", 0.5f, "default", Map.of(), 0f);
    }

    @Test void bodyPartStalenessRoundTripsAndDefaultsForLegacyData() {
        var source = new BodyPartData(ResourceLocation.parse("arms_core:minimal_body"), "body",
                UUID.randomUUID().toString(), "default", 1f, "default", Map.of(), 0.35f);
        var encoded = BodyPartData.CODEC.encodeStart(JsonOps.INSTANCE, source).getOrThrow().getAsJsonObject();
        var decoded = BodyPartData.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(0.35f, decoded.staleness, 0.0001f);

        var legacy = encoded.deepCopy();
        legacy.remove("staleness");
        var legacyDecoded = BodyPartData.CODEC.parse(JsonOps.INSTANCE, legacy).getOrThrow();
        assertEquals(0f, legacyDecoded.staleness, 0.0001f);
    }

    @Test void compositionRejectsAmbiguousIdentities() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID assembly = UUID.randomUUID();
        ArmsBodyData data = new ArmsBodyData(assembly, "sample", second, List.of(part(first), part(second)),
                List.of(), Optional.empty());
        assertTrue(data.validate().isSuccess());
        assertTrue(new ArmsBodyData(assembly, "", first, List.of(part(first), part(first)), List.of(), Optional.empty())
                .validate().error().isPresent());
        assertTrue(new ArmsBodyData(assembly, "", second, List.of(part(first)), List.of(), Optional.empty())
                .validate().error().isPresent());
        assertTrue(new ArmsBodyData(assembly, "", null, List.of(part(first)), List.of(), Optional.empty())
                .validate().error().isPresent());
        assertTrue(new ArmsBodyData(assembly, "", first, List.of(), List.of(), Optional.empty())
                .validate().error().isPresent());
        assertTrue(ArmsBodyData.codec(false).parse(JsonOps.INSTANCE, JsonParser.parseString("{}")).error().isPresent());
    }

    @Test void connectionUuidRecordsRemainStringEncodedAndValidateAsMembers() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        var frame = new PosRot(new Transform());
        var connection = new ConnectionData(first, "body", "advanced", frame,
                second, "body", "simple", frame);
        var body = new ArmsBodyData(UUID.randomUUID(), "sample", first, List.of(part(first), part(second)),
                List.of(connection), Optional.empty());

        assertTrue(body.validate().isSuccess());
        var encoded = ConnectionData.CODEC.encodeStart(JsonOps.INSTANCE, connection).getOrThrow().getAsJsonObject();
        assertTrue(encoded.getAsJsonPrimitive("partUuidA").isString());
        assertTrue(encoded.getAsJsonPrimitive("partUuidS").isString());

        var decoded = ConnectionData.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
        assertEquals(first, decoded.getPartUuidA());
        assertEquals(second, decoded.getPartUuidS());
    }

    @Test void assemblyIdentityIsRequiredByCodec() {
        UUID assembly = UUID.randomUUID();
        UUID core = UUID.randomUUID();
        assertEquals(assembly, new ArmsBodyData(assembly, "persistent", core, List.of(),
                List.of(), Optional.empty()).assemblyId());
        var withoutId = com.google.gson.JsonParser.parseString(
                "{\"name\":\"persistent\",\"core_part\":[0,0,0,0],\"parts\":[],\"connections\":[]}").getAsJsonObject();
        assertTrue(ArmsBodyData.codec(false).parse(JsonOps.INSTANCE, withoutId).error().isPresent());
    }

    @Test void collisionModelIsOneBoneOneCubeWithoutUvOrTextureAssets() throws Exception {
        try (var input = getClass().getResourceAsStream(
                "/spark_modules/arms_core.builtin/arms_core/models/part/minimal_body.json")) {
            assertNotNull(input);
            var root = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
            var geometry = root.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject();
            var bones = geometry.getAsJsonArray("bones");
            assertEquals(1, bones.size());
            assertEquals("body", bones.get(0).getAsJsonObject().get("name").getAsString());
            var cubes = bones.get(0).getAsJsonObject().getAsJsonArray("cubes");
            assertEquals(1, cubes.size());
            assertFalse(cubes.get(0).getAsJsonObject().has("uv"));
            assertFalse(root.has("textures"));
        }
    }
}
