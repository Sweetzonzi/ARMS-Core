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
import net.minecraft.world.level.block.state.BlockState;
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
