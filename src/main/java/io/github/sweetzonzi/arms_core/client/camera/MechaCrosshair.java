package io.github.sweetzonzi.arms_core.client.camera;

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.client.ARMSClient;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/** 大环固定在相机中心，小环标记眼位射线首次命中处。两条射线汇合时显示同心环。 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class MechaCrosshair {
    private static final ResourceLocation RING = ResourceLocation.fromNamespaceAndPath(
            "machine_max", "textures/gui/aim_ring.png");

    private MechaCrosshair() {}

    /**
     * 复用本帧选取结果和世界渲染视场角，换肩及镜头避障时不重新采样。
     * @param event 原版准星图层绘制后的客户端事件
     */
    @SubscribeEvent
    public static void render(RenderGuiLayerEvent.Post event) {
        if (!VanillaGuiLayers.CROSSHAIR.equals(event.getName())) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui) return;
        var core = MechaCameraController.inputCore(mc);
        if (core == null) return;
        boolean firstPerson = mc.options.getCameraType() == CameraType.FIRST_PERSON;
        if (firstPerson ? !ARMSClient.isAiming(core) : !MechaCameraController.hasPosition()) return;
        GuiGraphics gui = event.getGuiGraphics();
        float x = gui.guiWidth() * .5f;
        float y = gui.guiHeight() * .5f;
        ring(gui, x, y, 16);
        if (firstPerson) return;
        var point = MechaPicker.eyeHit();
        if (point == null) return;
        float[] offset = ScreenProjectionUtil.worldToScreenOffset(point, mc.gameRenderer.getMainCamera(),
                CameraController.getCurrentFov(), gui.guiWidth(), gui.guiHeight());
        if (offset != null) ring(gui, x + offset[0], y + offset[1], 8);
    }

    /**
     * @param gui 当前界面的绘制上下文
     * @param x 圆心距画面左侧的 GUI 像素数
     * @param y 圆心距画面上侧的 GUI 像素数
     * @param size 含透明边缘的贴图边长（GUI 像素）
     */
    private static void ring(GuiGraphics gui, float x, float y, int size) {
        // 保留亚像素坐标，不把屏幕外的落点吸附到边缘。
        if (x < 0 || y < 0 || x > gui.guiWidth() || y > gui.guiHeight()) return;
        gui.pose().pushPose();
        gui.pose().translate(x - size * .5f, y - size * .5f, 0);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        gui.blit(RING, 0, 0, 0, 0, size, size, size, size);
        RenderSystem.disableBlend();
        gui.pose().popPose();
    }
}
