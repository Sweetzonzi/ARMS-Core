package io.github.sweetzonzi.arms_core.client;

import cn.solarmoon.spark_core.physics.visualizer.CylinderVisualizer;
import cn.solarmoon.spark_core.visual_effect.CustomDebugRenderer;
import com.jme3.bullet.PhysicsSpace;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** F3+B 下用同步的控制器中心绘制圆柱。客户端物理空间只持有身体部件。 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class MechaControllerDebugRenderer extends CustomDebugRenderer {
    private static final int COLOR = 0xFF32E6FF;
    private final Vector3f center = new Vector3f();
    private final Matrix4f transform = new Matrix4f();

    private MechaControllerDebugRenderer() {}

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        // CustomDebugRenderer 在构造时加入共享渲染列表。
        event.enqueueWork(() -> { new MechaControllerDebugRenderer(); });
    }

    @Override
    public void render(Minecraft mc, Vec3 camera, PoseStack poses, MultiBufferSource buffers, float partialTick) {
        var level = mc.level;
        if (level == null || !mc.getEntityRenderDispatcher().shouldRenderHitBoxes()) return;
        for (var core : MechaCoreRegistry.all(level)) {
            if (core.getLevel() != level || !core.lerpPresentationPosition(partialTick, center)) continue;
            var attr = core.getControlAttr();
            transform.translation((float) (center.x - camera.x), (float) (center.y - camera.y),
                    (float) (center.z - camera.z));
            CylinderVisualizer.Companion.renderCylinderWireframe(transform, attr.radius(), attr.height(),
                    PhysicsSpace.AXIS_Y, COLOR, poses, buffers, 16);
        }
    }
}
