package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import lombok.Getter;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

/**
 * 运动控制中枢的静态属性。可选的 targeting 描述机体自身的虚拟观察者，缺省表示未安装传感器。
 */
public final class MechaControllerSubsystemStaticAttr extends BasicSubsystemStaticAttr {

    public static final MapCodec<MechaControllerSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(MechaControllerSubsystemStaticAttr::getBasicAttr),
            BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT)
                    .forGetter(MechaControllerSubsystemStaticAttr::getSoundAttr),
            ViewpointTargeting.CODEC.optionalFieldOf("targeting")
                    .forGetter(attr -> Optional.ofNullable(attr.targeting))
    ).apply(instance, MechaControllerSubsystemStaticAttr::new));

    @Getter
    private final @Nullable ViewpointTargeting targeting;

    public MechaControllerSubsystemStaticAttr(BasicAttr basicAttr, BasicSoundAttr soundAttr,
                                              Optional<ViewpointTargeting> targeting) {
        super(basicAttr, soundAttr);
        this.targeting = targeting.orElse(null);
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }
}
