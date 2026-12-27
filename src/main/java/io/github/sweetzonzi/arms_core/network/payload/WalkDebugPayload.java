package io.github.sweetzonzi.arms_core.network.payload;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.client.MechaControllerDebugRenderer;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.control.WalkFootprint;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.UUID;

/** F3+B 可选通道，只向当前宿主返回自己的落点，不参与常规姿态同步。 */
public record WalkDebugPayload(UUID coreId, List<WalkFootprint> marks) implements CustomPacketPayload {
    public record Toggle(UUID coreId, boolean enabled) implements CustomPacketPayload {
        public static final Type<Toggle> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(
                ARMS.MOD_ID, "walk_debug_toggle"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Toggle> CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, Toggle::coreId, ByteBufCodecs.BOOL, Toggle::enabled, Toggle::new);

        @Override
        public @NotNull Type<Toggle> type() { return TYPE; }

        public static void handle(Toggle toggle, IPayloadContext context) {
            if (!(context.player() instanceof ServerPlayer player) || !player.connection.hasChannel(WalkDebugPayload.TYPE)) return;
            var core = ((IArmsHost) player).getControlledArmsCore();
            if (core == null || core.getHost() != player || !core.getAssemblyId().equals(toggle.coreId)) return;
            var control = core.getMechaControl();
            if (control != null) control.getLocomotion().setFootprintViewer(toggle.enabled ? player.getUUID() : null);
        }
    }

    public static final Type<WalkDebugPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(
            ARMS.MOD_ID, "walk_debug"));
    private static final StreamCodec<RegistryFriendlyByteBuf, WalkFootprint> MARK = StreamCodec.of(
            (buf, mark) -> {
                buf.writeVarInt(mark.leg());
                buf.writeEnum(mark.kind());
                buf.writeDouble(mark.x()).writeDouble(mark.y()).writeDouble(mark.z());
                buf.writeFloat(mark.yaw()).writeFloat(mark.seconds()).writeFloat(mark.length());
            }, buf -> new WalkFootprint(buf.readVarInt(), buf.readEnum(WalkFootprint.Kind.class),
                    buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readFloat(), buf.readFloat(), buf.readFloat()));
    public static final StreamCodec<RegistryFriendlyByteBuf, WalkDebugPayload> CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, WalkDebugPayload::coreId,
            MARK.apply(ByteBufCodecs.list(WalkFootprint.MAX_MARKS)), WalkDebugPayload::marks, WalkDebugPayload::new);

    @Override
    public @NotNull Type<WalkDebugPayload> type() { return TYPE; }

    public static void sendIfRequested(ArmsCore core) {
        var control = core.getMechaControl();
        if (control == null) return;
        var player = core.getHost() instanceof ServerPlayer host ? host : null;
        var snapshot = control.getLocomotion().pollFootprints(player == null ? null : player.getUUID());
        if (player != null && snapshot != null) {
            PacketDistributor.sendToPlayer(player, new WalkDebugPayload(core.getAssemblyId(), snapshot));
        }
    }

    public static void handle(WalkDebugPayload packet, IPayloadContext context) {
        if (context.player().level().isClientSide) MechaControllerDebugRenderer.receive(packet);
    }
}
