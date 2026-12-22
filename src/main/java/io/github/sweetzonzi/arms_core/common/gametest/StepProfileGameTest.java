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
import net.minecraft.world.level.block.SnowLayerBlock;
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
        run(helper, false, false);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void driveAcrossSlabs(GameTestHelper helper) {
        run(helper, true, false);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void standAcrossSnow(GameTestHelper helper) {
        run(helper, false, true);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void wheelsAcrossSnow(GameTestHelper helper) {
        run(helper, true, true);
    }

    /** 步行跨上半砖后停在棱边过渡区内，双脚均已上踏面时应自动起身站直而非双腿屈膝。 */
    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void standAtSlabEdgeStraightensLegs(GameTestHelper helper) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.parse("arms_core:regular_wheel"), new Transform());
        var start = new BlockPos(101, 180, 67);
        var saved = new HashMap<BlockPos, BlockState>();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 5; z++) {
                var floor = start.offset(x, -1, z);
                saved.put(floor, level.getBlockState(floor));
                level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
                if (z >= 2) {
                    saved.put(floor.above(), level.getBlockState(floor.above()));
                    level.setBlockAndUpdate(floor.above(), Blocks.STONE_SLAB.defaultBlockState());
                }
            }
        }
        var host = helper.makeMockPlayer(GameType.CREATIVE);
        var spawn = new Vector3f(start.getX() + 0.5f,
                start.getY() + core.getControlAttr().height() / 2f,
                start.getZ() + 0.5f);
        var terrain = physics.getTerrainManager();
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();
        var finished = new CompletableFuture<String>();
        var walk = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).tryWalk(true).build();
        var idle = MechaConditionSnapshot.builder().build();
        class Trace {
            int step, phase, phaseStart = -1, lowStraight, highStraight;
            float lowGap, highGap, peakBend, peakError;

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
                if (step == 40) core.writeConditionSnapshot(walk);
                var body = core.getBody();
                float ground = body.getGroundY() - start.getY();
                float smooth = body.getSmoothGroundY() - start.getY();
                var feet = core.getMechaControl().getLocomotion().footSamples();
                // 阶段 0 → 1：刚进入半砖下沿预抬区停住（smooth > 0.04，双脚均在低踏面 0.0），应降骨盆不悬空。
                if (phase == 0 && step > 60 && ground > 0.49f && smooth > 0.04f && smooth < 0.20f) {
                    core.writeConditionSnapshot(idle);
                    phase = 1;
                    phaseStart = step;
                } else if (phase == 1) {
                    if (step >= phaseStart + 60 && feet.size() == 2 && body.getPlantedLegCount() == 2) {
                        float footGround = feet.getFirst().targetY() - feet.getFirst().radius() - start.getY();
                        boolean bothLow = feet.stream().allMatch(f -> Math.abs((f.targetY() - f.radius()) - start.getY()) < 0.01f);
                        if (bothLow && smooth > 0.03f) {
                            lowGap = smooth - footGround;
                            float bend = Math.max(Math.abs(feet.getFirst().targetY() - feet.getFirst().baseY()),
                                    Math.abs(feet.getLast().targetY() - feet.getLast().baseY()));
                            float err = Math.max(Math.abs(feet.getFirst().physicalY() - feet.getFirst().targetY()),
                                    Math.abs(feet.getLast().physicalY() - feet.getLast().targetY()));
                            peakBend = Math.max(peakBend, bend);
                            peakError = Math.max(peakError, err);
                            if (bend < 0.015f && err < 0.01f && Math.abs(body.getLegHeightOffset() + lowGap) < 0.015f) {
                                lowStraight++;
                            }
                        }
                    }
                    if (step >= phaseStart + 100) {
                        core.writeConditionSnapshot(walk);
                        phase = 2;
                    }
                // 阶段 2 → 3：继续走过棱边停在上沿过渡区（smooth ∈ (0.28, 0.43)，双脚均已上高踏面 0.5），应抬骨盆不屈膝。
                } else if (phase == 2 && ground > 0.49f && smooth > 0.28f && smooth < 0.43f) {
                    core.writeConditionSnapshot(idle);
                    phase = 3;
                    phaseStart = step;
                } else if (phase == 3) {
                    if (step >= phaseStart + 60 && feet.size() == 2 && body.getPlantedLegCount() == 2) {
                        boolean bothHigh = feet.stream().allMatch(f -> Math.abs((f.targetY() - f.radius()) - (start.getY() + 0.5f)) < 0.01f);
                        float gap = 0.5f - smooth;
                        if (bothHigh && gap > 0.03f) {
                            highGap = gap;
                            float bend = Math.max(Math.abs(feet.getFirst().targetY() - feet.getFirst().baseY()),
                                    Math.abs(feet.getLast().targetY() - feet.getLast().baseY()));
                            float err = Math.max(Math.abs(feet.getFirst().physicalY() - feet.getFirst().targetY()),
                                    Math.abs(feet.getLast().physicalY() - feet.getLast().targetY()));
                            peakBend = Math.max(peakBend, bend);
                            peakError = Math.max(peakError, err);
                            if (bend < 0.015f && err < 0.01f && Math.abs(body.getLegHeightOffset() - gap) < 0.015f) {
                                highStraight++;
                            }
                        }
                    }
                }
                if ((phase == 3 && step >= phaseStart + 120) || step >= 600) {
                    var report = "phase=" + phase + " ground=" + ground + " smooth=" + smooth
                            + " offset=" + body.getLegHeightOffset() + " planted=" + body.getPlantedLegCount()
                            + " lowStraight=" + lowStraight + " (gap=" + lowGap + ")"
                            + " highStraight=" + highStraight + " (gap=" + highGap + ")"
                            + " peakBend=" + peakBend + " peakError=" + peakError + " " + feet;
                    ARMS.LOGGER.info("[LegIK-Edge] {}", report);
                    finished.complete(lowStraight >= 25 && highStraight >= 40 ? "" : report);
                }
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(start.below());
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待半砖边沿路面更新");
                })
                .thenExecute(() -> {
                    host.setPos(spawn.x, start.getY(), spawn.z);
                    ArmsCore.bindHostOf(host, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, spawn);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待素体入场"))
                .thenExecute(new Trace()::schedule)
                .thenWaitUntil(() -> helper.assertTrue(finished.isDone(), "等待半砖边沿站定回正"))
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

    private static void run(GameTestHelper helper, boolean driving, boolean split) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var frame = ResourceLocation.parse(driving ? "arms_core:regular_wheel" : "arms_core:regular");
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame, new Transform());
        // 每条测试路都放在独立区块内，避开牵引测试所在的区块，免得一边还原地形时另一边仍在采样。
        var start = new BlockPos(driving ? 69 : 37, 180, split ? 100 : 67);
        var saved = new HashMap<BlockPos, BlockState>();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 9; z++) {
                var floor = start.offset(x, -1, z);
                saved.put(floor, level.getBlockState(floor));
                level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
                if (split && x >= 0) {
                    saved.put(floor.above(), level.getBlockState(floor.above()));
                    level.setBlockAndUpdate(floor.above(), Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2));
                } else if (!split && z >= 2 && z < 5) {
                    saved.put(floor.above(), level.getBlockState(floor.above()));
                    level.setBlockAndUpdate(floor.above(), Blocks.STONE_SLAB.defaultBlockState());
                }
            }
        }
        var host = helper.makeMockPlayer(GameType.CREATIVE);
        var spawn = new Vector3f(start.getX() + (split ? 0f : 0.5f),
                start.getY() + (split ? 0.125f : 0f) + core.getControlAttr().height() / 2f,
                start.getZ() + 0.5f);
        var terrain = physics.getTerrainManager();
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();
        var finished = new CompletableFuture<String>();
        var forward = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).build();
        var idle = MechaConditionSnapshot.builder().build();
        // 用例结束后不再排入任务，避免后续批次的每个物理步都要遍历未到期的空采样。
        class Trace {
            int step, rises, steady, both;
            float peakError, peakRootStep;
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

            void checkWeight() {
                var feet = core.getMechaControl().getLocomotion().footSamples();
                long full = feet.stream().filter(f -> f.weight() == 1f && f.jointWeight() == 1f).count();
                if (core.getBody().getPlantedLegCount() > full) {
                    finished.complete("未满权重的腿参与站高判定 " + feet);
                }
            }

            void sampleSnow() {
                var body = core.getBody();
                var feet = core.getMechaControl().getLocomotion().footSamples();
                if (feet.size() != 2) {
                    finished.complete("支撑腿绑定异常 " + feet);
                    return;
                }
                float a = feet.getFirst().targetY() - feet.getFirst().radius();
                float b = feet.getLast().targetY() - feet.getLast().radius();
                if (body.getPlantedLegCount() == 2) both++;
                float y = core.getRootSubPart().body.getPhysicsLocation(null).y;
                if (Float.isFinite(lastRootY)) peakRootStep = Math.max(peakRootStep, Math.abs(y - lastRootY));
                lastRootY = y;
                if (body.isSupported() && body.isLastDriving() == driving
                        && Math.abs(Math.abs(a - b) - 0.125f) < 0.005f) {
                    steady++;
                    for (var foot : feet) peakError = Math.max(peakError, Math.abs(foot.physicalY() - foot.targetY()));
                }
                if (step == 320) {
                    var report = "drive=" + driving + " steady=" + steady + " both=" + both
                            + " peakError=" + peakError + " peakRootStep=" + peakRootStep
                            + " offset=" + body.getLegHeightOffset() + " " + feet;
                    ARMS.LOGGER.info("[LegIK] {}", report);
                    boolean stance = driving ? Math.abs(body.getLegHeightOffset()) < 0.01f
                            : Math.abs(body.getLegHeightOffset() + 0.125f) < 0.01f;
                    finished.complete(steady >= 190 && both >= 190 && peakError < 0.01f
                            && peakRootStep < 0.01f && stance ? "" : report);
                }
            }

            void sample() {
                step++;
                if (driving && step == 15) core.getMechaControl().postEvent(MechaEvent.TOGGLE_DRIVE);
                if (step <= 45 || step >= 90 && step <= 115) checkWeight();
                if (split) {
                    if (step >= 120) sampleSnow();
                    return;
                }
                if (step == 89 && (core.getBody().getPlantedLegCount() != 2
                        || Math.abs(core.getBody().getLegHeightOffset()) > 0.01f)) {
                    finished.complete("平地站姿异常 " + core.getMechaControl().getLocomotion().footSamples());
                    return;
                }
                if (step == 90) core.writeConditionSnapshot(forward);
                if (step < 90) return;
                var body = core.getBody();
                if (!driving && step == 115 && body.getPlantedLegCount() != 0) {
                    finished.complete("步行后仍由静止站高控制");
                    return;
                }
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
                            || body.getPlantedLegCount() != 0 || body.getLegHeightOffset() != 0f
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
