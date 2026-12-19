package io.github.sweetzonzi.arms_core.network.payload;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import io.github.sweetzonzi.arms_core.network.SyncedDataCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * 服务端 → 客户端的 {@link ArmsEntity} 范围增量。寻址先按实体网络 id 找到壳，再核对它自有的
 * {@link ArmsCore} 镜像 UUID；镜像不存在时丢弃，绝不由增量创建核心。
 */
public record ArmsEntitySyncPayload(
        int entityId,
        UUID coreId,
        List<SynchedEntityData.DataValue<?>> dirty,
        List<MotionEvent> events,
        boolean reset
) implements CustomPacketPayload {
    public static final Type<ArmsEntitySyncPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "arms_entity_sync"));
    public ArmsEntitySyncPayload {
        dirty = List.copyOf(dirty);
        events = List.copyOf(events);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, ArmsEntitySyncPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public @NotNull ArmsEntitySyncPayload decode(@NotNull RegistryFriendlyByteBuf buffer) {
                    int entityId = buffer.readVarInt();
                    UUID coreId = buffer.readUUID();
                    List<SynchedEntityData.DataValue<?>> dirty = SyncedDataCodec.readValues(buffer);
                    var motion = SyncedDataCodec.readMotionBatch(buffer);
                    return new ArmsEntitySyncPayload(entityId, coreId, dirty, motion.events(), motion.reset());
                }

                @Override
                public void encode(@NotNull RegistryFriendlyByteBuf buffer, @NotNull ArmsEntitySyncPayload value) {
                    buffer.writeVarInt(value.entityId());
                    buffer.writeUUID(value.coreId());
                    SyncedDataCodec.writeValues(buffer, value.dirty());
                    SyncedDataCodec.writeMotionBatch(buffer, value.events(), value.reset());
                }
            };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(ArmsEntitySyncPayload payload, IPayloadContext context) {
        Entity target = context.player().level().getEntity(payload.entityId());
        if (!(target instanceof ArmsEntity entity)) return;
        ArmsCore mirror = entity.getControlledArmsCore();
        if (mirror == null) {
            entity.queueClientDelta(payload);
            return;
        }
        if (!mirror.getAssemblyId().equals(payload.coreId())) return;
        mirror.getSyncedData().assignValues(payload.dirty());
        mirror.receiveMotion(payload.events(), payload.reset());
    }
}
