package io.github.sweetzonzi.arms_core.common.mech.subsystem;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.ArmAim;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.arms_core.network.payload.MechaAcceptedInputPayload;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractViewpointSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TargetLock;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.registry.MMEntityDataSerializers;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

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
    /** 主/副武器通道的发现结果；只在主线程整体替换。 */
    private volatile List<DiscoveredWeapon> mainWeapons = List.of();
    private volatile List<DiscoveredWeapon> secondaryWeapons = List.of();
    /** 本端接受的原始武器输入状态；主线程独占。 */
    private boolean weaponInputActive;
    /** 主线程接受输入，物理线程只用此位维持腰射姿态。 */
    private volatile boolean weaponMainHeld;
    private boolean weaponSecondaryHeld;
    private Vec3 weaponLook = Vec3.ZERO;
    private int weaponExecutorId = -1;
    /** 本端信号源的来源代次，供武器控制器作废旧快照。 */
    private long weaponSourceRevision;
    /** 是否已向武器频道投过值，用于失权时只清一次。 */
    private boolean weaponSignalsPublished;

    /** 已发现武器控制器及到达它的输出频道。 */
    public record DiscoveredWeapon(String channel, WeaponControllerSubsystem controller) {
    }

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
        deactivateWeaponInput(true);
        releaseTargeting();
    }

    @Override
    public void onDetach() {
        unbindRuntime(null);
        super.onDetach();
    }

    @Override
    public void onAttach() {
        super.onAttach();
        resolveWeaponControllers();
    }

    @Override
    public void onVehicleStructureChanged() {
        super.onVehicleStructureChanged();
        resolveWeaponControllers();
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
        // 换锁或清锁使旧火控解失效；两端都在本地同步回调里换代，不经过原始输入广播。
        weaponSourceRevision++;
    }

    @Override
    public void onTick() {
        super.onTick();
        targetLock.tick();
        tickWeaponInput();
    }

    @Override
    public void onDisabled() {
        super.onDisabled();
        deactivateWeaponInput(true);
        stopObservation();
    }

    @Override
    public void onDestroyed() {
        super.onDestroyed();
        deactivateWeaponInput(true);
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
    public @Nullable Player getSignalOperator() {
        Player player = targetSensorObserver();
        return player != null && player.isAlive() ? player : null;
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

    /**
     * 在主线程发现同装配体的主/副武器控制器。发现沿中枢声明的输出频道和首跳表进行；
     * 同一控制器同时进入两档属于接线错误，被记录并从两侧都排除。
     */
    public void resolveWeaponControllers() {
        List<DiscoveredWeapon> main = discoverWeapons(mechaAttr.getMainWeaponOutputs());
        List<DiscoveredWeapon> secondary = discoverWeapons(mechaAttr.getSecondaryWeaponOutputs());
        Set<WeaponControllerSubsystem> secondarySet =
                Collections.newSetFromMap(new IdentityHashMap<>());
        for (DiscoveredWeapon entry : secondary) secondarySet.add(entry.controller());
        List<DiscoveredWeapon> keptMain = new ArrayList<>(main.size());
        Set<WeaponControllerSubsystem> duplicateSet =
                Collections.newSetFromMap(new IdentityHashMap<>());
        for (DiscoveredWeapon entry : main) {
            if (secondarySet.contains(entry.controller())) {
                duplicateSet.add(entry.controller());
                warnDuplicateWeapon(entry.controller());
            } else {
                keptMain.add(entry);
            }
        }
        List<DiscoveredWeapon> keptSecondary = new ArrayList<>(secondary.size());
        for (DiscoveredWeapon entry : secondary) {
            if (!duplicateSet.contains(entry.controller())) keptSecondary.add(entry);
        }
        this.mainWeapons = List.copyOf(keptMain);
        this.secondaryWeapons = List.copyOf(keptSecondary);
    }

    private static void warnDuplicateWeapon(WeaponControllerSubsystem controller) {
        ARMS.LOGGER.warn(
                "武器控制器 {} 同时出现在主、副武器发现结果中，已拒绝该控制器的两档归属",
                controller.getName());
    }

    private List<DiscoveredWeapon> discoverWeapons(Map<String, List<String>> outputs) {
        List<DiscoveredWeapon> found = new ArrayList<>();
        Set<WeaponControllerSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<String, List<String>> entry : outputs.entrySet()) {
            String channel = entry.getKey();
            if (channel.isEmpty()) continue;
            for (List<ISignalReceiver> terminals : resolveTargets(channel, entry.getValue()).values()) {
                for (ISignalReceiver terminal : terminals) {
                    if (terminal instanceof WeaponControllerSubsystem controller
                            && controller.getOwner().getSubPart().getPart().assembly
                            == this.getOwner().getSubPart().getPart().assembly
                            && seen.add(controller)) {
                        found.add(new DiscoveredWeapon(channel, controller));
                    }
                }
            }
        }
        return found;
    }

    /** 当前已发现的主武器控制器与到达频道；列表不可变。 */
    public List<DiscoveredWeapon> getMainWeapons() {
        return mainWeapons;
    }

    /** 当前已发现的副武器控制器与到达频道；列表不可变。 */
    public List<DiscoveredWeapon> getSecondaryWeapons() {
        return secondaryWeapons;
    }

    /** 本端接受的原始武器输入状态是否有效。 */
    public boolean hasWeaponInput() {
        return weaponInputActive;
    }

    public boolean isMainWeaponHeld() {
        return weaponMainHeld;
    }

    public boolean isSecondaryWeaponHeld() {
        return weaponSecondaryHeld;
    }

    public long getWeaponSourceRevision() {
        return weaponSourceRevision;
    }

    /**
     * 服务端主线程接受一份上行原始输入。控制权、战斗模式或中枢状态不满足时不写状态。
     *
     * @return 是否接受
     */
    public boolean acceptServerWeaponInput(Player executor, boolean main, boolean secondary,
                                           Vec3 lookWorld) {
        if (!canOperateWeaponInput(executor) || !finiteDirection(lookWorld)) return false;
        applyWeaponInput(executor.getId(), main, secondary, lookWorld.normalize());
        return true;
    }

    /** 客户端主线程应用广播来的原始输入。 */
    public void applyWeaponInputFromSync(int executorId, boolean main, boolean secondary, Vec3 lookWorld) {
        if (!finiteDirection(lookWorld)) {
            clearWeaponInputFromSync();
            return;
        }
        applyWeaponInput(executorId, main, secondary, lookWorld.normalize());
    }

    private static boolean finiteDirection(Vec3 look) {
        return look != null && look.lengthSqr() > 1e-12
                && Double.isFinite(look.x) && Double.isFinite(look.y) && Double.isFinite(look.z);
    }

    private void applyWeaponInput(int executorId, boolean main, boolean secondary, Vec3 look) {
        boolean sourceChanged = !weaponInputActive || weaponExecutorId != executorId;
        if (sourceChanged) weaponSourceRevision++;
        weaponInputActive = true;
        weaponExecutorId = executorId;
        weaponMainHeld = main;
        weaponSecondaryHeld = secondary;
        weaponLook = look;
    }

    /** 客户端主线程处理服务端的清除样本；不向网络转发。 */
    public void clearWeaponInputFromSync() {
        deactivateWeaponInput(false);
    }

    /** 主线程收回服务端武器输入并清除已发布的频道槽位。 */
    public void revokeServerWeaponInput() {
        deactivateWeaponInput(true);
    }

    private void deactivateWeaponInput(boolean notifyClients) {
        int previousExecutor = weaponExecutorId;
        boolean wasActive = weaponInputActive || weaponSignalsPublished;
        weaponInputActive = false;
        weaponMainHeld = false;
        weaponSecondaryHeld = false;
        weaponLook = Vec3.ZERO;
        weaponExecutorId = -1;
        if (!wasActive) return;
        weaponSourceRevision++;
        clearPublishedWeaponSignals();
        if (notifyClients && !getLevel().isClientSide && previousExecutor >= 0
                && getLevel() instanceof ServerLevel serverLevel) {
            PacketDistributor.sendToPlayersInDimension(serverLevel, new MechaAcceptedInputPayload(
                    ((ArmsCore) getSubPart().part.assembly).getAssemblyId(), previousExecutor,
                    false, false, Vec3.ZERO));
        }
    }

    private void tickWeaponInput() {
        if (!(getSubPart().part.assembly instanceof ArmsCore)) return;
        if (!weaponInputActive) {
            clearPublishedWeaponSignals();
            return;
        }
        Player executor = resolveWeaponExecutor();
        if (executor == null || !canOperateWeaponInput(executor)) {
            // 服务端失权时把清除样本广播到客户端；客户端只清本地状态，不反向广播。
            deactivateWeaponInput(!getLevel().isClientSide);
            return;
        }
        publishWeaponSignals(executor);
    }

    private @Nullable Player resolveWeaponExecutor() {
        if (weaponExecutorId < 0) return null;
        return getLevel().getEntity(weaponExecutorId) instanceof Player player ? player : null;
    }

    /**
     * 输入执行关系与装配体绑定是否仍允许使用武器输入。服务端为权 Authoritative，客户端只用于本地模拟与表现。
     */
    private boolean canOperateWeaponInput(Player player) {
        if (runtime == null || !isActive() || isDestroyed()) return false;
        if (!(getSubPart().part.assembly instanceof ArmsCore core)) return false;
        if (core.getControllerSubsystem() != this || core.getMechaControl() != runtime
                || MechaCoreRegistry.get(getLevel(), core.getAssemblyId()) != core
                || !getLevel().isClientSide && !core.isInLevel()) return false;
        if (core.getOperatorMode() != OperatorMode.COMBAT) {
            return false;
        }
        IArmsHost host = core.getHost();
        return host != null && host.getControlledArmsCore() == core && host.getHostEntity() == player
                && player.level() == getLevel() && player.isAlive() && !player.isSpectator()
                && (!getLevel().isClientSide || player.isLocalPlayer())
                && player instanceof IEntityMixin binding
                && !(binding.machine_Max$getControllingSubsystem() instanceof ITargetLockHost);
    }

    /**
     * 本端信号源：由本机原始输入状态、本端目标锁定与本端世界求值构造 AimInputSignal，
     * 按主/副档直接投给已发现的控制器。只在主线程调用。
     */
    private void publishWeaponSignals(Player executor) {
        Vec3 aimPoint = ArmAim.aimPoint(executor, weaponLook);
        Target target = targetLock.target();
        AimInputSignal.Origin origin = new AimInputSignal.Origin(
                weaponSourceRevision, executor, null, true, false);
        AimInputSignal base = new AimInputSignal(aimPoint, Vec2.ZERO, AimTargetState.Mode.WORLD,
                false, 0, target, origin);
        for (DiscoveredWeapon entry : mainWeapons) {
            sendSignalToTarget(entry.channel(), SignalPins.AIM_FIRE, entry.controller(), base.withFiring(weaponMainHeld));
        }
        for (DiscoveredWeapon entry : secondaryWeapons) {
            sendSignalToTarget(entry.channel(), SignalPins.AIM_FIRE, entry.controller(), base.withFiring(weaponSecondaryHeld));
        }
        weaponSignalsPublished = true;
    }

    private void clearPublishedWeaponSignals() {
        if (!weaponSignalsPublished) return;
        for (DiscoveredWeapon entry : mainWeapons) {
            sendSignalToTarget(entry.channel(), SignalPins.AIM_FIRE, entry.controller(), EmptySignal.INSTANCE);
        }
        for (DiscoveredWeapon entry : secondaryWeapons) {
            sendSignalToTarget(entry.channel(), SignalPins.AIM_FIRE, entry.controller(), EmptySignal.INSTANCE);
        }
        weaponSignalsPublished = false;
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        return mechaAttr.getAllOutputs();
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
