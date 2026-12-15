package io.github.sweetzonzi.arms_core.client.camera;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.jetbrains.annotations.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 相机确定观察目标，眼位到目标的首次命中决定落点和交互对象。 */
public final class MechaPicker {
    /** 观察射线的搜索下限（格），与交互距离分开。 */
    private static final double VIEW_RANGE = 64;
    private static Vec3 eyeHit;

    /** @return 本帧眼位射线的首个世界命中点（格），未命中时为空，独立于交互距离 */
    static @Nullable Vec3 eyeHit() {
        return eyeHit;
    }

    private MechaPicker() {}

    /**
     * @param mc 当前客户端，结果同步写入原版选框和指向实体
     * @param partialTick 插值玩家眼位的刻内比例
     * @return 是否已处理选取，包括明确的未命中
     */
    public static boolean pick(Minecraft mc, float partialTick) {
        eyeHit = null;
        if (!MechaCameraController.hasPosition() || MechaCameraController.activeCore(mc) == null) return false;
        LocalPlayer player = mc.player;
        var camera = mc.gameRenderer.getMainCamera();
        Vec3 eye = player.getEyePosition(partialTick);
        Vec3 start = camera.getPosition();
        double blocks = player.blockInteractionRange();
        double entities = player.entityInteractionRange();

        // 相机看向远处时也需要准确的会聚方向，空中则使用远端点。
        double range = Math.max(VIEW_RANGE, start.distanceTo(eye) + Math.max(blocks, entities));
        Vec3 end = start.add(new Vec3(camera.getLookVector()).scale(range));
        Vec3 target = trace(player, start, end).getLocation();

        // 穿过目标表面极小距离，避免恰好停在方块边界时漏选。命中面也取自眼位。
        Vec3 direction = target.subtract(eye).normalize();
        HitResult hit = trace(player, eye, target.add(direction.scale(1e-5)));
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

    /**
     * 先用方块轮廓截断射线，再查找截断段内更近的实体。
     * @param player 本地玩家，用于方块选取上下文和排除自身
     * @param start 射线世界起点（格），第一段为相机，第二段为玩家眼位
     * @param end 射线世界终点（格）
     * @return 首个可选取对象，未命中时保留终点
     */
    private static HitResult trace(LocalPlayer player, Vec3 start, Vec3 end) {
        BlockHitResult block = player.level().clip(new ClipContext(start, end, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, player));
        Vec3 stop = block.getLocation();
        EntityHitResult entity = ProjectileUtil.getEntityHitResult(player, start, stop,
                new AABB(start, stop).inflate(1), e -> !e.isSpectator() && e.isPickable(), start.distanceToSqr(stop));
        return entity == null ? block : entity;
    }
}
