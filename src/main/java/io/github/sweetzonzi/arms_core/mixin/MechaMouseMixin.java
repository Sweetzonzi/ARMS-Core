package io.github.sweetzonzi.arms_core.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.sweetzonzi.arms_core.client.camera.MechaCameraController;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 在原版应用鼠标增量时交给当前观察视角。 */
@Mixin(MouseHandler.class)
abstract class MechaMouseMixin {
    /**
     * @param player 本地玩家
     * @param right 原版处理后的向右增量
     * @param down 原版处理后的向下增量
     * @param original 未接管时的原版转向
     */
    @WrapOperation(method = "turnPlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V"))
    private void armsCore$turn(LocalPlayer player, double right, double down, Operation<Void> original) {
        if (!MechaCameraController.turnCamera(right, down)) original.call(player, right, down);
    }
}
