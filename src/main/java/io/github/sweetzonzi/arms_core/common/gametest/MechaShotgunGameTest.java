package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.ArmAim;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimGroups;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPreset;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoLoaderSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.RegenAmmoRackSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** 右手霰弹的主武器接线、自动装填与按住/松开扳机开火闭环。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public class MechaShotgunGameTest {

    private static void checkWeaponWiring(GameTestHelper helper, ArmsCore core) {
        var host = core.getControllerSubsystem();
        helper.assertTrue(host.getMainWeapons().size() == 1,
                "常规机体应发现一台主武器控制器，实际 " + host.getMainWeapons().size());
        var discovered = host.getMainWeapons().getFirst();
        helper.assertTrue(discovered.channel().equals("main_weapon_control")
                        && discovered.controller() instanceof WeaponControllerSubsystem,
                "主武器应经 main_weapon_control 发现 WeaponControllerSubsystem");

        WeaponControllerSubsystem controller = null;
        LauncherSubsystem launcher = null;
        AmmoLoaderSubsystem loader = null;
        RegenAmmoRackSubsystem rack = null;
        for (var subsystem : core.getSubsystemController().getAllSubsystems()) {
            if (!subsystem.getName().startsWith("subsystem.arms_core.right_shotgun_")) continue;
            if (subsystem instanceof WeaponControllerSubsystem wc) controller = wc;
            else if (subsystem instanceof LauncherSubsystem l) launcher = l;
            else if (subsystem instanceof AmmoLoaderSubsystem l) loader = l;
            else if (subsystem instanceof RegenAmmoRackSubsystem r) rack = r;
        }
        helper.assertTrue(controller != null && launcher != null && loader != null && rack != null,
                "控制器、发射器、装弹机与弹药架都应存在于装配体");
        helper.assertTrue(controller == discovered.controller(), "发现结果应指向实际控制器实例");
        helper.assertTrue(launcher.getSubPart().hasLocator("shotgun_muzzle"), "右前臂模型应解析 shotgun_muzzle locator");
        helper.assertTrue(!launcher.getSubPart().hasLocator("shotgun") && !launcher.getSubPart().hasLocator("shotgun_aim"),
                "右前臂模型不应保留分离的 shotgun / shotgun_aim locator");

        var key = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "12g_00_buckshot");
        helper.assertTrue(MMDynamicRes.SERVER_PROJECTILE_TYPES.get(key) instanceof BallisticProjectileType,
                "12 号鹿弹投射物应已装载为 BallisticProjectileType");
    }

    @GameTest(template = "empty_platform", batch = "armsShotgun", timeoutTicks = 600)
    public static void heldTriggerFiresAndReleaseStops(GameTestHelper helper) {
        checkFireCycle(helper, "regular", 36);
    }

    @GameTest(template = "empty_platform", batch = "armsShotgunWheel", timeoutTicks = 600)
    public static void wheelFiresFromReadyAndDuringTraverse(GameTestHelper helper) {
        checkFireCycle(helper, "regular_wheel", 68);
    }

    /** 两种素体均从低持枪起步，连续观察静止首发和转火中的下一发。 */
    private static void checkFireCycle(GameTestHelper helper, String frameName, int x) {
        var level = helper.getLevel();
        var chunk = new ChunkPos(x >> 4, 12 >> 4);
        boolean wasForced = level.getForcedChunks().contains(chunk.toLong());
        level.setChunkForced(chunk.x, chunk.z, true);
        var frame = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frameName);
        var forward = new Vec3(0, 0, 1);
        var physics = SparkLevel.getPhysicsLevel(level);
        var floor = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(4, .5f, 4)), 0f);
        floor.setCollisionGroup(CollisionGroups.TERRAIN);
        var first = new CompletableFuture<LauncherSubsystem.Discharge>();
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame, new Transform());
        var aligned = new AtomicBoolean();
        var entered = new CompletableFuture<Void>();
        physics.submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(x, 180f, 12f));
                floor.setPhysicsLocation(core.getBody().getPhysicsLocation(null)
                        .addLocal(0, -core.getControlAttr().height() * .5f - .5f, 0));
                physics.getWorld().addCollisionObject(floor);
                entered.complete(null);
            } catch (Throwable failure) {
                entered.completeExceptionally(failure);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        entered.isDone() && level.isPositionEntityTicking(new BlockPos(x, 179, 12)),
                        "等待试验机体入世与试验区块进入实体刻"))
                .thenExecute(() -> {
                    entered.join();
                    checkWeaponWiring(helper, core);
                    var player = helper.makeMockPlayer(GameType.SURVIVAL);
                    player.setPos(x, 179, 12);
                    level.addFreshEntity(player);
                    helper.assertTrue(level.getEntity(player.getId()) == player, "试验玩家应可按实体 ID 解析");
                    ArmsCore.bindHostOf(player, core);
                    helper.assertTrue(MechaCoreRegistry.addServer(core, player.getId()), "登记机体");
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder().lookWorld(forward).aiming(false).build());
                })
                .thenWaitUntil(() -> helper.assertTrue(core.getLogicState() != null, "等待首个逻辑快照"))
                .thenExecute(() -> core.getMechaControl().postEvent(MechaEvent.TOGGLE_OPERATOR_MODE))
                .thenWaitUntil(() -> helper.assertTrue(core.getOperatorMode()
                        == io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode.COMBAT,
                        "等待进入战斗模式，当前=" + core.getOperatorMode() + " 快照=" + core.getLogicState()
                                + " inLevel=" + core.isInLevel() + " active=" + core.getControllerSubsystem().isActive()
                                + " runtime=" + (core.getControllerSubsystem().getRuntime() != null)))
                .thenExecute(() -> {
                    var player = (net.minecraft.world.entity.player.Player) core.getHost().getHostEntity();
                    helper.assertTrue(core.getControllerSubsystem().acceptServerWeaponInput(player, 0, forward),
                            "战斗模式应接受松开扳机时的观察输入");
                })
                .thenWaitUntil(() -> {
                    var wc = core.getControllerSubsystem().getMainWeapons().getFirst().controller();
                    // 主线程每刻根据移动的眼位更新 P。等物理步完成本次跟瞄后再精确比较 P 与 Q。
                    if (!aligned.get()) {
                        physics.submitImmediateTask(PPhase.POST, () -> {
                            Vec3 target = wc.getTargetPosition();
                            aligned.set(target != null && target.equals(wc.getExecutionTarget()));
                            return null;
                        });
                    }
                    boolean wasAligned = aligned.getAndSet(false);
                    helper.assertTrue(wasAligned && launcherOf(core).hasRoundToFire()
                                    && core.getLogicState().combatPose() == CombatPose.READY,
                            "等待低持枪状态跟瞄收敛和首发就绪，aligned=" + wasAligned
                                    + " hasRound=" + launcherOf(core).hasRoundToFire()
                                    + " pose=" + core.getLogicState().combatPose()
                                    + " P=" + wc.getTargetPosition()
                                    + " Q=" + wc.getExecutionTarget());
                })
                .thenExecute(() -> {
                    var host = core.getControllerSubsystem();
                    var player = (net.minecraft.world.entity.player.Player) core.getHost().getHostEntity();
                    helper.assertTrue(host.acceptServerWeaponInput(player, 1 << 0,
                            new Vec3(0, 0, 1)), "服务端应接受战斗模式主手扳机");
                    helper.assertTrue(host.isMainWeaponHeld(), "主扳机应保持按住");
                })
                .thenWaitUntil(() -> helper.assertTrue(!launcherOf(core).hasRoundToFire(),
                        "按住后应消耗膛内霰弹并开始下一轮装填；已发布信号="
                                + core.getControllerSubsystem().getMainWeapons()
                                + " 仍按住=" + core.getControllerSubsystem().isMainWeaponHeld()
                                + " 炮口=" + launcherOf(core).getMuzzleWorldPosition()
                                + " 指向=" + launcherOf(core).getEffectiveFireDirection()))
                .thenExecute(() -> {
                    var host = core.getControllerSubsystem();
                    var player = (net.minecraft.world.entity.player.Player) core.getHost().getHostEntity();
                    helper.assertTrue(host.acceptServerWeaponInput(player, 0, new Vec3(0, 0, 1)),
                            "服务端应接受松开扳机");
                    helper.assertTrue(!host.isMainWeaponHeld(), "松开后主扳机应归零");
                })
                .thenWaitUntil(() -> {
                    var animations = launcherOf(core).getSubPart().part.getAnimController();
                    var fire = animations.getLayers().get(MechaAnimGroups.FIRE);
                    helper.assertTrue(core.getLogicState().combatPose() == CombatPose.HIP
                            && fire != null && fire.snapshotAnimations().stream().anyMatch(anim ->
                            anim.getOrigin() == animations.getOriginAnimations().getValidAnimation(MechaAnimPreset.FIRE)),
                            "主武器出膛应触发一次腰射动作");
                })
                .thenWaitUntil(() -> helper.assertTrue(launcherOf(core).getLastDischarge() != null, "等待实际出膛"))
                .thenExecute(() -> {
                    checkDischarge(helper, core, frameName, false);
                    first.complete(launcherOf(core).getLastDischarge());
                })
                .thenWaitUntil(() -> {
                    var wc = core.getControllerSubsystem().getMainWeapons().getFirst().controller();
                    var p = wc.getTargetPosition();
                    var q = wc.getExecutionTarget();
                    helper.assertTrue(p != null && q != null, "等待出膛后的执行点");
                    double pitch = Math.toDegrees(Math.asin((q.y - p.y) / ArmAim.VIEW_RANGE));
                    helper.assertTrue(pitch > .5 && pitch < 3, "单发应带动执行点上跳，实测 " + pitch + "°");
                })
                .thenExecute(() -> helper.assertTrue(launcherOf(core).getShotIndex() == 1, "九丸鹿弹只计一发"))
                .thenWaitUntil(() -> helper.assertTrue(launcherOf(core).hasRoundToFire(),
                        "松开后装弹机仍应补回下一发，等待下一轮就绪"))
                .thenWaitUntil(() -> helper.assertTrue(core.getLogicState().combatPose() == CombatPose.READY,
                        "松开扳机后应回到低持枪姿态"))
                .thenExecute(() -> {
                    var host = core.getControllerSubsystem();
                    var player = (net.minecraft.world.entity.player.Player) core.getHost().getHostEntity();
                    var launcher = launcherOf(core);
                    helper.assertTrue(!host.isMainWeaponHeld() && launcher.getLastDischarge() == first.join(),
                            "松开期间不能继续发射");
                    Vec3 staticMuzzle = SparkMathKt.toVec3(
                            launcher.getSubPart().getLocatorWorldTransform("shotgun_muzzle").getTranslation());
                    double deployShift = launcher.getMuzzleWorldPosition().distanceTo(staticMuzzle);
                    helper.assertTrue(deployShift > .45 && deployShift < .65,
                            "展开动画应带动炮口前移约 0.55 m，实测 " + deployShift + " m");
                    var wc = host.getMainWeapons().getFirst().controller();
                    double settleDistance = wc.getExecutionTarget().distanceTo(wc.getTargetPosition());
                    helper.assertTrue(settleDistance < .5,
                            "停火装填期间应回正，实测=" + settleDistance
                                    + " P=" + wc.getTargetPosition() + " Q=" + wc.getExecutionTarget()
                                    + " pos=" + core.getBody().getPhysicsLocation(null));
                    helper.assertTrue(host.acceptServerWeaponInput(player, 1, new Vec3(1, 0, 0)), "转火并按下扳机");
                })
                .thenWaitUntil(() -> helper.assertTrue(launcherOf(core).getLastDischarge() != first.join(),
                        "允许在大角度转向途中发射"))
                .thenExecute(() -> {
                    try {
                        var host = core.getControllerSubsystem();
                        var player = (net.minecraft.world.entity.player.Player) core.getHost().getHostEntity();
                        host.acceptServerWeaponInput(player, 0, forward);
                        checkDischarge(helper, core, frameName, true);
                        helper.assertTrue(launcherOf(core).getShotIndex() == 2, "转火第二发单独编号");
                    } finally {
                        var player = core.getHost().getHostEntity();
                        ArmsCore.bindHostOf(player, null);
                        if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
                        player.discard();
                        if (!wasForced) level.setChunkForced(chunk.x, chunk.z, false);
                        physics.submitImmediateTask(PPhase.ALL, () -> {
                            if (floor.isInWorld()) physics.getWorld().removeCollisionObject(floor);
                            return null;
                        });
                    }
                }).thenSucceed();
    }

    /** 检查实际传给散布算法的中心线，避免用九粒鹿弹的落点反推枪口方向。 */
    private static void checkDischarge(GameTestHelper helper, ArmsCore core, String frameName, boolean turning) {
        var shot = launcherOf(core).getLastDischarge();
        helper.assertTrue(shot.shooterId() == core.getHost().getHostEntity().getId(), "出膛归属应为扣弹时的操作者");
        Vec3 toDesired = shot.target().subtract(shot.muzzle()).normalize();
        Vec3 toExecution = shot.execution().subtract(shot.muzzle()).normalize();
        double error = angle(shot.direction(), toDesired);
        double executionError = angle(shot.direction(), toExecution);
        helper.assertTrue(executionError < .001, frameName + " 转火=" + turning
                + "，实际枪口未指向本发执行点，偏差 " + executionError + "°，" + shot);
        if (turning) {
            helper.assertTrue(error > 2, "应在小圈未追上期望点时开火，实际偏差 " + error + "°");
        } else {
            helper.assertTrue(shot.muzzle().distanceTo(shot.target()) > 50, "首发验收应使用无遮挡远靶");
            helper.assertTrue(error < .5, "低持枪抬臂带偏首发，偏差 " + error + "°");
        }
        ARMS.LOGGER.info("霰弹实测 frame={} turning={} tick={} desiredDeg={} executionDeg={}",
                frameName, turning, shot.physicsTick(), error, executionError);
    }

    private static double angle(Vec3 direction, Vec3 reference) {
        return Math.toDegrees(Math.atan2(direction.cross(reference).length(), direction.dot(reference)));
    }

    /** 不把试验机体注册进自动步进队列，精确安排扣弹与换人之间的先后次序。 */
    @GameTest(template = "empty_platform", batch = "armsShotQueue", timeoutTicks = 200)
    public static void coverReleaseAndHandoverRespectCommittedShot(GameTestHelper helper) {
        var level = helper.getLevel();
        var frame = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame,
                new Transform(new Vector3f(96, 180, 12), Quaternion.IDENTITY));
        var sender = core.getControllerSubsystem();
        var main = sender.getMainWeapons().getFirst();
        var wc = main.controller();
        var launcher = launcherOf(core);
        var a = helper.makeMockPlayer(GameType.SURVIVAL);
        var b = helper.makeMockPlayer(GameType.SURVIVAL);
        var channel = wc.getSignalChannel(main.channel(), SignalPins.AIM_FIRE);
        var physics = SparkLevel.getPhysicsLevel(level);
        var ready = new CompletableFuture<Vec3>();
        var committed = new CompletableFuture<Void>();
        var ammo = MMDynamicRes.SERVER_PROJECTILE_TYPES.get(ResourceLocation.fromNamespaceAndPath(
                ARMS.MOD_ID, "12g_00_buckshot"));
        helper.assertTrue(launcher.loadRound(ammo), "试验管应有一发可用");
        Vec3 muzzle = launcher.getMuzzleWorldPosition();
        Vec3 eye = muzzle.add(0, 0, -4);
        Vec3 point = muzzle.add(0, 0, -1);
        var fire = new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD, true, 0, null,
                new AimInputSignal.Origin(1, a, null, true, false), eye, 1f);
        // 独立驱动主线程与物理步。首个物理步只跟瞄，随后均在同一份姿态采样上判定。
        var simulation = new SubsystemController(level);
        simulation.addSubsystems(java.util.List.of(launcher, wc));
        channel.put(sender, fire.withFiring(false));
        simulation.tick();
        physics.submitImmediateTask(PPhase.ALL, () -> {
            try {
                simulation.prePhysicsTick();
                simulation.postPhysicsTick();
                ready.complete(wc.getExecutionTarget());
            } catch (Throwable error) {
                ready.completeExceptionally(error);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ready.isDone(), "等待射手 A 获得开火授权"))
                .thenExecute(() -> {
                    helper.assertTrue(point.equals(ready.join()), "第一次有效输入直接对准 A 的目标");
                    channel.put(sender, new AimInputSignal(eye.add(64, 0, 0), Vec2.ZERO, AimTargetState.Mode.WORLD,
                            true, 0, null, fire.origin, eye, 1f));
                    simulation.tick();
                    helper.assertTrue(launcher.hasRoundToFire() && launcher.getShotIndex() == 0, "转火超过 1° 容差时应保留膛内弹");
                    channel.put(sender, fire.withFiring(false));
                    simulation.tick();
                    helper.assertTrue(launcher.hasRoundToFire() && launcher.getShotIndex() == 0, "扣弹前松手应停火且不编号");
                    var wall = BlockPos.containing(muzzle.add(0, 0, -2.5));
                    helper.assertTrue(level.isEmptyBlock(wall), "遮挡试验必须在空处");
                    try {
                        level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
                        channel.put(sender, fire);
                        simulation.tick();
                        helper.assertTrue(!launcher.hasRoundToFire() && launcher.getShotIndex() == 1,
                                "目标与执行点重合时符合 1° 容差，眼位到枪口间的方块和目标在枪口后方均不阻止扣弹");
                    } finally {
                        level.removeBlock(wall, false);
                    }
                    simulation.tick();
                    helper.assertTrue(launcher.getShotIndex() == 1, "空膛不能推进序号");
                    channel.put(sender, new AimInputSignal(eye.add(64, 0, 0), Vec2.ZERO, AimTargetState.Mode.WORLD,
                            false, 0, null, new AimInputSignal.Origin(2, b, null, true, false), eye, 1f));
                    simulation.tick();
                    physics.submitImmediateTask(PPhase.ALL, () -> {
                        try {
                            // 排队后将枪口横移一格，出膛方向必须重新指向 A 的近目标。
                            var body = launcher.getSubPart().getBody();
                            body.setPhysicsLocation(body.getPhysicsLocation(new Vector3f()).add(1, 0, 0));
                            simulation.prePhysicsTick();
                            simulation.postPhysicsTick();
                            for (int i = 1; i <= physics.getTps() * 4 / 5; i++) {
                                wc.onPrePhysicsTick();
                                wc.onPostPhysicsTick();
                                if (i == physics.getTps() / 20 || i == physics.getTps() * 4 / 5) {
                                    var line = wc.getExecutionTarget().subtract(eye);
                                    double pitch = Math.toDegrees(Math.asin(line.y / line.length()));
                                    double expected = i == physics.getTps() / 20 ? 2.894 : .044;
                                    ARMS.LOGGER.info("霰弹后坐 step={} hz={} stationDeg={}", i, physics.getTps(), pitch);
                                    if (Math.abs(pitch - expected) > .01) {
                                        throw new AssertionError("换人后本站应继承一发后坐，实际 " + pitch + "°");
                                    }
                                }
                            }
                            committed.complete(null);
                        } catch (Throwable error) {
                            committed.completeExceptionally(error);
                        }
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(committed.isDone(), "等待 B 接管后出膛"))
                .thenExecute(() -> {
                    try {
                        committed.join();
                        var shot = launcher.getLastDischarge();
                        helper.assertTrue(wc.getExecutionTarget() != null && !point.equals(wc.getExecutionTarget()),
                                "B 应接管后续跟瞄");
                        helper.assertTrue(shot != null && shot.shooterId() == a.getId() && shot.execution().equals(point)
                                        && shot.muzzle().distanceTo(muzzle.add(1, 0, 0)) < .001
                                    && angle(shot.direction(), point.subtract(shot.muzzle())) < .001,
                                "已扣弹的一发必须保留 A 的归属和执行点");
                    } finally {
                        core.disposeBody();
                    }
                }).thenSucceed();
    }

    /** 一根管先逻辑跟瞄，再用同来源的无起点输入试射。切换期间不插入物理步。 */
    @GameTest(template = "empty_platform", batch = "armsShotFallback", timeoutTicks = 200)
    public static void missingOriginUsesLocalAim(GameTestHelper helper) {
        var level = helper.getLevel();
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular"),
                new Transform(new Vector3f(108, 180, 12), Quaternion.IDENTITY));
        var sender = core.getControllerSubsystem();
        var main = sender.getMainWeapons().getFirst();
        var wc = main.controller();
        var launcher = launcherOf(core);
        var channel = wc.getSignalChannel(main.channel(), SignalPins.AIM_FIRE);
        var simulation = new SubsystemController(level);
        simulation.addSubsystems(java.util.List.of(launcher, wc));
        var physics = SparkLevel.getPhysicsLevel(level);
        var ammo = MMDynamicRes.SERVER_PROJECTILE_TYPES.get(ResourceLocation.fromNamespaceAndPath(
                ARMS.MOD_ID, "12g_00_buckshot"));
        helper.assertTrue(launcher.loadRound(ammo), "无起点测试需要膛内有弹");
        Vec3 muzzle = launcher.getMuzzleWorldPosition();
        Vec3 bore = launcher.getMuzzleDirection();
        Vec3 side = bore.cross(Math.abs(bore.y) < .9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0)).normalize();
        Vec3 point = muzzle.add(side.scale(32));
        Vec3 next = muzzle.subtract(side.scale(32));
        var origin = new AimInputSignal.Origin(1, helper.makeMockPlayer(GameType.SURVIVAL), null, true, false);
        channel.put(sender, new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD,
                false, 0, null, origin, muzzle, 1f));
        simulation.tick();
        var ready = new CompletableFuture<Void>();
        var done = new CompletableFuture<Void>();
        physics.submitImmediateTask(PPhase.ALL, () -> {
            try {
                simulation.prePhysicsTick();
                simulation.postPhysicsTick();
                ready.complete(null);
            } catch (Throwable error) {
                ready.completeExceptionally(error);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ready.isDone(), "等待逻辑射向"))
                .thenExecute(() -> {
                    ready.join();
                    helper.assertTrue(angle(launcher.getEffectiveFireDirection(), side) < .001, "有起点时应指向执行点");
                    channel.put(sender, new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD,
                            true, 0, null, origin, null, 1f));
                    simulation.tick();
                    helper.assertTrue(launcher.hasRoundToFire() && launcher.getShotIndex() == 0,
                            "无起点时以炮轴复核 1° 容差，不能套用逻辑射向");
                    channel.put(sender, new AimInputSignal(next, Vec2.ZERO, AimTargetState.Mode.WORLD,
                            true, 0, null, origin, null, 180f));
                    simulation.tick();
                    helper.assertTrue(!launcher.hasRoundToFire() && launcher.getShotIndex() == 1, "无起点且不限偏角时应扣弹");
                    physics.submitImmediateTask(PPhase.ALL, () -> {
                        try {
                            simulation.prePhysicsTick();
                            simulation.postPhysicsTick();
                            simulation.prePhysicsTick();
                            simulation.postPhysicsTick();
                            done.complete(null);
                        } catch (Throwable error) {
                            done.completeExceptionally(error);
                        }
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待局部射向出膛"))
                .thenExecute(() -> {
                    try {
                        done.join();
                        var shot = launcher.getLastDischarge();
                        helper.assertTrue(next.equals(wc.getExecutionTarget()), "无起点时执行点直接取新目标");
                        helper.assertTrue(shot != null && next.equals(shot.execution()) && angle(shot.direction(), bore) < .001
                                        && angle(launcher.getEffectiveFireDirection(), bore) < .001,
                                "无起点时实际射向和准星均沿本管炮轴");
                    } finally {
                        core.disposeBody();
                    }
                }).thenSucceed();
    }

    private static LauncherSubsystem launcherOf(ArmsCore core) {
        for (var subsystem : core.getSubsystemController().getAllSubsystems()) {
            if (subsystem instanceof LauncherSubsystem launcher
                    && "subsystem.arms_core.right_shotgun_launcher".equals(launcher.getName())) return launcher;
        }
        throw new IllegalStateException("未找到右臂霰弹发射器");
    }
}
