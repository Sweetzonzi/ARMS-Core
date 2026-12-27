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
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/**
 * 大环固定在相机中心表示观察方向。一般模式下小环投影眼位射线的首个命中点；
 * 战斗模式下按实际控制的四槽发射管投影小环，槽位和对准状态由短刻与亮度表示。
 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class MechaCrosshair {
    private static final WeaponReticles<MechaControllerSubsystem> WEAPONS = new WeaponReticles<>();

    private MechaCrosshair() {}

    /**
     * 客户端主线程绘制观察环。战斗模式由 MM 投影各管指向，一般模式复用眼位选取结果。
     *
     * @param event 原版准星图层绘制后的客户端事件
     */
    @SubscribeEvent
    public static void render(RenderGuiLayerEvent.Post event) {
        if (!VanillaGuiLayers.CROSSHAIR.equals(event.getName())) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || WeaponSelectorOverlay.isOpen()) return;
        ArmsCore core = MechaCameraController.inputCore(mc);
        if (core == null) return;
        boolean firstPerson = mc.options.getCameraType() == CameraType.FIRST_PERSON;
        boolean combat = ARMSClient.isLocalCombatMode();
        if (firstPerson ? !combat && !ARMSClient.isAiming(core) : !MechaCameraController.hasPosition()) return;
        GuiGraphics gui = event.getGuiGraphics();
        float x = gui.guiWidth() * .5f;
        float y = gui.guiHeight() * .5f;
        WeaponReticles.drawRing(gui, x, y, WeaponReticles.TARGET_SIZE);
        if (combat) {
            WEAPONS.render(gui, core.getControllerSubsystem());
            return;
        }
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
