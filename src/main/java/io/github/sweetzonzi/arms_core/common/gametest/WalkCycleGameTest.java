package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Transform;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimGroups;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WalkCycleGameTest {
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void walkCyclesReadyBeforePhysicsEntry(GameTestHelper helper) {
        check(helper, "regular", 1.54f, 4.88f, 5.42f);
        check(helper, "regular_wheel", 1.93f, 5.62f, 5.97f);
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

    private static void check(GameTestHelper helper, String frame, float walk, float run, float sprint) {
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
            helper.assertTrue(Math.abs(cycles.get("walk").naturalSpeed() - walk) < 0.1f
                    && Math.abs(cycles.get("run").naturalSpeed() - run) < 0.15f
                    && Math.abs(cycles.get("sprint").naturalSpeed() - sprint) < 0.15f, frame + " 自然速度异常");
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
                    if (name.equals("walk") && foot.hip().equals("right_hip_socket")) {
                        float expectedLiftOff = frame.equals("regular") ? 0.08f : 0.87f;
                        helper.assertTrue(Math.abs(stance.liftOffPhase() - expectedLiftOff) < 0.03f,
                                frame + " 慢走右脚离地相位异常");
                    }
                    helper.assertTrue(stance.fraction() > 0.25f && stance.fraction() < 0.7f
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
