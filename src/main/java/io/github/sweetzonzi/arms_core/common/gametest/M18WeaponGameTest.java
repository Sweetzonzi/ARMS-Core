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
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TurretDriverSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 右腿随动的主炮与机背机枪共享视线，各自负责驱动、供弹和扳机。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public class M18WeaponGameTest {
    private static final ResourceLocation FRAME = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "m18_exosuit");

    private static LauncherSubsystem station(GameTestHelper helper, ArmsCore core, boolean secondary) {
        var host = core.getControllerSubsystem();
        var group = secondary ? host.getSecondaryWeapons() : host.getMainWeapons();
        String label = secondary ? "M2" : "主炮";
        helper.assertTrue(group.size() == 1, label + " 应有独立火控，实际 " + group.size());
        WeaponControllerSubsystem wc = group.getFirst().controller();
        var part = wc.getSubPart().part;
        helper.assertTrue(part instanceof RegularPart, label + " 火控应随武器站装配");
        var drivers = wc.getTurrets().keySet();
        helper.assertTrue(drivers.size() == 2 && drivers.stream().allMatch(d -> d.getSubPart().part == part)
                && drivers.stream().anyMatch(TurretDriverSubsystem::hasPitchAxis)
                && drivers.stream().anyMatch(TurretDriverSubsystem::hasYawAxis), label + " 的两个轴应只接受本站火控");
        var yaw = drivers.stream().filter(TurretDriverSubsystem::hasYawAxis).findFirst().orElseThrow();
        var support = yaw.connector.attachedConnector.subPart;
        helper.assertTrue(secondary ? support == core.getRootSubPart() : support.hasLocator("right_hip_plug"),
                label + " 基座挂点错误");
        helper.assertTrue(wc.getLaunchers().size() == 1, label + " 应只发现一个发射器");
        var launcher = wc.getLaunchers().keySet().iterator().next();
        helper.assertTrue(launcher.getSubPart().part == part && launcher.getSubPart() != wc.getSubPart()
                        && launcher.getSubPart().hasLocator(secondary ? "m18_m2_muzzle" : "m18_gun_muzzle"),
                label + " 发射器和炮口应位于本站的俯仰刚体");
        return launcher;
    }

    @GameTest(template = "empty_platform", batch = "armsM18")
    public static void restoredStationsCanBeDisabledIndependently(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), FRAME, new Transform());
        try {
            station(helper, core, false);
            station(helper, core, true);
            var restored = new ArmsCore(helper.getLevel(), core.saveBody());
            try {
                helper.assertTrue(restored.getPartMap().keySet().equals(core.getPartMap().keySet()), "读档应保留武器站身份");
                var main = station(helper, restored, false);
                var secondary = station(helper, restored, true);
                var host = restored.getControllerSubsystem();
                var wc = host.getMainWeapons().getFirst().controller();
                helper.assertTrue(main.isActive() && wc.isActive(), "读档后主炮应可用");
                main.getSubPart().setDestroyed();
                helper.assertTrue(!main.isActive() && wc.isActive(), "炮管损坏应单独停用发射器");
                wc.getSubPart().setDestroyed();
                helper.assertTrue(!wc.isActive() && secondary.isActive()
                                && host.getSecondaryWeapons().getFirst().controller().isActive() && host.isActive(),
                        "主炮塔损毁后机体和机枪仍应可用");
                helper.assertTrue(wc.getTurrets().keySet().stream().allMatch(driver -> driver.connector.hasPart()),
                        "损毁后保留挂接关系");
            } finally {
                restored.disposeBody();
            }
        } finally {
            core.disposeBody();
        }
        helper.succeed();
    }

    @GameTest(template = "empty_platform", batch = "armsM18", timeoutTicks = 480)
    public static void independentTriggersFireMountedWeapons(GameTestHelper helper) {
        var level = helper.getLevel();
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), FRAME, new Transform());
        var host = core.getControllerSubsystem();
        var cannon = station(helper, core, false);
        var mg = station(helper, core, true);
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        // Minecraft 零偏航沿世界 +Z，武器局部前向为 -Z。
        var look = new Vec3(0, 0, 1);
        var elevated = new Vec3(0, Math.tan(Math.toRadians(20)), 1).normalize();
        var entered = new CompletableFuture<Void>();
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(56, 180, 12));
                entered.complete(null);
            } catch (Throwable error) {
                entered.completeExceptionally(error);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entered.isDone(), "等待 M18 入世"))
                .thenExecute(() -> {
                    entered.join();
                    player.setPos(56, 179, 12);
                    level.addFreshEntity(player);
                    ArmsCore.bindHostOf(player, core);
                    helper.assertTrue(MechaCoreRegistry.addServer(core, player.getId()), "登记 M18");
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder().lookWorld(look).build());
                })
                .thenWaitUntil(() -> helper.assertTrue(core.getLogicState() != null, "等待逻辑快照"))
                .thenExecute(() -> core.getMechaControl().postEvent(MechaEvent.TOGGLE_OPERATOR_MODE))
                .thenWaitUntil(() -> helper.assertTrue(core.getOperatorMode() == OperatorMode.COMBAT, "等待进入战斗模式"))
                .thenWaitUntil(() -> helper.assertTrue(cannon.hasRoundToFire() && mg.hasRoundToFire(),
                        "两站应能自行供弹，主炮=" + cannon.hasRoundToFire() + " M2=" + mg.hasRoundToFire()))
                .thenExecute(() -> helper.assertTrue(host.acceptServerWeaponInput(player, false, true, look), "扣副扳机"))
                .thenWaitUntil(() -> {
                    var belt = mg.getLoadedBelt();
                    helper.assertTrue(belt != null && belt.length() - belt.remaining() >= 5,
                            "等待 M2 跟瞄并连射，枪口=" + mg.getEffectiveFireDirection());
                })
                .thenExecute(() -> {
                    helper.assertTrue(cannon.hasRoundToFire(), "副扳机不得消耗主炮膛内弹");
                    helper.assertTrue(host.acceptServerWeaponInput(player, true, false, elevated), "抬高视线，切换主扳机");
                })
                .thenWaitUntil(() -> helper.assertTrue(!cannon.hasRoundToFire(),
                        "等待倾斜主炮跟瞄并开火，炮口=" + cannon.getEffectiveFireDirection()))
                .thenExecute(() -> helper.assertTrue(host.acceptServerWeaponInput(player, false, false, elevated), "松开扳机"))
                .thenWaitUntil(() -> helper.assertTrue(cannon.hasRoundToFire(), "等待主炮重新装填"))
                .thenExecute(() -> {
                    ArmsCore.bindHostOf(player, null);
                    if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
                    player.discard();
                }).thenSucceed();
    }
}
