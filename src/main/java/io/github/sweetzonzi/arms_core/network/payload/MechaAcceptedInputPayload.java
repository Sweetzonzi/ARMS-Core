package io.github.sweetzonzi.arms_core.network.payload;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.mech.subsystem.MechaControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * 服务端已接受并广播给同维度客户端的 4 路原始武器输入副本。
 * <p>
 * 载荷只携带 4 路扳机位掩码与执行者路由身份，不携带 {@code AimInputSignal}、瞄准点、目标或来源代次。
 * {@code lookWorld} 为零向量且掩码为 0 表示清除本装配体的武器输入。
 */
public record MechaAcceptedInputPayload(
        UUID coreId,
        int executingPlayerId,
        int weaponTriggerMask,
        Vec3 lookWorld
) implements CustomPacketPayload {

    public MechaAcceptedInputPayload {
        weaponTriggerMask = weaponTriggerMask & 0xF;
    }

    public static final Type<MechaAcceptedInputPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "mecha_accepted_input"));

    public static final StreamCodec<RegistryFriendlyByteBuf, MechaAcceptedInputPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public @NotNull MechaAcceptedInputPayload decode(@NotNull RegistryFriendlyByteBuf buffer) {
                    UUID coreId = buffer.readUUID();
                    int playerId = buffer.readVarInt();
                    int triggerMask = buffer.readUnsignedByte() & 0xF;
                    Vec3 look = new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
                    return new MechaAcceptedInputPayload(coreId, playerId, triggerMask, look);
                }

                @Override
                public void encode(@NotNull RegistryFriendlyByteBuf buffer, @NotNull MechaAcceptedInputPayload value) {
                    buffer.writeUUID(value.coreId());
                    buffer.writeVarInt(value.executingPlayerId());
                    buffer.writeByte(value.weaponTriggerMask() & 0xF);
                    buffer.writeFloat((float) value.lookWorld().x);
                    buffer.writeFloat((float) value.lookWorld().y);
                    buffer.writeFloat((float) value.lookWorld().z);
                }
            };

    public boolean isSlotHeld(ActiveWeaponSelection.Slot slot) {
        return (weaponTriggerMask & (1 << slot.index())) != 0;
    }

    public boolean hasObservation() {
        return lookWorld.lengthSqr() > 0.0;
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** 客户端主线程：把已接受的原始输入交给本地中枢的武器输入状态。 */
    public static void handle(MechaAcceptedInputPayload payload, IPayloadContext context) {
        Player receiver = context.player();
        if (!receiver.level().isClientSide) return;
        ArmsCore core = MechaCoreRegistry.get(receiver.level(), payload.coreId());
        if (core == null) return;
        MechaControllerSubsystem controller = core.getControllerSubsystem();
        if (controller == null) return;
        if (!payload.hasObservation() && payload.weaponTriggerMask() == 0) {
            controller.clearWeaponInputFromSync();
            return;
        }
        if (receiver.level().getEntity(payload.executingPlayerId()) instanceof Player executor) {
            controller.applyWeaponInputFromSync(executor.getId(), payload.weaponTriggerMask(), payload.lookWorld());
        }
    }
}
