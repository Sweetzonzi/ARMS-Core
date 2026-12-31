package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

/** 近原点的武器试验场。机体、宿主和靶标共用同一条已加载的射道。 */
final class WeaponTestRange {
    private final ServerLevel level;
    private final ArrayList<ChunkPos> forced = new ArrayList<>();
    private final int endZ;
    private CompletableFuture<?> entered;
    private PhysicsRigidBody floor;
    final Player player;
    final GameTestSequence sequence;
    int x;

    /**
     * 主线程等待区块与存档实体就绪，登记驾驶员后才让物理线程放置机体和地板。
     * @param helper 当前用例
     * @param core 待入场的机体
     * @param preferredX 首选射道的世界 X 坐标，单位格
     * @param endZ 射道末端的世界 Z 坐标，单位格
     */
    WeaponTestRange(GameTestHelper helper, ArmsCore core, int preferredX, int endZ) {
        level = helper.getLevel();
        this.endZ = endZ;
        player = helper.makeMockPlayer(GameType.SURVIVAL);
        var physics = SparkLevel.getPhysicsLevel(level);
        GameTestTasks.onFinish(helper, () -> {
            ArmsCore.bindHostOf(player, null);
            if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
            player.discard();
            physics.submitImmediateTask(PPhase.ALL, () -> {
                if (floor != null && floor.isInWorld()) physics.getWorld().removeCollisionObject(floor);
                return null;
            });
            for (var pos : forced) level.setChunkForced(pos.x, pos.z, false);
        });

        load(preferredX);
        sequence = helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ready(), "等待武器试验区块和实体加载"))
                .thenExecute(() -> {
                    if (!clear()) load(preferredX + 16);
                })
                .thenWaitUntil(() -> helper.assertTrue(ready(), "等待备用射道加载"))
                .thenExecute(() -> {
                    helper.assertTrue(clear(), "射道被已有实体占用，X=" + x);
                    player.setPos(x, 179, 12);
                    helper.assertTrue(level.addFreshEntity(player) && level.getEntity(player.getId()) == player,
                            "试验玩家应可按实体 ID 解析");
                    ArmsCore.bindHostOf(player, core);
                    helper.assertTrue(MechaCoreRegistry.addServer(core, player.getId()), "登记机体");
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder().lookWorld(new Vec3(0, 0, 1)).build());
                    int lane = x;
                    entered = physics.submitImmediateTaskFuture(PPhase.ALL, () -> {
                        core.enterPhysicsSpace(new Vector3f(lane, 180, 12));
                        floor = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(4, .5f, 4)), 0f);
                        floor.setCollisionGroup(CollisionGroups.TERRAIN);
                        floor.setPhysicsLocation(core.getBody().getPhysicsLocation(null)
                                .addLocal(0, -core.getControlAttr().height() * .5f - .5f, 0));
                        physics.getWorld().addCollisionObject(floor);
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(entered != null && entered.isDone(), "等待机体和地板入场"))
                .thenExecute(() -> GameTestTasks.result(entered));
    }

    /** 主线程只记录本用例新申请的强加载区块。 */
    private void load(int lane) {
        x = lane;
        for (int z = 0; z <= (endZ >> 4); z++) {
            if (level.setChunkForced(x >> 4, z, true)) forced.add(new ChunkPos(x >> 4, z));
        }
    }

    /** 主线程同时检查实体刻和存档实体装载，避免射手生成后才发现同位置的生物。 */
    private boolean ready() {
        for (int z = 0; z <= (endZ >> 4); z++) {
            if (!level.areEntitiesLoaded(ChunkPos.asLong(x >> 4, z))
                    || !level.isPositionEntityTicking(new BlockPos(x, 179, z << 4))) return false;
        }
        return true;
    }

    /** 主线程检查出生点和正前方的瞄准通道，保留场内的其他实体。 */
    private boolean clear() {
        return level.getEntities(player, new AABB(x - 3, 174, 9, x + 3, 187, endZ + 1),
                entity -> !entity.isSpectator() && entity.isPickable()).isEmpty();
    }
}
