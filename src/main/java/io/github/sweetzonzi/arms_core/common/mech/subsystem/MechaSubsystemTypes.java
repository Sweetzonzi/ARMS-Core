package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.SubsystemKinds;
import net.minecraft.resources.ResourceLocation;

/**
 * ARMS-Core 向 MM 子系统类型表登记的全部类型。必须在内容包装载封表之前执行一次，
 * 资源重载不重复登记。
 */
public final class MechaSubsystemTypes {

    /** 运动控制中枢的类型 ID。 */
    public static final ResourceLocation CONTROLLER_ID =
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "mecha_controller");

    private static boolean registered;

    private MechaSubsystemTypes() {
    }

    /** 模组构造阶段的双端初始化入口；内容包装载开始前调用，重复调用不再次登记。 */
    public static synchronized void register() {
        if (registered) return;
        SubsystemKinds.register(CONTROLLER_ID, new SubsystemKinds.Kind(
                MechaControllerSubsystemAttr.CODEC, MechaControllerSubsystemStaticAttr.CODEC));
        registered = true;
    }
}
