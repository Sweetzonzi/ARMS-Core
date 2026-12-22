package io.github.sweetzonzi.arms_core.common.mech.subsystem;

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

/**
 * 运动控制中枢的安装属性。{@code definition} 引用共享型号；可选的 {@code control_outputs}
 * 保存执行器路由声明，{@code main_weapon_outputs} 与 {@code secondary_weapon_outputs}
 * 声明两档武器发现和投递频道，未声明时为空。
 */
@Getter
public final class MechaControllerSubsystemAttr extends BasicSubsystemDynamicAttr {

    public static final MapCodec<MechaControllerSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            AbstractSubsystemAttr.SIGNAL_TARGETS_CODEC.optionalFieldOf("control_outputs", Map.of())
                    .forGetter(MechaControllerSubsystemAttr::getControlOutputs),
            AbstractSubsystemAttr.SIGNAL_TARGETS_CODEC.optionalFieldOf("main_weapon_outputs", Map.of())
                    .forGetter(MechaControllerSubsystemAttr::getMainWeaponOutputs),
            AbstractSubsystemAttr.SIGNAL_TARGETS_CODEC.optionalFieldOf("secondary_weapon_outputs", Map.of())
                    .forGetter(MechaControllerSubsystemAttr::getSecondaryWeaponOutputs)
    ).apply(instance, MechaControllerSubsystemAttr::new));

    /** 控制输出频道到目标名列表的只读声明。 */
    private final Map<String, List<String>> controlOutputs;
    /** 主武器频道到目标名列表的只读声明；中枢用于发现主武器控制器。 */
    private final Map<String, List<String>> mainWeaponOutputs;
    /** 副武器频道到目标名列表的只读声明；中枢用于发现副武器控制器。 */
    private final Map<String, List<String>> secondaryWeaponOutputs;

    public MechaControllerSubsystemAttr(ResourceLocation modelName, Map<String, List<String>> controlOutputs,
                                        Map<String, List<String>> mainWeaponOutputs,
                                        Map<String, List<String>> secondaryWeaponOutputs) {
        super(modelName);
        this.controlOutputs = copyTargets(controlOutputs, "control_outputs");
        this.mainWeaponOutputs = copyTargets(mainWeaponOutputs, "main_weapon_outputs");
        this.secondaryWeaponOutputs = copyTargets(secondaryWeaponOutputs, "secondary_weapon_outputs");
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

    /** 合并全部输出声明，顺序为普通控制、主武器、副武器；同一频道取有序并集。 */
    public Map<String, List<String>> getAllOutputs() {
        var all = new LinkedHashMap<String, List<String>>();
        appendOutputs(all, controlOutputs);
        appendOutputs(all, mainWeaponOutputs);
        appendOutputs(all, secondaryWeaponOutputs);
        return Collections.unmodifiableMap(all);
    }

    private static void appendOutputs(Map<String, List<String>> into, Map<String, List<String>> from) {
        from.forEach((channel, targets) -> into.merge(channel, targets, (first, second) -> {
            var union = new java.util.ArrayList<String>(first);
            for (String target : second) if (!union.contains(target)) union.add(target);
            return List.copyOf(union);
        }));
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
