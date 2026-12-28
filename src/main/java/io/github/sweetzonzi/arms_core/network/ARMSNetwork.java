package io.github.sweetzonzi.arms_core.network;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.network.payload.ArmsAssemblySyncPayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreCreatePayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreRemovePayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsEntityMirrorReadyPayload;
import io.github.sweetzonzi.arms_core.network.payload.MechaAcceptedInputPayload;
import io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload;
import io.github.sweetzonzi.arms_core.network.payload.WalkDebugPayload;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.MainThreadPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** 载荷注册器。{@link #PROTOCOL_VERSION} 是注册给 NeoForge 的载荷版本。 */
@EventBusSubscriber(modid = ARMS.MOD_ID)
public final class ARMSNetwork {

    private ARMSNetwork() {
    }

    /** 当前载荷版本。 */
    public static final String PROTOCOL_VERSION = "arms_core:22";

    @SubscribeEvent
    public static void register(final RegisterPayloadHandlersEvent event) {
        final PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION);

        // 下行：服务端 → 客户端
        registrar.playToClient(
                ArmsCoreCreatePayload.TYPE,
                ArmsCoreCreatePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ArmsCoreCreatePayload::handle));
        registrar.playToClient(
                ArmsCoreRemovePayload.TYPE,
                ArmsCoreRemovePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ArmsCoreRemovePayload::handle));
        registrar.playToClient(
                ArmsAssemblySyncPayload.TYPE,
                ArmsAssemblySyncPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ArmsAssemblySyncPayload::handle));
        registrar.playToClient(
                MechaAcceptedInputPayload.TYPE,
                MechaAcceptedInputPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(MechaAcceptedInputPayload::handle));

        // 上行：客户端 → 服务端。处理器写入的是 volatile 快照与原子事件闩锁，
        // 与 MechaConditionSnapshot 现有的跨线程纪律一致。
        registrar.playToServer(
                MechaInputPayload.TYPE,
                MechaInputPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(MechaInputPayload::handle));
        registrar.playToServer(
                ArmsEntityMirrorReadyPayload.TYPE,
                ArmsEntityMirrorReadyPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ArmsEntityMirrorReadyPayload::handle));

        registrar.optional().playToServer(WalkDebugPayload.Toggle.TYPE, WalkDebugPayload.Toggle.CODEC,
                new MainThreadPayloadHandler<>(WalkDebugPayload.Toggle::handle));
        registrar.optional().playToClient(WalkDebugPayload.TYPE, WalkDebugPayload.CODEC,
                new MainThreadPayloadHandler<>(WalkDebugPayload::handle));
    }
}
