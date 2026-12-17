package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 机娘的运动控制中枢。作为 MM 子系统提供安装身份、损伤与启停状态，并在被装配体选中后持有唯一的
 * {@link MechaControl}。普通回调只履行 {@link BasicSubsystem} 的职责；逻辑推进与身体步进由持有该
 * 运动编排器的装配体在明确的物理步位置调度，不会因子系统成员顺序被再次推进。
 *
 * <p>只有核心 Part 内的实例可以成为运行时中枢。非核心成员上的同类实例保持普通子系统状态，
 * 不创建也不接受运行时。</p>
 */
public class MechaControllerSubsystem extends BasicSubsystem {

    private final MechaControllerSubsystemAttr mechaAttr;
    /** 被选中的装配体发布的唯一运行时；主线程绑定与解绑，物理线程只读。 */
    private volatile @Nullable MechaControl runtime;

    public MechaControllerSubsystem(ISubsystemHost owner, String name, MechaControllerSubsystemAttr attr) {
        super(owner, name, attr);
        this.mechaAttr = attr;
    }

    /** 本中枢的安装与型号属性。 */
    public MechaControllerSubsystemAttr getControllerAttr() {
        return mechaAttr;
    }

    /** 当前绑定的运动编排器；非核心实例与尚未绑定的实例为 {@code null}。 */
    public @Nullable MechaControl getRuntime() {
        return runtime;
    }

    /**
     * 显式绑定运动编排器。一个中枢实例只持有一个运行时，重复绑定同一实例无副作用。
     *
     * @param control 装配体创建的运行时
     * @throws IllegalStateException 已绑定另一个运行时
     */
    public synchronized void bindRuntime(MechaControl control) {
        Objects.requireNonNull(control, "control");
        if (runtime != null && runtime != control) throw new IllegalStateException("运动控制中枢已持有另一个运行时");
        runtime = control;
    }

    /**
     * 仅解除指定运行时的绑定；传入 {@code null} 时无条件解除。重复调用无副作用。
     */
    public synchronized void unbindRuntime(@Nullable MechaControl expected) {
        if (expected == null || runtime == expected) runtime = null;
    }

    @Override
    public void onDetach() {
        runtime = null;
        super.onDetach();
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        // 路由声明已解析并保存在安装属性中；本轮不把任何频道接入信号拓扑。
        return Map.of();
    }

    /**
     * 在核心 Part 的全部 SubPart 已安装子系统中查找唯一中枢。
     * <p>只按类型收集，读取安装宿主决定运动参考根；不按名字猜、不看质量或声明序、不看启用状态，
     * 以便损坏存档仍可恢复。缺失或存在多个实例都报告内容错误。
     *
     * @param corePart 装配体核心部件
     * @return 唯一中枢实例
     * @throws PackContentException 缺失或重复时抛出，消息列出核心型号、变体、候选宿主与安装名
     */
    public static MechaControllerSubsystem requireUnique(BodyPart corePart) {
        Objects.requireNonNull(corePart, "corePart");
        List<MechaControllerSubsystem> candidates = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (SubPart subPart : corePart.subParts.values()) {
            for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                if (subsystem instanceof MechaControllerSubsystem controller) {
                    candidates.add(controller);
                    labels.add(subPart.name + "/" + controller.getName());
                }
            }
        }
        if (candidates.size() == 1) return candidates.get(0);
        String context = "核心部件 " + corePart.type.getRegistryKey() + "（变体 " + corePart.variantName + "）";
        String problem = candidates.isEmpty()
                ? "缺少运动控制中枢，必须恰好安装一个类型为 " + MechaSubsystemTypes.CONTROLLER_ID + " 的子系统"
                : "存在 " + candidates.size() + " 个运动控制中枢，" + MechaSubsystemTypes.CONTROLLER_ID + " 在核心内必须唯一";
        throw new PackContentException(Component.literal(problem + "：" + context + "；候选 SubPart/安装名 = " + labels));
    }
}
