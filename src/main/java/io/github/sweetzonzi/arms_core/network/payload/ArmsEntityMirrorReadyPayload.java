package io.github.sweetzonzi.arms_core.network.payload;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * 客户端 → 服务端：实体范围内的只读镜像已经物化，可发送其余初始同步状态（子系统全量值）。
 * 它不参与装配体或镜像的创建，也不改变绑定；仅避免客户端资源未就绪时早期同步批次落空。
 */
public record ArmsEntityMirrorReadyPayload(UUID coreId) implements CustomPacketPayload {
    public static final Type<ArmsEntityMirrorReadyPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "arms_entity_mirror_ready"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ArmsEntityMirrorReadyPayload> STREAM_CODEC =
            StreamCodec.composite(UUIDUtil.STREAM_CODEC, ArmsEntityMirrorReadyPayload::coreId,
                    ArmsEntityMirrorReadyPayload::new);

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void handle(ArmsEntityMirrorReadyPayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)
                || !(player.level() instanceof ServerLevel level)) return;
        ArmsCore core = MechaCoreRegistry.get(level, payload.coreId());
        if (core == null || !(core.getHost() instanceof ArmsEntity shell)
                || level.getEntity(shell.getId()) != shell) return;
        core.getSubsystemController().pushAllTo(payload.coreId(), player);
    }
}
