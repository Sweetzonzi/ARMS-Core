package io.github.sweetzonzi.arms_core.client.camera;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.client.ARMSClient;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.mech.subsystem.MechaControllerSubsystem;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponReticles;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/**
 * 一般模式用大环表示观察方向，第三人称小环投影眼位射线的首个命中点。
 * 战斗模式用固定的中心点和横线表示瞄准意图，小环表示各管指向，短刻和亮度表示槽位与对准状态。
 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class MechaCrosshair {
    private static final WeaponReticles<MechaControllerSubsystem> WEAPONS = new WeaponReticles<>();

    private MechaCrosshair() {}

    /**
     * 客户端主线程绘制机体准星。战斗模式接管准星层，避免第一人称十字遮住中心点。
     * 一般模式保留原版准星层，第三人称复用眼位选取结果。
     *
     * @param event 原版准星图层绘制前的客户端事件
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(RenderGuiLayerEvent.Pre event) {
        if (!VanillaGuiLayers.CROSSHAIR.equals(event.getName())) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui) return;
        ArmsCore core = MechaCameraController.inputCore(mc);
        if (core == null) return;
        boolean firstPerson = mc.options.getCameraType() == CameraType.FIRST_PERSON;
        boolean combat = ARMSClient.isLocalCombatMode();
        if (combat) event.setCanceled(true);
        if (WeaponSelectorOverlay.isOpen() || !firstPerson && !MechaCameraController.hasPosition()) return;
        GuiGraphics gui = event.getGuiGraphics();
        if (combat) {
            WEAPONS.renderWithCenterMark(gui, core.getControllerSubsystem());
            return;
        }
        if (firstPerson && !ARMSClient.isAiming(core)) return;
        float x = gui.guiWidth() * .5f;
        float y = gui.guiHeight() * .5f;
        WeaponReticles.drawRing(gui, x, y, WeaponReticles.TARGET_SIZE);
        if (firstPerson) return;
        var point = MechaPicker.eyeHit();
        if (point == null) return;
        float[] offset = ScreenProjectionUtil.worldToScreenOffset(point, mc.gameRenderer.getMainCamera(),
                CameraController.getCurrentFov(), gui.guiWidth(), gui.guiHeight());
        if (offset != null) {
            WeaponReticles.drawRing(gui, x + offset[0], y + offset[1], WeaponReticles.TUBE_SIZE);
        }
    }

    /**
     * 客户端主线程在战斗模式每刻末采样受控发射管，离开机体或战斗模式时清空机位数据。
     *
     * @param event 客户端逻辑刻结束事件
     */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        ArmsCore core = MechaCameraController.inputCore(Minecraft.getInstance());
        WEAPONS.sample(core != null && ARMSClient.isLocalCombatMode() ? core.getControllerSubsystem() : null);
    }
}
