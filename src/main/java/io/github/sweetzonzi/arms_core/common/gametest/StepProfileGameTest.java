package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 验证半砖上行、步行贴阶下行和轮足高速驶出后的离地与落地。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class StepProfileGameTest {
    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void walkAcrossSlabs(GameTestHelper helper) {
        run(helper, false);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void driveAcrossSlabs(GameTestHelper helper) {
        run(helper, true);
    }

    private static void run(GameTestHelper helper, boolean driving) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var frame = ResourceLocation.parse(driving ? "arms_core:regular_wheel" : "arms_core:regular");
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame, new Transform());
        // 每条测试路都放在独立区块内，避开牵引测试所在的区块，免得一边还原地形时另一边仍在采样。
        var start = new BlockPos(driving ? 69 : 37, 180, 67);
        var saved = new HashMap<BlockPos, BlockState>();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 9; z++) {
                var floor = start.offset(x, -1, z);
                saved.put(floor, level.getBlockState(floor));
                level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
                if (z >= 2 && z < 5) {
                    saved.put(floor.above(), level.getBlockState(floor.above()));
                    level.setBlockAndUpdate(floor.above(), Blocks.STONE_SLAB.defaultBlockState());
                }
            }
        }
        var host = helper.makeMockPlayer(GameType.CREATIVE);
        var spawn = new Vector3f(start.getX() + 0.5f, start.getY() + core.getControlAttr().height() / 2f,
                start.getZ() + 0.5f);
        var terrain = physics.getTerrainManager();
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();
        var finished = new CompletableFuture<String>();
        var forward = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).build();
        var idle = MechaConditionSnapshot.builder().build();
        // 用例结束后不再排入任务，避免后续批次的每个物理步都要遍历未到期的空采样。
        class Trace {
            int step, rises;
            float lastRootY = Float.NaN, lastSmoothY;
            boolean up, down, lifted, predicted, airborne, confirmed, landed;

            void schedule() {
                physics.submitDelayedTask(PPhase.POST, 1, () -> {
                    try {
                        sample();
                        if (!finished.isDone()) schedule();
                    } catch (RuntimeException | Error error) {
                        finished.completeExceptionally(error);
                    }
                    return null;
                });
            }

            void sample() {
                step++;
                if (driving && step == 15) core.getMechaControl().postEvent(MechaEvent.TOGGLE_DRIVE);
                if (step == 90) core.writeConditionSnapshot(forward);
                if (step < 90) return;
                var body = core.getBody();
                var root = core.getRootSubPart().body.getPhysicsLocation(null);
                float ground = body.getGroundY() - start.getY();
                float smooth = body.getSmoothGroundY() - start.getY();
                if (body.isLastDriving() != driving || !Float.isFinite(root.y) || Math.abs(root.y - lastRootY) > .15f) {
                    finished.complete("模式异常或身体突跳 " + step + " " + root + " previousRootY=" + lastRootY);
                    return;
                }
                lastRootY = root.y;
                if (!body.isSupported()) {
                    if (!driving || !predicted || landed || root.z < spawn.z + 4.5f || step >= 550
                            || Float.isFinite(smooth) || Float.isFinite(body.getLastMinRootY())
                            || body.getTractionLegCount() != 0 || body.getLastStepForce().lengthSquared() != 0f) {
                        finished.complete("意外离地或腾空时仍有地面作用 " + step + " " + root + " " + body.getGroundProbeTrace());
                        return;
                    }
                    airborne = true;
                    confirmed |= body.isAirConfirmed();
                    return;
                }
                boolean touchingDown = airborne && !landed;
                if (touchingDown) landed = confirmed && body.getLandingSpeed() > 1f && Math.abs(ground) < .01f;
                if (!Float.isFinite(body.getLastMinRootY()) || !Float.isFinite(smooth)
                        || driving && body.getTractionLegCount() != 2
                        || (touchingDown ? !landed : Math.abs(smooth - lastSmoothY) > .12f)) {
                    finished.complete("承重、动力轮腿或落地异常 " + step + " " + root + " " + body.getGroundProbeTrace());
                    return;
                }
                if (body.getRequiredDropExtension() > body.getDropSuspensionTravel()) {
                    predicted = true;
                    if (smooth < .49f || body.getLastStepForce().lengthSquared() != 0f) {
                        finished.complete("驶出上沿前不应预降或获得下坡助力 " + step + " " + root);
                        return;
                    }
                }
                lastSmoothY = smooth;
                if (body.isSteppedUpThisStep()) rises++;
                if (driving && root.z < spawn.z + 3f && body.getLastStepForce().y > 0f
                        && body.getLinearVelocity(null).y > 1f) lifted = true;
                if (ground > 0.49f && smooth > 0.1f && smooth < 0.4f) {
                    if (root.z < spawn.z + 3f) up = true;
                    else down = true;
                }
                if ((root.z > spawn.z + 6f && (!driving || landed)) || step >= 550) {
                    core.writeConditionSnapshot(idle);
                    boolean crossed = root.z > spawn.z + 6f && Math.abs(ground) < 0.01f
                            && Math.abs(smooth) < 0.01f && up && (driving ? lifted && landed : down) && rises == 1;
                    finished.complete(crossed ? "" : "未连续走完半砖 " + root
                            + " rises=" + rises + " up=" + up + " lifted=" + lifted + " down=" + down + " landed=" + landed);
                }
            }
        }
        // 让铺路的方块更新先经过一次完整物理交接，避免异步重建与首次激活落在同一轮。
        // 尚未加载的区块由正常入场流程建造，已有的区块等当前重建结束。
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(start.below());
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待半砖路面更新");
                })
                .thenExecute(() -> {
                    host.setPos(spawn.x, start.getY(), spawn.z);
                    ArmsCore.bindHostOf(host, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, spawn);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待素体入场"))
                .thenExecute(new Trace()::schedule)
                .thenWaitUntil(() -> helper.assertTrue(finished.isDone(), "等待上下半砖"))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(finished.join().isEmpty(), finished.join());
                    } finally {
                        ArmsCore.bindHostOf(host, null);
                        MechaCoreRegistry.removeServer(core);
                        saved.forEach(level::setBlockAndUpdate);
                    }
                }).thenSucceed();
    }
}
