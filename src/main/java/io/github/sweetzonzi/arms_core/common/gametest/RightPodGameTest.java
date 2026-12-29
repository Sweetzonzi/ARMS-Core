package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoLoaderSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.RegenAmmoRackSubsystem;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 在真实四槽输入、供弹、主线程扣弹与物理出膛之间核对两种共用胸部的机体。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RightPodGameTest {
    private static final ActiveWeaponSelection.Slot RIGHT = ActiveWeaponSelection.Slot.WEAPON_4;
    private static final int POD_MASK = 1 << RIGHT.index();
    private static final int TUBES = 32;

    @GameTest(template = "empty_platform", batch = "armsRightPod", timeoutTicks = 600)
    public static void rightPodOnRegular(GameTestHelper helper) {
        verify(helper, "regular", 132);
    }

    @GameTest(template = "empty_platform", batch = "armsRightPodWheel", timeoutTicks = 600)
    public static void rightPodOnWheels(GameTestHelper helper) {
        verify(helper, "regular_wheel", 164);
    }

    private static void verify(GameTestHelper helper, String frameName, int x) {
        var level = helper.getLevel();
        var chunk = new ChunkPos(x >> 4, 12 >> 4);
        boolean wasForced = level.getForcedChunks().contains(chunk.toLong());
        level.setChunkForced(chunk.x, chunk.z, true);
        var frame = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frameName);
        var forward = new Vec3(0, 0, 1);
        var physics = SparkLevel.getPhysicsLevel(level);
        var floor = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(4, .5f, 4)), 0f);
        floor.setCollisionGroup(CollisionGroups.TERRAIN);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame, new Transform());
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
        var host = core.getControllerSubsystem();
        var pods = host.getActiveWeapons(RIGHT);
        helper.assertTrue(pods.size() == 1 && pods.getFirst().channel().equals("right_shoulder_weapon_control"),
                "第四槽应独占右肩控制频道");
        var station = pods.getFirst().controller();
        var main = host.getMainWeapons().getFirst().controller();
        helper.assertTrue(main != station && host.getActiveWeapons(ActiveWeaponSelection.Slot.WEAPON_3).isEmpty(),
                "肩巢不得接入主手或左肩");
        var sequence = helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        entered.isDone() && level.isPositionEntityTicking(new BlockPos(x, 179, 12)),
                        "等待试验机体入世与试验区块进入实体刻"))
                .thenExecute(() -> {
                    entered.join();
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
                .thenWaitUntil(() -> helper.assertTrue(core.getOperatorMode() == OperatorMode.COMBAT, "等待战斗模式"))
                .thenExecute(() -> press(helper, core, 0, forward))
                .thenWaitUntil(() -> helper.assertTrue(station.getLaunchers().size() == TUBES,
                        "等待全部管接入右肩站，当前 " + station.getLaunchers().size()))
                .thenWaitUntil(() -> {
                    var tubes = station.getAllBoundLaunchers();
                    helper.assertTrue(tubes.stream().allMatch(LauncherSubsystem::isFireReady),
                            "等待共享装弹机装满全部管，就绪 " + tubes.stream().filter(LauncherSubsystem::isFireReady).count());
                })
                .thenExecute(() -> {
                    var tubes = station.getAllBoundLaunchers();
                    var gun = main.getAllBoundLaunchers().getFirst();
                    var path = tubes.getFirst().getRoutes().getFirst();
                    helper.assertTrue(path.transporter() instanceof AmmoLoaderSubsystem loader && loader.canServeMultipleConsumers()
                                    && path.provider() instanceof RegenAmmoRackSubsystem rack && rack.getCapacity() == TUBES
                                    && rack.getReservedTotal() == 0 && rack.getAmmoCount() == 0,
                            "首轮并行装填应消耗整架 32 枚并释放全部预留");
                    for (int i = 0; i < tubes.size(); i++) {
                        var tube = tubes.get(i);
                        String id = String.format(Locale.ROOT, "%02d", i + 1);
                        var route = tube.getRoutes().getFirst();
                        helper.assertTrue(tube.getName().equals("subsystem.arms_core.right_pod_launcher_" + id)
                                        && tube.attr.locator.equals("right_pod_muzzle_" + id)
                                        && tube.getSubPart().hasLocator(tube.attr.locator), "管号与定位器应一致 " + id);
                        helper.assertTrue(tube.getRoutes().size() == 1 && route.transporter() == path.transporter()
                                        && route.provider() == path.provider() && route.provider() != gun.getRoutes().getFirst().provider(),
                                "只允许从肩巢弹仓装填 " + id);
                        helper.assertTrue(tube.getChamberedType().getRegistryKey().toString().equals("arms_core:regular_pod_marker")
                                        && !tube.canAccept(gun.getChamberedType()) && !gun.canAccept(tube.getChamberedType()),
                                "肩弹与鹿弹应互斥 " + id);
                        var local = tube.getSubPart().getLocatorLocalTransform(tube.attr.locator);
                        var axis = local.getRotation().toRotationMatrix().mult(new Vector3f(0, 0, -1), new Vector3f());
                        helper.assertTrue(axis.x > .33 && axis.y > .93 && Math.abs(axis.z) < .001,
                                "管口应沿胸部向上、向右外倾 20° " + id + " " + axis);
                        for (int j = 0; j < i; j++) {
                            helper.assertTrue(tube.getMuzzleWorldPosition().distanceTo(tubes.get(j).getMuzzleWorldPosition()) > .02,
                                    "管口应分离 " + id);
                        }
                    }
                    helper.assertTrue(new ArrayList<>(station.getLaunchers().keySet()).equals(tubes),
                            "轮射装配顺序应与管号一致");
                    press(helper, core, POD_MASK, new Vec3(0, -1, 0));
                })
                .thenExecuteAfter(5, () -> {
                    helper.assertTrue(station.getAllBoundLaunchers().stream().allMatch(t -> t.getLastDischarge() == null),
                            "垂直俯瞄超出肩站许可角，不得沿用主手容差");
                    press(helper, core, 0, forward);
                })
                .thenExecuteAfter(2, () -> press(helper, core, POD_MASK, forward))
                .thenWaitUntil(() -> helper.assertTrue(station.getAllBoundLaunchers().getFirst().getLastDischarge() != null,
                        "等待第一管真正出膛"))
                .thenExecuteAfter(8, () -> {
                    var tubes = station.getAllBoundLaunchers();
                    helper.assertTrue(tubes.stream().filter(t -> t.getLastDischarge() != null).count() == 1,
                            "按住第四槽不得连续轮射");
                    helper.assertTrue(!tubes.getFirst().hasRoundToFire(), "第一管应处于独立装填期");
                    press(helper, core, 0, forward);
                });

        for (int i = 1; i < TUBES; i++) {
            int index = i;
            sequence.thenExecuteAfter(2, () -> press(helper, core, POD_MASK, forward))
                    .thenWaitUntil(() -> helper.assertTrue(station.getAllBoundLaunchers().get(index).getLastDischarge() != null,
                            "应按编号轮选至第 " + (index + 1) + " 管"))
                    .thenExecute(() -> press(helper, core, 0, forward));
        }
        sequence.thenExecute(() -> {
                    var tubes = station.getAllBoundLaunchers();
                    var player = core.getHost().getHostEntity();
                    long previous = -1;
                    for (var tube : tubes) {
                        var shot = tube.getLastDischarge();
                        helper.assertTrue(shot.physicsTick() > previous && shot.shooterId() == player.getId()
                                        && shot.direction().y > .8, "逐管出膛顺序、操作者和方向 " + tube.getName());
                        previous = shot.physicsTick();
                    }
                    var gun = main.getAllBoundLaunchers().getFirst();
                    helper.assertTrue(gun.getLastDischarge() == null && gun.hasRoundToFire() && !host.mainWeaponFiredThisTick(),
                            "肩巢不得扣除主手弹药或触发主手开火动作");
                })
                .thenWaitUntil(() -> helper.assertTrue(station.getAllBoundLaunchers().stream().allMatch(LauncherSubsystem::isFireReady),
                        "等待肩巢独立补满"))
                .thenWaitUntil(() -> {
                    var path = station.getAllBoundLaunchers().getFirst().getRoutes().getFirst();
                    helper.assertTrue(path.provider() instanceof RegenAmmoRackSubsystem rack
                                    && rack.getAvailableCount() == TUBES && rack.getReservedTotal() == 0,
                            "全部管补满后，弹架应再生到 32 枚可用备弹");
                })
                .thenExecute(() -> {
                    var player = core.getHost().getHostEntity();
                    ArmsCore.bindHostOf(player, null);
                    if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
                    player.discard();
                    if (!wasForced) level.setChunkForced(chunk.x, chunk.z, false);
                    physics.submitImmediateTask(PPhase.ALL, () -> {
                        if (floor.isInWorld()) physics.getWorld().removeCollisionObject(floor);
                        return null;
                    });
                }).thenSucceed();
    }

    private static void press(GameTestHelper helper, ArmsCore core, int mask, Vec3 look) {
        var player = (Player) core.getHost().getHostEntity();
        helper.assertTrue(core.getControllerSubsystem().acceptServerWeaponInput(player, mask, look), "战斗模式接受肩巢输入");
    }
}
