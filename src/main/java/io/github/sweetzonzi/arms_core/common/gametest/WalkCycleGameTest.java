package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimGroups;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WalkCycleGameTest {
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void walkCyclesReadyBeforePhysicsEntry(GameTestHelper helper) {
        check(helper, "regular");
        check(helper, "regular_wheel");
        helper.succeed();
    }

    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 1000)
    public static void walkRateFollowsClipWithoutRestarting(GameTestHelper helper) {
        var level = helper.getLevel();
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), ResourceLocation.parse("arms_core:regular_wheel"),
                new Transform());
        var physics = SparkLevel.getPhysicsLevel(level);
        var result = new CompletableFuture<Void>();
        physics.submitImmediateTask(PPhase.ALL, () -> {
            try {
                var control = core.getMechaControl();
                var cycles = control.getLocomotion().walkCycles();
                var presenter = control.getPresentation();
                var vars = control.getLogicStateMachine().getVariables();
                var motion = core.getCorePart().getMechaMolangContext();
                float dt = 1f / physics.getTps();
                vars.set(MechaStateVariableKeys.LOCOMOTION_MODE, LocomotionMode.WALK);
                MechaStateActions.writePostureFlags(vars, Posture.STAND);
                MechaStateActions.writeGaitPreservingFlags(vars, Gait.JOG);
                float speed = cycles.get("run").naturalSpeed();
                motion.setWorldVelocity(0, 0, speed, 0);
                motion.setMotion(speed, 0);
                presenter.progress(dt);
                physics.submitDelayedTask(PPhase.PRE, 2, () -> {
                    try {
                        var layer = core.getCorePart().getAnimController().getLayers().get(MechaAnimGroups.LOCOMOTION);
                        var anim = layer.snapshotAnimations().getFirst();
                        for (int i = 0; i < physics.getTps() / 2; i++) layer.physicsTick(1f);
                        float before = anim.getTime();
                        motion.setMotion(speed * 0.75f, 0);
                        presenter.progress(dt);
                        layer.physicsTick(1f);
                        if (before <= 0 || anim.getSpeed() != 0.75f
                                || Math.abs(anim.getTime() - before - 0.75f * dt) > 1e-5f) {
                            throw new AssertionError("同档调速应从原相位按新倍率推进");
                        }
                        motion.setWorldVelocity(1, 0, 0, 0);
                        motion.setMotion(cycles.get("walk_left").naturalSpeed() * 0.5f, 0);
                        presenter.progress(dt);
                        if (presenter.getWalkRate() != 0.5f) throw new AssertionError("侧移应使用侧移原片的自然速度");
                        vars.set(MechaStateVariableKeys.LOCOMOTION_MODE, LocomotionMode.DRIVE);
                        presenter.progress(dt);
                        if (presenter.getWalkRate() != 1f) throw new AssertionError("行驶不继承步行倍率");
                        result.complete(null);
                    } catch (RuntimeException | Error error) {
                        result.completeExceptionally(error);
                    }
                    return null;
                });
            } catch (RuntimeException | Error error) {
                result.completeExceptionally(error);
            }
            return null;
        });
        var done = result.handle((ignored, error) -> core.disposeBody())
                .thenCompose(released -> released).thenApply(ignored -> result.join());
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待实际步行片段变速和卸载"))
                .thenExecute(done::join).thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void walkLocksStanceFootOnFlatGround(GameTestHelper helper) {
        runWalkLock(helper, "regular", 133);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void wheelWalkLocksStanceFootOnFlatGround(GameTestHelper helper) {
        runWalkLock(helper, "regular_wheel", 165);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void walkSwingsOverStairs(GameTestHelper helper) {
        runStairTraversal(helper, 197, true, false);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void sprintSwingsOverMultiStepStairs(GameTestHelper helper) {
        runStairTraversal(helper, 229, false, true);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void walkStopsOnStairsWithSettlingStep(GameTestHelper helper) {
        runStairStop(helper, 261);
    }

    private static void runStairTraversal(GameTestHelper helper, int startX, boolean slowWalk, boolean sprint) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular"), new Transform());
        var start = new BlockPos(startX, 180, 67);
        var saved = new HashMap<BlockPos, BlockState>();
        // 铺设 4 级上行半砖楼梯（+2.0 m）→ 平台 → 4 级下行半砖楼梯（回到 0.0 m），每级踏面深 1 格。
        int[] halfLevels = {0, 0, 1, 2, 3, 4, 4, 4, 3, 2, 1, 0, 0, 0};
        for (int x = -1; x <= 1; x++) {
            for (int i = 0; i < halfLevels.length; i++) {
                int z = i - 1;
                int h = halfLevels[i];
                int fullBlocks = h / 2;
                boolean topSlab = (h & 1) == 1;
                for (int y = -1; y <= 2; y++) {
                    var pos = start.offset(x, y, z);
                    saved.putIfAbsent(pos, level.getBlockState(pos));
                    BlockState state;
                    if (y < fullBlocks) state = Blocks.STONE.defaultBlockState();
                    else if (y == fullBlocks && topSlab) {
                        state = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                    } else state = Blocks.AIR.defaultBlockState();
                    level.setBlockAndUpdate(pos, state);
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
        var move = MechaConditionSnapshot.builder()
                .moveWorld(new WorldDirection(0, 1))
                .tryWalk(slowWalk)
                .trySprint(sprint)
                .build();
        var idle = MechaConditionSnapshot.builder().build();
        class Trace {
            int step, swingLiftSteps, descentSwingSteps, lockedSteps, slopeScaledSteps;
            float maxTargetLift, maxPhysicalLift, peakGroundY, peakPathScale = 1f, lastRootY = Float.NaN;
            boolean reachedTop;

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
                if (step == 50) core.writeConditionSnapshot(move);
                if (step < 50) return;
                var body = core.getBody();
                var root = core.getRootSubPart().body.getPhysicsLocation(null);
                if (!Float.isFinite(root.y) || (Float.isFinite(lastRootY) && Math.abs(root.y - lastRootY) > 0.15f)) {
                    finished.complete("楼梯行走身体突跳 step=" + step + " root=" + root + " prevY=" + lastRootY);
                    return;
                }
                lastRootY = root.y;
                if (!body.isSupported()) {
                    finished.complete("楼梯行走意外离地 step=" + step + " root=" + root);
                    return;
                }
                float ground = body.getGroundY() - start.getY();
                peakGroundY = Math.max(peakGroundY, ground);
                if (ground > 1.95f) reachedTop = true;
                float pathScale = body.getWalkPathScale();
                peakPathScale = Math.max(peakPathScale, pathScale);
                if (pathScale > 1.05f) slopeScaledSteps++;
                var feet = core.getMechaControl().getLocomotion().footSamples();
                if (step >= 90) {
                    if (body.getPlantedLegCount() != 0) {
                        finished.complete("楼梯步行不应向站高提交约束 step=" + step);
                        return;
                    }
                    for (var foot : feet) {
                        if (foot.locked() && foot.weight() == 1f) {
                            lockedSteps++;
                        } else if (!foot.locked() && foot.weight() > 0.5f
                                && Float.isFinite(foot.targetY()) && Float.isFinite(foot.baseY())) {
                            float targetLift = foot.targetY() - foot.baseY();
                            float physicalLift = foot.physicalY() - foot.baseY();
                            if (!reachedTop) {
                                if (targetLift > 0.05f) swingLiftSteps++;
                                maxTargetLift = Math.max(maxTargetLift, targetLift);
                                maxPhysicalLift = Math.max(maxPhysicalLift, physicalLift);
                            } else {
                                descentSwingSteps++;
                            }
                        }
                    }
                }
                if (root.z > spawn.z + 11.2f || step >= 1200) {
                    core.writeConditionSnapshot(idle);
                    var report = "mode=" + (sprint ? "sprint" : "walk")
                            + " steps=" + step + " z=" + (root.z - spawn.z)
                            + " peakGround=" + peakGroundY + " endGround=" + ground
                            + " peakPathScale=" + peakPathScale + " slopeScaledSteps=" + slopeScaledSteps
                            + " swingLiftSteps=" + swingLiftSteps + " descentSwingSteps=" + descentSwingSteps
                            + " lockedSteps=" + lockedSteps
                            + " maxTargetLift=" + maxTargetLift + " maxPhysicalLift=" + maxPhysicalLift;
                    ARMS.LOGGER.info("[WalkSwing] {}", report);
                    int minSwingLift = sprint ? 6 : 15;
                    int minDescent = sprint ? 4 : 10;
                    int minLocked = sprint ? 10 : 30;
                    boolean ok = reachedTop && root.z > spawn.z + 11.2f && Math.abs(ground) < 0.02f
                            && peakPathScale > 1.08f && slopeScaledSteps >= 20
                            && swingLiftSteps >= minSwingLift && descentSwingSteps >= minDescent
                            && lockedSteps >= minLocked
                            && maxTargetLift > 0.12f && maxPhysicalLift > 0.08f;
                    finished.complete(ok ? "" : report);
                }
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(start.below());
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待楼梯路面更新");
                })
                .thenExecute(() -> {
                    host.setPos(spawn.x, start.getY(), spawn.z);
                    ArmsCore.bindHostOf(host, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, spawn);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待素体入场"))
                .thenExecute(new Trace()::schedule)
                .thenWaitUntil(() -> helper.assertTrue(finished.isDone(), "等待上下楼梯行走完成"))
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

    private static void runStairStop(GameTestHelper helper, int startX) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular"), new Transform());
        var start = new BlockPos(startX, 180, 67);
        var saved = new HashMap<BlockPos, BlockState>();
        int[] halfLevels = {0, 0, 1, 2, 3, 4, 4, 4};
        for (int x = -1; x <= 1; x++) {
            for (int i = 0; i < halfLevels.length; i++) {
                int z = i - 1;
                int h = halfLevels[i];
                int fullBlocks = h / 2;
                boolean topSlab = (h & 1) == 1;
                for (int y = -1; y <= 2; y++) {
                    var pos = start.offset(x, y, z);
                    saved.putIfAbsent(pos, level.getBlockState(pos));
                    BlockState state;
                    if (y < fullBlocks) state = Blocks.STONE.defaultBlockState();
                    else if (y == fullBlocks && topSlab) {
                        state = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                    } else state = Blocks.AIR.defaultBlockState();
                    level.setBlockAndUpdate(pos, state);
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
            int step, stopStep = -1, steadyBothPlanted, settlingSwings, doubleFloating;
            float peakPhysicalYError, lastRootY = Float.NaN;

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
                if (step == 50) core.writeConditionSnapshot(walk);
                if (step < 50) return;
                var body = core.getBody();
                var root = core.getRootSubPart().body.getPhysicsLocation(null);
                if (!Float.isFinite(root.y) || (Float.isFinite(lastRootY) && Math.abs(root.y - lastRootY) > 0.15f)) {
                    finished.complete("楼梯停步身体突跳 step=" + step + " root=" + root + " prevY=" + lastRootY);
                    return;
                }
                lastRootY = root.y;
                if (!body.isSupported()) {
                    finished.complete("楼梯停步意外离地 step=" + step + " root=" + root);
                    return;
                }
                float ground = body.getGroundY() - start.getY();
                if (stopStep < 0 && ground >= 0.99f && root.z > spawn.z + 2.6f) {
                    core.writeConditionSnapshot(idle);
                    stopStep = step;
                }
                if (stopStep >= 0) {
                    var feet = core.getMechaControl().getLocomotion().footSamples();
                    int sinceStop = step - stopStep;
                    if (sinceStop >= 15 && sinceStop <= 80) {
                        long lockedCount = feet.stream().filter(f -> f.locked() && f.weight() > 0.5f).count();
                        long swingCount = feet.stream().filter(f -> !f.locked() && f.weight() > 0.5f).count();
                        if (swingCount >= 1) settlingSwings++;
                        if (lockedCount == 0 && swingCount >= 2) doubleFloating++;
                    }
                    if (sinceStop >= 80 && body.getPlantedLegCount() == 2) {
                        steadyBothPlanted++;
                        for (var f : feet) {
                            if (Float.isFinite(f.targetY())) {
                                peakPhysicalYError = Math.max(peakPhysicalYError, Math.abs(f.physicalY() - f.targetY()));
                            }
                        }
                    }
                    if (sinceStop >= 140) {
                        var report = "stopStep=" + stopStep + " ground=" + ground
                                + " settlingSwings=" + settlingSwings
                                + " doubleFloating=" + doubleFloating
                                + " steadyBothPlanted=" + steadyBothPlanted
                                + " peakPhysY=" + peakPhysicalYError + " " + feet;
                        ARMS.LOGGER.info("[StairStop] {}", report);
                        boolean ok = doubleFloating == 0 && steadyBothPlanted >= 40 && peakPhysicalYError < 0.025f;
                        finished.complete(ok ? "" : report);
                    }
                } else if (step >= 600) {
                    finished.complete("未在规定步数内走到楼梯中段 z=" + (root.z - spawn.z) + " ground=" + ground);
                }
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(start.below());
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待楼梯路面更新");
                })
                .thenExecute(() -> {
                    host.setPos(spawn.x, start.getY(), spawn.z);
                    ArmsCore.bindHostOf(host, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, spawn);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待素体入场"))
                .thenExecute(new Trace()::schedule)
                .thenWaitUntil(() -> helper.assertTrue(finished.isDone(), "等待楼梯中途停步收步完成"))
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

    private static void runWalkLock(GameTestHelper helper, String frame, int startX) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frame), new Transform());
        var start = new BlockPos(startX, 180, 67);
        var saved = new HashMap<BlockPos, BlockState>();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 12; z++) {
                var floor = start.offset(x, -1, z);
                saved.put(floor, level.getBlockState(floor));
                level.setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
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
            int step;
            final int[] lockSteps = new int[2];
            final int[] swingSteps = new int[2];
            final int[] lockedWindows = new int[2];
            final int[] currentRun = new int[2];
            float peakSolvedYError, peakPhysicalYError, peakFootSpanZ;
            final float[] minZ = new float[2];
            final float[] maxZ = new float[2];
            int stopPlanted;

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
                if (step == 60) core.writeConditionSnapshot(walk);
                if (step == 420) core.writeConditionSnapshot(idle);
                var body = core.getBody();
                var feet = core.getMechaControl().getLocomotion().footSamples();
                if (feet.size() != 2) {
                    finished.complete(frame + " 支撑腿绑定异常 " + feet);
                    return;
                }
                if (step >= 100 && step < 420) {
                    if (!body.isSupported()) {
                        finished.complete(frame + " 平地慢走意外离地 step=" + step);
                        return;
                    }
                    if (body.getPlantedLegCount() != 0) {
                        finished.complete(frame + " 平地步行阶段不应提交站高约束 step=" + step);
                        return;
                    }
                    for (int i = 0; i < 2; i++) {
                        var foot = feet.get(i);
                        if (foot.locked() && foot.weight() == 1f) {
                            lockSteps[i]++;
                            currentRun[i]++;
                            peakSolvedYError = Math.max(peakSolvedYError, Math.abs(foot.solvedY() - foot.targetY()));
                            peakPhysicalYError = Math.max(peakPhysicalYError, Math.abs(foot.physicalY() - foot.targetY()));
                            float z = foot.physicalZ();
                            if (currentRun[i] == 1) {
                                minZ[i] = maxZ[i] = z;
                            } else {
                                minZ[i] = Math.min(minZ[i], z);
                                maxZ[i] = Math.max(maxZ[i], z);
                            }
                        } else {
                            if (currentRun[i] >= 10) {
                                lockedWindows[i]++;
                                peakFootSpanZ = Math.max(peakFootSpanZ, maxZ[i] - minZ[i]);
                            }
                            currentRun[i] = 0;
                            if (foot.weight() == 0f) swingSteps[i]++;
                        }
                    }
                } else if (step >= 480 && body.getPlantedLegCount() == 2) {
                    stopPlanted++;
                }
                if (step == 540) {
                    for (int i = 0; i < 2; i++) {
                        if (currentRun[i] >= 10) {
                            lockedWindows[i]++;
                            peakFootSpanZ = Math.max(peakFootSpanZ, maxZ[i] - minZ[i]);
                        }
                    }
                    var report = "frame=" + frame + " locks=" + lockSteps[0] + "/" + lockSteps[1]
                            + " swings=" + swingSteps[0] + "/" + swingSteps[1]
                            + " windows=" + lockedWindows[0] + "/" + lockedWindows[1]
                            + " peakSolvedY=" + peakSolvedYError
                            + " peakPhysY=" + peakPhysicalYError
                            + " peakFootSpanZ=" + peakFootSpanZ
                            + " stopPlanted=" + stopPlanted
                            + " z=" + core.getRootSubPart().body.getPhysicsLocation(null).z;
                    ARMS.LOGGER.info("[WalkIK] {}", report);
                    boolean ok = lockedWindows[0] >= 2 && lockedWindows[1] >= 2
                            && swingSteps[0] >= 20 && swingSteps[1] >= 20
                            && peakSolvedYError < 0.015f
                            && peakPhysicalYError < 0.025f
                            && peakFootSpanZ < 0.03f
                            && stopPlanted >= 20;
                    finished.complete(ok ? "" : report);
                }
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(start.below());
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待平地路面更新");
                })
                .thenExecute(() -> {
                    host.setPos(spawn.x, start.getY(), spawn.z);
                    ArmsCore.bindHostOf(host, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, spawn);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待素体入场"))
                .thenExecute(new Trace()::schedule)
                .thenWaitUntil(() -> helper.assertTrue(finished.isDone(), "等待平地行走锁脚完成"))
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

    private static void check(GameTestHelper helper, String frame) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frame);
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        try {
            var assembly = core.getMechaControl().getLocomotion();
            var cycles = assembly.walkCycles();
            helper.assertTrue(cycles.keySet().equals(Set.of("walk", "run", "sprint", "walk_left", "walk_right", "walk_back",
                            "combat_walk", "combat_run", "combat_sprint")),
                    frame + " 未在装配期取得完整步态");
            for (var gait : List.of("walk", "run", "sprint")) {
                helper.assertTrue(cycles.get(gait).equals(cycles.get("combat_" + gait)),
                        frame + " 战斗步态改变了足底采样 " + gait);
            }
            float walkSpeed = cycles.get("walk").naturalSpeed();
            float runSpeed = cycles.get("run").naturalSpeed();
            float sprintSpeed = cycles.get("sprint").naturalSpeed();
            helper.assertTrue(walkSpeed > 0f && walkSpeed < runSpeed && runSpeed < sprintSpeed,
                    frame + " 自然速度应正且随步态单调递增：" + walkSpeed + "/" + runSpeed + "/" + sprintSpeed);
            cycles.forEach((name, cycle) -> {
                helper.assertTrue(cycle.playbackRate(0) == 0.35f && cycle.playbackRate(cycle.naturalSpeed()) == 1f
                        && cycle.playbackRate(3 * cycle.naturalSpeed()) == 2f, name + " 播放倍率或限幅异常");
                var feet = cycle.feet();
                helper.assertTrue(feet.size() == 2 && !feet.getFirst().hip().equals(feet.getLast().hip()),
                        name + " 缺少独立双脚");
                var left = feet.getFirst().samples();
                var right = feet.getLast().samples();
                helper.assertTrue(left.size() == right.size() && !left.isEmpty(), name + " 采样数量不一致");
                for (var foot : feet) {
                    var stance = foot.stance();
                    helper.assertTrue(stance.liftOffPhase() >= 0f && stance.liftOffPhase() < 1f
                                    && stance.fraction() > 0.25f && stance.fraction() < 0.7f
                                    && stance.naturalSpeed() > 0f, name + " 支撑段异常");
                }
            });
            var duplicate = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
            try {
                helper.assertTrue(duplicate.getMechaControl().getLocomotion().walkCycles() == cycles,
                        frame + " 同一素体重复分析");
            } finally {
                duplicate.disposeBody();
            }
            assembly.loadWalkCycles(null);
            helper.assertTrue(assembly.walkCycles().equals(cycles), frame + " 重载后采样不一致");
            helper.assertTrue(core.getPartMap().values().stream().noneMatch(p -> p.getAnimController().isPlayingAnim()),
                    frame + " 采样意外启动动画");
        } finally {
            core.disposeBody();
        }
    }
}
