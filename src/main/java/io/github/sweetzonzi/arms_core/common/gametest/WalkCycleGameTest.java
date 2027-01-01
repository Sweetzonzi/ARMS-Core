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
import net.minecraft.world.phys.Vec3;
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

    /**
     * 服务端主线程在机体入场前检验每条腿的相位、受控关节和声源绑定。
     * @param helper 机体装配测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void m18FootAndWheelShareOneWalkPhasePerLeg(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(),
                ResourceLocation.parse("arms_core:m18_exosuit"), new Transform());
        try {
            var assembly = core.getMechaControl().getLocomotion();
            var hips = assembly.walkHips();
            var feet = assembly.footSamples();
            var walk = assembly.walkCycles().get("walk");
            var legs = core.getTopology().nodes().stream().filter(p -> p.subParts.containsKey("foot")).toList();
            helper.assertTrue(legs.size() == 2 && hips.size() == 2 && !hips.getFirst().equals(hips.getLast())
                            && feet.size() == 2 && feet.stream().allMatch(f -> f.radius() == 0f),
                    "每条 M18 腿应只绑定一个脚掌盒，独立轮子不占步行相位 " + hips);
            helper.assertTrue(walk != null && walk.feet().size() == 2 && walk.naturalSpeed() > 0f,
                    "M18 需要沿髋、膝、踝采样两条有效步行轨迹");
            var root = core.getRootSubPart();
            var tree = core.getTopology().joints().rootedAt(root);
            for (int i = 0; i < legs.size(); i++) {
                var leg = legs.get(i);
                var foot = tree.uniquePath(leg.subParts.get("foot"));
                var wheel = tree.uniquePath(leg.subParts.get("wheel"));
                helper.assertTrue(foot.size() == 3 && wheel.size() == 3
                                && foot.getLast().parent == wheel.getLast().parent,
                        "M18 脚掌和轮子应分别连接到同一小腿");
                String hip = foot.getFirst().incoming.drive().attr.locatorName;
                String ankle = foot.getLast().incoming.drive().attr.locatorName;
                var hipBone = root.part.modelController.getModel().getOrigin().getLocators().get(hip).getBone();
                var ankleBone = leg.modelController.getModel().getOrigin().getLocators().get(ankle).getBone();
                var sampled = walk.feet().get(i);
                var source = assembly.walkSoundSource(i);
                helper.assertTrue(source != null && source.sole() == leg.subParts.get("foot")
                                && source.sounds().step().isPresent() && source.sounds().land().isPresent()
                                && source.sounds().heavyLand().isPresent(),
                        "步行相位和三类足音必须指向同一条腿的脚掌 " + hip);
                helper.assertTrue(hip.equals(hips.get(i)) && hip.equals(feet.get(i).name())
                                && hip.equals(sampled.hip()) && !sampled.samples().isEmpty()
                                && assembly.walkTrackGroups(root.part.uuid).getOrDefault(hipBone.getName(), -1) == i
                                && assembly.walkTrackGroups(leg.uuid).getOrDefault(ankleBone.getName(), -1) == i,
                        "安装序、相位表、髋踝轨道和原片脚掌轨迹应一一对应 " + hip);
            }
            helper.assertTrue(assembly.gaitMask(LocomotionMode.WALK) == (Gait.CREEP.bit() | Gait.JOG.bit())
                            && assembly.gaitMask(LocomotionMode.DRIVE) == Gait.ALL_GEARS,
                    "M18 步行提供慢走和常速，轮驱提供三档");
            for (var leg : legs) leg.subParts.get("foot").setDestroyed();
            helper.assertTrue(assembly.refresh() == LocomotionMode.DRIVE.bit() && assembly.walkingLegs().isEmpty()
                            && assembly.gaitMask(LocomotionMode.WALK) == 0
                            && assembly.gaitMask(LocomotionMode.DRIVE) == Gait.ALL_GEARS,
                    "双脚损坏应单独撤销步行动力，轮子仍可驱动");
        } finally {
            core.disposeBody();
        }
        helper.succeed();
    }

    /**
     * 服务端主线程用客户端恢复入口重建未入场的镜像，检查外部关节、轨道和脚掌声源。
     * @param helper 机体装配测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void m18MirrorBindsBothFeetWithoutAddingConstraints(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(),
                ResourceLocation.parse("arms_core:m18_exosuit"), new Transform());
        ArmsCore mirror = null;
        try {
            mirror = ArmsCore.newClientInstance(helper.getLevel(), core.saveBody());
            var server = core.getMechaControl().getLocomotion();
            var client = mirror.getMechaControl().getLocomotion();
            helper.assertTrue(!server.walkHips().isEmpty() && client.walkHips().equals(server.walkHips()),
                    "镜像的髋部安装序必须与服务端一致");
            for (var link : mirror.getBodyLinks()) {
                var joint = link.advanced().joint;
                helper.assertTrue(joint != null && joint == link.simple().joint && joint.getPhysicsSpace() == null,
                        "镜像的外部关节必须成对创建且不参与物理求解");
            }
            for (int i = 0; i < server.walkHips().size(); i++) {
                var expected = server.walkSoundSource(i);
                var actual = client.walkSoundSource(i);
                helper.assertTrue(expected != null && actual != null && actual.sole() != expected.sole()
                                && actual.sole().part.uuid.equals(expected.sole().part.uuid)
                                && actual.sole().name.equals(expected.sole().name)
                                && actual.sounds().step().isPresent() && actual.sounds().land().isPresent()
                                && actual.sounds().heavyLand().isPresent(),
                        "两端同一足端索引必须解析到各自的脚掌和三类声音");
            }
        } finally {
            if (mirror != null) mirror.disposeBody();
            core.disposeBody();
        }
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
                        // 没有驱动预测时按原片自然速度同时分配步频、步幅，各承担速度比的平方根。
                        float expectedRate = (float) Math.sqrt(0.75);
                        if (before <= 0 || Math.abs(anim.getSpeed() - expectedRate) > 1e-5f
                                || Math.abs(anim.getTime() - before - expectedRate * dt) > 1e-5f) {
                            throw new AssertionError("同档调速应从原相位按新倍率推进 before=" + before
                                    + " after=" + anim.getTime() + " rate=" + anim.getSpeed());
                        }
                        motion.setWorldVelocity(1, 0, 0, 0);
                        motion.setMotion(cycles.get("walk_left").naturalSpeed() * 0.5f, 0);
                        presenter.progress(dt);
                        if (Math.abs(presenter.getWalkRate() - Math.sqrt(0.5)) > 1e-5) throw new AssertionError("侧移应使用侧移原片的自然速度");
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

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void walkCurvesSmoothlyWhileTurning(GameTestHelper helper) {
        runCurvedWalk(helper, "regular", 293);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void inPlaceTurnStepsCleanlyOnFlatGround(GameTestHelper helper) {
        runInPlaceTurn(helper, "regular", 325, false, 90f);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void inPlaceTurnStepsCleanlyOnStairs(GameTestHelper helper) {
        runInPlaceTurn(helper, "regular", 357, true, 60f);
    }

    @GameTest(template = "empty_platform", batch = "armsSteps", timeoutTicks = 18000)
    public static void lateralStartWhileTurningStepsSidewaysWithActiveIk(GameTestHelper helper) {
        runLateralStart(helper, "regular", 389);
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
                        } else if (!foot.grounded() && foot.weight() > 0.5f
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
                        long swingCount = feet.stream().filter(f -> !f.grounded() && f.weight() > 0.5f).count();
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
            int peakStep;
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
                            float error = Math.abs(foot.physicalY() - foot.targetY());
                            if (error > peakPhysicalYError) {
                                peakPhysicalYError = error;
                                peakStep = step;
                            }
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
                            // 规划摆动全程保留 IK。按实际鞋底参考点或轮底离地判断摆腿。
                            if (!foot.grounded() && foot.physicalY() - foot.radius() > start.getY() + 0.02f) swingSteps[i]++;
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
                            + " peakStep=" + peakStep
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

    private static void runCurvedWalk(GameTestHelper helper, String frame, int startX) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frame), new Transform());
        var start = new BlockPos(startX, 180, 67);
        var saved = new HashMap<BlockPos, BlockState>();
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 8; z++) {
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
        var idle = MechaConditionSnapshot.builder().build();
        float dt = 1f / physics.getTps();
        float turnRate = -1.2f; // rad/s (~-69°/s 左转急弯)，检验外侧右腿绕过承重左腿不穿插
        class Trace {
            int step;
            final int[] lockSteps = new int[2];
            final int[] curvedSwingSteps = new int[2];
            final int[] lockedWindows = new int[2];
            final int[] currentRun = new int[2];
            float peakSolvedYError, peakPhysicalYError, peakFootSpanXZ, settledFootSpanXZ, solvedFootSpanXZ;
            float minInterFootXZ = Float.POSITIVE_INFINITY;
            float minSwingSideLat = Float.POSITIVE_INFINITY;
            final float[] footSide = new float[2];
            final float[] minX = new float[2];
            final float[] maxX = new float[2];
            final float[] minZ = new float[2];
            final float[] maxZ = new float[2];
            final float[] settledMinX = new float[2];
            final float[] settledMaxX = new float[2];
            final float[] settledMinZ = new float[2];
            final float[] settledMaxZ = new float[2];
            final float[] solvedMinX = new float[2];
            final float[] solvedMaxX = new float[2];
            final float[] solvedMinZ = new float[2];
            final float[] solvedMaxZ = new float[2];
            float lastYaw = Float.NaN;
            float totalYawTurn;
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
                if (step >= 60 && step < 420) {
                    float angle = (step - 60) * dt * turnRate;
                    var dir = new WorldDirection((float) -Math.sin(angle), (float) Math.cos(angle));
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder()
                            .moveWorld(dir)
                            .tryWalk(true)
                            .build());
                } else if (step == 420) {
                    core.writeConditionSnapshot(idle);
                }
                var body = core.getBody();
                var feet = core.getMechaControl().getLocomotion().footSamples();
                if (feet.size() != 2) {
                    finished.complete(frame + " 弯道行走腿部绑定异常 " + feet);
                    return;
                }
                if (step == 55) {
                    var rootPos = core.getRootSubPart().body.getPhysicsLocation(null);
                    float yaw0 = body.getCurrentYaw();
                    float sin0 = (float) Math.sin(yaw0), cos0 = (float) Math.cos(yaw0);
                    for (int i = 0; i < 2; i++) {
                        float wx = feet.get(i).physicalX() - rootPos.x;
                        float wz = feet.get(i).physicalZ() - rootPos.z;
                        float bx = -cos0 * wx - sin0 * wz;
                        footSide[i] = Math.signum(bx);
                    }
                }
                if (step >= 100 && step < 420) {
                    if (!body.isSupported()) {
                        finished.complete(frame + " 弯道慢走意外离地 step=" + step);
                        return;
                    }
                    if (body.getPlantedLegCount() != 0) {
                        finished.complete(frame + " 弯道步行阶段不应提交站高约束 step=" + step);
                        return;
                    }
                    float yaw = body.getCurrentYaw();
                    if (Float.isFinite(lastYaw)) {
                        float delta = yaw - lastYaw;
                        while (delta > Math.PI) delta -= (float) (2.0 * Math.PI);
                        while (delta < -Math.PI) delta += (float) (2.0 * Math.PI);
                        totalYawTurn += Math.abs(delta);
                    }
                    lastYaw = yaw;
                    var rootPos = core.getRootSubPart().body.getPhysicsLocation(null);
                    float sinY = (float) Math.sin(yaw), cosY = (float) Math.cos(yaw);
                    var f0 = feet.get(0);
                    var f1 = feet.get(1);
                    if (Float.isFinite(f0.solvedX()) && Float.isFinite(f1.solvedX())) {
                        float interDist = (float) Math.hypot(f0.solvedX() - f1.solvedX(), f0.solvedZ() - f1.solvedZ());
                        minInterFootXZ = Math.min(minInterFootXZ, interDist);
                    }
                    for (int i = 0; i < 2; i++) {
                        var foot = feet.get(i);
                        if (foot.locked() && foot.weight() == 1f) {
                            lockSteps[i]++;
                            currentRun[i]++;
                            peakSolvedYError = Math.max(peakSolvedYError, Math.abs(foot.solvedY() - foot.targetY()));
                            peakPhysicalYError = Math.max(peakPhysicalYError, Math.abs(foot.physicalY() - foot.targetY()));
                            float x = foot.physicalX();
                            float z = foot.physicalZ();
                            float sx = foot.solvedX();
                            float sz = foot.solvedZ();
                            if (currentRun[i] == 1) {
                                minX[i] = maxX[i] = x;
                                minZ[i] = maxZ[i] = z;
                                solvedMinX[i] = solvedMaxX[i] = sx;
                                solvedMinZ[i] = solvedMaxZ[i] = sz;
                            } else {
                                minX[i] = Math.min(minX[i], x);
                                maxX[i] = Math.max(maxX[i], x);
                                minZ[i] = Math.min(minZ[i], z);
                                maxZ[i] = Math.max(maxZ[i], z);
                                solvedMinX[i] = Math.min(solvedMinX[i], sx);
                                solvedMaxX[i] = Math.max(solvedMaxX[i], sx);
                                solvedMinZ[i] = Math.min(solvedMinZ[i], sz);
                                solvedMaxZ[i] = Math.max(solvedMaxZ[i], sz);
                            }
                            if (currentRun[i] == 5) {
                                settledMinX[i] = settledMaxX[i] = x;
                                settledMinZ[i] = settledMaxZ[i] = z;
                            } else if (currentRun[i] > 5) {
                                settledMinX[i] = Math.min(settledMinX[i], x);
                                settledMaxX[i] = Math.max(settledMaxX[i], x);
                                settledMinZ[i] = Math.min(settledMinZ[i], z);
                                settledMaxZ[i] = Math.max(settledMaxZ[i], z);
                            }
                        } else {
                            if (currentRun[i] >= 10) {
                                lockedWindows[i]++;
                                peakFootSpanXZ = Math.max(peakFootSpanXZ,
                                        (float) Math.hypot(maxX[i] - minX[i], maxZ[i] - minZ[i]));
                                settledFootSpanXZ = Math.max(settledFootSpanXZ,
                                        (float) Math.hypot(settledMaxX[i] - settledMinX[i],
                                                settledMaxZ[i] - settledMinZ[i]));
                                solvedFootSpanXZ = Math.max(solvedFootSpanXZ,
                                        (float) Math.hypot(solvedMaxX[i] - solvedMinX[i],
                                                solvedMaxZ[i] - solvedMinZ[i]));
                            }
                            currentRun[i] = 0;
                            if (foot.weight() > 0.5f) {
                                curvedSwingSteps[i]++;
                                if (Float.isFinite(foot.solvedX()) && footSide[i] != 0f) {
                                    float swx = foot.solvedX() - rootPos.x;
                                    float swz = foot.solvedZ() - rootPos.z;
                                    float sbx = -cosY * swx - sinY * swz;
                                    minSwingSideLat = Math.min(minSwingSideLat, sbx * footSide[i]);
                                }
                            }
                        }
                    }
                } else if (step >= 480 && body.getPlantedLegCount() == 2) {
                    stopPlanted++;
                }
                if (step == 540) {
                    for (int i = 0; i < 2; i++) {
                        if (currentRun[i] >= 10) {
                            lockedWindows[i]++;
                            peakFootSpanXZ = Math.max(peakFootSpanXZ,
                                    (float) Math.hypot(maxX[i] - minX[i], maxZ[i] - minZ[i]));
                            settledFootSpanXZ = Math.max(settledFootSpanXZ,
                                    (float) Math.hypot(settledMaxX[i] - settledMinX[i],
                                            settledMaxZ[i] - settledMinZ[i]));
                            solvedFootSpanXZ = Math.max(solvedFootSpanXZ,
                                    (float) Math.hypot(solvedMaxX[i] - solvedMinX[i],
                                            solvedMaxZ[i] - solvedMinZ[i]));
                        }
                    }
                    var report = "frame=" + frame + " yawTurn=" + String.format("%.2f", totalYawTurn)
                            + " locks=" + lockSteps[0] + "/" + lockSteps[1]
                            + " curvedSwings=" + curvedSwingSteps[0] + "/" + curvedSwingSteps[1]
                            + " windows=" + lockedWindows[0] + "/" + lockedWindows[1]
                            + " peakSolvedY=" + peakSolvedYError
                            + " peakPhysY=" + peakPhysicalYError
                            + " solvedFootSpanXZ=" + solvedFootSpanXZ
                            + " peakFootSpanXZ=" + peakFootSpanXZ
                            + " settledFootSpanXZ=" + settledFootSpanXZ
                            + " minInterFootXZ=" + minInterFootXZ
                            + " minSwingSideLat=" + minSwingSideLat
                            + " stopPlanted=" + stopPlanted;
                    ARMS.LOGGER.info("[WalkCurve] {}", report);
                    boolean ok = totalYawTurn > 3.2f
                            && lockedWindows[0] >= 2 && lockedWindows[1] >= 2
                            && curvedSwingSteps[0] >= 15 && curvedSwingSteps[1] >= 15
                            && peakSolvedYError < 0.02f
                            && peakPhysicalYError < 0.03f
                            && solvedFootSpanXZ < 0.03f
                            && peakFootSpanXZ < 0.12f
                            && minInterFootXZ > 0.12f
                            && minSwingSideLat > 0.03f
                            && stopPlanted >= 20;
                    finished.complete(ok ? "" : report);
                }
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(start.below());
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待弯道平台路面更新");
                })
                .thenExecute(() -> {
                    host.setPos(spawn.x, start.getY(), spawn.z);
                    ArmsCore.bindHostOf(host, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, spawn);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待素体入场"))
                .thenExecute(new Trace()::schedule)
                .thenWaitUntil(() -> helper.assertTrue(finished.isDone(), "等待弯道行走完成"))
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

    private static void runInPlaceTurn(GameTestHelper helper, String frame, int startX,
                                       boolean onStairs, float turnRateDegPerSec) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frame), new Transform());
        var start = new BlockPos(startX, 180, 67);
        var saved = new HashMap<BlockPos, BlockState>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                for (int y = -1; y <= 1; y++) {
                    var pos = start.offset(x, y, z);
                    saved.putIfAbsent(pos, level.getBlockState(pos));
                    BlockState state;
                    if (y == -1) state = Blocks.STONE.defaultBlockState();
                    else if (onStairs && y == 0 && z >= 0) {
                        state = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                    } else state = Blocks.AIR.defaultBlockState();
                    level.setBlockAndUpdate(pos, state);
                }
            }
        }
        var host = helper.makeMockPlayer(GameType.CREATIVE);
        // 阶梯测试把素体放在半砖台阶分界线上（z = start.z），180° 原地转身会跨过 0.5 m 立面。
        float spawnY = start.getY() + (onStairs ? 0.5f : 0f) + core.getControlAttr().height() / 2f;
        float spawnZ = onStairs ? start.getZ() + 0.02f : start.getZ() + 0.5f;
        var spawn = new Vector3f(start.getX() + 0.5f, spawnY, spawnZ);
        var terrain = physics.getTerrainManager();
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();
        var finished = new CompletableFuture<String>();
        float dt = 1f / physics.getTps();
        float turnRateRad = (float) Math.toRadians(turnRateDegPerSec);
        int turnSteps = (int) Math.ceil(Math.PI / turnRateRad / dt);
        int endTurnStep = 60 + turnSteps;
        int finishStep = endTurnStep + 120;
        class Trace {
            int step;
            final int[] swingSteps = new int[2];
            final int[] plantedSteps = new int[2];
            final int[] currentRun = new int[2];
            final float[] solvedMinX = new float[2];
            final float[] solvedMaxX = new float[2];
            final float[] solvedMinZ = new float[2];
            final float[] solvedMaxZ = new float[2];
            float solvedFootSpanXZ;
            float minInterFootXZ = Float.POSITIVE_INFINITY;
            float standRootY = Float.NaN;
            float minTurnRootY = Float.POSITIVE_INFINITY;
            float lastYaw = Float.NaN;
            float totalYawTurn;
            int bothAirSteps;
            int settledPlanted;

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
                if (step >= 60 && step < endTurnStep) {
                    float angle = (step - 60) * dt * turnRateRad;
                    var facing = new WorldDirection((float) -Math.sin(angle), (float) Math.cos(angle));
                    var look = new Vec3(-Math.sin(angle), 0.0, Math.cos(angle));
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder()
                            .facingWorld(facing)
                            .lookWorld(look)
                            .aiming(true)
                            .build());
                } else if (step == endTurnStep) {
                    var facing = new WorldDirection((float) -Math.sin(Math.PI), (float) Math.cos(Math.PI));
                    var look = new Vec3(-Math.sin(Math.PI), 0.0, Math.cos(Math.PI));
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder()
                            .facingWorld(facing)
                            .lookWorld(look)
                            .aiming(true)
                            .build());
                }
                var body = core.getBody();
                var feet = core.getMechaControl().getLocomotion().footSamples();
                if (feet.size() != 2) {
                    finished.complete(frame + " 原地转身腿部绑定异常 " + feet);
                    return;
                }
                if (step == 55) {
                    standRootY = core.getRootSubPart().body.getPhysicsLocation(null).y;
                }
                if (step >= 65 && step < endTurnStep) {
                    if (!body.isSupported()) {
                        finished.complete(frame + " 原地转身意外离地 onStairs=" + onStairs + " step=" + step);
                        return;
                    }
                    minTurnRootY = Math.min(minTurnRootY, core.getRootSubPart().body.getPhysicsLocation(null).y);
                    float yaw = body.getCurrentYaw();
                    if (Float.isFinite(lastYaw)) {
                        float delta = yaw - lastYaw;
                        while (delta > Math.PI) delta -= (float) (2.0 * Math.PI);
                        while (delta < -Math.PI) delta += (float) (2.0 * Math.PI);
                        totalYawTurn += Math.abs(delta);
                    }
                    lastYaw = yaw;
                    var f0 = feet.get(0);
                    var f1 = feet.get(1);
                    if (!f0.grounded() && !f1.grounded()) bothAirSteps++;
                    if (Float.isFinite(f0.solvedX()) && Float.isFinite(f1.solvedX())) {
                        float inter = (float) Math.hypot(f0.solvedX() - f1.solvedX(), f0.solvedZ() - f1.solvedZ());
                        minInterFootXZ = Math.min(minInterFootXZ, inter);
                    }
                    for (int i = 0; i < 2; i++) {
                        var foot = feet.get(i);
                        if (foot.locked() && foot.weight() == 1f) {
                            plantedSteps[i]++;
                            currentRun[i]++;
                            float sx = foot.solvedX();
                            float sz = foot.solvedZ();
                            if (currentRun[i] == 1) {
                                solvedMinX[i] = solvedMaxX[i] = sx;
                                solvedMinZ[i] = solvedMaxZ[i] = sz;
                            } else {
                                solvedMinX[i] = Math.min(solvedMinX[i], sx);
                                solvedMaxX[i] = Math.max(solvedMaxX[i], sx);
                                solvedMinZ[i] = Math.min(solvedMinZ[i], sz);
                                solvedMaxZ[i] = Math.max(solvedMaxZ[i], sz);
                            }
                        } else {
                            if (currentRun[i] >= 5) {
                                solvedFootSpanXZ = Math.max(solvedFootSpanXZ,
                                        (float) Math.hypot(solvedMaxX[i] - solvedMinX[i],
                                                solvedMaxZ[i] - solvedMinZ[i]));
                            }
                            currentRun[i] = 0;
                            if (foot.weight() > 0.5f) swingSteps[i]++;
                        }
                    }
                } else if (step >= endTurnStep + 60 && body.getPlantedLegCount() == 2) {
                    settledPlanted++;
                }
                if (step == finishStep) {
                    for (int i = 0; i < 2; i++) {
                        if (currentRun[i] >= 5) {
                            solvedFootSpanXZ = Math.max(solvedFootSpanXZ,
                                    (float) Math.hypot(solvedMaxX[i] - solvedMinX[i],
                                            solvedMaxZ[i] - solvedMinZ[i]));
                        }
                    }
                    float rootDrop = Float.isFinite(standRootY) ? standRootY - minTurnRootY : Float.NaN;
                    var report = "frame=" + frame + " onStairs=" + onStairs
                            + " rateDeg=" + turnRateDegPerSec
                            + " yawTurn=" + String.format("%.2f", totalYawTurn)
                            + " planted=" + plantedSteps[0] + "/" + plantedSteps[1]
                            + " swings=" + swingSteps[0] + "/" + swingSteps[1]
                            + " bothAir=" + bothAirSteps
                            + " solvedFootSpanXZ=" + solvedFootSpanXZ
                            + " minInterFootXZ=" + minInterFootXZ
                            + " rootDrop=" + rootDrop
                            + " settledPlanted=" + settledPlanted;
                    ARMS.LOGGER.info("[TurnInPlaceIK] {}", report);
                    boolean ok = totalYawTurn > 2.7f
                            && bothAirSteps == 0
                            && swingSteps[0] >= 5 && swingSteps[1] >= 5
                            && solvedFootSpanXZ < (onStairs ? 0.045f : 0.025f)
                            && minInterFootXZ > 0.14f
                            && (onStairs || rootDrop < 0.03f)
                            && settledPlanted >= 20;
                    finished.complete(ok ? "" : report);
                }
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(start.below());
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待原地转身场地更新");
                })
                .thenExecute(() -> {
                    host.setPos(spawn.x, start.getY() + (onStairs ? 0.5 : 0.0), spawn.z);
                    ArmsCore.bindHostOf(host, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, spawn);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待素体入场"))
                .thenExecute(new Trace()::schedule)
                .thenWaitUntil(() -> helper.assertTrue(finished.isDone(), "等待原地转身完成"))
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

    private static void runLateralStart(GameTestHelper helper, String frame, int startX) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frame), new Transform());
        var start = new BlockPos(startX, 180, 67);
        var saved = new HashMap<BlockPos, BlockState>();
        for (int x = -2; x <= 10; x++) {
            for (int z = -2; z <= 2; z++) {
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
        // 面朝 +Z 时直接按左移（+X）：身体需慢转 90° 到 +X，同时水平速度先向侧面建立。
        var moveLeft = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(1, 0)).tryWalk(true).build();
        class Trace {
            int step;
            int earlyActiveWalkSteps;
            int earlyTurnHijackSteps;
            int lockedStanceSteps;
            int sideClipSteps;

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
                if (step == 60) core.writeConditionSnapshot(moveLeft);
                var body = core.getBody();
                var presenter = core.getMechaControl().getPresentation();
                var cycles = core.getMechaControl().getLocomotion().walkCycles();
                var feet = core.getMechaControl().getLocomotion().footSamples();
                if (step >= 65 && step < 120) {
                    if (!body.isSupported()) {
                        finished.complete(frame + " 侧向起步意外离地 step=" + step);
                        return;
                    }
                    if (presenter.isTurningInPlace()) earlyTurnHijackSteps++;
                    if (presenter.hasActiveWalk()) earlyActiveWalkSteps++;
                    if (presenter.activeWalkCycle() == cycles.get("walk_left")) sideClipSteps++;
                    if (feet.stream().anyMatch(f -> f.locked() && f.weight() > 0.5f)) lockedStanceSteps++;
                }
                if (step == 200) {
                    var report = "frame=" + frame
                            + " earlyWalk=" + earlyActiveWalkSteps
                            + " sideClip=" + sideClipSteps
                            + " lockedStance=" + lockedStanceSteps
                            + " turnHijack=" + earlyTurnHijackSteps
                            + " finalYawDeg=" + String.format("%.1f", Math.toDegrees(body.getCurrentYaw()));
                    ARMS.LOGGER.info("[LateralStart] {}", report);
                    boolean ok = earlyTurnHijackSteps == 0
                            && earlyActiveWalkSteps >= 40
                            && sideClipSteps >= 10
                            && lockedStanceSteps >= 10;
                    finished.complete(ok ? "" : report);
                }
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(start.below());
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待侧向起步路面更新");
                })
                .thenExecute(() -> {
                    host.setPos(spawn.x, start.getY(), spawn.z);
                    ArmsCore.bindHostOf(host, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, spawn);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待素体入场"))
                .thenExecute(new Trace()::schedule)
                .thenWaitUntil(() -> helper.assertTrue(finished.isDone(), "等待侧向起步完成"))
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
            var groups = assembly.walkTrackGroups(core.getRootSubPart().part.uuid);
            helper.assertTrue(new java.util.HashSet<>(groups.values()).size() == cycles.get("walk").feet().size(),
                    frame + " 髋分支未独立绑定");
            float walkSpeed = cycles.get("walk").naturalSpeed();
            float runSpeed = cycles.get("run").naturalSpeed();
            float sprintSpeed = cycles.get("sprint").naturalSpeed();
            helper.assertTrue(walkSpeed > 0f && walkSpeed < runSpeed && runSpeed < sprintSpeed,
                    frame + " 自然速度应正且随步态单调递增：" + walkSpeed + "/" + runSpeed + "/" + sprintSpeed);
            cycles.forEach((name, cycle) -> {
                helper.assertTrue(cycle.playbackRate(0) == 0.35f && cycle.playbackRate(cycle.naturalSpeed()) == 1f
                        && cycle.playbackRate(3.0 * cycle.naturalSpeed()) == 2f, name + " 播放倍率或限幅异常");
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
            helper.assertTrue(assembly.walkTrackGroups(core.getRootSubPart().part.uuid).equals(groups),
                    frame + " 重载后轨道归属不一致");
            helper.assertTrue(core.getPartMap().values().stream().noneMatch(p -> p.getAnimController().isPlayingAnim()),
                    frame + " 采样意外启动动画");
        } finally {
            core.disposeBody();
        }
    }
}
