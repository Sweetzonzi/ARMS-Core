package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.client.camera.MechaCameraController;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;

/** 绑定装配体的玩家用各 SubPart 的呈现位姿绘制机体。 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class MechaPlayerRenderer {

    private MechaPlayerRenderer() {
    }

    /** 第一人称的相机实体由世界渲染器跳过，此处直接从相机原点绘制机体。 */
    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        var mc = Minecraft.getInstance();
        var camera = event.getCamera();
        if (camera != mc.gameRenderer.getMainCamera()) return;
        var core = MechaCameraController.firstPersonCore(mc);
        if (core == null) return;
        var eye = core.getCameraSettings().eye().orElseThrow();
        var hidden = eye.hideSubPart() ? core.getCorePart().subParts.get(eye.subPart()) : null;
        ArmsBodyRenderer.renderBodyParts(event.getPoseStack(), mc.renderBuffers().bufferSource(), mc.level,
                core, camera.getPosition(), camera.getPartialTickTime(), hidden);
    }

    @SubscribeEvent
    public static void onRenderHand(RenderHandEvent event) {
        if (event.getItemStack().isEmpty() && MechaCameraController.firstPersonCore(Minecraft.getInstance()) != null) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onRenderPlayerPre(RenderPlayerEvent.Pre event) {
        Player player = event.getEntity();
        ArmsCore core = ((IArmsHost) player).getControlledArmsCore();
        if (core == null || !(player.level() instanceof ClientLevel level)) return;
        if (MechaCoreRegistry.get(level, core.getAssemblyId()) != core) return;

        float partialTick = event.getPartialTick();
        event.setCanceled(true);
        ArmsBodyRenderer.renderBodyParts(event.getPoseStack(), event.getMultiBufferSource(), level, core,
                player.getPosition(partialTick), partialTick);
    }
}
