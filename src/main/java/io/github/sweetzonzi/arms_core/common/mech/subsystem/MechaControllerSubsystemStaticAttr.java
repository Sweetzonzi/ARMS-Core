package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetLockSoundAttr;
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
            TargetLockSoundAttr.FIELD.forGetter(MechaControllerSubsystemStaticAttr::getSounds),
            BasicParticleAttr.FIELD.forGetter(MechaControllerSubsystemStaticAttr::getParticleAttr),
            ViewpointTargeting.CODEC.optionalFieldOf("targeting")
                    .forGetter(attr -> Optional.ofNullable(attr.targeting))
    ).apply(instance, MechaControllerSubsystemStaticAttr::new));

    @Getter
    private final TargetLockSoundAttr sounds;

    @Getter
    private final @Nullable ViewpointTargeting targeting;

    /** 探索模式沿用型号的发现、识别和夜视能力，不提供锁定距离。 */
    @Getter
    private final @Nullable ViewpointTargeting explorationTargeting;

    /**
     * 资源加载时解析中枢型号，主线程按控制模式选取观察能力。
     *
     * @param basicAttr 耐久与传伤配置
     * @param sounds 生命周期音效和本地操作者的目标提示音
     * @param particleAttr 生命周期粒子
     * @param targeting 战斗模式传感器配置，空值表示未安装传感器
     */
    public MechaControllerSubsystemStaticAttr(BasicAttr basicAttr, TargetLockSoundAttr sounds,
                                              BasicParticleAttr particleAttr, Optional<ViewpointTargeting> targeting) {
        super(basicAttr, sounds.basicSounds(), particleAttr);
        this.sounds = sounds;
        this.targeting = targeting.orElse(null);
        this.explorationTargeting = this.targeting == null || !this.targeting.canLock() ? this.targeting
                : new ViewpointTargeting(this.targeting.searchRange(), this.targeting.identifyRange(), null,
                        this.targeting.nightVision(), this.targeting.referenceSilhouetteArea());
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }
}
