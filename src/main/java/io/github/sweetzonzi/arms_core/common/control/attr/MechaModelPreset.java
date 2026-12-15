package io.github.sweetzonzi.arms_core.common.control.attr;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import io.github.sweetzonzi.arms_core.ARMS;
import net.minecraft.resources.ResourceLocation;

/** 表现层使用的素体模型和内置动画集索引。 */
public final class MechaModelPreset {

    private MechaModelPreset() {
        throw new UnsupportedOperationException("常量类，不可实例化");
    }

    /** 标准人形骨架的同名动作回退集，独立于具体机体模型。 */
    public static final ModelIndex HUMANOID_ANIMATIONS = new ModelIndex(
            "frame", ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "humanoid"));

    /** 素体机体模型（BMPT 机娘） */
    public static final ModelIndex FRAME_MODEL = new ModelIndex(
            "frame", ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "bmpt"));
}
