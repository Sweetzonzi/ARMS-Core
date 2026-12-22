package io.github.sweetzonzi.arms_core.mixin;

import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** MM 在物理线程逐发处理出膛。一发霰弹只触发一次整机动作，副武器不接管主手。 */
@Mixin(value = LauncherSubsystem.class, remap = false)
abstract class LauncherAnimationMixin {
    @Inject(method = "fireSingle", at = @At("TAIL"))
    private void armsCore$onShot(CallbackInfo ci) {
        var launcher = (LauncherSubsystem) (Object) this;
        if (launcher.getSubPart().part.assembly instanceof ArmsCore core && !core.getLevel().isClientSide) {
            for (var weapon : core.getControllerSubsystem().getMainWeapons()) {
                if (weapon.controller().getLaunchers().containsKey(launcher)) {
                    core.getMechaControl().onMainWeaponShot();
                    return;
                }
            }
        }
    }
}
