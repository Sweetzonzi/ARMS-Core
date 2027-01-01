package io.github.sweetzonzi.arms_core.common.gametest;

import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.ArmsGameRules;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimGroups;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMolangContext;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import io.github.sweetzonzi.arms_core.common.control.state.preset.GaitSubGraphs;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyGeometry;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.DODGE_DIRECTION;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.EVENT_TOGGLE_DRIVE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.HAS_JUMP_IMPULSE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.LOCOMOTION_MODE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.LOCOMOTION_MODES;

/** 用完整装配验证逐侧失效、整机查询和控制器水平交接。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class LocomotionGameTest {
    /**
     * 服务端主线程验证注册表按物理快照通知机体，并让同一轮查询复用完整结果。
     * @param helper 实际挂入刚体的测试场地
     */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 200)
    public static void registeredAssemblyRefreshesPhysicsGeometry(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(),
                ResourceLocation.parse("arms_core:regular_wheel"), new Transform());
        helper.assertTrue(MechaCoreRegistry.addServer(core, core.getBoundHostEntityId()), "应登记机体");
        GameTestTasks.onFinish(helper, () -> MechaCoreRegistry.removeServer(core));
        var placement = core.getPhysicsGeometry();
        helper.assertTrue(placement != null && placement.worldBounds().getSize() > 0, "离线布放应有整机范围");
        var start = helper.absolutePos(new BlockPos(2, 4, 2));
        MechaCoreRegistry.enterPhysicsSpace(core, new Vector3f(start.getX(), start.getY(), start.getZ()));
        helper.assertTrue(core.getPhysicsGeometry() == placement, "入场申请本身不改变布放位姿");
        AssemblyGeometry.Sample[] first = new AssemblyGeometry.Sample[1];
        helper.succeedWhen(() -> {
            helper.assertTrue(core.isInLevel(), "等待机体挂入");
            var sample = core.getPhysicsGeometry();
            helper.assertTrue(sample != null && sample != placement, "入场后应按物理采样重算整机范围");
            helper.assertTrue(sample == core.getPhysicsGeometry(), "同批重复查询应复用结果");
            var root = core.getRootSubPart().body.getBodyStateOrNull();
            helper.assertTrue(root != null && sample.referencePosition().equals(root.getAbsoluteLocation()),
                    "整机参考点应取本轮运动根位姿");
            if (first[0] == null) first[0] = sample;
            helper.assertTrue(sample != first[0], "下一批物理快照应使机体缓存失效");
        });
    }

    /**
     * 主线程验证机体无物理挂入也可按运动控制中枢定义呈现坐标系。缺件与结构变化须中断采集。
     * @param helper 真实机体装配夹具所在关卡
     */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void assemblyPresentationUsesMotionReference(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(),
                ResourceLocation.parse("arms_core:regular_wheel"), new Transform());
        try {
            var geometry = core.getAssemblyGeometry();
            var root = core.getRootSubPart();
            var members = core.getPartMap().values().stream().flatMap(part -> part.subParts.values().stream()).toList();
            var placement = core.getPhysicsGeometry();
            geometry.beginPresentation();
            geometry.contribute(root, null);
            geometry.finishPresentation();
            helper.assertTrue(core.getPresentationGeometry() == null, "只收到参考根时不能发布局部盒");
            geometry.beginPresentation();
            for (var member : members) if (member != root) geometry.contribute(member, null);
            geometry.contribute(root, null);
            geometry.finishPresentation();
            var sample = core.getPresentationGeometry();
            double volume = members.stream().mapToDouble(member -> member.attr.getShapeVolume()).sum();
            helper.assertTrue(sample != null && sample.referencePosition().equals(root.getPresentationPosition())
                            && sample.localBounds().getSize() > 0 && sample.worldBounds().getSize() > 0
                            && volume > 0 && Math.abs(sample.shapeVolume() - volume) < 1e-6,
                    "参考根最后贡献时也应覆盖完整机体，体积按安装实例求和");
            helper.assertTrue(placement != null && placement != sample && core.getPhysicsGeometry() == placement
                            && placement.shapeVolume() == sample.shapeVolume(),
                    "离线机体的布放和呈现几何应独立缓存，共用结构体积");
            geometry.beginPresentation();
            for (var member : members) geometry.contribute(member, null);
            var hip = core.getBodyLinks().stream().filter(link -> link.simple().subPart.part.subParts.containsKey("wheel"))
                    .findFirst().orElseThrow();
            var leg = hip.simple().subPart.part;
            helper.assertTrue(hip.advanced().detach(false), "测试机体的髋关节应能解扣");
            core.removePart(leg);
            geometry.finishPresentation();
            helper.assertTrue(core.getPresentationGeometry() == null, "结算期间拆腿应使整批结果失效");
        } finally {
            core.disposeBody();
        }
        helper.succeed();
    }

    /** 使用实际装配和资源验证动作层，与普通足、轮足的移动层同时播放。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 300)
    public static void regularDodgeOverlaysMovement(GameTestHelper helper) {
        var done = CompletableFuture.allOf(checkDodge(helper, "regular", LocomotionMode.WALK),
                checkDodge(helper, "regular_wheel", LocomotionMode.DRIVE));
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待两种腿型的闪避覆盖层"))
                .thenExecute(() -> GameTestTasks.result(done)).thenSucceed();
    }

    private static CompletableFuture<Void> checkDodge(GameTestHelper helper, String frame, LocomotionMode mode) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frame);
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        var result = new CompletableFuture<Void>();
        var level = SparkLevel.getPhysicsLevel(helper.getLevel());
        level.submitImmediateTask(PPhase.ALL, () -> {
            try {
                var control = core.getMechaControl();
                var vars = control.getLogicStateMachine().getVariables();
                var presenter = control.getPresentation();
                vars.set(LOCOMOTION_MODE, mode);
                MechaStateActions.writePostureFlags(vars, Posture.STAND);
                MechaStateActions.writeGaitPreservingFlags(vars, Gait.JOG);
                float dt = 1f / level.getTps();
                presenter.progress(dt);
                MechaStateActions.writeGaitPreservingFlags(vars, Gait.DODGE);
                vars.set(DODGE_DIRECTION, DodgeDirection.LEFT);
                presenter.progress(dt);
                level.submitDelayedTask(PPhase.PRE, 2, () -> {
                    try {
                        var layers = core.getCorePart().getAnimController().getLayers();
                        var movement = layers.get(MechaAnimGroups.LOCOMOTION);
                        var action = layers.get(MechaAnimGroups.DODGE);
                        if (movement == null || action == null) {
                            throw new AssertionError(frame + " 闪避缺层 " + presenter.snapshotStates());
                        }
                        for (int i = 0; i < level.getTps() / 5; i++) {
                            presenter.progress(dt);
                            movement.physicsTick(1f);
                            action.physicsTick(1f);
                        }
                        String knee = mode == LocomotionMode.WALK ? "LeftLowerLeg" : "LeftLowerLegArmor";
                        String dodgeNode = mode == LocomotionMode.WALK ? "dash_L" : "drive_dash_L";
                        if (action.getBoneWeight(knee) != 1f || movement.getBoneWeight(knee) != 1f
                                || action.snapshotAnimations().size() != 1
                                || !dodgeNode.equals(presenter.snapshotStates().get("presentation.dodge"))) {
                            throw new AssertionError(frame + " 闪避未覆盖 " + knee + " " + presenter.snapshotStates());
                        }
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
        return result.handle((ignored, error) -> core.disposeBody())
                .thenCompose(released -> released).thenApply(ignored -> result.join());
    }

    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void oneConnectedWheelLegSuffices(GameTestHelper helper) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_wheel");
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        try {
            var legs = core.getPartMap().values().stream().filter(part -> part.subParts.containsKey("wheel")).toList();
            helper.assertTrue(legs.size() == 2, "轮足素体应有两条独立的轮足腿");
            var control = core.getMechaControl();
            var logic = control.getLogicStateMachine();
            var vars = logic.getVariables();
            vars.set(StateVariableKeys.ON_GROUND, true);
            vars.set(HAS_JUMP_IMPULSE, true);
            vars.set(EVENT_TOGGLE_DRIVE, true);
            int both = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit();
            for (int lost = 0; lost <= legs.size(); lost++) {
                if (lost > 0) legs.get(lost - 1).rootSubPart.setDestroyed();
                int available = core.getAvailableLocomotionModes();
                helper.assertTrue(Math.abs(core.supportedMass() - 73f) < 0.01f, "失效但未断开的轮足仍应计入支承质量");
                var walking = core.getDrivingAttrs();
                helper.assertTrue(walking.size() == 2 - lost && walking.stream()
                        .mapToDouble(leg -> leg.maxForce()).sum() == (2 - lost) * 350.0, "失效腿仍在贡献步行力");
                boolean mobile = lost < legs.size();
                helper.assertTrue(available == (mobile ? both : 0), "失效腿数与整机能力不符 " + lost);
                vars.set(LOCOMOTION_MODES, available);
                logic.progress(0.01f);
                vars.set(EVENT_TOGGLE_DRIVE, false);
                helper.assertTrue(control.canMove() == mobile && control.canJump() == mobile, "移动或跳跃许可错误");
                for (var part : core.getPartMap().values()) {
                    var context = (MechaMolangContext) part.getMolangContext();
                    helper.assertTrue(context.queryIsLocomotionMode("drive") == 1, "应保持轮驱姿态");
                    helper.assertTrue(context.queryHasLocomotionMode("drive") == (mobile ? 1 : 0), "部件未读到整机能力");
                }
            }
        } finally {
            core.disposeBody();
        }
        helper.succeed();
    }

    /** 物理关节可以先失效，宿主稍后才从成员表移除整条腿。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void detachedBranchStopsCarryingMassBeforeRemoval(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(),
                ResourceLocation.parse("arms_core:regular_wheel"), new Transform());
        try {
            var topology = core.getTopology();
            var graph = topology.joints();
            var hip = core.getBodyLinks().stream().filter(link -> link.simple().subPart.part.subParts.containsKey("wheel"))
                    .findFirst().orElseThrow();
            var leg = hip.simple().subPart.part;
            var wheel = leg.subParts.get("wheel");
            var tree = graph.rootedAt(core.getRootSubPart());
            helper.assertTrue(core.getPartMap() == topology.parts() && topology.edges().size() == core.getBodyLinks().size()
                            && tree.uniquePath(wheel).size() >= 2,
                    "外部髋关节与腿内关节应在同一条装配路径上");
            float before = core.supportedMass();
            double lost = leg.subParts.values().stream().mapToDouble(part -> part.body.getMass()).sum();
            helper.assertTrue(hip.advanced().detach(false), "髋关节应能解扣");
            helper.assertTrue(topology.joints() == graph && Math.abs(core.supportedMass() - (before - lost)) < .001
                            && core.getDrivingAttrs().size() == 1,
                    "关节失效后立即排除脱落支路的质量和动力，即使宿主尚未删边");
            core.removePart(leg);
            var rebuilt = topology.joints();
            helper.assertTrue(rebuilt != graph && rebuilt.rootedAt(core.getRootSubPart()).uniquePath(wheel).isEmpty()
                            && Math.abs(core.supportedMass() - (before - lost)) < .001 && core.getDrivingAttrs().size() == 1,
                    "宿主移除后应重新绑定，保留另一侧轮足且不重复扣减质量");
        } finally {
            core.disposeBody();
        }
        helper.succeed();
    }

    /** 同一髋下的步行脚掌和行驶轮子分别接管 IK，收放滑轨由原片驱动。 */
    @GameTest(template = "empty_platform", batch = "armsWheel", timeoutTicks = 1000)
    public static void m18SwitchesBetweenSolesAndWheels(GameTestHelper helper) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), ResourceLocation.parse("arms_core:m18_exosuit"),
                new Transform());
        var control = core.getMechaControl();
        var tree = core.getTopology().joints().rootedAt(core.getRootSubPart());
        var ankles = core.getTopology().nodes().stream().filter(part -> part.subParts.containsKey("foot"))
                .map(part -> tree.uniquePath(part.subParts.get("foot")).getLast().incoming.drive()).toList();
        var host = helper.makeMockPlayer(GameType.SURVIVAL);
        var start = new BlockPos(89, 180, 73);
        var floor = new HashMap<BlockPos, BlockState>();
        for (int x = -2; x <= 2; x++) {
            // 闪避后的制动距离由足底和地面材质决定，整段制动都要有连续踏面。
            for (int z = -2; z <= 32; z++) {
                var pos = start.offset(x, -1, z);
                floor.put(pos, level.getBlockState(pos));
                level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
            }
        }
        var done = new CompletableFuture<Void>();
        var idle = MechaConditionSnapshot.builder().build();
        var forward = new WorldDirection(0, 1);
        var walk = MechaConditionSnapshot.builder().moveWorld(forward).tryWalk(true).build();
        var jog = MechaConditionSnapshot.builder().moveWorld(forward).build();
        var sprint = MechaConditionSnapshot.builder().moveWorld(forward).trySprint(true).build();
        class Trace {
            void checkState(LocomotionMode mode, Gait gait) {
                if (control.getCurrentLocomotionMode() != mode || control.getCurrentGait() != gait) {
                    throw new AssertionError("预期 " + mode + "/" + gait + "，实际 " + control.snapshotLogicState());
                }
            }

            void check(LocomotionMode mode, Gait gait) {
                checkState(mode, gait);
                boolean drive = mode == LocomotionMode.DRIVE;
                var feet = control.getLocomotion().footSamples();
                if (ankles.size() != 2 || feet.size() != 2 || feet.stream().anyMatch(foot ->
                        foot.wheel() != drive || foot.status() == null || foot.jointWeight() != 1f)) {
                    throw new AssertionError("支撑末端未按模式绑定 " + feet);
                }
                if (mode == LocomotionMode.WALK && (gait == Gait.DRIFT || gait == Gait.IDLE)
                        && feet.stream().anyMatch(foot -> !foot.grounded() || foot.locked() != (gait == Gait.IDLE))) {
                    throw new AssertionError("前闪结束后双脚应贴地滑动，停稳时应锁脚 " + feet);
                }
                // DRIVE 三个片段的收脚位移均为 [0, 9, -3]，模型比例 0.7，安装帧 Z 反向。
                var expected = drive ? new Vector3f(0, 9, 3).multLocal(0.7f / 16f) : new Vector3f();
                for (var ankle : ankles) {
                    var target = new Vector3f(ankle.animationTarget(0), ankle.animationTarget(1), ankle.animationTarget(2));
                    var actual = ankle.joint.getPivotOffset(null);
                    if (!(target.distance(expected) < 1e-4f && actual.distance(expected) < 0.02f)) {
                        throw new AssertionError(mode + " 收放滑轨应由动画驱动 " + target + " 实际 " + actual);
                    }
                }
            }

            /** 物理线程逐步检查减速时的模式和末端，首次进入停车速度区间时必须已经待机。 */
            void checkBraking() {
                if (control.getVariables().get(StateVariableKeys.SPEED) > GaitSubGraphs.STOP_SPEED_THRESHOLD) {
                    check(LocomotionMode.WALK, Gait.DRIFT);
                    at(1, this::checkBraking);
                    return;
                }
                check(LocomotionMode.WALK, Gait.IDLE);
                done.complete(null);
            }

            void at(int step, Runnable action) {
                physics.submitDelayedTask(PPhase.POST, step, () -> {
                    try {
                        if (!done.isDone()) action.run();
                    } catch (RuntimeException | Error error) {
                        done.completeExceptionally(error);
                    }
                    return null;
                });
            }
        }
        var trace = new Trace();
        GameTestTasks.onFinish(helper, () -> {
            ArmsCore.bindHostOf(host, null);
            MechaCoreRegistry.removeServer(core);
            floor.forEach(level::setBlockAndUpdate);
        });
        host.setPos(start.getX() + 0.5, start.getY(), start.getZ() + 0.5);
        ArmsCore.bindHostOf(host, core);
        MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
        MechaCoreRegistry.enterPhysicsSpace(core, new Vector3f(start.getX() + 0.5f,
                start.getY() + core.getControlAttr().height() / 2, start.getZ() + 0.5f));
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待 M18 入场"))
                .thenExecute(() -> {
                    trace.at(60, () -> core.writeConditionSnapshot(walk));
                    trace.at(90, () -> {
                        trace.check(LocomotionMode.WALK, Gait.CREEP);
                        core.writeConditionSnapshot(jog);
                    });
                    trace.at(110, () -> {
                        trace.check(LocomotionMode.WALK, Gait.JOG);
                        core.writeConditionSnapshot(sprint);
                    });
                    trace.at(111, () -> trace.checkState(LocomotionMode.DRIVE, Gait.SPRINT));
                    trace.at(130, () -> {
                        trace.checkState(LocomotionMode.DRIVE, Gait.SPRINT);
                        core.writeConditionSnapshot(idle);
                    });
                    trace.at(230, () -> {
                        trace.check(LocomotionMode.DRIVE, Gait.IDLE);
                        control.postDodge(forward);
                    });
                    trace.at(231, () -> {
                        trace.checkState(LocomotionMode.WALK, Gait.DODGE);
                        if (!core.getBody().isInvulnerable() || core.getBody().getLinearVelocity(null).z < 1f) {
                            throw new AssertionError("M18 轮足闪避应在切换步产生前向冲量和无敌窗口");
                        }
                        var states = control.getPresentation().snapshotStates();
                        if (!"dash_F".equals(states.get("presentation.dodge"))) {
                            throw new AssertionError("M18 闪避当步未选中步行前闪 " + states);
                        }
                    });
                    trace.at(380, trace::checkBraking);
                }).thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待 M18 切换支撑末端"))
                .thenExecute(() -> GameTestTasks.result(done)).thenSucceed();
    }

    /** 验证足底承重时的轮式牵引、转向、制动以及离地后的动力释放。 */
    @GameTest(template = "empty_platform", batch = "armsWheel", timeoutTicks = 18000)
    public static void wheelTractionReleaseBrakeAndPivot(GameTestHelper helper) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), ResourceLocation.parse("arms_core:regular_wheel"),
                new Transform());
        var host = helper.makeMockPlayer(GameType.CREATIVE);
        // 远原点场地的单精度坐标分辨率可能超过轮径。近原点独立铺设实体路面并保存原方块。
        var start = new BlockPos(57, 180, 73);
        var floor = new HashMap<BlockPos, BlockState>();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 8; z++) {
                var pos = start.offset(x, -1, z);
                floor.put(pos, level.getBlockState(pos));
                level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
            }
        }
        var center = new Vector3f(start.getX() + 0.5f, start.getY() + core.getControlAttr().height() / 2,
                start.getZ() + 0.5f);
        host.setPos(center.x, start.getY(), center.z);
        ArmsCore.bindHostOf(host, core);
        MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
        MechaCoreRegistry.enterPhysicsSpace(core, center);
        var jump = new CompletableFuture<Boolean>();
        var landed = new CompletableFuture<Boolean>();
        var firstMiss = new CompletableFuture<String>();
        var physicalEvents = new java.util.ArrayList<MotionEvent>();
        var logicEvents = new java.util.ArrayList<MotionEvent>();
        var mismatch = new CompletableFuture<String>();
        var speed = new CompletableFuture<Float>();
        var stopped = new CompletableFuture<Float>();
        var turned = new CompletableFuture<Float>();
        var right = MechaConditionSnapshot.builder().facingWorld(new WorldDirection(0, 1))
                .moveWorld(new WorldDirection(-1, 0)).build();
        var forward = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).build();
        var idle = MechaConditionSnapshot.builder().build();
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待轮足入场"))
                .thenExecute(() -> {
                    // 从入场起按物理步排程，分别留出着地、姿态切换、起步和制停时间。
                    physics.submitDelayedTask(PPhase.POST, 15, () -> {
                        core.getMechaControl().postEvent(MechaEvent.TOGGLE_DRIVE);
                        return null;
                    });
                    for (int step = 16; step <= 240; step++) {
                        int sample = step;
                        physics.submitDelayedTask(PPhase.POST, step, () -> {
                            var body = core.getBody();
                            if ((!body.isOnGround() || body.isAirConfirmed() || !body.motionEvents().isEmpty()) && !firstMiss.isDone()) {
                                firstMiss.complete(sample + " " + body.getGroundProbeTrace().toCsv()
                                        + " tractionLegs=" + body.getTractionLegCount());
                            }
                            return null;
                        });
                    }
                    physics.submitDelayedTask(PPhase.POST, 80, () -> {
                        core.writeConditionSnapshot(forward);
                        return null;
                    });
                    physics.submitDelayedTask(PPhase.POST, 150, () -> {
                        speed.complete(core.getBody().getLinearVelocity(null).z);
                        core.writeConditionSnapshot(idle);
                        return null;
                    });
                    physics.submitDelayedTask(PPhase.POST, 240, () -> {
                        stopped.complete(core.getBody().getLinearVelocity(null).z);
                        float before = wheelYaw(core);
                        core.writeConditionSnapshot(right);
                        physics.submitDelayedTask(PPhase.POST, 30, () -> {
                            turned.complete(Mth.wrapDegrees(wheelYaw(core) - before));
                            core.writeConditionSnapshot(idle.toBuilder().jumpPressed(true).build());
                            return null;
                        });
                        return null;
                    });
                    physics.submitDelayedTask(PPhase.POST, 280, () -> {
                        jump.complete(!core.getBody().isOnGround() && core.getBody().getLinearVelocity(null).y > 0f
                                && core.getBody().getTractionLegCount() == 0 && !core.getBody().isMinRootHeightValid());
                        core.writeConditionSnapshot(idle);
                        core.getMechaControl().postDodge(new WorldDirection(1, 0));
                        return null;
                    });
                    for (int step = 270; step < 550; step++) {
                        int sample = step;
                        physics.submitDelayedTask(PPhase.POST, step, () -> {
                            // 本步发布的动作必须与上次求解结果相同，并随对应的逻辑姿态一起出现。
                            var events = core.getMechaControl().motionEvents();
                            logicEvents.addAll(events);
                            var state = core.getLogicState();
                            if (state.gait() == Gait.DODGE || core.getBody().isInvulnerable()) {
                                mismatch.complete(sample + " 未承重的轮足不应触发闪避 " + state);
                            }
                            if (!logicEvents.equals(physicalEvents)
                                    || events.contains(MotionEvent.JUMP) && (!state.airConfirmed() || state.posture() != Posture.AIR)
                                    || events.contains(MotionEvent.LAND) && (state.airConfirmed() || state.posture() != Posture.STAND)) {
                                mismatch.complete(sample + " " + events + " " + state);
                            }
                            physicalEvents.addAll(core.getBody().motionEvents());
                            return null;
                        });
                    }
                    physics.submitDelayedTask(PPhase.POST, 550, () -> {
                        landed.complete(core.getBody().isOnGround() && !core.getBody().isAirConfirmed()
                                && logicEvents.equals(java.util.List.of(MotionEvent.JUMP, MotionEvent.LAND)));
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(landed.isDone(), "等待轮足跳跃和着地"))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(core.getLogicState().locomotionMode() == LocomotionMode.DRIVE,
                                "未进入轮履模式 " + core.getLogicState() + " " + core.getBody().syncState());
                        helper.assertTrue(!firstMiss.isDone(), "平地切换、起步或制停时失地 " + firstMiss.getNow(""));
                        helper.assertTrue(!mismatch.isDone(), "起落事件与姿态不同步 " + mismatch.getNow(""));
                        helper.assertTrue(jump.join() && landed.join(), "主动跳跃后应只落地一次 " + jump.join()
                                + " events=" + logicEvents + " " + core.getBody().getGroundProbeTrace());
                        helper.assertTrue(turned.join() > 5f, "瞄准按 D 后车头应向右偏转，实际角度 " + turned.join());
                        helper.assertTrue(speed.join() > 0.5f && Math.abs(stopped.join()) < speed.join() * 0.6f,
                                "轮足应向前加速并在松键后减速，速度为 " + speed.join() + " -> " + stopped.join());
                    } finally {
                        ArmsCore.bindHostOf(host, null);
                        MechaCoreRegistry.removeServer(core);
                        floor.forEach(level::setBlockAndUpdate);
                    }
                }).thenSucceed();
    }

    /** 读取模型局部负 Z 对应的实际车头，避免把伺服目标误当成物理转角。 */
    private static float wheelYaw(ArmsCore core) {
        var axis = core.getRootSubPart().body.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z, new Vector3f());
        return (float) Math.toDegrees(Math.atan2(axis.x, -axis.z));
    }

    /** 轮足的两个地面模式共用单腿参数。损坏一侧后短按只得到另一条腿的一次冲量。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 300)
    public static void onePoweredLegSuppliesOneTapImpulse(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(),
                ResourceLocation.parse("arms_core:regular_wheel"), new Transform());
        var level = SparkLevel.getPhysicsLevel(helper.getLevel());
        var result = new CompletableFuture<Void>();
        level.submitImmediateTask(PPhase.ALL, () -> {
            float half = core.getControlAttr().height() * .5f;
            var floor = new PhysicsRigidBody(new BoxCollisionShape(2f, .5f, 2f), 0f);
            floor.setCollisionGroup(CollisionGroups.TERRAIN);
            floor.setPhysicsLocation(new Vector3f(36f, 179.5f, 12f));
            level.getWorld().addCollisionObject(floor);
            try {
                core.enterPhysicsSpace(new Vector3f(36f, 180f + half, 12f));
                var body = core.getBody();
                core.prePhysicsTick(.01f);
                core.prePhysicsTick(.01f);
                if (!body.isSupported()) throw new AssertionError("起跳前没有足底支撑");
                core.getPartMap().values().stream().filter(p -> p.subParts.containsKey("wheel"))
                        .findFirst().orElseThrow().rootSubPart.setDestroyed();
                float before = body.getLinearVelocity(null).y;
                core.writeConditionSnapshot(MechaConditionSnapshot.builder().jumpPressed(true).build());
                core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
                core.prePhysicsTick(.01f);
                float impulse = (body.getLinearVelocity(null).y - before) * body.getControllerMass();
                if (Math.abs(impulse - 182.5f) > .02f || body.isBoosting()
                        || !body.motionEvents().equals(java.util.List.of(MotionEvent.JUMP))) {
                    throw new AssertionError("单腿轻点冲量或起跳事件错误 " + impulse + " " + body.motionEvents());
                }
                result.complete(null);
            } catch (RuntimeException | Error error) {
                result.completeExceptionally(error);
            } finally {
                level.getWorld().removeCollisionObject(floor);
            }
            return null;
        });
        var done = result.handle((ignored, error) -> core.disposeBody())
                .thenCompose(released -> released).thenApply(ignored -> result.join());
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待单腿起跳"))
                .thenExecute(() -> GameTestTasks.result(done)).thenSucceed();
    }

    /** 未注册的轮足装配在物理线程手动推进，隔离自动步进和地形影响。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 300)
    public static void wheelModeHandsHorizontalMotionBackToWalk(GameTestHelper helper) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_wheel");
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        var result = new CompletableFuture<Void>();
        var level = SparkLevel.getPhysicsLevel(helper.getLevel());
        level.submitImmediateTask(PPhase.ALL, () -> {
            var floor = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(2, 0.5f, 2)), 0f);
            floor.setCollisionGroup(CollisionGroups.TERRAIN);
            floor.setPhysicsLocation(new Vector3f(48f, 179.5f - core.getControlAttr().height() / 2f, 12f));
            level.getWorld().addCollisionObject(floor);
            try {
                core.enterPhysicsSpace(new Vector3f(48f, 180f, 12f));
                var control = core.getMechaControl();
                var root = core.getRootSubPart().body;
                var controller = core.getBody();
                float feet = 180f - core.getControlAttr().height() * 0.5f;
                if (Math.abs(controller.syncState().bottomY() - feet) > 0.0001f) {
                    throw new AssertionError("入场初始快照应包含出生脚底高度 " + controller.syncState().bottomY());
                }

                // 出生偏移和本帧动画腿长并不相等。此处没有步进世界，令测试平面贴住采样后的足底。
                core.prePhysicsTick(0.01f);
                floor.setPhysicsLocation(new Vector3f(48f,
                        controller.getPhysicsLocation(null).y - core.getControlAttr().height() / 2f - 0.5f, 12f));
                core.prePhysicsTick(0.01f);
                if (!controller.isOnGround()) throw new AssertionError("未检测到测试平面 " + controller.getGroundGap());
                control.postEvent(MechaEvent.TOGGLE_DRIVE);
                core.prePhysicsTick(0.01f);
                if (control.getCurrentLocomotionMode() != LocomotionMode.DRIVE) throw new AssertionError("未进入行驶 " + control.snapshotLogicState());
                var constraint = Objects.requireNonNull(core.getBodyPhysics()).rootConstraint();
                if (controller.isInWorld() || !constraint.isSupporting()) throw new AssertionError("行驶应由根约束承重，探针不入世");
                root.setLinearVelocity(new Vector3f(3f, 0f, -1f));
                core.postPhysicsTick();
                float fraction = root.getMass() / core.supportedMass();
                var velocity = controller.getLinearVelocity(null);
                if (Math.abs(velocity.x - 3f * fraction) > 1e-4f || Math.abs(velocity.z + fraction) > 1e-4f)
                    throw new AssertionError("探针应读取整机质心速度 " + velocity);
                control.postEvent(MechaEvent.TOGGLE_DRIVE);
                core.prePhysicsTick(0.01f);
                if (control.getCurrentLocomotionMode() != LocomotionMode.WALK) throw new AssertionError("未返回步行");
                core.postPhysicsTick();
                if (controller.isInWorld()) throw new AssertionError("模式切换不得注册探针");
                for (var part : core.getPartMap().values()) {
                    if (part.subParts.containsKey("wheel")) part.rootSubPart.setDestroyed();
                }
                core.prePhysicsTick(0.01f);
                if (!controller.isOnGround() || controller.getLastAppliedForce().lengthSquared() != 0f) {
                    throw new AssertionError("失去双腿后仍有主动制动");
                }
                result.complete(null);
            } catch (RuntimeException | Error error) {
                result.completeExceptionally(error);
            } finally {
                level.getWorld().removeCollisionObject(floor);
            }
            return null;
        });
        var done = result.handle((ignored, error) -> core.disposeBody())
                .thenCompose(released -> released).thenApply(ignored -> result.join());
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待轮足交接和卸载"))
                .thenExecute(() -> GameTestTasks.result(done)).thenSucceed();
    }

    /** 关闭 armsCreativeFlightAssist 后，创造玩家不再获得虚拟悬浮能力位，恢复后重新生效。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void creativeFlightAssistGameruleGatesCreativeHover(GameTestHelper helper) {
        var level = helper.getLevel();
        var rule = level.getGameRules().getRule(ArmsGameRules.CREATIVE_FLIGHT_ASSIST);
        boolean original = rule.get();
        var player = helper.makeMockPlayer(GameType.CREATIVE);
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), id, new Transform());
        try {
            rule.set(false, level.getServer());
            ((IArmsHost) player).setControlledArmsCore(core);
            int disabledModes = core.getMechaControl().refreshAvailableLocomotionModes();
            helper.assertFalse(LocomotionMode.HOVER.availableIn(disabledModes),
                    "关闭 armsCreativeFlightAssist 后，无悬浮部件的创造玩家不应获得 HOVER 能力位");

            rule.set(true, level.getServer());
            core.getMechaControl().setCreativeFlight(ArmsGameRules.grantsCreativeFlightAssist(player));
            int enabledModes = core.getMechaControl().refreshAvailableLocomotionModes();
            helper.assertTrue(LocomotionMode.HOVER.availableIn(enabledModes),
                    "重新开启 armsCreativeFlightAssist 后，创造玩家应恢复 HOVER 能力位");

            // 创造飞行在水下（inWater=true）仍应保留 HOVER 能力位。
            core.writeConditionSnapshot(new MechaConditionSnapshot(
                    WorldDirection.NONE, WorldDirection.NONE, Vec3.ZERO, Vec3.ZERO, Vec3.ZERO,
                    false, false, false, false, false, false,
                    true, false, false, false, false, false, false));
            int underwaterCreative = core.getMechaControl().refreshAvailableLocomotionModes();
            helper.assertTrue(LocomotionMode.HOVER.availableIn(underwaterCreative),
                    "开启 armsCreativeFlightAssist 时，水下创造飞行应继续保留 HOVER 能力位");
            helper.succeed();
        } finally {
            ((IArmsHost) player).setControlledArmsCore(null);
            rule.set(original, level.getServer());
            core.disposeBody().join();
        }
    }
}
