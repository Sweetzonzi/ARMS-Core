package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.client.camera.MechaCameraController;
import io.github.sweetzonzi.arms_core.client.camera.MechaPicker;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.HitResult;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.client.input.KeyBinding;
import io.github.sweetzonzi.machine_max.client.input.TargetLockInputHandler;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.client.target.TargetDesignatorHandler;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TargetLock;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.network.payload.WeaponSelectionPayload;
import lombok.Getter;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.lwjgl.glfw.GLFW;

import java.util.UUID;

/**
 * ARMS-Core 客户端输入采集与上行发送。
 * <p>
 * 客户端不构造 {@code MechaCharacter}、不运行 {@link io.github.sweetzonzi.arms_core.common.control.MechaControl}、
 * 不推进状态机，只做两件事：
 * <ol>
 *   <li>将方向键和观察角换算为世界意图，与跳跃、慢走、冲刺和蹲伏请求一起上行；</li>
 *   <li>维护事件序号与重发窗口，保证单帧边沿跨网络不丢。</li>
 * </ol>
 * <p>
 * <b>发送条件</b>：连续量只在值变化时发包；另有两条强制发包条件——
 * 重发窗口未清空（有待确认事件），以及距上次发包超过 {@link #HEARTBEAT_MS}。
 * 心跳的目的不是补齐延迟，而是让服务端能区分「玩家没动」与「这个客户端的包断了」。
 * <p>
 * <b>为什么离散边沿要带序号。</b> 跳跃松开与 {@link MechaEvent} 的其余项都是单帧标记，
 * 服务端控制器在下一个物理步帧首就会整批取走。只发一帧则丢一个包就永久丢失。
 * 一批事件使用同一个序号和位集，最多发送 {@link #RESEND_WINDOW} 次。新边沿开始下一批，
 * 服务端按序号去重。每批只含在发送间隔内采集的事件，避免按键切换被下一次松键再次触发。
 *
 * @author Sweetzonzi
 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class ARMSClient {

    private ARMSClient() {
    }

    /** 重发窗口：同一对 {@code (eventSeq, eventBits)} 连续携带的包数 */
    private static final int RESEND_WINDOW = 3;

    /** 心跳间隔 (ms)：无输入变化时也发一包，便于服务端判断上行是否断了 */
    private static final long HEARTBEAT_MS = 1000L;

    /** 本客户端当前控制的装配体；{@code null} 表示尚未认领 */
    @Getter
    private static volatile UUID targetCoreId;

    /** 本地预测的操作模式；权威快照到达后对账，仅用于本地输入与 HUD。 */
    private static OperatorMode localOperatorMode = OperatorMode.EXPLORE;
    private static final double AUTO_LOCK_COSINE = Math.cos(Math.toRadians(12));
    private static TargetLock combatLock;
    /** 最近一次读到的权威操作模式，用于识别服务端是否已处理切换请求。 */
    private static OperatorMode observedSyncedOperatorMode = OperatorMode.EXPLORE;
    private static int operatorModeConfirmTicks;
    /** 权威快照迟迟未确认切换时，本地预测回退到已确认值的时限（客户端刻）。 */
    private static final int OPERATOR_MODE_CONFIRM_TICKS = 40;
    /** Tab 键长按呼出武器快切叠层的阈值（与 Machine-Max 保持一致：180 ms）。 */
    private static final long TAB_HOLD_THRESHOLD_NS = 180_000_000L;
    private static boolean tabArmed;
    private static boolean tabOpenedOverlay;
    private static boolean ownsWeaponOverlay;
    private static long tabPressStartNs;

    /** 上帧跳跃键状态，用于检测松开边沿 */
    private static boolean wasJumpDown;
    /** 空中按住下降到落地，松开后才允许宿主潜行。 */
    private static boolean descending;

    private static final GaitInput gaitInput = new GaitInput();
    private static final HipInput hipInput = new HipInput();
    private static final AimFacing aimFacing = new AimFacing();
    private static boolean lastWalkToggle;

    /** 上帧是否已随目标切换重置过跟踪状态 */
    private static Level trackedLevel;

    // ── 连续量：用于「仅在值变化时发包」 ──

    private static WorldDirection lastMove;
    private static WorldDirection lastFacing;
    private static Vec3 lastLook = Vec3.ZERO;
    private static Vec3 lastGlance = Vec3.ZERO;
    private static float lastFlightPitch;
    /** 交互收尾维持六个游戏刻，正常刻速下约 300 毫秒。 */
    private static final int INTERACTION_HOLD = 6;
    private static int interactionTicks;
    private static ArmsCore aimOwner;
    private static int lastKeyFlags;
    private static boolean hasSentOnce;

    // ── 离散事件：序号 + 重发窗口 ──

    private static final EventWindow events = new EventWindow();

    /** 首次发包前合并边沿。首发后位集冻结，下一次按键独立编号。 */
    static final class EventWindow {
        private int sequence;
        private int bits;
        private int remaining;
        private WorldDirection dodge = WorldDirection.NONE;

        /**
         * @param direction 按下瞬间的世界水平闪避方向，重发时保持不变
         */
        void queueDodge(WorldDirection direction) {
            if (justQueued(MechaEvent.DODGE)) return;
            queue(MechaEvent.DODGE);
            dodge = direction;
        }

        boolean justQueued(MechaEvent event) {
            return remaining == RESEND_WINDOW && (bits & (1 << event.ordinal())) != 0;
        }

        /** @return 当前批次冻结的世界闪避方向 */
        WorldDirection dodgeWorld() { return dodge; }

        /** @param event 同一发送周期内按类型合并的动作边沿 */
        void queue(MechaEvent event) {
            if (remaining != RESEND_WINDOW) {
                bits = 0;
                dodge = WorldDirection.NONE;
                sequence++;
                remaining = RESEND_WINDOW;
            }
            bits |= 1 << event.ordinal();
        }

        int sequence() { return sequence; }
        int bits() { return bits; }

        void sent() {
            if (remaining > 0 && --remaining == 0) clear();
        }

        void clear() {
            dodge = WorldDirection.NONE;
            remaining = 0;
            bits = 0;
        }
    }

    private static long lastSendMs;

    /**
     * 接收原版交互动作，过滤空挥、界面输入和被精瞄切换消费的右键。
     * @param event 通过按键映射触发的交互事件
     */
    @SubscribeEvent(priority = net.neoforged.bus.api.EventPriority.LOWEST)
    public static void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null) return;
        if (WeaponSelectorOverlay.isOpen()) {
            event.setSwingHand(false);
            event.setCanceled(true);
            return;
        }
        if (isCombatInputActive(mc)) {
            event.setSwingHand(false);
            event.setCanceled(true);
            return;
        }
        if (MechaCameraController.activeCore(mc) == null) return;
        if (event.isUseItem() || event.isAttack() && mc.hitResult != null
                && mc.hitResult.getType() != HitResult.Type.MISS) interactionTicks = INTERACTION_HOLD;
    }

    // ==========================================
    // 主线程 tick：采集 + 发送
    // ==========================================

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        Level level = mc.level;
        if (level != trackedLevel) {
            trackedLevel = level;
            targetCoreId = null;
            resetInput();
        }

        UUID previous = targetCoreId;
        UUID coreId = player == null || level == null ? null : resolveTargetCore(level, player);
        if (coreId == null || !coreId.equals(previous)) resetInput();
        var active = MechaCameraController.inputCore(mc);
        if (active != aimOwner) aimOwner = null;

        ArmsCore boundCore = coreId == null || level == null ? null : MechaCoreRegistry.get(level, coreId);
        tickWeaponSelectorTab(mc, player, boundCore);

        if (coreId != null) collectAndSend(player, coreId, active);
    }

    /**
     * 客户端主线程在 MM 发布观测后只填补空锁。首锁与重获都取后坐前视轴附近的第一个敌对候选。
     * 长按清锁持续到手动选敌或进入下一次战斗，开关界面和切换视角不会恢复自动获取。
     *
     * @param event 客户端逻辑刻结束事件
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void acquireCombatTarget(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (!isLocalCombatMode() || mc.player == null || mc.level == null) {
            combatLock = null;
            return;
        }
        ArmsCore active = MechaCameraController.inputCore(mc);
        if (active == null) return;
        var host = active.getControllerSubsystem();
        if (TargetDesignatorHandler.getActiveLockHost() != host) return;
        TargetLock lock = host.targetLock();
        if (combatLock != lock) {
            combatLock = lock;
            lock.resumeAutoAcquisition();
        }
        if (!ARMSClientConfig.AUTO_LOCK.get() || !weaponInputEnabled(mc) || !mc.isWindowActive()
                || TargetLockInputHandler.isSelectingTarget() || !lock.canAutoAcquire() || !lock.hasCurrentContacts()) return;
        Vec3 camera = mc.gameRenderer.getMainCamera().getPosition();
        Vec3 axis = CameraController.getLookBeforeRecoil().normalize();
        for (var candidate : lock.getLockCandidates()) {
            // 候选已按相机夹角排序。全向传感器不能让屏外目标自动接管武器。
            Vec3 direction = candidate.point(1).subtract(camera).normalize();
            if (axis.dot(direction) < AUTO_LOCK_COSINE) break;
            if (!host.canAutoAcquireTarget(candidate)) continue;
            lock.requestTargetLock(candidate, true);
            break;
        }
    }

    /** 清除跨世界和跨机体不可复用的状态，事件序号继续递增。 */
    private static void resetInput() {
        combatLock = null;
        MechaCameraController.resetTargetFollow();
        events.clear();
        aimOwner = null;
        hasSentOnce = wasJumpDown = descending = lastWalkToggle = false;
        gaitInput.clear();
        hipInput.clear();
        aimFacing.clear();
        interactionTicks = 0;
        localOperatorMode = OperatorMode.EXPLORE;
        observedSyncedOperatorMode = OperatorMode.EXPLORE;
        operatorModeConfirmTicks = 0;
        if (ownsWeaponOverlay && WeaponSelectorOverlay.isOpen()) {
            WeaponSelectorOverlay.close(false);
        }
        ownsWeaponOverlay = false;
        tabArmed = false;
        tabOpenedOverlay = false;
    }

    /**
     * 机娘未乘坐 MM 载具座椅时的 Tab 短/长按分流状态机：
     * 短按（&lt;180ms）切换探索 ⇄ 战斗模式；长按（≥180ms）呼出跨模组共用的无边框单色 AUI 武器快切叠层，
     * 松开时一次性提交第二层选态（探索态选定变更后自动切入战斗模式）。
     */
    private static void tickWeaponSelectorTab(Minecraft mc, LocalPlayer player, ArmsCore core) {
        var controller = core == null ? null : core.getControllerSubsystem();
        boolean ridingSeat = player instanceof IEntityMixin binding
                && binding.machine_Max$getControllingSubsystem() != null;
        boolean eligible = player != null
                && controller != null
                && !ridingSeat
                && controller.isWeaponControlAuthorized(player)
                && mc.screen == null
                && mc.getOverlay() == null
                && mc.isWindowActive();

        if (!eligible) {
            if (ownsWeaponOverlay && WeaponSelectorOverlay.isOpen()) {
                WeaponSelectorOverlay.close(false);
            }
            ownsWeaponOverlay = false;
            tabArmed = false;
            tabOpenedOverlay = false;
            return;
        }

        if (ownsWeaponOverlay && WeaponSelectorOverlay.isOpen() && WeaponSelectorOverlay.activeSource() != controller) {
            WeaponSelectorOverlay.close(false);
            ownsWeaponOverlay = false;
            tabOpenedOverlay = false;
        }

        boolean tabDown = ARMSKeyMappings.TOGGLE_OPERATOR_MODE.isDown();
        if (tabDown) {
            suppressVanillaPlayerList(mc);
            long now = System.nanoTime();
            if (!tabArmed) {
                tabArmed = true;
                tabOpenedOverlay = false;
                tabPressStartNs = now;
            } else if (!tabOpenedOverlay && now - tabPressStartNs >= TAB_HOLD_THRESHOLD_NS) {
                aimOwner = null;
                tabOpenedOverlay = WeaponSelectorOverlay.open(controller, committed -> {
                    if (committed && localOperatorMode == OperatorMode.EXPLORE) {
                        toggleOperatorMode();
                    }
                });
                ownsWeaponOverlay = tabOpenedOverlay;
            }
            if (ownsWeaponOverlay && WeaponSelectorOverlay.isOpen()) {
                WeaponSelectorOverlay.tickOpen();
            }
            return;
        }

        if (!tabArmed) {
            if (ownsWeaponOverlay && WeaponSelectorOverlay.isOpen()) {
                WeaponSelectorOverlay.close(true);
            }
            ownsWeaponOverlay = false;
            return;
        }

        boolean wasOverlayOpen = tabOpenedOverlay;
        tabArmed = false;
        tabOpenedOverlay = false;
        ownsWeaponOverlay = false;
        if (wasOverlayOpen) {
            WeaponSelectorOverlay.close(true);
        } else {
            toggleOperatorMode();
        }
    }

    private static void suppressVanillaPlayerList(Minecraft mc) {
        if (ARMSKeyMappings.TOGGLE_OPERATOR_MODE.getKey().equals(mc.options.keyPlayerList.getKey())) {
            while (mc.options.keyPlayerList.consumeClick()) {
                // 清空点击计数，Tab 在机体控制期间不呼出原版玩家列表。
            }
            mc.options.keyPlayerList.setDown(false);
        }
    }

    /**
     * 客户端主线程将机体下蹲同步给宿主的潜行交互，跳跃只交给机体处理。
     * @param event 宿主本刻的移动输入，乘客和旁观者沿用原版操作
     */
    @SubscribeEvent
    public static void onMovementInput(MovementInputUpdateEvent event) {
        var player = event.getEntity();
        if (!player.isPassenger() && !player.isSpectator() && player instanceof IArmsHost host) {
            var core = host.getControlledArmsCore();
            if (core == null) return;
            var data = core.getSyncedData();
            boolean down = ARMSKeyMappings.CROUCH.isDown();
            var mode = LocomotionMode.fromMolangName(data.get(ArmsCore.DATA_LOCOMOTION_MODE));
            descending = down && (descending || Posture.AIR.molangName().equals(data.get(ArmsCore.DATA_POSTURE))
                    || mode != null && !mode.isGroundMode());
            event.getInput().jumping = false;
            event.getInput().shiftKeyDown = down && !descending;
        }
    }

    /**
     * @param event 键盘映射更新后的事件，只接受物理按下，忽略系统自动重复
     */
    @SubscribeEvent
    public static void onKey(InputEvent.Key event) {
        readActions(event.getAction());
        Minecraft mc = Minecraft.getInstance();
        if (isCombatInputActive(mc) && !WeaponSelectorOverlay.isOpen()) {
            trySelectCombatAmmoBelt(mc);
            suppressCombatVanillaKeys(mc);
        }
    }

    /** @param event 允许玩家将离散动作重绑到鼠标按键 */
    @SubscribeEvent
    public static void onMouseMapped(InputEvent.MouseButton.Post event) {
        readActions(event.getAction());
        Minecraft mc = Minecraft.getInstance();
        if (isCombatInputActive(mc) && !WeaponSelectorOverlay.isOpen()) {
            suppressCombatVanillaKeys(mc);
        }
    }

    /** 战斗模式下数字键 1–4 为当前激活主手多弹种武器快捷切弹，避免数字键闲置。 */
    private static void trySelectCombatAmmoBelt(Minecraft mc) {
        ArmsCore active = MechaCameraController.inputCore(mc);
        if (active == null) return;
        var controller = active.getControllerSubsystem();
        if (controller == null) return;
        for (int i = 0; i < 4 && i < mc.options.keyHotbarSlots.length; i++) {
            boolean pressed = false;
            while (mc.options.keyHotbarSlots[i].consumeClick()) pressed = true;
            if (!pressed) continue;
            var activeMain = controller.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_1);
            if (activeMain.isEmpty()) continue;
            java.util.List<ActiveWeaponSelection.BeltSelection> belts = new java.util.ArrayList<>();
            for (WeaponControllerSubsystem wc : activeMain) {
                if (i < wc.getAvailableBelts().size()) {
                    belts.add(new ActiveWeaponSelection.BeltSelection(ActiveWeaponSelection.TargetRef.of(wc), wc.representative(i)));
                }
            }
            if (belts.isEmpty()) continue;
            ActiveWeaponSelection.WireSnapshot base = controller.captureWeaponSelection();
            ActiveWeaponSelection.WireSnapshot withBelts = new ActiveWeaponSelection.WireSnapshot(base.slots(), belts);
            PacketDistributor.sendToServer(new WeaponSelectionPayload(
                    controller.getWeaponHostSubPartId(),
                    controller.getWeaponHostSubsystemIndex(),
                    withBelts
            ));
        }
    }

    /**
     * 客户端主线程在按键回调中消费映射，避免按下到下一次客户端刻之间的松键或转向影响闪避。
     * @param action GLFW 按下、重复或松开动作，重复点击也必须排空
     */
    private static void readActions(int action) {
        Minecraft mc = Minecraft.getInstance();
        boolean accept = action == GLFW.GLFW_PRESS && mc.screen == null && mc.getOverlay() == null
                && !WeaponSelectorOverlay.isOpen();
        // 只消费跳跃映射自身的按下边沿，按住期间的键盘重复和其他按键都不能触发双击。
        while (ARMSKeyMappings.JUMP.consumeClick()) {
            if (!accept || targetCoreId == null || mc.player == null || mc.player.isPassenger()) continue;
            var core = MechaCoreRegistry.get(mc.player.level(), targetCoreId);
            boolean hover = core != null && LocomotionMode.HOVER.availableIn(
                    core.getSyncedData().get(ArmsCore.DATA_LOCOMOTION_MODES));
            queueEvent(gaitInput.pressJump(hover) ? MechaEvent.TOGGLE_FLY : MechaEvent.JUMP_PRESS);
        }
        while (KeyBinding.generalTargetFollowKey.consumeClick()) {
            if (accept && isLocalCombatMode()) MechaCameraController.toggleTargetFollow(mc);
        }
        while (ARMSKeyMappings.SWAP_SHOULDER.consumeClick()) {
            if (accept && MechaCameraController.activeCore(mc) != null) MechaCameraController.swapShoulder();
        }
        while (ARMSKeyMappings.TOGGLE_WALK.consumeClick()) {
            if (accept && targetCoreId != null) gaitInput.toggleWalk();
        }
        while (ARMSKeyMappings.DODGE.consumeClick()) {
            if (accept && mc.player != null && targetCoreId != null) queueEvent(MechaEvent.DODGE);
        }
        while (ARMSKeyMappings.TOGGLE_PRONE.consumeClick()) {
            if (accept && targetCoreId != null) queueEvent(MechaEvent.TOGGLE_PRONE);
        }
        while (ARMSKeyMappings.CYCLE_LOCOMOTION.consumeClick()) {
            if (accept && targetCoreId != null) queueEvent(MechaEvent.TOGGLE_DRIVE);
        }
        while (ARMSKeyMappings.TOGGLE_HOVER.consumeClick()) {
            if (accept && targetCoreId != null && mc.player != null && !mc.player.isPassenger()) {
                gaitInput.jumpWindowTicks = 0;
                queueEvent(MechaEvent.TOGGLE_FLY);
            }
        }
        while (ARMSKeyMappings.TOGGLE_FLIGHT.consumeClick()) {
            if (accept && targetCoreId != null && mc.player != null && !mc.player.isPassenger()) {
                queueEvent(MechaEvent.TOGGLE_FLIGHT);
            }
        }
        while (ARMSKeyMappings.TOGGLE_OPERATOR_MODE.consumeClick()) {
            // 短/长按分流由 tickWeaponSelectorTab 统一轮询处理，此处只排空点击队列防止积压。
            suppressVanillaPlayerList(mc);
        }
    }

    /** 战斗模式期间消费并清除原版动作键的点击与按下状态。 */
    private static void suppressCombatVanillaKeys(Minecraft mc) {
        drainKey(mc.options.keyAttack);
        drainKey(mc.options.keyUse);
        drainKey(mc.options.keyPickItem);
        for (KeyMapping slot : mc.options.keyHotbarSlots) drainKey(slot);
        drainKey(mc.options.keyInventory);
        drainKey(mc.options.keyDrop);
        drainKey(mc.options.keySwapOffhand);
    }

    private static void drainKey(KeyMapping mapping) {
        while (mapping.consumeClick()) {
            // 丢弃战斗模式期间的原版点击意图。
        }
        mapping.setDown(false);
    }

    /** 战斗模式期间取消原版滚轮换槽。 */
    @SubscribeEvent
    public static void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        if (isCombatInputActive(Minecraft.getInstance())) event.setCanceled(true);
    }

    /** 战斗模式隐藏本地受控机体的原版快捷栏。 */
    @SubscribeEvent
    public static void onRenderGuiLayer(RenderGuiLayerEvent.Pre event) {
        if (VanillaGuiLayers.HOTBAR.equals(event.getName()) && isLocalCombatMode()) event.setCanceled(true);
    }

    /** @return 含本地预测的操作模式，未接管机体时按探索处理 */
    public static OperatorMode localOperatorMode() {
        return targetCoreId != null ? localOperatorMode : OperatorMode.EXPLORE;
    }

    public static boolean isLocalCombatMode() {
        return localOperatorMode() == OperatorMode.COMBAT;
    }

    private static boolean isCombatInputActive(Minecraft mc) {
        return mc.player != null && mc.screen == null && mc.getOverlay() == null && isLocalCombatMode();
    }

    private static void toggleOperatorMode() {
        Minecraft mc = Minecraft.getInstance();
        if (localOperatorMode == OperatorMode.EXPLORE
                && (mc.player == null || !mc.player.isAlive() || mc.player.isPassenger())) return;
        localOperatorMode = localOperatorMode.toggle();
        operatorModeConfirmTicks = OPERATOR_MODE_CONFIRM_TICKS;
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.translatable(
                    localOperatorMode == OperatorMode.EXPLORE
                            ? "message.arms_core.mode_explore" : "message.arms_core.mode_combat"), true);
        }
        if (localOperatorMode == OperatorMode.COMBAT) {
            if (mc.player != null && mc.gameMode != null) mc.gameMode.stopDestroyBlock();
        }
        queueEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
    }

    /** 权威状态变化时立即采用；被拒绝时等到时限后回退到权威值。 */
    private static void reconcileOperatorMode(ArmsCore core) {
        OperatorMode synced = core.getOperatorMode();
        if (synced != observedSyncedOperatorMode) {
            observedSyncedOperatorMode = synced;
            localOperatorMode = synced;
            operatorModeConfirmTicks = 0;
        } else if (operatorModeConfirmTicks > 0) {
            if (--operatorModeConfirmTicks == 0) localOperatorMode = synced;
        } else {
            localOperatorMode = synced;
        }
    }

    /** 步态先按键位判断是否移动，精瞄与冲刺互斥处理后再选择这一刻的参考轴。 */
    private record DirectionKeys(int forward, int left) {
        static DirectionKeys read(Minecraft mc) {
            var keys = mc.options;
            return new DirectionKeys((keys.keyUp.isDown() ? 1 : 0) - (keys.keyDown.isDown() ? 1 : 0),
                    (keys.keyLeft.isDown() ? 1 : 0) - (keys.keyRight.isDown() ? 1 : 0));
        }

        boolean moving() { return forward != 0 || left != 0; }

        WorldDirection movement(float yaw) { return WorldDirection.relative(yaw, forward, left); }
    }

    /** 主手扳机立即切换本地输入。松键后预测一秒，服务端确认的腰射可覆盖延迟出膛。 */
    static final class HipInput {
        private int remaining;

        void clear() { remaining = 0; }

        void tick(boolean combat, boolean held) {
            remaining = !combat ? 0 : held ? 20 : Math.max(0, remaining - 1);
        }

        CombatPose pose(boolean aiming, boolean combat, boolean held, CombatPose synced) {
            if (aiming) return CombatPose.AIM;
            return combat && (held || remaining > 0 || synced == CombatPose.HIP) ? CombatPose.HIP : CombatPose.READY;
        }
    }

    /** 客户端主线程按精瞄目标与移动轴的夹角确定下身朝向，转速由根关节控制。 */
    static final class AimFacing {
        private static final float MAX_OFFSET = 45f;
        private static final float STRAFE_ANGLE = 80f;
        private static final int HOLD_TICKS = 3;

        private LocomotionMode heldMode;
        private float offset;
        private int remaining;

        /** 客户端主线程退出精瞄、切换机体或切换输入参考轴时清除松键保持。 */
        void clear() {
            remaining = 0;
        }

        /**
         * 客户端主线程每刻计算一次。前进和倒退共用同一条轴，接近横移时平滑收回偏角。
         * 松键仅保留相对偏角，新的瞄准方向当刻生效。
         *
         * @param mode 当前步行或自由悬浮模式
         * @param move 世界水平移动意图，松键时为空方向
         * @param target 瞄准方向的非零水平投影，竖直瞄准时取镜头偏航
         * @return 相对目标偏转不超过 45° 的机体期望朝向
         */
        WorldDirection step(LocomotionMode mode, WorldDirection move, WorldDirection target) {
            float yaw = target.yawDegrees();
            if (move.present()) {
                // 以 180° 为周期折叠移动方向，左后退和右前进对应同一个下身朝向。
                offset = (float) Math.IEEEremainder(move.yawDegrees() - yaw, 180.0);
                float angle = Math.abs(offset);
                if (angle > MAX_OFFSET) {
                    float t = Math.max(0f, (STRAFE_ANGLE - angle) / (STRAFE_ANGLE - MAX_OFFSET));
                    offset = Math.copySign(MAX_OFFSET * t * t * (3f - 2f * t), offset);
                }
                heldMode = mode;
                remaining = HOLD_TICKS;
            } else if (heldMode == mode && remaining > 0) {
                remaining--;
            } else {
                clear();
                return target;
            }
            return offset == 0f ? target : WorldDirection.relative(yaw + offset, 1, 0);
        }
    }

    private static ControlProfile controls(ArmsCore active, boolean mainHeld) {
        if (active == null) return ControlProfile.defaults(LocomotionMode.WALK, CombatPose.READY);
        var data = active.getSyncedData();
        var mode = LocomotionMode.fromMolangName(data.get(ArmsCore.DATA_LOCOMOTION_MODE));
        var pose = hipInput.pose(isAiming(active), isLocalCombatMode(), mainHeld,
                CombatPose.fromId(data.get(ArmsCore.DATA_COMBAT_POSE)));
        return ARMSClientConfig.row(mode == null ? LocomotionMode.WALK : mode, pose).read();
    }

    private static boolean weaponInputEnabled(Minecraft mc) {
        return isCombatInputActive(mc) && !WeaponSelectorOverlay.isOpen();
    }

    /**
     * 客户端主线程只在战斗模式接管右键。副手武器激活时交给
     * {@link ARMSKeyMappings#FIRE_OFFHAND}，空槽时切换精瞄。探索模式沿用原版使用动作。
     * @param event 原版处理按键映射之前的鼠标事件
     */
    @SubscribeEvent
    public static void onMouse(InputEvent.MouseButton.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT || event.getAction() != GLFW.GLFW_PRESS) return;
        Minecraft mc = Minecraft.getInstance();
        if (!weaponInputEnabled(mc) || mc.player.isPassenger()) return;
        ArmsCore core = MechaCameraController.inputCore(mc);
        if (core == null) return;
        if (hasActiveOffhandWeapon(mc, core)) {
            aimOwner = null;
            return;
        }
        event.setCanceled(true);
        aimOwner = aimOwner == core || gaitInput.sprinting || core.isSprintGait() ? null : core;
    }

    /** 战斗模式下 2 号武器槽（副手）是否拥有激活态武器，决定 Smart RMB 归属。 */
    private static boolean hasActiveOffhandWeapon(Minecraft mc, ArmsCore core) {
        if (!isCombatInputActive(mc) || core == null) return false;
        var controller = core.getControllerSubsystem();
        return controller != null
                && !controller.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_2).isEmpty();
    }

    /**
     * @param core 当前镜头跟随的本地机体
     * @return 逻辑精瞄是否生效，独立于镜头过渡进度
     */
    public static boolean isAiming(ArmsCore core) {
        return core != null && aimOwner == core;
    }

    /**
     * 选取要控制的装配体。
     * <p>
     * 绑定字段是唯一判据：创建包携带 {@code hostEntityId}，客户端只在它等于本地玩家实体 id 时
     * 建立绑定，因此这里直接读本地玩家承载的那一个。
     * <p>
     * 绑定为空时回落到「当前维度内恰好有一个装配体就自动认领」，只为保留调试路径（{@code /arms spawn}
     * 会绑定，但手工构造的、{@code hostEntityId} 为
     * {@link io.github.sweetzonzi.arms_core.network.payload.ArmsCoreCreatePayload#NO_HOST_ENTITY}
     * 的装配体没有宿主）。多个装配体且都没有绑定本地玩家时不做选择。
     */
    private static UUID resolveTargetCore(Level level, LocalPlayer player) {
        ArmsCore bound = ((IArmsHost) player).getControlledArmsCore();
        if (bound != null && MechaCoreRegistry.get(level, bound.getAssemblyId()) != null) {
            targetCoreId = bound.getAssemblyId();
            return targetCoreId;
        }
        UUID current = targetCoreId;
        if (current != null && MechaCoreRegistry.get(level, current) != null) {
            return current;
        }
        UUID only = null;
        int count = 0;
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            only = core.getAssemblyId();
            count++;
            if (count > 1) break;
        }
        if (count != 1) {
            targetCoreId = null;
            return null;
        }
        targetCoreId = only;
        ARMS.LOGGER.info("[ARMS-Core] 客户端认领装配体 {}", only);
        return only;
    }

    /**
     * 客户端主线程在输入边界一次性转换坐标，换肩与镜头位置不影响方向。
     * @param player 本地玩家，偏航采用世界角度
     * @param coreId 输入接收者
     * @param active 接受第一人称或后置第三人称操作的机体，其余视角传空
     */
    private static void collectAndSend(LocalPlayer player, UUID coreId, ArmsCore active) {
        Minecraft mc = Minecraft.getInstance();

        // ── 连续输入 ──
        boolean jumpDown = ARMSKeyMappings.JUMP.isDown();
        boolean jumpReleased = wasJumpDown && !jumpDown;
        wasJumpDown = jumpDown;

        float yaw = MechaCameraController.inputYaw(mc);
        var keys = DirectionKeys.read(mc);
        ArmsCore lookTarget = MechaCoreRegistry.get(player.level(), coreId);
        var mode = lookTarget == null ? null : LocomotionMode.fromMolangName(
                lookTarget.getSyncedData().get(ArmsCore.DATA_LOCOMOTION_MODE));
        if (mc.screen != null || mc.getOverlay() != null || WeaponSelectorOverlay.isOpen() || player.isPassenger()) {
            gaitInput.jumpWindowTicks = 0;
        }
        int keyFlags = gaitInput.advance(keys.moving(), mc.options.keyUp.isDown(),
                ARMSKeyMappings.SPRINT.isDown(), ARMSKeyMappings.CROUCH.isDown());
        if (gaitInput.walking != lastWalkToggle) {
            lastWalkToggle = gaitInput.walking;
            player.displayClientMessage(Component.translatable(
                    lastWalkToggle ? "message.arms_core.walk_on" : "message.arms_core.walk_off"), true);
        }
        if (lookTarget != null) reconcileOperatorMode(lookTarget);
        boolean offhandActive = hasActiveOffhandWeapon(mc, active);
        if (!isLocalCombatMode() || gaitInput.sprinting || active != null && active.isSprintGait()
                || offhandActive || WeaponSelectorOverlay.isOpen()) {
            aimOwner = null;
        }
        boolean aiming = isAiming(active);
        boolean firstPerson = active != null && mc.options.getCameraType() == CameraType.FIRST_PERSON;
        // 观察射线独立于方向键参考轴，贴墙、视差和垂直观察都不应旋转移动意图。
        Vec3 look = Vec3.ZERO;
        if (firstPerson && (aiming || MechaCameraController.isFollowingTarget())) look = MechaPicker.firstPersonAim(mc);
        else if (active != null && !firstPerson) look = MechaPicker.lookWorld();
        if (look.lengthSqr() == 0) look = player.getLookAngle();
        float bodyYaw = lookTarget == null ? yaw : lookTarget.getSyncedData().get(ArmsCore.DATA_YAW).getY();
        if (lookTarget != null) lookTarget.getMechaControl().applyClientLook(look, bodyYaw);

        boolean weapons = weaponInputEnabled(mc);
        boolean mainHeld = weapons && ARMSKeyMappings.FIRE_MAIN.isDown();
        hipInput.tick(active != null && isLocalCombatMode(), mainHeld);
        var profile = controls(active, mainHeld);
        boolean flight = active != null && (mode == LocomotionMode.FLIGHT || events.justQueued(MechaEvent.TOGGLE_FLIGHT));
        boolean coast = flight && !firstPerson && profile.facing() == ControlProfile.Facing.MOVEMENT
                && !keys.moving() && !jumpDown && (keyFlags & MechaInputPayload.BIT_TRY_CROUCH) == 0;
        float flightPitch = flight && !coast ? MechaCameraController.inputPitch(mc) : 0f;
        if (flight) keyFlags |= MechaInputPayload.BIT_FLIGHT_VIEW;
        // 飞行的平移键和驾驶朝向共用编码基准，服务端还原各轴后才按实际机体姿态施力。
        var move = keys.movement(flight ? yaw : profile.movementYaw(yaw, bodyYaw));
        WorldDirection facing;
        if (active != null && !flight && profile.usesAimFacing(mode, firstPerson, aiming)) {
            var controller = active.getControllerSubsystem();
            Vec3 tracked = controller == null ? Vec3.ZERO : controller.getWeaponDirection();
            var target = profile.requestedFacing(false, yaw, bodyYaw, tracked.lengthSqr() > 1e-8 ? tracked : look);
            facing = aimFacing.step(mode, move, target);
        } else {
            aimFacing.clear();
            if (coast) facing = WorldDirection.NONE;
            else if (active == null || flight) facing = WorldDirection.relative(yaw, 1, 0);
            else facing = profile.requestedFacing(firstPerson, yaw, bodyYaw, look);
        }
        if (active == null || mc.screen != null) interactionTicks = 0;
        else if (player.isUsingItem() || mc.gameMode != null && mc.gameMode.isDestroying()) interactionTicks = INTERACTION_HOLD;
        boolean interacting = interactionTicks > 0;
        if (interacting) interactionTicks--;
        Vec3 glance = active != null && !firstPerson && !aiming && !interacting
                ? MechaPicker.glanceWorld() : Vec3.ZERO;

        if (interacting) keyFlags |= MechaInputPayload.BIT_INTERACT;
        if (aiming) keyFlags |= MechaInputPayload.BIT_AIM;
        if (aiming && mode == LocomotionMode.DRIVE && !facing.present()) {
            if (keys.forward() > 0) keyFlags |= MechaInputPayload.BIT_DRIVE_FORWARD;
            if (keys.forward() < 0) keyFlags |= MechaInputPayload.BIT_DRIVE_BACKWARD;
        }
        if (jumpDown) keyFlags |= MechaInputPayload.BIT_JUMP;
        if (weapons) {
            if (mainHeld) keyFlags |= MechaInputPayload.BIT_WEAPON_1_FIRE;
            if (offhandActive && ARMSKeyMappings.FIRE_OFFHAND.isDown()) keyFlags |= MechaInputPayload.BIT_WEAPON_2_FIRE;
            if (ARMSKeyMappings.FIRE_SECONDARY_LEFT.isDown()) keyFlags |= MechaInputPayload.BIT_WEAPON_3_FIRE;
            if (ARMSKeyMappings.FIRE_SECONDARY_RIGHT.isDown()) keyFlags |= MechaInputPayload.BIT_WEAPON_4_FIRE;
        }

        boolean changed = !hasSentOnce || !move.equals(lastMove) || !facing.equals(lastFacing)
                || look.distanceToSqr(lastLook) > 1e-6 || glance.distanceToSqr(lastGlance) > 1e-6
                || flightPitch != lastFlightPitch || keyFlags != lastKeyFlags;
        lastMove = move;
        lastFacing = facing;
        lastKeyFlags = keyFlags;

        if (jumpReleased) {
            queueEvent(MechaEvent.JUMP_RELEASE);
        }

        int eventBits = events.bits();

        boolean heartbeat = System.currentTimeMillis() - lastSendMs >= HEARTBEAT_MS;
        boolean forced = eventBits != 0;
        if (!changed && !forced && !heartbeat) return;

        PacketDistributor.sendToServer(new MechaInputPayload(
                coreId, move, facing, look, glance,
                keyFlags, events.sequence(), eventBits, events.dodgeWorld(), flightPitch));
        lastFlightPitch = flightPitch;

        lastLook = look;
        lastGlance = glance;
        hasSentOnce = true;
        lastSendMs = System.currentTimeMillis();
        events.sent();
    }

    /** 本机步态手势。上行只发当前请求，切换慢走不占用事件序号。 */
    static final class GaitInput {
        /** 前进和跳跃分别计时，双击窗口均为 7 个客户端刻。 */
        private static final int DOUBLE_TAP_TICKS = 7;

        private int sprintWindowTicks;
        private int jumpWindowTicks;
        private boolean wasForwardDown;
        private boolean sprinting;
        private boolean walking;

        void clear() {
            walking = sprinting = wasForwardDown = false;
            sprintWindowTicks = jumpWindowTicks = 0;
        }

        /**
         * 客户端主线程接收一次跳跃按下。首击立即请求跳跃，第二击用完窗口。
         * @param canHover 当前机体是否具备悬浮能力
         * @return 本次按下应请求切换悬浮时为真
         */
        boolean pressJump(boolean canHover) {
            boolean toggle = canHover && jumpWindowTicks > 0;
            jumpWindowTicks = canHover && !toggle ? DOUBLE_TAP_TICKS : 0;
            return toggle;
        }

        void toggleWalk() {
            walking = !walking;
            sprinting = false;
            sprintWindowTicks = 0;
        }

        void onDodge() {
            walking = false;
            sprintWindowTicks = 0;
        }

        /**
         * 客户端主线程每刻独立采集水平档位与下蹲或下降请求。
         * @param moving 是否有水平移动意图
         * @param forwardDown 前进键是否按住
         * @param sprintDown 冲刺键是否按住
         * @param down 下蹲或下降键是否按住
         * @return 上行的步态和下蹲或下降标志位
         */
        int advance(boolean moving, boolean forwardDown, boolean sprintDown, boolean down) {
            if (jumpWindowTicks > 0) jumpWindowTicks--;
            boolean forwardPressed = forwardDown && !wasForwardDown;
            wasForwardDown = forwardDown;
            sprinting = advanceSprintRequest(moving, forwardPressed, sprintDown);
            if (sprintDown || sprinting) walking = false;
            int flags = sprinting ? MechaInputPayload.BIT_TRY_SPRINT : walking ? MechaInputPayload.BIT_TRY_WALK : 0;
            return down ? flags | MechaInputPayload.BIT_TRY_CROUCH : flags;
        }

        /**
         * 客户端主线程按冲刺键或双击前进识别冲刺请求。
         * @param moving 是否有水平移动意图
         * @param forwardPressed 前进键的按下边沿
         * @param sprintDown 冲刺键是否按住
         * @return 有效移动持续期间的冲刺请求
         */
        private boolean advanceSprintRequest(boolean moving, boolean forwardPressed, boolean sprintDown) {
            if (sprintWindowTicks > 0) sprintWindowTicks--;
            // 两次按下之间的松键只结束冲刺请求，保留双击窗口。
            if (!moving) return false;
            if (sprintDown) {
                sprintWindowTicks = 0;
                return true;
            }
            if (forwardPressed) {
                if (sprintWindowTicks > 0) {
                    sprintWindowTicks = 0;
                    return true;
                }
                sprintWindowTicks = DOUBLE_TAP_TICKS;
            }
            return sprinting;
        }
    }

    // ==========================================
    // 事件产生入口
    // ==========================================

    /**
     * @param event 本地按下边沿，闪避在此绑定世界方向，无移动时沿镜头水平前方
     */
    public static void queueEvent(MechaEvent event) {
        if (event == MechaEvent.DODGE) {
            var mc = Minecraft.getInstance();
            if (mc.player == null) return;
            gaitInput.onDodge();
            float yaw = MechaCameraController.inputYaw(mc);
            var active = MechaCameraController.inputCore(mc);
            float bodyYaw = active == null ? yaw : active.getSyncedData().get(ArmsCore.DATA_YAW).getY();
            var profile = controls(active, weaponInputEnabled(mc) && ARMSKeyMappings.FIRE_MAIN.isDown());
            var move = DirectionKeys.read(mc).movement(profile.movementYaw(yaw, bodyYaw));
            events.queueDodge(move.present() ? move : WorldDirection.relative(yaw, 1, 0));
        } else {
            events.queue(event);
        }
    }

    /** 待上行事件位集的大小，用于调试显示。 */
    public static int pendingEventCount() {
        return Integer.bitCount(events.bits());
    }
}
