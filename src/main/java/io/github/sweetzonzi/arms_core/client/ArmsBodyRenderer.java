package io.github.sweetzonzi.arms_core.client;

import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Brightness;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;

/** 按核心镜像呈现的 SubPart 位姿绘制整机，玩家宿主与 ArmsEntity 共用。 */
public final class ArmsBodyRenderer {
    private static final int WHITE = 0xFFFFFFFF;

    private ArmsBodyRenderer() {
    }

    /**
     * @param poseStack 原点已在宿主实体渲染位置；内部按 {@code anchorPosition} 回到世界坐标读零件矩阵
     * @param anchorPosition 渲染宿主当帧插值位置
     */
    public static void renderBodyParts(PoseStack poseStack, MultiBufferSource buffers, ClientLevel level,
                                       ArmsCore core, Vec3 anchorPosition, float partialTick) {
        renderBodyParts(poseStack, buffers, level, core, anchorPosition, partialTick, null);
    }

    /** 仅对本次绘制跳过指定实例，其他成员的同名子部件照常绘制。 */
    static void renderBodyParts(PoseStack poseStack, MultiBufferSource buffers, ClientLevel level,
                                ArmsCore core, Vec3 anchorPosition, float partialTick, @Nullable SubPart hidden) {
        poseStack.pushPose();
        poseStack.translate(-anchorPosition.x, -anchorPosition.y, -anchorPosition.z);
        for (var part : core.getPartMap().values()) {
            var model = part.getModelController().getModel();
            if (model == null) continue;
            var pose = model.getPose();
            if (pose.getBonePoseList().isEmpty()) continue;
            for (var sub : part.subParts.values()) {
                if (sub == hidden) continue;
                var lightPosition = sub.getRenderPosition(partialTick);
                int light = sampleLight(level, BlockPos.containing(lightPosition));
                poseStack.pushPose();
                poseStack.mulPose(sub.getRenderWorldPositionMatrix(partialTick));
                renderBones(sub.getBones().values(), pose, model.getTextureLocation(), poseStack, buffers, light, partialTick);
                poseStack.popPose();
            }
        }
        poseStack.popPose();
    }

    private static int sampleLight(ClientLevel level, BlockPos pos) {
        return LightTexture.pack(level.getBrightness(LightLayer.BLOCK, pos), level.getBrightness(LightLayer.SKY, pos));
    }

    private static void renderBones(Collection<OBone> bones, ModelPose pose, ResourceLocation texture,
                                    PoseStack poseStack, MultiBufferSource buffers, int light, float partialTick) {
        for (OBone bone : bones) {
            boolean glow = bone.getShouldGlow();
            ModelRenderHelperKt.render(
                    bone,
                    pose,
                    poseStack,
                    buffers.getBuffer(glow ? RenderType.eyes(texture) : RenderType.entityCutout(texture)),
                    glow ? Brightness.FULL_BRIGHT.pack() : light,
                    OverlayTexture.NO_OVERLAY,
                    WHITE,
                    partialTick,
                    false);
        }
    }
}
