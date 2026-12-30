package io.github.sweetzonzi.arms_core.client.camera;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.client.ARMSClient;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMotionInputs;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.machine_max.client.event.ComputeCameraPosEvent;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import net.minecraft.client.Camera;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.CalculateDetachedCameraDistanceEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import static io.github.sweetzonzi.arms_core.client.camera.CameraProfile.*;

/** 第一人称跟随呈现根位置，后置镜头独立维护观察角和跟随位置。 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class MechaCameraController {
    private static final boolean LATERAL_LOOK_AHEAD = false;
    private static final Vector3f SAMPLE = new Vector3f();
    private static int side = 1;
    private static Camera positioned;
    private static @Nullable ArmsFrame.Eye firstPersonEye;
    // 旋转独立于位置历史。传送和呈现样本短暂缺失不应丢失鼠标输入。
    private static ArmsCore viewOwner;
    private static LocalPlayer viewer;
    private static float yaw;
    private static float pitch;
    private static MechaCameraController current;
    // 跟踪只改变显示角。行走、轮足驾驶和闪避继续使用操作者输入偏航。
    private static ArmsCore followOwner;
    private static Target followedTarget;
    private static float followYaw, followPitch;
    private static float trimYaw, trimPitch;
    private static long lastFollowNanos;

    private final ArmsCore owner;
    private Vec3 previous;
    private final FollowSpring horizontal = new FollowSpring();
    private final FollowSpring vertical = new FollowSpring();
    /** 上一帧使用的运动快照，首个有效样本只建立速度基准。 */
    private MechaMotionInputs.@Nullable Sample previousMotion;
    private long lastTime;
    private double shoulder = side;
    private double aim;
    private double wide;
    private double dodgeSpeed;
    private double dodgeBlend;
    private double lead;
    private double clearance = 1;

    /**
     * @param core 当前本地机体
     * @param center 当前呈现中心的世界坐标（格）
     * @param now 单调时钟时间（纳秒）
     */
    private MechaCameraController(ArmsCore core, Vec3 center, long now) {
        owner = core;
        previous = center;
        lastTime = now;
        aim = ARMSClient.isAiming(core) ? 1 : 0;
        Gait gait = currentGait();
        wide = gait == Gait.SPRINT ? 1 : 0;
        dodgeBlend = gait == Gait.DODGE ? 1 : 0;
    }

    /** @return 已获准的同步步态，未收到首个样本时使用静止景别 */
    private Gait currentGait() {
        var control = owner.getMechaControl();
        var state = control == null ? null : control.getSyncedLogicState();
        return state == null ? Gait.IDLE : state.gait();
    }

    /**
     * 冲刺使用完整远景。闪避短暂拉远并保持基础构图。
     * @param gait 本帧已同步的机体步态
     * @param dt 渲染帧间隔（秒）
     */
    private void updateAction(Gait gait, double dt) {
        boolean dodge = gait == Gait.DODGE;
        // 从冲刺接闪避时维持远景，避免两次冲刺间出现一次短促推近。
        double target = gait == Gait.SPRINT ? 1 : dodge ? wide : 0;
        wide = Mth.lerp(1 - Math.exp(-dt / (target > wide ? WIDE : COMBAT).response()), wide, target);

        // 临界阻尼的解析解。目标改变时保留权重和速度，避免拉远或回收首帧速度突变。
        double omega = dodge ? 12 : 9;
        double error = dodgeBlend - (dodge ? 1 : 0);
        double slope = dodgeSpeed + omega * error;
        double decay = Math.exp(-omega * dt);
        dodgeBlend = (dodge ? 1 : 0) + (error + slope * dt) * decay;
        dodgeSpeed = (dodgeSpeed - omega * slope * dt) * decay;
    }

    /**
     * 客户端主线程用 MM 的视角跟踪键切换当前机体的观察方式，不改变武器跟踪许可。
     *
     * @param mc 当前客户端，座位接管或无目标时忽略
     */
    public static void toggleTargetFollow(Minecraft mc) {
        ArmsCore core = inputCore(mc);
        if (core == null || core.getControllerSubsystem().targetLock().target() == null) return;
        if (followOwner == core) {
            followOwner = null;
            return;
        }
        followOwner = core;
        followedTarget = core.getControllerSubsystem().targetLock().target();
        trimYaw = trimPitch = 0;
        lastFollowNanos = System.nanoTime();
    }

    /** 客户端主线程在换世界、换机体或交还视角时释放目标引用和未完成的回正。 */
    public static void resetTargetFollow() {
        followOwner = null;
        followedTarget = null;
        followYaw = followPitch = trimYaw = trimPitch = 0;
        lastFollowNanos = 0;
    }

    /** @return 镜头跟踪或回到手动角的过渡期间，第一人称手瞄应取实际观察射线 */
    public static boolean isFollowingTarget() {
        return followOwner != null || lastFollowNanos != 0;
    }

    /** 镜像基础肩偏，保留观察方向与运动方向。 */
    public static void swapShoulder() {
        side = -side;
    }

    /**
     * @param mc 当前客户端
     * @return 有权接管后置镜头的机体，座位、设备视点和旁观时返回空
     */
    public static @Nullable ArmsCore activeCore(Minecraft mc) {
        return mc.options.getCameraType() == CameraType.THIRD_PERSON_BACK ? controlledCore(mc) : null;
    }

    /** 第一人称和后置第三人称共用机体操作，只有后置镜头接管鼠标观察角。 */
    public static @Nullable ArmsCore inputCore(Minecraft mc) {
        return mc.options.getCameraType() == CameraType.THIRD_PERSON_FRONT ? null : controlledCore(mc);
    }

    private static @Nullable ArmsCore controlledCore(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.getCameraEntity() != mc.player
                || mc.player.isSpectator() || mc.player.isSleeping() || CameraController.shouldSuppressVanillaTurn() || CameraController.isOnBoard() || CameraController.isCameraMode()) return null;
        ArmsCore core = ((IArmsHost) mc.player).getControlledArmsCore();
        return core != null && MechaCoreRegistry.get(mc.level, core.getAssemblyId()) == core ? core : null;
    }

    /**
     * 进入后置视角时继承一次观察角。退出时仅给同一玩家交还最后的逻辑角。
     * @param mc 本地客户端
     * @return 本次输入或渲染是否由机体相机接管
     */
    private static boolean bindView(Minecraft mc) {
        ArmsCore core = activeCore(mc);
        if (core != viewOwner || viewer != mc.player) {
            if (viewer != null && viewer == mc.player && mc.getCameraEntity() == viewer
                    && !CameraController.shouldSuppressVanillaTurn() && !CameraController.isOnBoard()) {
                copyViewToPlayer();
            }
            viewer = core == null ? null : mc.player;
            viewOwner = core;
            current = null;
            if (viewer != null) {
                yaw = viewer.getYRot();
                pitch = viewer.getXRot();
            }
        }
        return core != null;
    }

    /** 退出接管时还原镜头观察角，避免把眼位视差带入其他视角。 */
    private static void copyViewToPlayer() {
        viewer.yRotO = yaw;
        viewer.xRotO = pitch;
        viewer.setYRot(yaw);
        viewer.setXRot(pitch);
    }

    /**
     * @param mc 本地客户端
     * @return 移动和闪避使用的世界偏航（度），不包含镜头震动，非接管时沿用玩家角度
     */
    public static float inputYaw(Minecraft mc) {
        return bindView(mc) ? yaw : mc.player.getYRot();
    }

    /** 客户端主线程读取驾驶员俯仰，独立于锁定修正、武器视差和振动。
     * @param mc 正在操控机体的客户端
     * @return 逻辑俯仰角（度），向下为正
     */
    public static float inputPitch(Minecraft mc) {
        return bindView(mc) ? pitch : mc.player.getXRot();
    }

    /**
     * 从原版鼠标处理末端取得增量，灵敏度、平滑和反转已由原版处理。
     * @param right 向右为正的横向鼠标增量，每单位对应 0.15 度
     * @param down 向下为正的纵向鼠标增量，每单位对应 0.15 度
     * @return 是否已消费输入，未接管时由原版处理
     */
    public static boolean turnCamera(double right, double down) {
        if (WeaponSelectorOverlay.isOpen()) return true;
        Minecraft mc = Minecraft.getInstance();
        if (followOwner != null && followOwner == inputCore(mc)) {
            trimYaw = Mth.clamp(trimYaw + (float) (right * .15), -60, 60);
            trimPitch = Mth.clamp(trimPitch + (float) (down * .15), -60, 60);
            return true;
        }
        if (!bindView(mc)) return false;
        yaw += (float) (right * .15);
        pitch = Mth.clamp(pitch + (float) (down * .15), -90, 90);
        return true;
    }

    /**
     * 在附加画面震动之前写入逻辑观察角，渲染结果不反向影响输入。
     * @param event 主相机设置旋转时的角度事件
     */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void angles(ViewportEvent.ComputeCameraAngles event) {
        Minecraft mc = Minecraft.getInstance();
        if (event.getCamera() != mc.gameRenderer.getMainCamera()) return;
        if (bindView(mc)) {
            event.setYaw(yaw);
            event.setPitch(pitch);
        }
        if (!isFollowingTarget()) return;
        ArmsCore core = inputCore(mc);
        if (core == null || !ARMSClient.isLocalCombatMode() || (followOwner != null && core != followOwner)) {
            resetTargetFollow();
            return;
        }
        var lock = core.getControllerSubsystem().targetLock();
        Target next = followOwner == null ? null : lock.target();
        if (next != followedTarget) {
            followedTarget = next;
            trimYaw = trimPitch = 0;
        }
        Vec3 point = next == null ? null : lock.point((float) event.getPartialTick());
        float desiredYaw = 0, desiredPitch = 0;
        if (point == null) {
            followOwner = null;
        } else {
            // 从实际机位求角，计入换肩与贴墙退让。按最短角插值穿过 ±180°。
            Vec3 d = point.subtract(event.getCamera().getPosition());
            desiredYaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z)) + trimYaw - event.getYaw();
            desiredPitch = (float) Math.toDegrees(Math.atan2(-d.y, d.horizontalDistance())) + trimPitch - event.getPitch();
        }
        long now = System.nanoTime();
        double dt = mc.isPaused() ? 0 : Math.min(.1, (now - lastFollowNanos) * 1e-9);
        lastFollowNanos = now;
        float weight = (float) (1 - Math.exp(-dt * 14));
        followYaw = Mth.wrapDegrees(followYaw + weight * Mth.wrapDegrees(desiredYaw - followYaw));
        followPitch = Mth.lerp(weight, followPitch, desiredPitch);
        if (point == null && Math.abs(followYaw) + Math.abs(followPitch) < .05f) {
            resetTargetFollow();
        }
        event.setYaw(event.getYaw() + followYaw);
        event.setPitch(Mth.clamp(event.getPitch() + followPitch, -90, 90));
    }

    /**
     * 客户端主线程从与模型同一时刻的中心开始跟随，离散跳变直接重建历史。
     * 战斗机位确定后由 MM 叠加各受控武器站的逻辑后坐，画面偏转不驱动跟随弹簧或避障。
     *
     * @param event 原版设置眼位后、执行第三人称后退前的位置事件
     */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void position(ComputeCameraPosEvent event) {
        Minecraft mc = Minecraft.getInstance();
        Camera camera = event.getCamera();
        if (camera != mc.gameRenderer.getMainCamera()) return;
        positioned = null;
        firstPersonEye = null;
        if (mc.options.getCameraType() == CameraType.FIRST_PERSON && !camera.isDetached()
                && camera.getEntity() == mc.player) {
            current = null;
            positionFirstPerson(mc, event);
            return;
        }
        ArmsCore core = activeCore(mc);
        if (core == null || !camera.isDetached() || camera.getEntity() != mc.player
                || !core.lerpPresentationRootPosition((float) event.getPartialTick(), SAMPLE) || !SAMPLE.isFinite()) {
            current = null;
            return;
        }
        Vec3 center = new Vec3(SAMPLE.x, SAMPLE.y + core.getCameraSettings().thirdPersonOffsetY(), SAMPLE.z);
        long now = System.nanoTime();
        if (current == null || current.owner != core || center.distanceToSqr(current.previous) > 64
                || now - current.lastTime > 500_000_000L) {
            current = new MechaCameraController(core, center, now);
        }
        double dt = mc.isPaused() ? 0 : (now - current.lastTime) * 1e-9;
        current.lastTime = now;
        event.setCameraPos(current.update(mc, camera, center, dt));
        if (ARMSClient.isLocalCombatMode()) event.setRecoilHost(core.getControllerSubsystem());
        positioned = camera;
    }

    /**
     * 客户端主线程与模型取同一帧的根位置。先按玩家视向摆放眼位，再指定镜头跟随的武器宿主。
     *
     * @param mc 本地客户端
     * @param event 主相机的机位与刻间插值比例
     */
    private static void positionFirstPerson(Minecraft mc, ComputeCameraPosEvent event) {
        ArmsCore core = controlledCore(mc);
        if (core == null || !core.lerpPresentationRootPosition((float) event.getPartialTick(), SAMPLE)
                || !SAMPLE.isFinite()) return;
        var root = new Vec3(SAMPLE.x, SAMPLE.y, SAMPLE.z);
        var settings = core.getCameraSettings();
        var vertical = new Vec3(0, settings.firstPersonOffsetY(), 0);
        // 先确定可用视高。贴墙时仅缩短水平偏移，避免镜头向胸口下沉。
        var position = root.add(vertical.scale(clip(mc, root, vertical)));
        var eye = settings.eye().orElse(null);
        if (eye != null) {
            var sub = core.getCorePart().subParts.get(eye.subPart());
            if (sub != null && sub.hasLocator(eye.locator())) {
                // 眼位子部件局部 -Z 向前。只绕水平视向摆放眼位，俯仰和关节振动不带动镜头。
                var local = sub.getLocatorLocalPos(eye.locator());
                var horizontal = new Vec3(-local.x, 0, -local.z).yRot(-event.getCamera().getYRot() * Mth.DEG_TO_RAD);
                position = position.add(horizontal.scale(clip(mc, position, horizontal)));
                firstPersonEye = eye;
            }
        }
        event.setCameraPos(position);
        if (ARMSClient.isLocalCombatMode()) event.setRecoilHost(core.getControllerSubsystem());
    }

    /** 仅在主相机成功取得本帧第一人称呈现样本时允许绘制自身。 */
    public static @Nullable ArmsCore firstPersonCore(Minecraft mc) {
        if (firstPersonEye == null) return null;
        var core = controlledCore(mc);
        return core != null && core.getCameraSettings().eye().orElse(null) == firstPersonEye ? core : null;
    }

    /** @return 本帧是否已成功应用机体机位 */
    static boolean hasPosition() {
        return current != null && current.owner == viewOwner;
    }

    /** @param event 仅在本次已经给出完整机位时取消原版二次后退 */
    @SubscribeEvent
    public static void distance(CalculateDetachedCameraDistanceEvent event) {
        if (event.getCamera() == positioned) {
            event.setDistance(0);
            positioned = null;
        }
    }

    /**
     * 客户端渲染线程按呈现位置构图，用同一时间轴上的世界速度变化驱动跟随弹簧。
     * @param mc 客户端，提供画幅和玩家设置的垂直视场角
     * @param camera 已应用本帧观察角的镜头
     * @param center 呈现中心的世界坐标（格）
     * @param dt 渲染帧间隔（秒），首次定位或暂停时为零
     * @return 避障后的世界机位（格）
     */
    private Vec3 update(Minecraft mc, Camera camera, Vec3 center, double dt) {
        double height = owner.getControlAttr().height();
        Vec3 right = new Vec3(camera.getLeftVector()).reverse();
        Vec3 forward = new Vec3(camera.getLookVector());
        Vec3 up = new Vec3(camera.getUpVector());
        previous = center;
        boolean aiming = ARMSClient.isAiming(owner);
        aim = Mth.lerp(1 - Math.exp(-dt / (aiming ? AIM : COMBAT).response()), aim, aiming ? 1 : 0);
        updateAction(currentGait(), dt);
        shoulder = Mth.lerp(1 - Math.exp(-dt / .10), shoulder, side);

        double aspect = (double) mc.getWindow().getWidth() / Math.max(1, mc.getWindow().getHeight());
        double fov = mc.options.fov().get();
        double normal = Mth.lerp(aim, COMBAT.distance(height, fov), AIM.distance(height, fov));
        double baseDistance = Mth.lerp(wide, normal, WIDE.distance(height, fov));
        // 闪避时肩偏、抬升和距离同比例缩放，回收景别时机体投影不会再次横移。
        double zoom = 1 + (.16 - .08 * aim) * dodgeBlend * (1 - wide);
        double distance = baseDistance * zoom;
        double screenHeight = 2 * distance * Math.tan(Math.toRadians(fov) / 2);
        double screenWidth = screenHeight * aspect;

        var motion = owner.getPresentedMotion();
        var last = previousMotion;
        previousMotion = motion;
        if (dt > 0) {
            // 同一快照可跨多帧，速度变化只作用一次，弹簧每帧继续收敛。
            Vec3 change = motion == null || last == null || motion == last ? Vec3.ZERO
                    : new Vec3(motion.x() - last.x(), motion.y() - last.y(), motion.z() - last.z());
            horizontal.step(change.dot(right), Mth.lerp(aim, 7, 18), screenWidth * Mth.lerp(aim, .13, .04), dt);
            vertical.step(change.y, Mth.lerp(aim, 10, 22), screenHeight * Mth.lerp(aim, .10, .04), dt);
            if (LATERAL_LOOK_AHEAD) {
                // 可选前瞻仅调整构图，不参与弹簧运动。
                double lateral = motion == null ? 0
                        : motion.x() * right.x + motion.y() * right.y + motion.z() * right.z;
                double target = Mth.clamp(lateral / 5, -1, 1) * (Math.signum(lateral) == side ? .035 : .055);
                lead = Mth.lerp(1 - Math.exp(-dt / .22), lead, target);
            }
        }

        // 精瞄沿视线推进，肩偏和抬升采用各景别的世界长度。换肩只镜像基础构图。
        double shift = lead * (1 - aim);
        double combatX = Mth.lerp(aim, (.5 - COMBAT.x()) / COMBAT.size(), (.5 - AIM.x()) / AIM.size());
        double wideX = (.5 - WIDE.x()) / WIDE.size();
        double x = height * Math.min(aspect, 2.2) * (shoulder * Mth.lerp(wide, combatX, wideX)
                + shift * Mth.lerp(wide, 1 / COMBAT.size(), 1 / WIDE.size()));
        double normalY = Mth.lerp(aim, (COMBAT.y() - .5) / COMBAT.size(), (AIM.y() - .5) / AIM.size());
        double y = height * Mth.lerp(wide, normalY, (WIDE.y() - .5) / WIDE.size());
        // 垂向惯性沿世界 Y 轴施加，俯仰只改变构图的抬升方向。
        Vec3 offset = right.scale(x * zoom + horizontal.offset).add(up.scale(y * zoom))
                .add(0, vertical.offset, 0).subtract(forward.scale(distance));

        // 检查包含肩偏的完整斜线。障碍立即压缩，离开后只缓慢恢复可用比例。
        double limit = clip(mc, center, offset);
        clearance = Math.min(limit, Mth.lerp(1 - Math.exp(-dt / .18), clearance, 1));
        return center.add(offset.scale(clearance));
    }

    /** 单轴临界阻尼弹簧。偏移（格）和速度（格/秒）均相对机体呈现中心。 */
    private static final class FollowSpring {
        private double offset;
        private double speed;

        /**
         * 客户端渲染线程以帧内匀速运动的跟随点为参考系，解析推进相对运动。
         * @param velocityChange 呈现快照的速度变化量（格/秒），横向沿当前镜头右轴，垂向沿世界正 Y 轴
         * @param omega 自然角频率（弧度/秒），阻尼比固定为一
         * @param limit 当前构图下该轴允许的最大绝对偏移（格）
         * @param dt 渲染帧间隔（秒），须为正值
         */
        private void step(double velocityChange, double omega, double limit, double dt) {
            // 机体变速瞬间相机保留原速度。匀速时相对误差自行收敛，无需区分运动来源。
            speed -= velocityChange;
            double slope = speed + omega * offset;
            double decay = Math.exp(-omega * dt);
            offset = (offset + slope * dt) * decay;
            speed = (speed - omega * slope * dt) * decay;
            // 触及构图边界时只截去继续向外的速度，保留回正速度。
            if (Math.abs(offset) > limit) {
                offset = Math.copySign(limit, offset);
                if (offset * speed > 0) speed = 0;
            }
        }
    }

    /**
     * @param mc 提供世界和碰撞上下文的客户端
     * @param center 机体世界中心（格）
     * @param offset 从跟随点到目标机位的世界位移（格）
     * @return 最早碰撞前可用的路径比例，取值零到一
     */
    private static double clip(Minecraft mc, Vec3 center, Vec3 offset) {
        double length = offset.length();
        if (length < 1e-6) return 0;
        double limit = 1;
        // 八角采样为近裁面留出体积，忽略流体。
        for (int i = 0; i < 8; i++) {
            Vec3 start = center.add((i & 1) == 0 ? -.1 : .1, (i & 2) == 0 ? -.1 : .1, (i & 4) == 0 ? -.1 : .1);
            var hit = mc.level.clip(new ClipContext(start, start.add(offset), ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, mc.player));
            if (hit.getType() != HitResult.Type.MISS) {
                limit = Math.min(limit, Math.max(0, start.distanceTo(hit.getLocation()) - .08) / length);
            }
        }
        return limit;
    }
}
