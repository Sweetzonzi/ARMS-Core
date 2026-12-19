package io.github.sweetzonzi.arms_core.common.entity;

import io.github.sweetzonzi.arms_core.common.ArmsCore;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.Rotations;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArmsEntitySnapshotTest {
    @Test
    void diskSnapshotCarriesVersionIdentityAndBodyAndRejectsMismatchedVersion() {
        UUID assembly = UUID.randomUUID();
        CompoundTag body = new CompoundTag();
        body.putString("marker", "body");
        ArmsEntitySnapshot snapshot = new ArmsEntitySnapshot(ArmsEntitySnapshot.SCHEMA_VERSION, assembly,
                List.of(), body);
        CompoundTag encoded = snapshot.toDiskTag();
        body.putString("marker", "changed");

        ArmsEntitySnapshot decoded = ArmsEntitySnapshot.fromDiskTag(encoded);
        assertEquals(ArmsEntitySnapshot.SCHEMA_VERSION, decoded.schemaVersion());
        assertEquals(assembly, decoded.assemblyId());
        assertEquals("body", decoded.body().getString("marker"));
        assertTrue(encoded.contains("assembly_id"));
        assertTrue(encoded.contains("body"));

        encoded.putInt("schema_version", 999);
        assertThrows(IllegalArgumentException.class, () -> ArmsEntitySnapshot.fromDiskTag(encoded));
    }

    @Test
    void malformedDiskSnapshotIsRejectedBeforeAnyRuntimeCoreExists() {
        CompoundTag missing = new CompoundTag();
        missing.putInt("schema_version", ArmsEntitySnapshot.SCHEMA_VERSION);
        assertThrows(IllegalArgumentException.class, () -> ArmsEntitySnapshot.fromDiskTag(missing));
        CompoundTag wrong = new CompoundTag();
        wrong.putInt("schema_version", 0);
        wrong.putUUID("assembly_id", UUID.randomUUID());
        wrong.put("body", new CompoundTag());
        assertThrows(IllegalArgumentException.class, () -> ArmsEntitySnapshot.fromDiskTag(wrong));
    }

    @Test
    void placementSeedFillsPositionAndYawOnlyWhenInitialValuesAreMissing() {
        UUID assembly = UUID.randomUUID();
        ArmsEntitySnapshot disk = new ArmsEntitySnapshot(ArmsEntitySnapshot.SCHEMA_VERSION, assembly,
                List.of(), new CompoundTag());

        ArmsEntitySnapshot seeded = disk.withPlacementSeed(new Vec3(4.0, 64.0, -3.0), 90f);

        assertEquals(2, seeded.initial().size());
        assertEquals(ArmsCore.DATA_POS.id(), seeded.initial().get(0).id());
        assertEquals(new Vector3f(4f, 65.2f, -3f), seeded.initial().get(0).value());
        assertEquals(ArmsCore.DATA_YAW.id(), seeded.initial().get(1).id());
        assertEquals(90f, ((Rotations) seeded.initial().get(1).value()).getY());
        assertSame(seeded, seeded.withPlacementSeed(new Vec3(0.0, 0.0, 0.0), 0f));
        assertTrue(seeded.initial() != disk.initial());
    }
}
