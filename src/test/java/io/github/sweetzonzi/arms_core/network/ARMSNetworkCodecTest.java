package io.github.sweetzonzi.arms_core.network;

import net.minecraft.world.phys.Vec3;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreCreatePayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreRemovePayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsAssemblySyncPayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsEntityMirrorReadyPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload;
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

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 四个载荷的编解码往返测试。
 * <p>
 * 承载这些包的是 TCP 语义的连接，格式错配的表现是「连不上」或「解出乱数据」，
 * 而不是崩溃；如果不在这里固定住字段顺序，将来任何一次字段调整都只能靠实机联调发现。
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
     * 编解码路径，只验证字段顺序与取值。这里用带连接上下文的三参数重载，因为不带上下文的那条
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
    void inputPayloadEventBitsMapToTheRightEnum() {
        MechaInputPayload payload = new MechaInputPayload(
                UUID.randomUUID(), WorldDirection.NONE, WorldDirection.NONE, Vec3.ZERO, Vec3.ZERO, 0, 1,
                (1 << MechaEvent.DODGE.ordinal()) | (1 << MechaEvent.JUMP_RELEASE.ordinal()), new WorldDirection(1, 0));

        assertTrue(payload.hasEvent(MechaEvent.DODGE));
        assertTrue(payload.hasEvent(MechaEvent.JUMP_RELEASE));
        assertFalse(payload.hasEvent(MechaEvent.STUN));
    }

    /**
     * 事件位序即 {@link MechaEvent#ordinal()}，因此枚举只能追加。
     * <p>
     * 中间插入会让该位置之后的位全部平移：老客户端发来的 {@code DODGE} 位会在新服务端解成别的
     * 事件，而两端都看不出错。这份清单把顺序钉死，改动它必须同时提升
     * {@link ARMSNetwork#PROTOCOL_VERSION}。
     */
    @Test
    void eventOrdinalsAreAppendOnly() {
        MechaEvent[] expected = {
                MechaEvent.ATTACK_PRIMARY,
                MechaEvent.ATTACK_SECONDARY,
                MechaEvent.USE_ITEM,
                MechaEvent.INTERACT,
                MechaEvent.TOGGLE_DRIVE,
                MechaEvent.TOGGLE_PRONE,
                MechaEvent.TOGGLE_FLY,
                MechaEvent.DODGE,
                MechaEvent.HURT,
                MechaEvent.STUN,
                MechaEvent.MOUNT,
                MechaEvent.DISMOUNT,
                MechaEvent.JUMP_RELEASE,
        };
        assertEquals(expected.length, MechaEvent.values().length,
                "事件枚举的数量变了；新事件只能追加在末尾");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(i, expected[i].ordinal(),
                    "事件 " + expected[i] + " 的 ordinal 变了；说明在中间插入或删除过常量");
        }
    }

    @Test
    void syncPayloadRoundTripsSyncedEntityData() {
        // 用真实的 ArmsCore accessor，同时检查字段编号与序列化器。
        List<SynchedEntityData.DataValue<?>> dirty = List.of(
                SynchedEntityData.DataValue.create(ArmsCore.DATA_POS, new Vector3f(1.5f, -2.5f, 3.5f)),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_POSTURE, "crouch"),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_DODGE_DIRECTION, DodgeDirection.LEFT.id()),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_WALK_RATE, 0.75f));
        var connector = new AssemblySync.Connector(6, List.of(new SynchedEntityData.DataValue<>(
                0, net.minecraft.network.syncher.EntityDataSerializers.FLOAT, 0f)));
        var member = new AssemblySync.Entry(103, List.of(dirty.getFirst()), List.of(connector), 0.5f, null);
        ArmsAssemblySyncPayload original = new ArmsAssemblySyncPayload(ArmsCoreCreatePayload.NO_HOST_ENTITY,
                new AssemblySync(UUID.randomUUID(), List.of(member)), dirty,
                List.of(MotionEvent.JUMP, MotionEvent.LAND, MotionEvent.JUMP), true);

        RegistryFriendlyByteBuf buffer = newBuffer();
        ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, original);
        ArmsAssemblySyncPayload decoded = ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer);

        assertEquals(original.common(), decoded.common());
        assertEquals(original.entityId(), decoded.entityId());
        assertEquals(original.events(), decoded.events());
        assertTrue(decoded.reset());
        assertEquals(0, buffer.readableBytes());
        assertEquals(4, decoded.dirty().size());
        assertEquals(ArmsCore.DATA_POS.id(), decoded.dirty().get(0).id());
        assertEquals(new Vector3f(1.5f, -2.5f, 3.5f), decoded.dirty().get(0).value());
        assertEquals(ArmsCore.DATA_POSTURE.id(), decoded.dirty().get(1).id());
        assertEquals("crouch", decoded.dirty().get(1).value());
        assertEquals(ArmsCore.DATA_DODGE_DIRECTION.id(), decoded.dirty().get(2).id());
        assertEquals(DodgeDirection.LEFT.id(), decoded.dirty().get(2).value());
        assertEquals(ArmsCore.DATA_WALK_RATE.id(), decoded.dirty().get(3).id());
        assertEquals(0.75f, decoded.dirty().get(3).value());
    }

    @Test
    void entitySyncPayloadRoundTripsEntityScopedAddressAndInitialData() {
        List<SynchedEntityData.DataValue<?>> dirty = List.of(
                SynchedEntityData.DataValue.create(ArmsCore.DATA_POS, new Vector3f(1f, 2f, 3f)),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_GAIT, "sprint"));
        var original = new ArmsAssemblySyncPayload(77,
                new AssemblySync(UUID.randomUUID(), List.of(new AssemblySync.Entry(204, List.of(dirty.getFirst()),
                        List.of(), 0f, new AssemblySync.Progress(0.625f, 17, false)))), dirty,
                List.of(MotionEvent.JUMP, MotionEvent.LAND), true);
        var buffer = newBuffer();
        ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, original);
        var decoded = ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer);
        assertEquals(77, decoded.entityId());
        assertEquals(original.common(), decoded.common());
        assertEquals(original.entityId(), decoded.entityId());
        assertEquals(original.events(), decoded.events());
        assertTrue(decoded.reset());
        assertEquals(2, decoded.dirty().size());
        assertEquals(new Vector3f(1f, 2f, 3f), decoded.dirty().getFirst().value());
        assertEquals("sprint", decoded.dirty().get(1).value());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void spawnSnapshotInitialValuesRoundTripIncludingPositionAndYaw() {
        var values = List.of(
                SynchedEntityData.DataValue.create(ArmsCore.DATA_POS, new Vector3f(4f, 5f, 6f)),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_YAW, new Rotations(0f, 45f, 0f)),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_HEAD, new Rotations(10f, -20f, 0f)));
        var buffer = newBuffer();
        AssemblySync.writeValues(buffer, values);
        var decoded = AssemblySync.readValues(buffer);
        assertEquals(3, decoded.size());
        assertEquals(new Vector3f(4f, 5f, 6f), decoded.getFirst().value());
        assertEquals(45f, ((Rotations) decoded.get(1).value()).getY());
        assertEquals(-20f, ((Rotations) decoded.get(2).value()).getY());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void mirrorReadyPayloadRoundTripsCoreId() {
        var original = new ArmsEntityMirrorReadyPayload(UUID.randomUUID());
        var buffer = newBuffer();
        ArmsEntityMirrorReadyPayload.STREAM_CODEC.encode(buffer, original);
        assertEquals(original, ArmsEntityMirrorReadyPayload.STREAM_CODEC.decode(buffer));
        assertEquals(0, buffer.readableBytes());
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
    void createPayloadCarriesFullInitialState() {
        List<SynchedEntityData.DataValue<?>> initial = List.of(
                SynchedEntityData.DataValue.create(ArmsCore.DATA_YAW, new Rotations(0f, 90f, 0f)),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_GAIT, "dodge"),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_ENERGY, 42f),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_LOCOMOTION_MODE, "drive"),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_LOCOMOTION_MODES, 3),
                SynchedEntityData.DataValue.create(ArmsCore.DATA_DODGE_DIRECTION, DodgeDirection.BACK.id()));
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
        assertEquals(6, decoded.initial().size());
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

    @Test
    void removePayloadRoundTrips() {
        ArmsCoreRemovePayload original = new ArmsCoreRemovePayload(
                ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse("minecraft:the_nether")),
                UUID.randomUUID());

        RegistryFriendlyByteBuf buffer = newBuffer();
        ArmsCoreRemovePayload.STREAM_CODEC.encode(buffer, original);
        ArmsCoreRemovePayload decoded = ArmsCoreRemovePayload.STREAM_CODEC.decode(buffer);

        assertEquals(original.dimension(), decoded.dimension());
        assertEquals(original.coreId(), decoded.coreId());
    }

    @Test
    void fieldTableHasContiguousAppendOnlyIds() {
        // 字段表只允许在末尾追加，id 从零开始连续递增。
        // 中间插入或删除会让其后的 id 全部平移，双端线上格式静默错配
        int[] ids = {
                ArmsCore.DATA_POS.id(),
                ArmsCore.DATA_VEL.id(),
                ArmsCore.DATA_YAW.id(),
                ArmsCore.DATA_POSTURE.id(),
                ArmsCore.DATA_GAIT.id(),
                ArmsCore.DATA_VERTICAL.id(),
                ArmsCore.DATA_ENERGY.id(),
                ArmsCore.DATA_LOCOMOTION_MODE.id(),
                ArmsCore.DATA_LOCOMOTION_MODES.id(),
                ArmsCore.DATA_HEAD.id(),
                ArmsCore.DATA_DRIVE_PHASE.id(),
                ArmsCore.DATA_DRIVE_PHASE_TIME.id(),
                ArmsCore.DATA_AIR_CONFIRMED.id(),
                ArmsCore.DATA_DODGE_DIRECTION.id(),
                ArmsCore.DATA_WALK_RATE.id(),
        };
        for (int expected = 0; expected < ids.length; expected++) {
            assertEquals(expected, ids[expected],
                    "字段表第 " + expected + " 项的 id 变了；说明中间插入或删除过 accessor");
        }
    }

    @Test
    void protocolVersionIsNamespaced() {
        assertTrue(ARMSNetwork.PROTOCOL_VERSION.startsWith(ARMS.MOD_ID),
                "协议版本串应带模组命名空间，避免与其他模组的版本串混淆");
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
}
