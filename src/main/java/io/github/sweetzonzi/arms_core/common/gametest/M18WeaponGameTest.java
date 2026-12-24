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
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlMode;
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

import java.util.List;
import java.util.Map;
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
                .thenExecute(() -> helper.assertTrue(host.acceptServerWeaponInput(player, 1 << 2, look), "扣 3 号槽（左肩 Q）扳机"))
                .thenWaitUntil(() -> {
                    var belt = mg.getLoadedBelt();
                    helper.assertTrue(belt != null && belt.length() - belt.remaining() >= 5,
                            "等待 M2 跟瞄并连射，枪口=" + mg.getEffectiveFireDirection());
                })
                .thenExecute(() -> {
                    helper.assertTrue(cannon.hasRoundToFire(), "3 号槽扳机不得消耗主炮膛内弹");
                    helper.assertTrue(host.acceptServerWeaponInput(player, 1 << 0, elevated), "抬高视线，切换 1 号槽主扳机");
                })
                .thenWaitUntil(() -> helper.assertTrue(!cannon.hasRoundToFire(),
                        "等待倾斜主炮跟瞄并开火，炮口=" + cannon.getEffectiveFireDirection()))
                .thenExecute(() -> helper.assertTrue(host.acceptServerWeaponInput(player, 0, elevated), "松开扳机"))
                .thenWaitUntil(() -> helper.assertTrue(cannon.hasRoundToFire(), "等待主炮重新装填"))
                .thenExecute(() -> {
                    ArmsCore.bindHostOf(player, null);
                    if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
                    player.discard();
                }).thenSucceed();
    }

    /** 验证机娘中枢自主持有 4 路控制组、人形正视元信息、第二层显式空选与跨槽重分配。 */
    @GameTest(template = "empty_platform", batch = "armsM18", timeoutTicks = 120)
    public static void fourSlotControlGroupAndLayer2SelectionWorkOnMecha(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), FRAME, new Transform());
        try {
            var host = core.getControllerSubsystem();
            helper.assertTrue(host.getControlGroupSet().getEffectiveControlMode() == ControlMode.MECH,
                    "M18 中枢控制组应为 MECH 模式");
            helper.assertTrue(host.isHumanoidWeaponPreview(), "机娘中枢应启用人形完全正视预览");
            helper.assertTrue(host.getVisibleWeaponSlots().size() == 4, "人形控制组应暴露全部 4 路武器槽");
            helper.assertTrue("[精瞄]".equals(host.getWeaponSlotEmptyTag(ActiveWeaponSelection.Slot.WEAPON_2)),
                    "人形 2 号副手槽空选时应提示 Smart RMB [精瞄]");

            var mainWc = host.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_1);
            var offhandWc = host.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_2);
            var leftShoulderWc = host.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_3);
            var rightShoulderWc = host.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_4);
            helper.assertTrue(mainWc.size() == 1 && offhandWc.isEmpty()
                            && leftShoulderWc.size() == 1 && rightShoulderWc.isEmpty(),
                    "默认预设下 1 号槽应激活 76mm 主炮、3 号槽激活 M2、2/4 号槽为空");

            // 第二层显式取消 3 号槽后，3 号槽保持静默而 1 号槽不受影响
            var disableSlot3 = new ActiveWeaponSelection.WireSnapshot(
                    List.of(
                            new ActiveWeaponSelection.SlotSnapshot(List.of(ActiveWeaponSelection.TargetRef.of(mainWc.getFirst())), false),
                            ActiveWeaponSelection.SlotSnapshot.EMPTY,
                            new ActiveWeaponSelection.SlotSnapshot(List.of(), true),
                            ActiveWeaponSelection.SlotSnapshot.EMPTY
                    ),
                    List.of()
            );
            host.applyWeaponSelection(disableSlot3, false);
            helper.assertTrue(host.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_3).isEmpty()
                            && host.isWeaponSlotExplicitEmpty(ActiveWeaponSelection.Slot.WEAPON_3),
                    "显式取消 3 号槽后不得回退默认激活");
            helper.assertTrue(host.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_1).size() == 1,
                    "取消 3 号槽不得影响 1 号槽");

            // 动态切换自定义 4 槽控制组：把 M2 放入 2 号槽（副手），4 号槽跨槽共享两台控制器
            ControlGroup custom = new ControlGroup(
                    "controlGroup.arms_core.test_dual",
                    ControlMode.MECH,
                    Map.of(), Map.of(), Map.of(),
                    Map.of("main_weapon_control", List.of("global")),
                    Map.of("left_shoulder_weapon_control", List.of("global")),
                    Map.of(),
                    Map.of("main_weapon_control", List.of("global"), "left_shoulder_weapon_control", List.of("global")),
                    Map.of(),
                    List.of()
            );
            host.setControlGroupSet(new ControlGroupSet(custom, List.of(), List.of(), -1));
            helper.assertTrue(host.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_2).size() == 1,
                    "将 M2 编入 2 号槽后应自动默认激活，启用 Smart RMB 副手开火");
            helper.assertTrue(host.getCandidateWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_4).size() == 2,
                    "4 号槽同时声明两条频道时应允许跨槽共享并发现全部 2 台武器控制器");
            helper.assertTrue(host.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_4).size() == 1,
                    "双候选槽默认应单选声明序首台");
        } finally {
            core.disposeBody();
        }
        helper.succeed();
    }
}
