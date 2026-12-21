package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.client.camera.MechaCameraController;
import io.github.sweetzonzi.arms_core.client.camera.MechaPicker;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.HitResult;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.network.payload.MechaInputPayload;
import lombok.Getter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import org.lwjgl.glfw.GLFW;

import java.util.UUID;

/**
 * ARMS-Core 客户端输入采集与上行发送。
 * <p>
 * 客户端不构造 {@code MechaCharacter}、不运行 {@link io.github.sweetzonzi.arms_core.common.control.MechaControl}、
 * 不推进状态机，只做两件事：
 * <ol>
 *   <li>将方向键和观察角换算为世界意图，与跳跃、冲刺和蹲伏请求一起上行；</li>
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

    /** 上帧跳跃键状态，用于检测松开边沿 */
    private static boolean wasJumpDown;
    private static final int JUMP_WINDOW_TICKS = 7;
    private static int jumpWindowTicks;

    /**
     * 双击前进键的触发窗口（tick）。
     * <p>
     * 与 {@code net.minecraft.client.player.LocalPlayer#sprintTriggerTime} 同值同义：7 tick 在
     * 20 TPS 下约 350 ms，也就是两次按下的间隔上限。这是<b>键位手势</b>，只属于本机按键这一侧；
     * 上行出去的是「请求冲刺」这个结果，服务端与其它输入源都不需要知道双击。
     */
    private static final int SPRINT_WINDOW_TICKS = 7;

    /** 双击窗口剩余 tick；大于 0 表示下一次按下前进键会置位冲刺请求 */
    private static int sprintWindowTicks;

    /** 上帧前进键是否按住，用于取按下沿 */
    private static boolean wasForwardDown;

    /** 冲刺请求：按住冲刺键，或双击窗口内的第二次按下前进键 */
    private static boolean trySprint;

    /** 上帧是否已随目标切换重置过跟踪状态 */
    private static Level trackedLevel;

    // ── 连续量：用于「仅在值变化时发包」 ──

    private static WorldDirection lastMove;
    private static WorldDirection lastFacing;
    private static Vec3 lastLook = Vec3.ZERO;
    private static Vec3 lastGlance = Vec3.ZERO;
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
            if (remaining == RESEND_WINDOW && (bits & (1 << MechaEvent.DODGE.ordinal())) != 0) return;
            queue(MechaEvent.DODGE);
            dodge = direction;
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
        if (mc.screen != null || MechaCameraController.activeCore(mc) == null) return;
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
        var active = MechaCameraController.activeCore(mc);
        if (active != aimOwner) aimOwner = null;

        if (coreId != null) collectAndSend(player, coreId, active);
    }

    /** 清除跨世界和跨机体不可复用的状态，事件序号继续递增。 */
    private static void resetInput() {
        events.clear();
        jumpWindowTicks = 0;
        aimOwner = null;
        hasSentOnce = wasJumpDown = wasForwardDown = trySprint = false;
        sprintWindowTicks = 0;
        interactionTicks = 0;
    }

    /** 绑定期间跳跃由机体读取原始按键，避免同一次双击还改变宿主自己的飞行状态。 */
    @SubscribeEvent
    public static void onMovementInput(MovementInputUpdateEvent event) {
        var player = event.getEntity();
        if (!player.isPassenger() && !player.isSpectator() && player instanceof IArmsHost host
                && host.getControlledArmsCore() != null) {
            event.getInput().jumping = false;
        }
    }

    /**
     * @param event 键盘映射更新后的事件，只接受物理按下，忽略系统自动重复
     */
    @SubscribeEvent
    public static void onKey(InputEvent.Key event) {
        readActions(event.getAction());
    }

    /** @param event 允许玩家将离散动作重绑到鼠标按键 */
    @SubscribeEvent
    public static void onMouseMapped(InputEvent.MouseButton.Post event) {
        readActions(event.getAction());
    }

    /**
     * 在实际按键回调中消费映射，避免按下到下一次客户端刻之间的松键或转向影响闪避。
     * @param action GLFW 按下、重复或松开动作，重复点击也必须排空
     */
    private static void readActions(int action) {
        Minecraft mc = Minecraft.getInstance();
        boolean accept = action == GLFW.GLFW_PRESS && mc.screen == null && mc.getOverlay() == null;
        while (ARMSKeyMappings.SWAP_SHOULDER.consumeClick()) {
            if (accept && MechaCameraController.activeCore(mc) != null) MechaCameraController.swapShoulder();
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
    }

    /**
     * @param mc 读取当前方向键状态的客户端
     * @param yaw 玩家观察方向的世界偏航（度），不含镜头抖动
     * @return 相对镜头的方向键合成为世界水平单位方向，互相抵消时返回空方向
     */
    private static WorldDirection movement(Minecraft mc, float yaw) {
        var keys = mc.options;
        int forward = (keys.keyUp.isDown() ? 1 : 0) - (keys.keyDown.isDown() ? 1 : 0);
        int left = (keys.keyLeft.isDown() ? 1 : 0) - (keys.keyRight.isDown() ? 1 : 0);
        return WorldDirection.relative(yaw, forward, left);
    }

    /**
     * 右键按下时切换精瞄，潜行右键留给原版交互。放行松开事件以免使用键卡住。
     * @param event 原版处理按键映射之前的鼠标事件
     */
    @SubscribeEvent
    public static void onMouse(InputEvent.MouseButton.Pre event) {
        if (event.getButton() != GLFW.GLFW_MOUSE_BUTTON_RIGHT || event.getAction() != GLFW.GLFW_PRESS) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen != null || mc.getOverlay() != null || mc.options.keyShift.isDown()) return;
        ArmsCore core = MechaCameraController.activeCore(mc);
        if (core == null) return;
        event.setCanceled(true);
        aimOwner = aimOwner == core || trySprint || core.isSprintGait() ? null : core;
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
     * 在输入边界一次性转换坐标，换肩与镜头位置不影响方向。
     * @param player 本地玩家，偏航采用世界角度
     * @param coreId 输入接收者
     * @param active 正在接管后置镜头的机体，其余视角传空
     */
    private static void collectAndSend(LocalPlayer player, UUID coreId, ArmsCore active) {
        Minecraft mc = Minecraft.getInstance();

        // ── 连续输入 ──
        boolean jumpDown = mc.options.keyJump.isDown();
        if (jumpWindowTicks > 0) jumpWindowTicks--;
        if (!player.isCreative() || player.isPassenger() || mc.screen != null || mc.getOverlay() != null) {
            jumpWindowTicks = 0;
        } else if (jumpDown && !wasJumpDown) {
            if (jumpWindowTicks > 0) {
                queueEvent(MechaEvent.TOGGLE_FLY);
                jumpWindowTicks = 0;
            } else {
                jumpWindowTicks = JUMP_WINDOW_TICKS;
            }
        }
        boolean jumpReleased = wasJumpDown && !jumpDown;
        wasJumpDown = jumpDown;

        // 三个连续量都只报「请求」：双击 W 这类键位手势在本类折算成冲刺请求，蹲伏与慢走直接取
        // 潜行键。都不读宿主实体的原版状态（isSprinting / isCrouching 那套属于宿主，且带着飞行、
        // 游泳、碰撞体能否放下这些与机体无关的门）。请求能不能兑现由服务端的姿态图与步态图判断。
        boolean forwardDown = mc.options.keyUp.isDown();
        boolean forwardPressed = forwardDown && !wasForwardDown;
        wasForwardDown = forwardDown;
        boolean sneakDown = mc.options.keyShift.isDown();
        float yaw = MechaCameraController.inputYaw(mc);
        var move = movement(mc, yaw);
        var front = WorldDirection.relative(yaw, 1, 0);
        trySprint = advanceSprintRequest(mc, move.present(), forwardPressed, sneakDown);
        if (trySprint || active != null && active.isSprintGait()) aimOwner = null;
        // 移动使用镜头偏航，交互与头部共用眼位到相机观察点的方向。
        Vec3 look = active == null ? player.getLookAngle() : MechaPicker.lookWorld();
        if (look.lengthSqr() == 0) look = player.getLookAngle();
        ArmsCore lookTarget = MechaCoreRegistry.get(player.level(), coreId);
        if (lookTarget != null) {
            float bodyYaw = lookTarget.getSyncedData().get(ArmsCore.DATA_YAW).getY();
            lookTarget.getMechaControl().applyClientLook(look, bodyYaw);
        }
        var aimFacing = new WorldDirection((float) look.x, (float) look.z);
        var facing = active == null ? front : isAiming(active)
                ? (aimFacing.present() ? aimFacing : front) : WorldDirection.NONE;
        if (active == null || mc.screen != null) interactionTicks = 0;
        else if (player.isUsingItem() || mc.gameMode != null && mc.gameMode.isDestroying()) interactionTicks = INTERACTION_HOLD;
        // 瞄准行驶时服务端用 facing 解出键盘两轴。近距离准星有视差，轴基准必须与 move 共用镜头偏航。
        if (active != null && facing.present()
                && LocomotionMode.DRIVE.molangName().equals(active.getSyncedData().get(ArmsCore.DATA_LOCOMOTION_MODE))) {
            facing = front;
        }
        boolean interacting = interactionTicks > 0;
        if (interacting) interactionTicks--;
        Vec3 glance = active != null && !isAiming(active) && !interacting
                ? MechaPicker.glanceWorld() : Vec3.ZERO;

        int keyFlags = 0;
        if (interacting) keyFlags |= MechaInputPayload.BIT_INTERACT;
        if (isAiming(active)) keyFlags |= MechaInputPayload.BIT_AIM;
        if (jumpDown) keyFlags |= MechaInputPayload.BIT_JUMP;
        if (trySprint) keyFlags |= MechaInputPayload.BIT_TRY_SPRINT;
        if (sneakDown) keyFlags |= MechaInputPayload.BIT_TRY_CROUCH;
        if (sneakDown) keyFlags |= MechaInputPayload.BIT_TRY_WALK;

        boolean changed = !hasSentOnce || !move.equals(lastMove) || !facing.equals(lastFacing)
                || look.distanceToSqr(lastLook) > 1e-6 || glance.distanceToSqr(lastGlance) > 1e-6
                || keyFlags != lastKeyFlags;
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
                keyFlags, events.sequence(), eventBits, events.dodgeWorld()));

        lastLook = look;
        lastGlance = glance;
        hasSentOnce = true;
        lastSendMs = System.currentTimeMillis();
        events.sent();
    }

    /**
     * 冲刺键支持任意移动方向，双击前进也可启动。无输入或潜行时结束。
     * @param mc 读取冲刺键的客户端
     * @param moving 抵消相反方向后是否仍有移动输入
     * @param forwardPressed 本 tick 是否为前进键的按下沿
     * @param sneakDown      本 tick 潜行键是否按住
     * @return 本 tick 的冲刺请求
     */
    private static boolean advanceSprintRequest(Minecraft mc, boolean moving,
                                                boolean forwardPressed, boolean sneakDown) {
        if (sprintWindowTicks > 0) {
            sprintWindowTicks--;
        }
        if (sneakDown) {
            // 蹲伏与冲刺在步态图上互斥；原版在按下蹲伏时同样把双击窗口归零
            sprintWindowTicks = 0;
            return false;
        }
        if (!moving) {
            // 移动方向归零只结束请求，不动窗口：双击的两次按下之间隔着的那次松开不该取消双击
            return false;
        }
        if (mc.options.keySprint.isDown()) {
            sprintWindowTicks = 0;
            return true;
        }
        if (forwardPressed) {
            if (sprintWindowTicks > 0) {
                sprintWindowTicks = 0;
                return true;
            }
            sprintWindowTicks = SPRINT_WINDOW_TICKS;
        }
        return trySprint;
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
            float yaw = MechaCameraController.inputYaw(mc);
            var move = movement(mc, yaw);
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
