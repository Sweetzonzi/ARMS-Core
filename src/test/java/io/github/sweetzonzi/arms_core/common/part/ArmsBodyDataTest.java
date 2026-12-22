package io.github.sweetzonzi.arms_core.common.part;

import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.assembly.ConnectionData;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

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
}
