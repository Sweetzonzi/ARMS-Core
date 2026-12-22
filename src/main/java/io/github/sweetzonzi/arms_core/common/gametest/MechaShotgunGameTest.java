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
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimGroups;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPreset;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoLoaderSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.RegenAmmoRackSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 右手霰弹的 P1 内容装载、主武器发现与关键机械属性。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public class MechaShotgunGameTest {

    @GameTest(template = "empty_platform", batch = "armsShotgun", timeoutTicks = 240)
    public static void regularShotgunContentIsWired(GameTestHelper helper) {
        var level = helper.getLevel();
        var frame = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame, new Transform());
        var entered = new CompletableFuture<Void>();
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(32f, 180f, 12f));
                entered.complete(null);
            } catch (Throwable failure) {
                entered.completeExceptionally(failure);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entered.isDone(), "等待试验机体入世"))
                .thenExecute(() -> {
                    try {
                        entered.join();
                        checkContent(helper, core);
                    } finally {
                        if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
                    }
                }).thenSucceed();
    }

    private static void checkContent(GameTestHelper helper, ArmsCore core) {
        var host = core.getControllerSubsystem();
        helper.assertTrue(host.getMainWeapons().size() == 1,
                "常规机体应发现一台主武器控制器，实际 " + host.getMainWeapons().size()
                        + "；中枢输出表=" + host.getControllerAttr().getMainWeaponOutputs()
                        + "；全部子系统=" + core.getSubsystemController().getAllSubsystems().stream()
                        .map(s -> s.getName() + ":" + s.getClass().getSimpleName()).toList());
        var discovered = host.getMainWeapons().getFirst();
        helper.assertTrue(discovered.channel().equals("main_weapon_control"),
                "主武器信号应走 main_weapon_control，实际 " + discovered.channel());
        helper.assertTrue(discovered.controller() instanceof WeaponControllerSubsystem,
                "主武器发现结果应是 MM 武器控制器");
        helper.assertTrue(host.getSecondaryWeapons().isEmpty(), "P1 未安装副武器控制器");

        WeaponControllerSubsystem controller = null;
        LauncherSubsystem launcher = null;
        AmmoLoaderSubsystem loader = null;
        RegenAmmoRackSubsystem rack = null;
        for (var subsystem : core.getSubsystemController().getAllSubsystems()) {
            if (subsystem instanceof WeaponControllerSubsystem wc) controller = wc;
            else if (subsystem instanceof LauncherSubsystem l) launcher = l;
            else if (subsystem instanceof AmmoLoaderSubsystem l) loader = l;
            else if (subsystem instanceof RegenAmmoRackSubsystem r) rack = r;
        }
        helper.assertTrue(controller != null && launcher != null && loader != null && rack != null,
                "控制器、发射器、装弹机与弹药架都应存在于装配体");
        helper.assertTrue(controller == discovered.controller(), "发现结果应指向实际控制器实例");
        var controllerStatic = controller.attr.staticAttribute;
        helper.assertTrue(controllerStatic.isTrackLockedTarget(), "P1 控制器应打开锁定跟瞄");
        helper.assertTrue(!controllerStatic.getFireControl().enabled(), "P1 不启用弹道预测或提前量");
        helper.assertTrue(Math.abs(controllerStatic.getAimToleranceDeg() - 90f) < 1e-4,
                "P1 瞄准容差初值 90°，覆盖未接右臂 IK 时的手臂姿态");

        var launcherStatic = launcher.attr.staticAttribute;
        helper.assertTrue(launcherStatic.isSingleRoundLoading(), "霰弹逐发进膛");
        helper.assertTrue(Math.abs(launcherStatic.getBreech().fireRate() - 75f) < 1e-4, "射速 75 RPM");
        helper.assertTrue(Math.abs(launcherStatic.getBarrel().recoilMultiplier() - 1.8f) < 1e-4,
                "后坐倍率 1.8");
        helper.assertTrue(launcher.getSubPart().hasLocator("shotgun"), "右前臂模型应解析 shotgun locator");
        helper.assertTrue(loader.attr.staticAttribute.getReloadTime() > 0.54f
                        && loader.attr.staticAttribute.getReloadTime() < 0.56f,
                "装弹机机械时间 0.55 s");
        helper.assertTrue(rack.attr.staticAttribute.getCapacity() == 24, "弹药架容量 24 发");
        helper.assertTrue(rack.attr.staticAttribute.getRegenPerMinute() > 0f,
                "测试供弹应启用回充");

        var key = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "12g_00_buckshot");
        var type = MMDynamicRes.SERVER_PROJECTILE_TYPES.get(key);
        helper.assertTrue(type instanceof BallisticProjectileType, "12 号鹿弹投射物应已装载");
        if (type instanceof BallisticProjectileType ballistic) {
            helper.assertTrue(ballistic.getBulletNum() == 9, "每发鹿弹应生成九颗弹丸");
            helper.assertTrue(Math.abs(ballistic.getMass() - 0.0034f) < 1e-6, "单颗弹丸质量");
            helper.assertTrue(ballistic.getMaxLifetimeTicks() == 40, "弹丸寿命 2 秒");
        }
    }

    @GameTest(template = "empty_platform", batch = "armsShotgun", timeoutTicks = 400)
    public static void heldTriggerFiresAndReleaseStops(GameTestHelper helper) {
        var level = helper.getLevel();
        var frame = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame, new Transform());
        var entered = new CompletableFuture<Void>();
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(36f, 180f, 12f));
                entered.complete(null);
            } catch (Throwable failure) {
                entered.completeExceptionally(failure);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entered.isDone(), "等待试验机体入世"))
                .thenExecute(() -> {
                    entered.join();
                    var player = helper.makeMockPlayer(GameType.SURVIVAL);
                    level.addFreshEntity(player);
                    ArmsCore.bindHostOf(player, core);
                    helper.assertTrue(MechaCoreRegistry.addServer(core, player.getId()), "登记机体");
                    core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.getLogicState() != null, "等待首个逻辑快照"))
                .thenExecute(() -> core.getMechaControl().postEvent(MechaEvent.TOGGLE_OPERATOR_MODE))
                .thenWaitUntil(() -> helper.assertTrue(core.getOperatorMode()
                        == io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode.COMBAT,
                        "等待进入战斗模式，当前=" + core.getOperatorMode() + " 快照=" + core.getLogicState()
                                + " inLevel=" + core.isInLevel() + " active=" + core.getControllerSubsystem().isActive()
                                + " runtime=" + (core.getControllerSubsystem().getRuntime() != null)))
                .thenWaitUntil(() -> helper.assertTrue(launcherOf(core).hasRoundToFire(),
                        "等待自动装弹机送入第一发"))
                .thenExecute(() -> {
                    var host = core.getControllerSubsystem();
                    var player = (net.minecraft.world.entity.player.Player) core.getHost().getHostEntity();
                    helper.assertTrue(host.acceptServerWeaponInput(player, true, false,
                            new Vec3(0, 0, 1)), "服务端应接受战斗模式主扳机");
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
                    helper.assertTrue(host.acceptServerWeaponInput(player, false, false, new Vec3(0, 0, 1)),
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
                .thenWaitUntil(() -> helper.assertTrue(launcherOf(core).hasRoundToFire(),
                        "松开后装弹机仍应补回下一发，等待下一轮就绪"))
                .thenWaitUntil(() -> helper.assertTrue(core.getLogicState().combatPose() == CombatPose.READY,
                        "松开扳机后应回到低持枪姿态"))
                .thenExecute(() -> {
                    try {
                        var host = core.getControllerSubsystem();
                        helper.assertTrue(!host.isMainWeaponHeld(), "补弹后就绪不应自行恢复按住");
                    } finally {
                        var player = core.getHost().getHostEntity();
                        ArmsCore.bindHostOf(player, null);
                        if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
                    }
                }).thenSucceed();
    }

    private static LauncherSubsystem launcherOf(ArmsCore core) {
        for (var subsystem : core.getSubsystemController().getAllSubsystems()) {
            if (subsystem instanceof LauncherSubsystem launcher) return launcher;
        }
        throw new IllegalStateException("未找到发射器");
    }
}
