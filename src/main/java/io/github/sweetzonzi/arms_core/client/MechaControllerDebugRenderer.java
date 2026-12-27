package io.github.sweetzonzi.arms_core.client;

import cn.solarmoon.spark_core.physics.visualizer.CylinderVisualizer;
import cn.solarmoon.spark_core.visual_effect.CustomDebugRenderer;
import com.jme3.bullet.PhysicsSpace;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.WalkFootprint;
import io.github.sweetzonzi.arms_core.network.payload.WalkDebugPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.gui.Font;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** F3+B 下显示控制器圆柱和当前驾驶机体的服务端足印。 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class MechaControllerDebugRenderer extends CustomDebugRenderer {
    private static final int COLOR = 0xFF32E6FF;
    private final Vector3f center = new Vector3f();
    private final Matrix4f transform = new Matrix4f();

    private final List<Label> labels = new ArrayList<>();
    private record Label(float x, float y, float width) {}
    private static UUID watching;
    private static List<WalkFootprint> marks = List.of();
    private static int age;

    private MechaControllerDebugRenderer() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        var core = mc.player == null ? null : ((IArmsHost) mc.player).getControlledArmsCore();
        boolean available = connection != null && connection.hasChannel(WalkDebugPayload.Toggle.TYPE)
                && connection.hasChannel(WalkDebugPayload.TYPE);
        UUID wanted = available && core != null && mc.getEntityRenderDispatcher().shouldRenderHitBoxes()
                ? core.getAssemblyId() : null;
        if (!marks.isEmpty() && ++age > 10) marks = List.of();
        if (java.util.Objects.equals(wanted, watching)) return;
        if (available && watching != null) PacketDistributor.sendToServer(new WalkDebugPayload.Toggle(watching, false));
        watching = wanted;
        marks = List.of();
        if (wanted != null) PacketDistributor.sendToServer(new WalkDebugPayload.Toggle(wanted, true));
    }

    public static void receive(WalkDebugPayload packet) {
        if (!packet.coreId().equals(watching)) return;
        marks = List.copyOf(packet.marks());
        age = 0;
    }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        // CustomDebugRenderer 在构造时加入共享渲染列表。
        event.enqueueWork(() -> { new MechaControllerDebugRenderer(); });
    }

    @Override
    public void render(Minecraft mc, Vec3 camera, PoseStack poses, MultiBufferSource buffers, float partialTick) {
        var level = mc.level;
        if (level == null || !mc.getEntityRenderDispatcher().shouldRenderHitBoxes()) return;
        for (var core : MechaCoreRegistry.clientPresentationCores(level)) {
            if (!core.lerpPresentationPosition(partialTick, center)) continue;
            var attr = core.getControlAttr();
            transform.translation((float) (center.x - camera.x), (float) (center.y - camera.y),
                    (float) (center.z - camera.z));
            CylinderVisualizer.Companion.renderCylinderWireframe(transform, attr.radius(), attr.height(),
                    PhysicsSpace.AXIS_Y, COLOR, poses, buffers, 16);
        }
        labels.clear();
        int step = 0;
        for (var mark : marks) {
            if (mark.kind() != WalkFootprint.Kind.SUPPORT) step++;
            drawFootprint(mc, mark, step, camera, poses, buffers);
        }
    }

    private void drawFootprint(Minecraft mc, WalkFootprint mark, int step, Vec3 camera,
                               PoseStack poses, MultiBufferSource buffers) {
        int color = switch (mark.kind()) {
            case SUPPORT -> 0xFF52FF85;
            case ACTIVE -> 0xFFFFCC47;
            case FORECAST -> 0xFFD3B0FF;
        };
        boolean forecast = mark.kind() == WalkFootprint.Kind.FORECAST;
        float size = 0.14f * mark.length();
        double y = mark.y() + 0.02;
        poses.pushPose();
        poses.translate(mark.x() - camera.x, y - camera.y, mark.z() - camera.z);
        poses.mulPose(new Quaternionf().rotationY(-mark.yaw()));
        poses.scale(size, size, size);
        var lines = buffers.getBuffer(RenderType.lines());
        var pose = poses.last();
        // 足尖指向预计落脚方向，空心断边表示尚未起摆。
        for (int side = -1; side <= 1; side += 2) {
            float x = side * 0.48f;
            line(lines, pose, color, x, 0.45f, 0, 1);
            if (forecast) {
                line(lines, pose, color, x, -1, x, -0.55f);
                line(lines, pose, color, x, 0, x, 0.45f);
            } else {
                line(lines, pose, color, x, -1, x, 0.45f);
            }
        }
        line(lines, pose, color, -0.48f, -1, 0.48f, -1);
        if (!forecast) line(lines, pose, color, 0, -0.65f, 0, 0.65f);
        poses.popPose();
        if (mark.kind() == WalkFootprint.Kind.SUPPORT) return;
        String label = "#" + step + " F" + (mark.leg() + 1) + " " + Math.round(mark.seconds() * 100f) / 100f + "s";
        drawLabel(mc, poses, buffers, mark.x() - camera.x, y - camera.y, mark.z() - camera.z, label, color);
    }

    /** 在相机平面排布标签，远处仍保留一个字体像素的分辨率，原地转向的重叠标签向上错开。 */
    private void drawLabel(Minecraft mc, PoseStack poses, MultiBufferSource buffers, double x, double y, double z,
                           String text, int color) {
        var rotation = mc.gameRenderer.getMainCamera().rotation();
        var view = rotation.transformInverse(new Vector3f((float) x, (float) y, (float) z));
        if (view.z >= 0f) return;
        float scale = -view.z * 2f * (float) Math.tan(Math.toRadians(mc.options.fov().get() * 0.5))
                / Math.min(800, Math.max(1, mc.getWindow().getHeight()));
        float width = mc.font.width(text), height = mc.font.lineHeight + 2;
        float left = view.x / scale - width * 0.5f;
        float top = view.y / scale + 2 * height;
        for (int pass = 0; pass < labels.size(); pass++) {
            boolean overlap = false;
            for (var other : labels) {
                if (left < other.x + other.width && left + width > other.x && Math.abs(top - other.y) < height) {
                    top = other.y + height + 1;
                    overlap = true;
                }
            }
            if (!overlap) break;
        }
        labels.add(new Label(left, top, width));
        poses.pushPose();
        poses.translate(x, y, z);
        poses.mulPose(rotation);
        poses.scale(scale, -scale, scale);
        mc.font.drawInBatch(text, -width * 0.5f, view.y / scale - top, color, true,
                poses.last().pose(), buffers, Font.DisplayMode.SEE_THROUGH, 0, 0xF000F0);
        poses.popPose();
    }

    private static void line(VertexConsumer lines, PoseStack.Pose pose, int color, float x, float z, float tx, float tz) {
        float length = (float) Math.hypot(tx - x, tz - z);
        float nx = (tx - x) / length, nz = (tz - z) / length;
        lines.addVertex(pose.pose(), x, 0, z).setColor(color).setNormal(pose, nx, 0, nz);
        lines.addVertex(pose.pose(), tx, 0, tz).setColor(color).setNormal(pose, nx, 0, nz);
    }
}
