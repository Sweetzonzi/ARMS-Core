package io.github.sweetzonzi.arms_core.common.part;

import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.assembly.ConnectionData;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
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

    /** 无世界测试线程在未装载内容定义时读写非 UUID 排序的成员，核心位于列表中间。 */
    @Test void diskKeepsInstallationOrderWithoutLoadedDefinitions() {
        UUID core = new UUID(0L, 1L);
        var parts = List.of(part(new UUID(0L, 3L)), part(core), part(new UUID(0L, 2L)));
        var data = new ArmsBodyData(UUID.randomUUID(), "ordered", core, List.copyOf(parts), List.of(), Optional.empty());
        var tag = (CompoundTag) ArmsBodyData.DISK_CODEC.encodeStart(NbtOps.INSTANCE, data).getOrThrow();
        var restored = ArmsBodyData.DISK_CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
        assertEquals(data.assemblyId(), restored.assemblyId());
        assertEquals(core, restored.corePartId());
        assertEquals(parts.stream().map(p -> p.uuid).toList(), restored.parts().stream().map(p -> p.uuid).toList());
        assertEquals(tag, ArmsBodyData.DISK_CODEC.encodeStart(NbtOps.INSTANCE, restored).getOrThrow());
        tag.getList("parts", Tag.TAG_COMPOUND).getCompound(0).putString("kind", "unknown");
        assertTrue(ArmsBodyData.DISK_CODEC.parse(NbtOps.INSTANCE, tag).error().isPresent());
    }

    /** 无世界测试线程验证机体和核心成员的身份缺失时，附件在解码边界拒绝输入。 */
    @Test void diskRequiresAssemblyAndCoreIdentity() {
        var id = UUID.randomUUID();
        var data = new ArmsBodyData(UUID.randomUUID(), "body", id, List.of(part(id)), List.of(), Optional.empty());
        var tag = (CompoundTag) ArmsBodyData.DISK_CODEC.encodeStart(NbtOps.INSTANCE, data).getOrThrow();
        for (var key : List.of("assembly_id", "core_part", "parts")) {
            var input = tag.copy();
            input.remove(key);
            assertTrue(ArmsBodyData.DISK_CODEC.parse(NbtOps.INSTANCE, input).error().isPresent(), key);
        }
        tag.putUUID("core_part", UUID.randomUUID());
        assertTrue(ArmsBodyData.DISK_CODEC.parse(NbtOps.INSTANCE, tag).error().isPresent());
    }

    /** 无世界测试线程验证待入场附件独立于来源标签以及供网络裁剪的输出标签。 */
    @Test void pendingBodyOwnsItsDiskTag() {
        var id = UUID.randomUUID();
        var data = new ArmsBodyData(UUID.randomUUID(), "body", id, List.of(part(id)), List.of(), Optional.empty());
        var tag = (CompoundTag) ArmsBodyData.DISK_CODEC.encodeStart(NbtOps.INSTANCE, data).getOrThrow();
        var expected = tag.copy();
        var pending = ArmsBodyData.DISK_CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
        tag.remove("parts");
        var outgoing = (CompoundTag) ArmsBodyData.DISK_CODEC.encodeStart(NbtOps.INSTANCE, pending).getOrThrow();
        assertEquals(expected, outgoing);
        outgoing.getList("parts", Tag.TAG_COMPOUND).getCompound(0).remove("kind");
        assertEquals(expected, ArmsBodyData.DISK_CODEC.encodeStart(NbtOps.INSTANCE, pending).getOrThrow());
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
