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
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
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
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetLockSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.PositionTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.registry.MMEntityDataSerializers;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 机娘的运动控制中枢。作为 MM 子系统提供安装身份、损伤与启停状态，在被装配体选中后持有唯一的
 * {@link MechaControl}，同时自主组合持有第一层 {@link ControlGroupSet} 与第二层
 * {@link ActiveWeaponSelection} 并实现 {@link IWeaponControlHost}，与 Machine-Max 载具座椅共享
 * 无边框单色 AUI 武器快切界面与双向选态同步载荷。
 *
 * <p>只有核心 Part 内的实例可以成为运行时中枢。非核心成员上的同类实例保持普通子系统状态，
 * 不创建也不接受运行时。</p>
 */
public class MechaControllerSubsystem extends BasicSubsystem implements ITargetLockHost, IWeaponControlHost {

    private static final EntityDataAccessor<Optional<TargetIdentity>> DATA_TARGET_LOCK_ID =
            SynchedEntityData.defineId(MechaControllerSubsystem.class, MMEntityDataSerializers.getOPTIONAL_TARGET_IDENTITY());
    private static final EntityDataAccessor<Boolean> DATA_WEAPON_TRACKING =
            SynchedEntityData.defineId(MechaControllerSubsystem.class, EntityDataSerializers.BOOLEAN);

    private final TargetLock targetLock = new TargetLock(this);
    private final MechaControllerSubsystemAttr mechaAttr;
    @Nullable
    private final ControlGroupSet boundControlGroupPreset;
    private ControlGroupSet controlGroupSet = ControlGroupSet.EMPTY;
    private final ActiveWeaponSelection weaponSelection = new ActiveWeaponSelection();
    private boolean attached;

    /** 被选中的装配体发布的唯一运行时；主线程绑定与解绑，物理线程只读。 */
    private volatile @Nullable MechaControl runtime;
    /** 各槽（WEAPON_1..4）第一层发现到的武器控制器与到达频道；只在主线程整体替换。 */
    private volatile Map<ActiveWeaponSelection.Slot, List<DiscoveredWeapon>> discoveredBySlot = emptySlotMap();
    /** 上一轮由武器槽写入 AIM_FIRE 的 (接收者, 到达频道) 集合，用于退选与失权时精准清槽。 */
    private final Set<WeaponDeliveryRoute> lastWeaponSignalRoutes = new LinkedHashSet<>();

    /** 主线程接受武器输入，物理线程据此区分本地驾驶员和旁观者。 */
    private volatile boolean weaponInputActive;
    /** 4 路扳机按住位掩码（bit 0..3 对应 WEAPON_1..4）；主线程写入，物理线程只读。 */
    private volatile int weaponTriggerMask;
    private volatile Vec3 weaponLook = Vec3.ZERO;
    private volatile Vec3 trackedDirection = Vec3.ZERO;
    private int weaponExecutorId = -1;
    /** 本端信号源的来源代次，供武器控制器作废旧快照。 */
    private long weaponSourceRevision;
    /** 是否已向武器频道投过值，用于失权时只清一次。 */
    private boolean weaponSignalsPublished;

    /** 已发现武器控制器、到达频道与该频道越级量。 */
    public record DiscoveredWeapon(String channel, WeaponControllerSubsystem controller, int priority) {
        public DiscoveredWeapon(String channel, WeaponControllerSubsystem controller) {
            this(channel, controller, 0);
        }
    }

    private record WeaponDeliveryRoute(ISignalReceiver receiver, String arrivedChannel) {
    }

    private record PendingWeaponDelivery(boolean firing, boolean mainFiring, int priority) {
    }

    public MechaControllerSubsystem(ISubsystemHost owner, String name, MechaControllerSubsystemAttr attr) {
        super(owner, name, attr);
        this.mechaAttr = attr;
        this.boundControlGroupPreset = resolveControlGroupPreset(attr);
        if (this.boundControlGroupPreset != null) {
            this.controlGroupSet = copyControlGroupSet(this.boundControlGroupPreset);
        }
    }

    @Nullable
    private static ControlGroupSet resolveControlGroupPreset(MechaControllerSubsystemAttr attr) {
        ResourceLocation presetRl = attr.getControlGroupPreset();
        if (presetRl.equals(AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET)) return null;
        ControlGroupSet preset = MMDynamicRes.CONTROL_GROUP_PRESETS.get(presetRl);
        if (preset == null) {
            ARMS.LOGGER.warn("机娘控制组预设 {} 未找到，使用空控制组", presetRl);
        }
        return preset;
    }

    private static ControlGroupSet copyControlGroupSet(ControlGroupSet source) {
        if (source == null || source == ControlGroupSet.EMPTY) return ControlGroupSet.EMPTY;
        return new ControlGroupSet(source.baseGroup, source.groups, source.getGuiActions(), source.getActiveIndex());
    }

    private static Map<ActiveWeaponSelection.Slot, List<DiscoveredWeapon>> emptySlotMap() {
        EnumMap<ActiveWeaponSelection.Slot, List<DiscoveredWeapon>> map = new EnumMap<>(ActiveWeaponSelection.Slot.class);
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            map.put(slot, List.of());
        }
        return Collections.unmodifiableMap(map);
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
        weaponSelection.reset();
        releaseTargeting();
    }

    @Override
    public void onDetach() {
        attached = false;
        unbindRuntime(null);
        super.onDetach();
    }

    @Override
    public void onAttach() {
        super.onAttach();
        attached = true;
        setTargetFromNames();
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
        builder.define(DATA_WEAPON_TRACKING, true);
    }

    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        // 跟踪开关和锁定身份各自失效上一份火控解，保留四路原始扳机。
        if (key == DATA_TARGET_LOCK_ID || key == DATA_WEAPON_TRACKING) weaponSourceRevision++;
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
    public boolean isWeaponTrackingEnabled() {
        return synchedData.get(DATA_WEAPON_TRACKING);
    }

    @Override
    public void setWeaponTrackingEnabled(boolean enabled) {
        if (!getLevel().isClientSide()) synchedData.set(DATA_WEAPON_TRACKING, enabled);
    }

    @Override
    public TargetLock targetLock() {
        return targetLock;
    }

    /**
     * 客户端主线程只向当前由本地玩家操控的机体提供提示音。
     *
     * @return 生效中枢的音效配置，座位接管或机体失去操作权时为空
     */
    @Override
    public @Nullable TargetLockSoundAttr localTargetSounds() {
        return canHoldTargetLock() && targetSensorObserver() instanceof IEntityMixin binding
                && binding.machine_Max$getActiveLockHost() == this ? mechaAttr.getControllerStaticAttr().getSounds() : null;
    }

    /** 客户端镜像由登记表管理。只有服务端的物理机体会设置入世标记。 */
    @Override
    public boolean canHoldTargetLock() {
        return mechaAttr.getControllerStaticAttr().getTargeting() != null && isHostControlActive();
    }

    /** 通用归属状态校验（不要求当前处于战斗模式，供目标锁定与武器快切共用）。 */
    private boolean isHostControlActive() {
        if (runtime == null || !isActive() || isDestroyed()
                || !(getSubPart().part.assembly instanceof ArmsCore core)
                || core.getControllerSubsystem() != this || core.getMechaControl() != runtime
                || MechaCoreRegistry.get(getLevel(), core.getAssemblyId()) != core
                || (!getLevel().isClientSide() && !core.isInLevel())) {
            return false;
        }
        IArmsHost host = core.getHost();
        return host != null && host.getControlledArmsCore() == core && host.getHostEntity() instanceof Player player
                && player.level() == getLevel() && player.isAlive() && !player.isSpectator()
                && (!getLevel().isClientSide() || player.isLocalPlayer())
                && player instanceof IEntityMixin binding
                && binding.machine_Max$getControllingSubsystem() == null;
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

    /**
     * 双端主线程仅自动获取非友方敌怪。中立生物、玩家和归属不明的装配体留给手动指定。
     *
     * @param candidate 当前可锁候选
     * @return 机体处于战斗模式且目标明确敌对时为真
     */
    @Override
    public boolean canAutoAcquireTarget(Target candidate) {
        if (!(candidate instanceof EntityTarget target) || !(target.entity() instanceof Enemy)
                || target.entity() instanceof NeutralMob) return false;
        Player player = targetSensorObserver();
        ViewpointTargeting targeting = currentTargeting();
        return player != null && !player.isAlliedTo(target.entity()) && targeting != null && targeting.canLock();
    }

    /**
     * 双端主线程按已确认的操作模式选择能力。探索时保留接触和识别，禁止获取并使已有锁定失效。
     *
     * @return 战斗时使用型号的完整能力，探索时只提供搜索与识别，未安装传感器时为空
     */
    @Override
    public @Nullable ViewpointTargeting currentTargeting() {
        var model = mechaAttr.getControllerStaticAttr();
        return getSubPart().part.assembly instanceof ArmsCore core && core.getOperatorMode() == OperatorMode.COMBAT
                ? model.getTargeting() : model.getExplorationTargeting();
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

    // ===== IWeaponControlHost 与控制组 =====

    @Override
    public AbstractSubsystem asSubsystem() {
        return this;
    }

    @Override
    public boolean isWeaponControlAuthorized(Player player) {
        return player != null && player == targetSensorObserver() && isHostControlActive();
    }

    @Override
    public ControlGroupSet getControlGroupSet() {
        return controlGroupSet;
    }

    @Override
    public void setControlGroupSet(ControlGroupSet cgs) {
        clearPublishedWeaponSignals();
        this.controlGroupSet = cgs != null ? copyControlGroupSet(cgs) : ControlGroupSet.EMPTY;
        if (!attached) return;
        setTargetFromNames();
        resolveWeaponControllers();
    }

    /**
     * 在主线程按当前 {@link ControlGroupSet} 的 4 路武器目标表发现同装配体武器控制器，
     * 并用第一层候选池裁剪第二层运行期激活选态。允许同一控制器跨槽共享。
     */
    public void resolveWeaponControllers() {
        EnumMap<ActiveWeaponSelection.Slot, List<DiscoveredWeapon>> next = new EnumMap<>(ActiveWeaponSelection.Slot.class);
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            next.put(slot, List.copyOf(discoverWeapons(controlGroupSet.getMergedWeaponTargets(slot))));
        }
        this.discoveredBySlot = Collections.unmodifiableMap(next);
        reconcileWeaponSelection();
    }

    private List<DiscoveredWeapon> discoverWeapons(Map<String, List<String>> outputs) {
        if (outputs.isEmpty()) return List.of();
        List<DiscoveredWeapon> found = new ArrayList<>();
        Set<WeaponControllerSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<String, List<String>> entry : outputs.entrySet()) {
            String channel = entry.getKey();
            if (channel.isEmpty()) continue;
            int priority = controlGroupSet.priorityOf(channel);
            for (Map.Entry<String, List<ISignalReceiver>> arrival : resolveTargets(channel, entry.getValue()).entrySet()) {
                String arrivedChannel = arrival.getKey();
                for (ISignalReceiver terminal : arrival.getValue()) {
                    if (terminal instanceof WeaponControllerSubsystem controller
                            && controller.getOwner().getSubPart().getPart().assembly
                            == this.getOwner().getSubPart().getPart().assembly
                            && seen.add(controller)) {
                        found.add(new DiscoveredWeapon(arrivedChannel, controller, priority));
                    }
                }
            }
        }
        return found;
    }

    @Override
    public List<WeaponControllerSubsystem> getCandidateWeaponControllers(ActiveWeaponSelection.Slot slot) {
        List<DiscoveredWeapon> discovered = discoveredBySlot.getOrDefault(slot, List.of());
        if (discovered.isEmpty()) return List.of();
        List<WeaponControllerSubsystem> result = new ArrayList<>(discovered.size());
        for (DiscoveredWeapon entry : discovered) {
            WeaponControllerSubsystem wc = entry.controller();
            if (wc.isActive() && !wc.isDestroyed() && !wc.getSubPart().isRemoved) {
                result.add(wc);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public List<WeaponControllerSubsystem> getActiveWeaponControllers(ActiveWeaponSelection.Slot slot) {
        return weaponSelection.resolveActive(slot, getCandidateWeaponControllers(slot));
    }

    @Override
    public boolean isWeaponSlotExplicitEmpty(ActiveWeaponSelection.Slot slot) {
        return weaponSelection.isExplicitEmpty(slot);
    }

    private Map<ActiveWeaponSelection.Slot, List<WeaponControllerSubsystem>> allSlotCandidates() {
        EnumMap<ActiveWeaponSelection.Slot, List<WeaponControllerSubsystem>> map =
                new EnumMap<>(ActiveWeaponSelection.Slot.class);
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            map.put(slot, getCandidateWeaponControllers(slot));
        }
        return map;
    }

    public void reconcileWeaponSelection() {
        weaponSelection.reconcile(allSlotCandidates());
    }

    @Override
    public ActiveWeaponSelection.WireSnapshot captureWeaponSelection() {
        return weaponSelection.captureSnapshot(allSlotCandidates());
    }

    @Override
    public void applyWeaponSelection(ActiveWeaponSelection.WireSnapshot snapshot, boolean executeBeltSelection) {
        if (snapshot == null) return;
        weaponSelection.applySnapshot(snapshot, allSlotCandidates());
        if (weaponInputActive) {
            Player executor = resolveWeaponExecutor();
            if (executor != null && canOperateWeaponInput(executor)) {
                publishWeaponSignals(executor);
            } else {
                clearInactiveWeaponSignalRoutes();
            }
        } else {
            clearInactiveWeaponSignalRoutes();
        }
        if (executeBeltSelection && getLevel() != null && !getLevel().isClientSide() && isActive() && !isDestroyed()) {
            applyBeltSelections(snapshot.beltSelections());
        }
    }

    private void applyBeltSelections(List<ActiveWeaponSelection.BeltSelection> selections) {
        if (selections == null || selections.isEmpty()) return;
        Map<WeaponControllerSubsystem, Integer> allowedPriority = new IdentityHashMap<>();
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            for (DiscoveredWeapon entry : discoveredBySlot.getOrDefault(slot, List.of())) {
                WeaponControllerSubsystem wc = entry.controller();
                if (wc.isActive() && !wc.isDestroyed() && !wc.getSubPart().isRemoved) {
                    allowedPriority.merge(wc, entry.priority(), Math::max);
                }
            }
        }
        List<WeaponControllerSubsystem> allCandidates = new ArrayList<>(allowedPriority.keySet());
        for (ActiveWeaponSelection.BeltSelection entry : selections) {
            WeaponControllerSubsystem target = ActiveWeaponSelection.resolveRef(allCandidates, entry.controller());
            if (target == null) continue;
            int priority = allowedPriority.getOrDefault(target, 0);
            target.selectBelt(entry.provider(), this, priority);
        }
    }

    /** 读取指定槽当前已发现（第一层）的武器控制器与到达频道。 */
    public List<DiscoveredWeapon> getDiscoveredWeapons(ActiveWeaponSelection.Slot slot) {
        return discoveredBySlot.getOrDefault(slot, List.of());
    }

    /** 读取指定槽当前激活（第二层）的武器控制器与到达频道。 */
    public List<DiscoveredWeapon> getActiveWeapons(ActiveWeaponSelection.Slot slot) {
        List<WeaponControllerSubsystem> active = getActiveWeaponControllers(slot);
        if (active.isEmpty()) return List.of();
        Set<WeaponControllerSubsystem> activeSet = Collections.newSetFromMap(new IdentityHashMap<>(active.size()));
        activeSet.addAll(active);
        List<DiscoveredWeapon> result = new ArrayList<>(active.size());
        for (DiscoveredWeapon entry : discoveredBySlot.getOrDefault(slot, List.of())) {
            if (activeSet.contains(entry.controller())) result.add(entry);
        }
        return List.copyOf(result);
    }

    /** 结算后只读本刻槽位归属与整发计数。共享站由任一扳机开火都可触发主手动作。 */
    public boolean mainWeaponFiredThisTick() {
        var slot = ActiveWeaponSelection.Slot.WEAPON_1;
        var weapons = discoveredBySlot.getOrDefault(slot, List.of());
        for (int i = 0; i < weapons.size(); i++) {
            var station = weapons.get(i).controller();
            if (station.getCommittedShotsThisTick() > 0 && weaponSelection.isSelected(slot, station)) return true;
        }
        return false;
    }

    /** 当前激活的主手（1 号槽）武器控制器，供右臂 IK 和准星使用。 */
    public List<DiscoveredWeapon> getMainWeapons() {
        return getActiveWeapons(ActiveWeaponSelection.Slot.WEAPON_1);
    }

    /** 当前激活的 2/3/4 号槽武器控制器并集（按槽序去重）。 */
    public List<DiscoveredWeapon> getSecondaryWeapons() {
        List<DiscoveredWeapon> result = new ArrayList<>();
        Set<WeaponControllerSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ActiveWeaponSelection.Slot slot : List.of(
                ActiveWeaponSelection.Slot.WEAPON_2,
                ActiveWeaponSelection.Slot.WEAPON_3,
                ActiveWeaponSelection.Slot.WEAPON_4)) {
            for (DiscoveredWeapon entry : getActiveWeapons(slot)) {
                if (seen.add(entry.controller())) result.add(entry);
            }
        }
        return List.copyOf(result);
    }

    /** 本端接受的原始武器输入状态是否有效。 */
    public boolean hasWeaponInput() {
        return weaponInputActive;
    }

    /** 4 路扳机按住位掩码（bit 0..3 对应 WEAPON_1..4）。 */
    public int getWeaponTriggerMask() {
        return weaponTriggerMask;
    }

    /**
     * 客户端主线程计算精瞄朝向，双端物理线程计算持枪角，两处优先使用跟踪方向。
     * 手瞄时本机直接采用本地视线，旁观者使用服务端接受的方向。
     * @return 跟踪方向或广播方向，零向量让控制器使用当下的观察输入
     */
    public Vec3 getWeaponDirection() {
        Vec3 tracked = trackedDirection;
        if (tracked.lengthSqr() > 1e-8) return tracked;
        return weaponInputActive && getLevel().isClientSide() ? Vec3.ZERO : weaponLook;
    }

    public boolean isWeaponSlotHeld(ActiveWeaponSelection.Slot slot) {
        return (weaponTriggerMask & (1 << slot.index())) != 0;
    }

    /** 1 号槽（主手）扳机是否按住，供物理线程维持腰射姿态。 */
    public boolean isMainWeaponHeld() {
        return isWeaponSlotHeld(ActiveWeaponSelection.Slot.WEAPON_1);
    }

    public boolean isSecondaryWeaponHeld() {
        return (weaponTriggerMask & 0b1110) != 0;
    }

    public long getWeaponSourceRevision() {
        return weaponSourceRevision;
    }

    /**
     * 服务端主线程接受一份 4 路原始武器输入。控制权、战斗模式或中枢状态不满足时不写状态。
     *
     * @param executor    操作玩家
     * @param triggerMask 4 路扳机位掩码（bit 0..3 对应 WEAPON_1..4）
     * @param lookWorld   世界观察方向
     * @return 是否接受
     */
    public boolean acceptServerWeaponInput(Player executor, int triggerMask, Vec3 lookWorld) {
        if (!canOperateWeaponInput(executor) || !finiteDirection(lookWorld)) return false;
        applyWeaponInput(executor.getId(), triggerMask & 0xF, lookWorld.normalize());
        return true;
    }

    /**
     * 客户端主线程接收服务端认可的输入。旁观机体只保留持枪方向，武器信号由本机驾驶员发布。
     * @param executorId 驾驶员实体编号
     * @param triggerMask 四路持续扳机，取低四位
     * @param lookWorld 世界观察方向，零向量清除输入
     */
    public void applyWeaponInputFromSync(int executorId, int triggerMask, Vec3 lookWorld) {
        if (!finiteDirection(lookWorld)) {
            clearWeaponInputFromSync();
            return;
        }
        if (!(getLevel().getEntity(executorId) instanceof Player executor)) return;
        if (!executor.isLocalPlayer()) {
            if (weaponInputActive) deactivateWeaponInput(false);
            weaponLook = lookWorld.normalize();
            return;
        }
        applyWeaponInput(executorId, triggerMask & 0xF, lookWorld.normalize());
    }

    private static boolean finiteDirection(Vec3 look) {
        return look != null && look.lengthSqr() > 1e-12
                && Double.isFinite(look.x) && Double.isFinite(look.y) && Double.isFinite(look.z);
    }

    private void applyWeaponInput(int executorId, int triggerMask, Vec3 look) {
        boolean sourceChanged = !weaponInputActive || weaponExecutorId != executorId;
        if (sourceChanged) {
            weaponSourceRevision++;
            trackedDirection = Vec3.ZERO;
        }
        weaponInputActive = true;
        weaponExecutorId = executorId;
        weaponTriggerMask = triggerMask;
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
        weaponTriggerMask = 0;
        weaponLook = Vec3.ZERO;
        trackedDirection = Vec3.ZERO;
        weaponExecutorId = -1;
        if (!wasActive) return;
        weaponSourceRevision++;
        clearPublishedWeaponSignals();
        if (notifyClients && !getLevel().isClientSide && previousExecutor >= 0
                && getLevel() instanceof ServerLevel serverLevel) {
            PacketDistributor.sendToPlayersInDimension(serverLevel, new MechaAcceptedInputPayload(
                    ((ArmsCore) getSubPart().part.assembly).getAssemblyId(), previousExecutor,
                    0, Vec3.ZERO));
        }
    }

    private void tickWeaponInput() {
        if (!(getSubPart().part.assembly instanceof ArmsCore)) return;
        // 旁观端也按本刻的锁定位置更新持枪，目标移动无需等待驾驶员的下一份输入。
        if (weaponLook.lengthSqr() > 0) {
            Vec3 point = isWeaponTrackingEnabled() ? targetLock.point(1) : null;
            Player observer = point == null ? null : targetSensorObserver();
            trackedDirection = observer == null || getMainWeapons().isEmpty()
                    ? Vec3.ZERO : point.subtract(observer.getEyePosition());
        }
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
     * 输入执行关系与装配体绑定是否仍允许使用武器输入。服务端为权威，客户端只用于本地模拟与表现。
     */
    private boolean canOperateWeaponInput(Player player) {
        if (!isHostControlActive()) return false;
        ArmsCore core = (ArmsCore) getSubPart().part.assembly;
        return core.getOperatorMode() == OperatorMode.COMBAT
                && core.getHost() != null
                && core.getHost().getHostEntity() == player;
    }

    /**
     * 本端信号源：由本机 4 路原始扳机、本端目标锁定与本端世界求值构造 {@link AimInputSignal}，
     * 按 view_targets（常驻只瞄）与第二层激活武器槽定向投递，并对退选控制器立刻写空释放操作权。
     */
    private void publishWeaponSignals(Player executor) {
        Vec3 eye = executor.getEyePosition();
        HitResult hit = ArmAim.trace(executor, eye, eye.add(weaponLook.scale(ArmAim.VIEW_RANGE)));
        Vec3 aimPoint = hit.getLocation();
        Target target = isWeaponTrackingEnabled() ? targetLock.target() : null;
        // 服务端把这条手瞄射线实际命中的表面交给导引头。瞄空时的射程末端只供指向。
        if (target == null && !getLevel().isClientSide() && hit.getType() != HitResult.Type.MISS) {
            target = new PositionTarget(aimPoint);
        }
        AimInputSignal.Origin origin = new AimInputSignal.Origin(
                weaponSourceRevision, executor, null, true, false);
        AimInputSignal base = new AimInputSignal(aimPoint, Vec2.ZERO, AimTargetState.Mode.WORLD,
                false, 0, target, origin, eye, null);

        // 按实际到达的频道收集，确保常驻只瞄和武器槽重合时只写一次。
        Map<WeaponDeliveryRoute, Integer> views = new LinkedHashMap<>();
        for (var entry : controlGroupSet.getMergedViewTargets().entrySet()) {
            String out = entry.getKey();
            if (out.isEmpty()) continue;
            int priority = controlGroupSet.priorityOf(out);
            resolveTargets(out, entry.getValue()).forEach((channel, receivers) -> {
                for (var receiver : receivers) {
                    views.merge(new WeaponDeliveryRoute(receiver, channel), priority, Math::max);
                }
            });
        }

        // 收集全部 4 路武器槽的第二层激活控制器（跨槽命中同一控制器时合并扳机位与最高越级量）
        Map<WeaponDeliveryRoute, PendingWeaponDelivery> activeDeliveries = new LinkedHashMap<>();
        int mask = weaponTriggerMask;
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            boolean firing = (mask & (1 << slot.index())) != 0;
            for (DiscoveredWeapon entry : getActiveWeapons(slot)) {
                WeaponDeliveryRoute route = new WeaponDeliveryRoute(entry.controller(), entry.channel());
                boolean mainFiring = firing && slot == ActiveWeaponSelection.Slot.WEAPON_1;
                activeDeliveries.merge(route, new PendingWeaponDelivery(firing, mainFiring, entry.priority()),
                        (a, b) -> new PendingWeaponDelivery(a.firing() || b.firing(),
                                a.mainFiring() || b.mainFiring(), Math.max(a.priority(), b.priority())));
            }
        }

        // 退选且不在 view_targets 覆盖集的路线立即写空信号，释放操作权
        for (WeaponDeliveryRoute previous : lastWeaponSignalRoutes) {
            if (!activeDeliveries.containsKey(previous) && !views.containsKey(previous)) {
                sendSignalToTarget(previous.arrivedChannel(), SignalPins.AIM_FIRE,
                        previous.receiver(), EmptySignal.INSTANCE, 0);
            }
        }

        views.forEach((route, priority) -> {
            if (!activeDeliveries.containsKey(route)) {
                sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE, route.receiver(),
                        base.viewOnly().withPriority(priority), priority);
            }
        });
        // 激活武器的完整请求覆盖同路只瞄请求。
        lastWeaponSignalRoutes.clear();
        for (Map.Entry<WeaponDeliveryRoute, PendingWeaponDelivery> entry : activeDeliveries.entrySet()) {
            WeaponDeliveryRoute route = entry.getKey();
            PendingWeaponDelivery delivery = entry.getValue();
            // 只有实际按下的主手扳机提供主手容差。锁定、精瞄和视点路线不改变许可。
            Float tolerance = delivery.mainFiring() ? mechaAttr.getMainWeaponAimToleranceDeg().orElse(null) : null;
            var signal = new AimInputSignal(aimPoint, Vec2.ZERO, AimTargetState.Mode.WORLD, delivery.firing(),
                    delivery.priority(), target, origin, eye, tolerance);
            sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE, route.receiver(), signal, delivery.priority());
            lastWeaponSignalRoutes.add(route);
        }
        weaponSignalsPublished = !lastWeaponSignalRoutes.isEmpty() || !views.isEmpty();
    }

    private void clearInactiveWeaponSignalRoutes() {
        if (lastWeaponSignalRoutes.isEmpty()) return;
        Set<WeaponControllerSubsystem> active = Collections.newSetFromMap(new IdentityHashMap<>());
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            active.addAll(getActiveWeaponControllers(slot));
        }
        var it = lastWeaponSignalRoutes.iterator();
        while (it.hasNext()) {
            WeaponDeliveryRoute route = it.next();
            if (route.receiver() instanceof WeaponControllerSubsystem wc && !active.contains(wc)) {
                sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE, wc, EmptySignal.INSTANCE, 0);
                it.remove();
            }
        }
    }

    private void clearPublishedWeaponSignals() {
        if (!weaponSignalsPublished && lastWeaponSignalRoutes.isEmpty()) return;
        for (WeaponDeliveryRoute route : lastWeaponSignalRoutes) {
            sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE,
                    route.receiver(), EmptySignal.INSTANCE, 0);
        }
        lastWeaponSignalRoutes.clear();
        for (String channel : controlGroupSet.getAllViewTargets().keySet()) {
            sendSignalToAllTargets(channel, SignalPins.AIM_FIRE, EmptySignal.INSTANCE);
        }
        weaponSignalsPublished = false;
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> all = new LinkedHashMap<>();
        mergeTargets(all, mechaAttr.getControlOutputs());
        mergeTargets(all, controlGroupSet.getAllMoveTargets());
        mergeTargets(all, controlGroupSet.getAllRegularTargets());
        mergeTargets(all, controlGroupSet.getAllViewTargets());
        mergeTargets(all, controlGroupSet.getAllWeaponTargetsUnion());
        mergeTargets(all, controlGroupSet.getAllBindingTargets());
        mergeTargets(all, controlGroupSet.getAllGuiActionTargets());
        return Collections.unmodifiableMap(all);
    }

    private static void mergeTargets(Map<String, List<String>> into, Map<String, List<String>> from) {
        if (from == null || from.isEmpty()) return;
        from.forEach((channel, targets) -> into.merge(channel, targets, (first, second) -> {
            List<String> union = new ArrayList<>(first);
            for (String target : second) {
                if (!union.contains(target)) union.add(target);
            }
            return List.copyOf(union);
        }));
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
