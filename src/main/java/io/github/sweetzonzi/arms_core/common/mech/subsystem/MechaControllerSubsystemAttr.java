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
 * 保存执行器路由声明，默认空表。运行时只解析并保留路由，不建立信号连接。
 */
@Getter
public final class MechaControllerSubsystemAttr extends BasicSubsystemDynamicAttr {

    public static final MapCodec<MechaControllerSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            AbstractSubsystemAttr.SIGNAL_TARGETS_CODEC.optionalFieldOf("control_outputs", Map.of())
                    .forGetter(MechaControllerSubsystemAttr::getControlOutputs)
    ).apply(instance, MechaControllerSubsystemAttr::new));

    /** 控制输出频道到目标名列表的只读声明；本轮不消费。 */
    private final Map<String, List<String>> controlOutputs;

    public MechaControllerSubsystemAttr(ResourceLocation modelName, Map<String, List<String>> controlOutputs) {
        super(modelName);
        Objects.requireNonNull(controlOutputs, "control_outputs");
        var copy = new LinkedHashMap<String, List<String>>();
        for (var entry : controlOutputs.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "control_outputs channel"),
                    List.copyOf(Objects.requireNonNull(entry.getValue(), "control_outputs targets")));
        }
        this.controlOutputs = Collections.unmodifiableMap(copy);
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
