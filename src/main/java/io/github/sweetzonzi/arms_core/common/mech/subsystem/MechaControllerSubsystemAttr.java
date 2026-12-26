package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 运动控制中枢的安装属性。{@code definition} 引用共享型号；可选的 {@code control_group_preset}
 * 引用 Machine-Max 统一控制组预设（声明 4 路武器槽与控制模式）；可选的 {@code control_outputs}
 * 保存非武器执行器路由声明，未声明时为空。
 */
@Getter
public final class MechaControllerSubsystemAttr extends BasicSubsystemDynamicAttr {

    public static final MapCodec<MechaControllerSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            ResourceLocation.CODEC.optionalFieldOf("control_group_preset", NO_CONTROL_GROUP_PRESET)
                    .forGetter(MechaControllerSubsystemAttr::getControlGroupPreset),
            AbstractSubsystemAttr.SIGNAL_TARGETS_CODEC.optionalFieldOf("control_outputs", Map.of())
                    .forGetter(MechaControllerSubsystemAttr::getControlOutputs),
            Codec.floatRange(0, 180).optionalFieldOf("main_weapon_aim_tolerance_deg")
                    .forGetter(MechaControllerSubsystemAttr::getMainWeaponAimToleranceDeg)
    ).apply(instance, MechaControllerSubsystemAttr::new));

    /** 构造期绑定的控制组预设 ID；缺省为 {@link #NO_CONTROL_GROUP_PRESET}。 */
    private final ResourceLocation controlGroupPreset;
    /** 非武器控制输出频道到目标名列表的只读声明。 */
    private final Map<String, List<String>> controlOutputs;
    /** 手动主手扳机允许的总偏角（度），缺省沿用武器站阈值。 */
    private final Optional<Float> mainWeaponAimToleranceDeg;

    public MechaControllerSubsystemAttr(ResourceLocation modelName,
                                        ResourceLocation controlGroupPreset,
                                        Map<String, List<String>> controlOutputs) {
        this(modelName, controlGroupPreset, controlOutputs, Optional.empty());
    }

    private MechaControllerSubsystemAttr(ResourceLocation modelName, ResourceLocation controlGroupPreset,
                                         Map<String, List<String>> controlOutputs, Optional<Float> mainWeaponAimToleranceDeg) {
        super(modelName);
        this.mainWeaponAimToleranceDeg = mainWeaponAimToleranceDeg;
        this.controlGroupPreset = controlGroupPreset != null ? controlGroupPreset : NO_CONTROL_GROUP_PRESET;
        this.controlOutputs = copyTargets(controlOutputs, "control_outputs");
    }

    @Override
    public ResourceLocation getControlGroupPresetRl() {
        return controlGroupPreset;
    }

    private static Map<String, List<String>> copyTargets(Map<String, List<String>> source, String label) {
        Objects.requireNonNull(source, label);
        var copy = new LinkedHashMap<String, List<String>>();
        for (var entry : source.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), label + " channel"),
                    List.copyOf(Objects.requireNonNull(entry.getValue(), label + " targets")));
        }
        return Collections.unmodifiableMap(copy);
    }

    /** 型号解析在超类构造时完成并核对过类型，这里只做具体类型视图。 */
    public MechaControllerSubsystemStaticAttr getControllerStaticAttr() {
        return (MechaControllerSubsystemStaticAttr) getStaticAttribute();
    }

    @Override
    public MapCodec<? extends AbstractSubsystemAttr> codec() {
        return CODEC;
    }

    @Override
    public AbstractSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new MechaControllerSubsystem(owner, name, this);
    }
}
