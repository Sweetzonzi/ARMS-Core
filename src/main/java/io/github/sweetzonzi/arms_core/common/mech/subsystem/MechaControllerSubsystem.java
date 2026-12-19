package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractViewpointSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TargetLock;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.registry.MMEntityDataSerializers;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 机娘的运动控制中枢。作为 MM 子系统提供安装身份、损伤与启停状态，并在被装配体选中后持有唯一的
 * {@link MechaControl}。主线程维护玩家目标锁定。运动与身体步进由装配体在物理步调度，
 * 只使用操作者的运动与观察意图，锁定点由需要瞄准的消费者独立采样。
 *
 * <p>只有核心 Part 内的实例可以成为运行时中枢。非核心成员上的同类实例保持普通子系统状态，
 * 不创建也不接受运行时。</p>
 */
public class MechaControllerSubsystem extends BasicSubsystem implements ITargetLockHost {

    private static final EntityDataAccessor<Optional<TargetIdentity>> DATA_TARGET_LOCK_ID =
            SynchedEntityData.defineId(MechaControllerSubsystem.class, MMEntityDataSerializers.getOPTIONAL_TARGET_IDENTITY());
    private final TargetLock targetLock = new TargetLock(this);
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
        if (runtime == null || expected != null && runtime != expected) return;
        runtime = null;
        releaseTargeting();
    }

    @Override
    public void onDetach() {
        unbindRuntime(null);
        super.onDetach();
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_TARGET_LOCK_ID, Optional.empty());
    }

    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (key == DATA_TARGET_LOCK_ID && getLevel().isClientSide()) {
            targetLock.acceptSyncedIdentity(synchedData.get(DATA_TARGET_LOCK_ID).orElse(null));
        }
    }

    @Override
    public void onTargetLockChanged(@Nullable TargetIdentity identity) {
        synchedData.set(DATA_TARGET_LOCK_ID, Optional.ofNullable(identity));
    }

    @Override
    public void onTick() {
        super.onTick();
        targetLock.tick();
    }

    @Override
    public void onDisabled() {
        super.onDisabled();
        stopObservation();
    }

    @Override
    public void onDestroyed() {
        super.onDestroyed();
        stopObservation();
    }

    /** 停用时保留玩家绑定。客户端只释放观测，同步身份由服务端维护。 */
    private void stopObservation() {
        if (getLevel().isClientSide()) targetLock.invalidateContacts();
        else targetLock.clear();
    }

    /** 实例退场时的主线程收尾。释放按实例核对，不能影响同一玩家刚取得的新机体。 */
    private void releaseTargeting() {
        if (getLevel().isClientSide() && targetSensorObserver() instanceof IEntityMixin binding) {
            binding.machine_Max$unbindIntrinsicLockHost(this);
        }
        targetLock.clear();
    }

    @Override
    public TargetLock targetLock() {
        return targetLock;
    }

    /** 客户端镜像由登记表管理。只有服务端的物理机体会设置入世标记。 */
    @Override
    public boolean canHoldTargetLock() {
        if (runtime == null || currentTargeting() == null || !isActive()
                || !(getSubPart().part.assembly instanceof ArmsCore core)
                || core.getControllerSubsystem() != this || core.getMechaControl() != runtime
                || MechaCoreRegistry.get(getLevel(), core.getAssemblyId()) != core
                || !getLevel().isClientSide() && !core.isInLevel()) return false;
        IArmsHost host = core.getHost();
        return host != null && host.getControlledArmsCore() == core && host.getHostEntity() instanceof Player player
                && player.level() == getLevel() && player.isAlive() && !player.isSpectator()
                && (!getLevel().isClientSide() || player.isLocalPlayer())
                && player instanceof IEntityMixin binding
                && !(binding.machine_Max$getControllingSubsystem() instanceof ITargetLockHost);
    }

    @Override
    public boolean isControlledBy(Player player) {
        return !getLevel().isClientSide() && player == targetSensorObserver() && canHoldTargetLock();
    }

    @Override
    public @Nullable Player targetSensorObserver() {
        if (!(getSubPart().part.assembly instanceof ArmsCore core)) return null;
        IArmsHost host = core.getHost();
        return host != null && host.getHostEntity() instanceof Player player ? player : null;
    }

    @Override
    public boolean isOwnTarget(Target target) {
        if (target instanceof EntityTarget entity) return entity.entity() == targetSensorObserver();
        return target instanceof HitBox box && box.getSubPart().part.assembly == getSubPart().part.assembly;
    }

    @Override
    public @Nullable ViewpointTargeting currentTargeting() {
        return mechaAttr.getControllerStaticAttr().getTargeting();
    }

    /** 机体仅使用随逻辑眼位移动的虚拟观察者，视角切换不改变获取来源。 */
    @Override
    public @Nullable AbstractViewpointSubsystem currentEntityViewpoint() {
        return null;
    }

    @Override
    public @Nullable Vec3 targetLockAnchor() {
        Player player = targetSensorObserver();
        return player == null ? null : player.getEyePosition();
    }

    @Override
    public boolean isTargetLockOwnerValid(@Nullable AbstractViewpointSubsystem owner) {
        ViewpointTargeting targeting = currentTargeting();
        return owner == null && targeting != null && targeting.canLock();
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
