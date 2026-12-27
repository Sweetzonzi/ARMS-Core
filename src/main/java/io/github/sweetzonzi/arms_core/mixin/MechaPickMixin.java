package io.github.sweetzonzi.arms_core.mixin;

import io.github.sweetzonzi.arms_core.client.camera.MechaPicker;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 接管本地机体的后置选取和第一人称战斗选取，实体自身的观察向量保持原版语义。 */
@Mixin(GameRenderer.class)
abstract class MechaPickMixin {
    /**
     * 客户端刻间也可能请求选取，使用最近一次已显示的相机。
     * @param partialTick 玩家眼位的刻内插值比例
     * @param ci 成功处理时跳过原版眼位选取
     */
    @Inject(method = "pick(F)V", at = @At("HEAD"), cancellable = true)
    private void armsCore$pick(float partialTick, CallbackInfo ci) {
        if (MechaPicker.pick(Minecraft.getInstance(), partialTick)) ci.cancel();
    }

    /**
     * 原版选取早于相机更新。换肩、避障和鼠标旋转后按最终机位刷新结果。
     * @param delta 当前帧的时间信息
     * @param ci 渲染回调
     */
    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Camera;setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V",
            shift = At.Shift.AFTER))
    private void armsCore$refresh(DeltaTracker delta, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        MechaPicker.pick(mc, mc.gameRenderer.getMainCamera().getPartialTickTime());
    }
}
