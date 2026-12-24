package io.github.sweetzonzi.arms_core.client.camera;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.client.ARMSClient;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.mech.subsystem.MechaControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.control.aim.AimMath;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 大环固定在相机中心表示观察方向。一般模式下小环投影眼位射线的首个命中点；
 * 战斗模式下小环投影主武器发射管修正后的实际出射方向，并对准目标时叠绘提亮。
 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class MechaCrosshair {
    private static final ResourceLocation RING = ResourceLocation.fromNamespaceAndPath(
            "machine_max", "textures/gui/aim_ring.png");
    private static final int RING_SIZE = 16;
    private static final int WEAPON_RING_SIZE = 8;
    private static final float CENTER_RING_OUTER_RADIUS = 6f;

    /** 主线程每刻发布的直射距离和发射管对准门。 */
    private record TubeSight(double distance, boolean aimed) {}

    private static Map<LauncherSubsystem, TubeSight> tubes = Map.of();

    private MechaCrosshair() {}

    /**
     * 一般模式复用本帧选取结果和世界渲染视场角，换肩及镜头避障时不重新采样。
     * 战斗模式读取主武器控制器发现到的发射管。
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
        ring(gui, x, y, RING_SIZE, false);
        if (combat) {
            renderWeaponRings(gui, core, x, y);
            return;
        }
        if (firstPerson) return;
        var point = MechaPicker.eyeHit();
        if (point == null) return;
        float[] offset = ScreenProjectionUtil.worldToScreenOffset(point, mc.gameRenderer.getMainCamera(),
                CameraController.getCurrentFov(), gui.guiWidth(), gui.guiHeight());
        if (offset != null) ring(gui, x + offset[0], y + offset[1], WEAPON_RING_SIZE, false);
    }

    /**
     * 客户端主线程每刻采样各主武器发射管的直射距离与瞄准门结果，
     * 与渲染帧读取同一控制器和发射管状态。
     */
    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        ArmsCore core = MechaCameraController.inputCore(mc);
        if (core == null || !ARMSClient.isLocalCombatMode() || mc.player == null || mc.level == null) {
            tubes = Map.of();
            return;
        }
        MechaControllerSubsystem host = core.getControllerSubsystem();
        boolean locked = host.targetLock().point(1f) != null;
        Map<LauncherSubsystem, TubeSight> measured = new IdentityHashMap<>();
        for (MechaControllerSubsystem.DiscoveredWeapon entry : host.getMainWeapons()) {
            WeaponControllerSubsystem controller = entry.controller();
            if (!controller.isActive() || controller.isDestroyed()) continue;
            Vec3 command = controller.getTargetPosition();
            float tolerance = controller.attr.staticAttribute.getAimToleranceDeg();
            boolean tracksLock = controller.attr.staticAttribute.isTrackLockedTarget();
            for (LauncherSubsystem launcher : controller.getLaunchers().keySet()) {
                if (measured.containsKey(launcher) || !launcher.isActive() || launcher.isDestroyed()
                        || launcher.getSubPart().isRemoved) continue;
                RayHit hit = locked && tracksLock ? null : launcher.findAimHit(AimMath.AIM_DISTANCE_METERS);
                double distance = hit == null ? AimMath.AIM_DISTANCE_METERS : hit.fraction() * AimMath.AIM_DISTANCE_METERS;
                measured.put(launcher, new TubeSight(distance,
                        command != null && launcher.isAimedAt(command, tolerance)));
            }
        }
        tubes = measured;
    }

    /**
     * 按发射管当前实际出射方向投影小环。锁定跟踪时使用到锁定点的距离，
     * 否则使用本刻直射命中距离或有限远点。
     */
    private static void renderWeaponRings(GuiGraphics gui, ArmsCore core, float screenX, float screenY) {
        Minecraft mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera();
        float partialTick = camera.getPartialTickTime();
        MechaControllerSubsystem host = core.getControllerSubsystem();
        Vec3 lockPoint = host.targetLock().point(partialTick);
        int screenW = gui.guiWidth();
        int screenH = gui.guiHeight();
        Set<LauncherSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (MechaControllerSubsystem.DiscoveredWeapon entry : host.getMainWeapons()) {
            WeaponControllerSubsystem controller = entry.controller();
            if (!controller.isActive() || controller.isDestroyed()) continue;
            boolean tracksLock = controller.attr.staticAttribute.isTrackLockedTarget();
            for (LauncherSubsystem launcher : controller.getLaunchers().keySet()) {
                var subPart = launcher.getSubPart();
                if (!seen.add(launcher) || !launcher.isActive() || launcher.isDestroyed() || subPart.isRemoved) continue;
                Transform mount = subPart.getLerpedLocatorWorldTransform(launcher.attr.locator, partialTick);
                Vec3 from = SparkMathKt.toVec3(mount.getTranslation());
                Vec3 forward = launcher.getInterpolatedEffectiveFireDirection(partialTick);
                TubeSight tube = tubes.get(launcher);
                double distance = lockPoint != null && tracksLock ? from.distanceTo(lockPoint)
                        : tube != null ? tube.distance : AimMath.AIM_DISTANCE_METERS;
                Vec3 point = from.add(forward.scale(distance));
                float[] offset = ScreenProjectionUtil.worldToScreenOffset(point, camera,
                        CameraController.getCurrentFov(), screenW, screenH);
                if (offset == null) continue;
                ring(gui, screenX + offset[0], screenY + offset[1], WEAPON_RING_SIZE,
                        tube != null && tube.aimed);
            }
        }
    }

    /**
     * @param gui 当前界面的绘制上下文
     * @param x 圆心距画面左侧的 GUI 像素数
     * @param y 圆心距画面上侧的 GUI 像素数
     * @param size 含透明边缘的贴图边长（GUI 像素）
     * @param highlight 是否叠绘同一圆环以提亮已达瞄准容差的发射管
     */
    private static void ring(GuiGraphics gui, float x, float y, int size, boolean highlight) {
        // 保留亚像素坐标，不把屏幕外的落点吸附到边缘。
        float radius = CENTER_RING_OUTER_RADIUS * size / RING_SIZE;
        if (x < radius || y < radius || x > gui.guiWidth() - radius || y > gui.guiHeight() - radius) return;
        gui.pose().pushPose();
        gui.pose().translate(x - size * .5f, y - size * .5f, 0);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        gui.blit(RING, 0, 0, 0, 0, size, size, size, size);
        if (highlight) gui.blit(RING, 0, 0, 0, 0, size, size, size, size);
        RenderSystem.disableBlend();
        gui.pose().popPose();
    }
}
