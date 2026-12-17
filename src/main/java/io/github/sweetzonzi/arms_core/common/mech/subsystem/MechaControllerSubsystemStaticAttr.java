package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicSubsystemStaticAttr;

/**
 * 运动控制中枢的静态属性。型号 JSON 只描述耐久、启停与损毁表现，沿用基础子系统的字段与默认值。
 */
public final class MechaControllerSubsystemStaticAttr extends BasicSubsystemStaticAttr {

    public static final MapCodec<MechaControllerSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(MechaControllerSubsystemStaticAttr::getBasicAttr),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT)
                    .forGetter(MechaControllerSubsystemStaticAttr::getSoundAttr)
    ).apply(instance, MechaControllerSubsystemStaticAttr::new));

    public MechaControllerSubsystemStaticAttr(BasicAttr basicAttr, BasicSoundAttr soundAttr) {
        super(basicAttr, soundAttr);
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }
}
