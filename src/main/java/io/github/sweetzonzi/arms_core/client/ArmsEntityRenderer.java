package io.github.sweetzonzi.arms_core.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.NotNull;

/** 无人壳不提交原版人形模型；它按自己拥有的核心镜像绘制部件。镜像未就绪时不画占位壳。 */
public final class ArmsEntityRenderer extends EntityRenderer<ArmsEntity> {
    private static final ResourceLocation PLACEHOLDER_TEXTURE =
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "textures/entity/arms_entity.png");

    public ArmsEntityRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    public void render(@NotNull ArmsEntity entity, float entityYaw, float partialTick,
                       @NotNull PoseStack poseStack, @NotNull MultiBufferSource buffers, int packedLight) {
        ArmsCore core = entity.getControlledArmsCore();
        if (core == null || entity.isDeadOrDying() || !(entity.level() instanceof ClientLevel level)) return;
        ArmsBodyRenderer.renderBodyParts(poseStack, buffers, level, core,
                entity.getPosition(partialTick), partialTick);
    }

    @Override
    public @NotNull ResourceLocation getTextureLocation(@NotNull ArmsEntity entity) {
        return PLACEHOLDER_TEXTURE;
    }
}
