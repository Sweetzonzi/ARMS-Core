package io.github.sweetzonzi.arms_core.client.camera;

import io.github.sweetzonzi.arms_core.common.control.ArmAim;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import net.minecraft.util.Mth;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.jetbrains.annotations.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 相机确定观察目标，眼位到目标的首次命中决定落点和交互对象。 */
public final class MechaPicker {
    private static Vec3 eyeHit;
    private static Vec3 look = Vec3.ZERO;
    private static Vec3 glance = Vec3.ZERO;

    /** @return 从玩家眼位到相机观察点的世界方向，无有效机位时为空方向 */
    public static Vec3 lookWorld() {
        return MechaCameraController.hasPosition() ? look : Vec3.ZERO;
    }

    /** @return 从玩家眼位指向实际相机位置的世界方向，供自由回望使用 */
    public static Vec3 glanceWorld() {
        return MechaCameraController.hasPosition() ? glance : Vec3.ZERO;
    }

    /** @return 本帧眼位射线的首个世界命中点（格），未命中时为空，独立于交互距离 */
    static @Nullable Vec3 eyeHit() {
        return eyeHit;
    }

    private MechaPicker() {}

    /** 第一人称精瞄从宿主眼位看向准星目标，保留鼠标直接控制的玩家观察角和原版交互选取。 */
    public static Vec3 firstPersonAim(Minecraft mc) {
        var player = mc.player;
        if (MechaCameraController.firstPersonCore(mc) == null) return player.getLookAngle();
        var camera = mc.gameRenderer.getMainCamera();
        Vec3 eye = player.getEyePosition(camera.getPartialTickTime());
        return cameraTarget(player, camera, ArmAim.VIEW_RANGE).subtract(eye).normalize();
    }

    /**
     * 客户端主线程沿主相机叠加武器后坐前的光轴取点。第一人称精瞄和后置选取都用这条射线，
     * 防止将镜头偏移写入眼位方向，导致武器再次跟随自身后坐。
     *
     * @param player 本地操作者
     * @param camera 已完成机位定位的主相机
     * @param range 射线长度（格）
     * @return 命中点的世界坐标，未命中时返回射线端点
     */
    private static Vec3 cameraTarget(LocalPlayer player, Camera camera, double range) {
        Vec3 start = camera.getPosition();
        Vec3 end = start.add(CameraController.getLookBeforeRecoil().scale(range));
        return ArmAim.trace(player, start, end).getLocation();
    }

    /**
     * @param mc 当前客户端，结果同步写入原版选框和指向实体
     * @param partialTick 插值玩家眼位的刻内比例
     * @return 是否已处理选取，包括明确的未命中
     */
    public static boolean pick(Minecraft mc, float partialTick) {
        eyeHit = null;
        look = glance = Vec3.ZERO;
        if (!MechaCameraController.hasPosition() || MechaCameraController.activeCore(mc) == null) return false;
        LocalPlayer player = mc.player;
        var camera = mc.gameRenderer.getMainCamera();
        Vec3 eye = player.getEyePosition(partialTick);
        Vec3 start = camera.getPosition();
        double blocks = player.blockInteractionRange();
        double entities = player.entityInteractionRange();

        // 相机看向远处时也需要准确的会聚方向，空中则使用远端点。
        double range = Math.max(ArmAim.VIEW_RANGE, start.distanceTo(eye) + Math.max(blocks, entities));
        Vec3 target = cameraTarget(player, camera, range);

        // 穿过目标表面极小距离，避免恰好停在方块边界时漏选。命中面也取自眼位。
        Vec3 direction = target.subtract(eye).normalize();
        // 逻辑观察角只跟随眼位射线。机体头部受限或回望不会改变玩家的选取与交互。
        if (direction.lengthSqr() > 0) {
            look = direction;
            glance = start.subtract(eye).normalize();
            if (direction.horizontalDistanceSqr() > 1e-8) {
                float yaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
                player.setYRot(player.getYRot() + Mth.wrapDegrees(yaw - player.getYRot()));
            }
            player.setXRot((float) Math.toDegrees(Math.atan2(-direction.y, direction.horizontalDistance())));
            player.setYHeadRot(player.getYRot());
        }
        HitResult hit = ArmAim.trace(player, eye, target.add(direction.scale(1e-5)));
        Vec3 point = hit.getLocation();
        if (hit.getType() != HitResult.Type.MISS) eyeHit = point;

        // 圆环显示真实命中位置。交互仍按原版分别检查方块和实体的可达距离。
        if (!point.closerThan(eye, hit instanceof EntityHitResult ? entities : blocks)) {
            hit = BlockHitResult.miss(point, Direction.getNearest(direction.x, direction.y, direction.z),
                    BlockPos.containing(point));
        }
        mc.hitResult = hit;
        mc.crosshairPickEntity = hit instanceof EntityHitResult result ? result.getEntity() : null;
        return true;
    }
}
