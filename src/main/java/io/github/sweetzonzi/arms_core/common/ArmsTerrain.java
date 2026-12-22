package io.github.sweetzonzi.arms_core.common;

import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkManager;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import kotlin.ranges.IntRange;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 主线程按控制器的实际占地保活物理地形。虚拟圆柱不在碰撞世界中，无法自行激活脚下区块。 */
final class ArmsTerrain {
    /** 只统计 Spark 成功交接的轮次，跳过物理步时地形也没有机会入场。 */
    static final int MAX_WAIT_TICKS = 100;
    /** 无上限 tick 速率的测试服会把 100 次交接压缩到不足 1 秒；至少给异步地形构建 5 秒真实时间。 */
    static final long MIN_WAIT_NANOS = 5_000_000_000L;

    private final PhysicsChunkManager terrain;
    private final UUID owner;
    private final List<ChunkPos> chunks = new ArrayList<>(4);
    private final Vector3f center;
    private final long waitStartNanos;
    private int waitTicks;
    private boolean submitted;

    ArmsTerrain(PhysicsChunkManager terrain, UUID owner, Vector3f target) {
        this.terrain = terrain;
        this.owner = owner;
        center = target.clone();
        waitStartNanos = System.nanoTime();
    }

    static boolean isEntryTimedOut(int waitTicks, long elapsedNanos) {
        return waitTicks >= MAX_WAIT_TICKS && elapsedNanos >= MIN_WAIT_NANOS;
    }

    /** 在 Spark 刷新地形、唤醒物理线程之前执行。出生时只等地形就绪，允许在空中入场。 */
    void update(ArmsCore core) {
        boolean entered = core.isInLevel();
        var pin = core.getPositionIntake().getPin();
        if (pin != null && !pin.landed()) center.set(pin.x(), pin.y(), pin.z());
        else if (entered) core.getBody().getPhysicsLocation(center);

        var attr = core.getControlAttr();
        int minX = section(center.x - attr.radius()), maxX = section(center.x + attr.radius());
        int minZ = section(center.z - attr.radius()), maxZ = section(center.z + attr.radius());
        // 脚底恰在 section 分界面时，支撑方块位于下一层。
        int minY = section(center.y - attr.height() * 0.5f) - 1;
        int maxY = section(center.y + attr.height() * 0.5f);
        updateChunks(minX, maxX, minZ, maxZ);
        for (var chunk : chunks) terrain.holdVehicleChunkTerrain(owner, chunk, minY, maxY);

        if (entered || submitted) return;
        var sections = new IntRange(minY, maxY);
        for (var chunk : chunks) {
            if (!terrain.isTerrainReady(chunk, sections)) {
                long elapsedNanos = System.nanoTime() - waitStartNanos;
                if (isEntryTimedOut(++waitTicks, elapsedNanos)) {
                    ARMS.LOGGER.warn("机体 {} 出生地形未就绪，取消入场，位置 {}（已等 {} 轮 / {} ms）",
                            owner, center, waitTicks, elapsedNanos / 1_000_000L);
                    MechaCoreRegistry.removeServer(core);
                }
                return;
            }
        }
        submitted = true;
        MechaCoreRegistry.submitPhysicsEntry(core, center.clone());
    }

    /** 仅在覆盖范围变化时增删区块，重叠部分保持原票。 */
    private void updateChunks(int minX, int maxX, int minZ, int maxZ) {
        for (int i = chunks.size() - 1; i >= 0; i--) {
            var chunk = chunks.get(i);
            if (chunk.x < minX || chunk.x > maxX || chunk.z < minZ || chunk.z > maxZ) {
                terrain.releaseVehicleHeldChunkTerrain(owner, chunks.remove(i));
            }
        }
        if (chunks.size() == (maxX - minX + 1) * (maxZ - minZ + 1)) return;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                var chunk = new ChunkPos(x, z);
                if (!chunks.contains(chunk)) chunks.add(chunk);
            }
        }
    }

    private static int section(float value) {
        return SectionPos.blockToSectionCoord((int) Math.floor(value));
    }

    void release() {
        for (var chunk : chunks) terrain.releaseVehicleHeldChunkTerrain(owner, chunk);
        chunks.clear();
    }
}
