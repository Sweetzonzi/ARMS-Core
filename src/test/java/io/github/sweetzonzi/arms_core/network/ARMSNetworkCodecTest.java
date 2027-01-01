package io.github.sweetzonzi.arms_core.network;

import net.minecraft.world.phys.Vec3;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreCreatePayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsAssemblySyncPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload;
import io.github.sweetzonzi.arms_core.network.payload.MechaAcceptedInputPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.Rotations;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 四个载荷的编解码往返测试。
 * <p>
 * 用 {@link RegistryAccess#EMPTY} 作为维度注册表：本模组的载荷只用到维度 {@code ResourceKey}
 * 的编解码，不需要真实的维度注册表内容。
 *
 * @author Sweetzonzi
 */
class ARMSNetworkCodecTest {

    /**
     * 造一个只用于编解码往返的缓冲。
     * <p>
     * 连接类型取 {@link ConnectionType#OTHER}：本测试不经过真实连接，也不涉及任何按对端平台分支的
     * 编解码路径，只验证编解码与取值。这里用带连接上下文的三参数重载，因为不带上下文的那条
     * 在 NeoForge 里标了 {@code @Deprecated}（`net.minecraft.network.RegistryFriendlyByteBuf`，
     * 见 `build/moddev/artifacts` 下的 neoforge sources jar）。
     */
    private static RegistryFriendlyByteBuf newBuffer() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
    }

    @Test
    void inputPayloadRoundTripsWorldDirections() {
        MechaInputPayload original = new MechaInputPayload(
                UUID.randomUUID(), new WorldDirection(3, 4), new WorldDirection(-1, 0),
                new Vec3(0, .5, 1), new Vec3(-.25, .5, -1),
                MechaInputPayload.BIT_AIM | MechaInputPayload.BIT_INTERACT
                        | MechaInputPayload.BIT_JUMP | MechaInputPayload.BIT_TRY_SPRINT,
                7, 1 << MechaEvent.DODGE.ordinal(), new WorldDirection(0, -1));

        RegistryFriendlyByteBuf buffer = newBuffer();
        MechaInputPayload.STREAM_CODEC.encode(buffer, original);
        MechaInputPayload decoded = MechaInputPayload.STREAM_CODEC.decode(buffer);

        assertEquals(original.coreId(), decoded.coreId());
        assertEquals(original.moveWorld(), decoded.moveWorld());
        assertEquals(original.facingWorld(), decoded.facingWorld());
        assertEquals(original.lookWorld(), decoded.lookWorld());
        assertEquals(original.glanceWorld(), decoded.glanceWorld());
        assertEquals(original.dodgeWorld(), decoded.dodgeWorld());
        assertEquals(original.keyFlags(), decoded.keyFlags());
        assertEquals(original.eventSeq(), decoded.eventSeq());
        assertEquals(original.eventBits(), decoded.eventBits());
    }

    @Test
    void directionalDriveKeysSurviveTheInputCodecIndependentlyOfWeaponsAndPitch() {
        int forward = MechaInputPayload.BIT_DRIVE_FORWARD;
        int back = MechaInputPayload.BIT_DRIVE_BACKWARD;
        for (int bits : new int[]{forward, back, 0, forward | back}) {
            int flags = bits | MechaInputPayload.BIT_AIM | MechaInputPayload.BIT_WEAPON_4_FIRE;
            var packet = new MechaInputPayload(UUID.randomUUID(), new WorldDirection(1, 0), WorldDirection.NONE,
                    new Vec3(0, 1, 0), Vec3.ZERO, flags, 7, 0, WorldDirection.NONE);
            var buffer = newBuffer();
            try {
                MechaInputPayload.STREAM_CODEC.encode(buffer, packet);
                var decoded = MechaInputPayload.STREAM_CODEC.decode(buffer);
                assertEquals(bits == forward ? 1 : bits == back ? -1 : 0, decoded.driveLongitudinal());
                assertEquals(8, decoded.weaponTriggerMask());
                assertEquals(packet, decoded);
                assertEquals(0, buffer.readableBytes());
            } finally {
                buffer.release();
            }
        }
    }

    @Test
    void acceptedInputPayloadRoundTripsRawInputOnly() {
        int mask = (1 << 0) | (1 << 2) | (1 << 3);
        MechaAcceptedInputPayload original = new MechaAcceptedInputPayload(
                UUID.randomUUID(), 42, mask, new Vec3(0.25, -0.5, 0.75));
        RegistryFriendlyByteBuf buffer = newBuffer();
        MechaAcceptedInputPayload.STREAM_CODEC.encode(buffer, original);
        MechaAcceptedInputPayload decoded = MechaAcceptedInputPayload.STREAM_CODEC.decode(buffer);
        assertEquals(original, decoded);
        assertEquals(mask, decoded.weaponTriggerMask());
        assertTrue(decoded.isSlotHeld(io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection.Slot.WEAPON_1));
        assertFalse(decoded.isSlotHeld(io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection.Slot.WEAPON_2));
        assertTrue(decoded.isSlotHeld(io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection.Slot.WEAPON_3));
        assertTrue(decoded.isSlotHeld(io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection.Slot.WEAPON_4));
        assertTrue(decoded.hasObservation());

        MechaAcceptedInputPayload cleared = new MechaAcceptedInputPayload(
                original.coreId(), 42, 0, Vec3.ZERO);
        RegistryFriendlyByteBuf clearBuffer = newBuffer();
        MechaAcceptedInputPayload.STREAM_CODEC.encode(clearBuffer, cleared);
        MechaAcceptedInputPayload decodedClear = MechaAcceptedInputPayload.STREAM_CODEC.decode(clearBuffer);
        assertEquals(cleared, decodedClear);
        assertEquals(0, decodedClear.weaponTriggerMask());
        assertFalse(decodedClear.hasObservation());
    }

    @Test
    void syncPayloadRoundTripsSyncedEntityData() {
        // 用真实的 ArmsCore accessor，同时检查字段编号与序列化器。
        List<SynchedEntityData.DataValue<?>> dirty = List.of(
                SynchedEntityData.DataValue.create(ArmsCore.DATA_POS, new Vector3f(1.5f, -2.5f, 3.5f)),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_POSTURE, "crouch"),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_DODGE_DIRECTION, DodgeDirection.LEFT.id()),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_WALK_RATE, 0.75f),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_OPERATOR_MODE, "combat"),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_COMBAT_POSE, CombatPose.AIM.id()));
        var connector = new AssemblySync.Connector(6, List.of(new SynchedEntityData.DataValue<>(
                0, net.minecraft.network.syncher.EntityDataSerializers.FLOAT, 0f)));
        var member = new AssemblySync.Entry(103, List.of(dirty.getFirst()), List.of(connector), 0.5f, null);
        ArmsAssemblySyncPayload original = new ArmsAssemblySyncPayload(ArmsCoreCreatePayload.NO_HOST_ENTITY,
                new AssemblySync(UUID.randomUUID(), List.of(member)), dirty,
                List.of(MotionEvent.JUMP, MotionEvent.HIP_FIRE, MotionEvent.LAND, MotionEvent.AIM_FIRE), true);

        RegistryFriendlyByteBuf buffer = newBuffer();
        ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, original);
        ArmsAssemblySyncPayload decoded = ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer);

        assertEquals(original.common(), decoded.common());
        assertEquals(original.entityId(), decoded.entityId());
        assertEquals(original.events(), decoded.events());
        assertTrue(decoded.reset());
        assertEquals(0, buffer.readableBytes());
        assertEquals(6, decoded.dirty().size());
        assertEquals(ArmsCore.DATA_POS.id(), decoded.dirty().get(0).id());
        assertEquals(new Vector3f(1.5f, -2.5f, 3.5f), decoded.dirty().get(0).value());
        assertEquals(ArmsCore.DATA_POSTURE.id(), decoded.dirty().get(1).id());
        assertEquals("crouch", decoded.dirty().get(1).value());
        assertEquals(ArmsCore.DATA_DODGE_DIRECTION.id(), decoded.dirty().get(2).id());
        assertEquals(DodgeDirection.LEFT.id(), decoded.dirty().get(2).value());
        assertEquals(ArmsCore.DATA_WALK_RATE.id(), decoded.dirty().get(3).id());
        assertEquals(0.75f, decoded.dirty().get(3).value());
        assertEquals(ArmsCore.DATA_OPERATOR_MODE.id(), decoded.dirty().get(4).id());
        assertEquals("combat", decoded.dirty().get(4).value());
        assertEquals(ArmsCore.DATA_COMBAT_POSE.id(), decoded.dirty().get(5).id());
        assertEquals(CombatPose.AIM, CombatPose.fromId((byte) decoded.dirty().get(5).value()));
    }

    @Test
    void steadyHeartbeatCarriesNoAnimationProgressOrEvents() {
        var buffer = newBuffer();
        var original = new ArmsAssemblySyncPayload(ArmsCoreCreatePayload.NO_HOST_ENTITY,
                new AssemblySync(UUID.randomUUID(), true, List.of()), List.of(), List.of(), false);
        ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, original);
        assertEquals(1 + 16 + 1 + 1 + 1, buffer.readableBytes(), "壳地址、UUID、成员数、字段终结符和空事件头");
        assertEquals(original, ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer));
    }

    @Test
    void phaseBytesShareTheMotionHeaderAndAreSelfContained() {
        var buffer = newBuffer();
        try {
            var common = new AssemblySync(UUID.randomUUID(), true, List.of());
            for (int legs : new int[]{2, 3, 4, 6, 8, 32}) {
                byte[] data = new byte[legs + 1];
                for (int i = 0; i < data.length; i++) data[i] = (byte) (255 - i * 63);
                var phases = ByteImmutableList.of(data);
                var packet = new ArmsAssemblySyncPayload(ArmsCoreCreatePayload.NO_HOST_ENTITY,
                        common, List.of(), List.of(), false, phases);
                ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, packet);
                if (legs < 31) assertEquals(20 + 1 + legs, buffer.readableBytes());
                assertEquals(packet, ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
                var events = List.of(MotionEvent.JUMP, MotionEvent.LAND);
                SyncedDataCodec.writeMotionBatch(buffer, events, true, phases);
                assertEquals(new SyncedDataCodec.MotionBatch(events, true, phases),
                        SyncedDataCodec.readMotionBatch(buffer));
                assertFalse(buffer.isReadable());
            }
            buffer.writeVarInt(3 << 2);
            buffer.writeShort(0);
            assertThrows(IllegalArgumentException.class, () -> SyncedDataCodec.readMotionBatch(buffer));
        } finally {
            buffer.release();
        }
    }

    /** 单测线程验证足端与动作共用变长整数，常用双足事件各占一字节。 */
    @Test
    void indexedFootSoundsRideTheOrderedMotionBatch() {
        var buffer = newBuffer();
        try {
            var events = List.of(new MotionEvent(MotionEvent.Kind.STEP, 0),
                    new MotionEvent(MotionEvent.Kind.STEP, 1), MotionEvent.JUMP,
                    new MotionEvent(MotionEvent.Kind.LAND, 1), MotionEvent.HIP_FIRE,
                    new MotionEvent(MotionEvent.Kind.HEAVY_LAND, 0), MotionEvent.LAND);
            SyncedDataCodec.writeMotionBatch(buffer, events, false, ByteImmutableList.of());
            assertEquals(2 + events.size(), buffer.readableBytes(), "事件头、事件数与逐个动作");
            assertEquals(events, SyncedDataCodec.readMotionBatch(buffer).events());
            var packet = new ArmsAssemblySyncPayload(ArmsCoreCreatePayload.NO_HOST_ENTITY,
                    new AssemblySync(UUID.randomUUID(), true, List.of()), List.of(),
                    List.of(new MotionEvent(MotionEvent.Kind.STEP, 32), MotionEvent.AIM_FIRE), false);
            ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, packet);
            assertEquals(packet, ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    /** 单测线程确认收包拒绝负值、未知动作、无足端脚步及附带足端的起跳。 */
    @Test
    void invalidFootEventEncodingsFailAtDecode() {
        var buffer = newBuffer();
        try {
            for (int code : new int[]{-1, 7, MotionEvent.Kind.STEP.ordinal(), 8 | MotionEvent.Kind.JUMP.ordinal()}) {
                buffer.writeVarInt(2);
                buffer.writeVarInt(1);
                buffer.writeVarInt(code);
                assertThrows(IllegalArgumentException.class, () -> SyncedDataCodec.readMotionBatch(buffer));
                assertFalse(buffer.isReadable());
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    void directionChangesAndReleaseCanRideARepeatedPose() {
        var sync = new AssemblySync(UUID.randomUUID(), true, List.of());
        var buffer = newBuffer();
        for (var direction : List.of(new WorldDirection(1, 0), new WorldDirection(-1, 0),
                new WorldDirection(-3, 4), new WorldDirection(1, -2), WorldDirection.NONE)) {
            var value = SynchedEntityData.DataValue.create(ArmsCore.DATA_MOVE_INTENT, direction.packed());
            var packet = new ArmsAssemblySyncPayload(ArmsCoreCreatePayload.NO_HOST_ENTITY, sync,
                    List.of(value), List.of(), false);
            ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, packet);
            var decoded = ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer);
            assertEquals(packet, decoded);
            var move = WorldDirection.unpack((int) decoded.dirty().getFirst().value());
            assertEquals(direction.present(), move.present());
            assertEquals(direction.x(), move.x(), 1f / Short.MAX_VALUE);
            assertEquals(direction.z(), move.z(), 1f / Short.MAX_VALUE);
        }
        assertEquals(0, WorldDirection.NONE.packed());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void createPayloadCarriesFullInitialState() {
        List<SynchedEntityData.DataValue<?>> initial = List.of(
                SynchedEntityData.DataValue.create(ArmsCore.DATA_YAW, new Rotations(0f, 90f, 0f)),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_GAIT, "dodge"),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_ENERGY, 42f),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_LOCOMOTION_MODE, "drive"),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_LOCOMOTION_MODES, 3),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_DODGE_DIRECTION, DodgeDirection.BACK.id()),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_MOVE_INTENT, new WorldDirection(0, -1).packed()));
        ArmsCoreCreatePayload original = new ArmsCoreCreatePayload(
                ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("minecraft:overworld")),
                UUID.randomUUID(), 42, initial, new net.minecraft.nbt.CompoundTag());

        RegistryFriendlyByteBuf buffer = newBuffer();
        ArmsCoreCreatePayload.STREAM_CODEC.encode(buffer, original);
        ArmsCoreCreatePayload decoded = ArmsCoreCreatePayload.STREAM_CODEC.decode(buffer);

        assertEquals(original.dimension(), decoded.dimension());
        assertEquals(original.coreId(), decoded.coreId());
        assertEquals(42, decoded.hostEntityId());
        assertNotNull(decoded.initial());
        assertEquals(initial, decoded.initial());
        assertEquals(new WorldDirection(0, -1), WorldDirection.unpack((int) decoded.initial().getLast().value()));
        assertEquals("dodge", decoded.initial().get(1).value());
        assertEquals(DodgeDirection.BACK.id(), decoded.initial().get(5).value());
        assertEquals("drive", decoded.initial().get(3).value());
        assertEquals(3, decoded.initial().get(4).value());
        assertEquals(42f, decoded.initial().get(2).value());
    }

    @Test
    void createPayloadToleratesAllDefaults() {
        // 服务端上全部字段都等于默认值时 getNonDefaultValues() 返回 null，
        // 客户端应保持默认值而不是抛异常
        ArmsCoreCreatePayload original = new ArmsCoreCreatePayload(
                ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("minecraft:overworld")),
                UUID.randomUUID(), ArmsCoreCreatePayload.NO_HOST_ENTITY, null, new net.minecraft.nbt.CompoundTag());

        RegistryFriendlyByteBuf buffer = newBuffer();
        ArmsCoreCreatePayload.STREAM_CODEC.encode(buffer, original);
        ArmsCoreCreatePayload decoded = ArmsCoreCreatePayload.STREAM_CODEC.decode(buffer);

        assertNull(decoded.initial());
        assertEquals(ArmsCoreCreatePayload.NO_HOST_ENTITY, decoded.hostEntityId());
    }

    @Test
    void createPayloadCarriesBodyCompositionAfterSyncedFields() {
        var body = new net.minecraft.nbt.CompoundTag();
        body.putString("name", "body composition");
        var original = new ArmsCoreCreatePayload(Level.OVERWORLD, UUID.randomUUID(), 17, null, body);
        body.putString("name", "caller changed");
        RegistryFriendlyByteBuf buffer = newBuffer();
        ArmsCoreCreatePayload.STREAM_CODEC.encode(buffer, original);
        var decoded = ArmsCoreCreatePayload.STREAM_CODEC.decode(buffer);
        assertEquals("body composition", decoded.body().getString("name"));
        assertEquals(0, buffer.readableBytes());
    }

    /** 空方向不能吞掉下一包的起始字节。 */
    @Test
    void continuousInputOmitsDodgeDirection() {
        var buffer = newBuffer();
        var input = new MechaInputPayload(UUID.randomUUID(), WorldDirection.NONE, WorldDirection.NONE, Vec3.ZERO, Vec3.ZERO,
                0, 0, 0, WorldDirection.NONE);
        MechaInputPayload.STREAM_CODEC.encode(buffer, input);
        buffer.writeInt(42);
        assertEquals(input, MechaInputPayload.STREAM_CODEC.decode(buffer));
        assertEquals(42, buffer.readInt());
    }

    @Test
    void flightPitchIsIndependentOfWeaponAimAndDodge() {
        var packet = new MechaInputPayload(UUID.randomUUID(), WorldDirection.NONE, new WorldDirection(1, 0),
                new Vec3(0, 0, 1), Vec3.ZERO, MechaInputPayload.BIT_FLIGHT_VIEW, 8,
                (1 << MechaEvent.TOGGLE_FLIGHT.ordinal()) | (1 << MechaEvent.DODGE.ordinal()),
                new WorldDirection(0, -1), -67.5f);
        var buffer = newBuffer();
        try {
            MechaInputPayload.STREAM_CODEC.encode(buffer, packet);
            assertEquals(packet, MechaInputPayload.STREAM_CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
