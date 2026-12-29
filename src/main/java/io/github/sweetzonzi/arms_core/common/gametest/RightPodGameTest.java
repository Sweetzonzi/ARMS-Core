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
import io.github.sweetzonzi.arms_core.common.control.ArmAim;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoLoaderSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.RegenAmmoRackSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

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
        var forced = new ArrayList<ChunkPos>();
        for (int z = chunk.z; z <= (85 >> 4); z++) {
            if (level.setChunkForced(chunk.x, z, true)) forced.add(new ChunkPos(chunk.x, z));
        }
        var ground = new BlockPos(x, 174, 49);
        var saved = level.getBlockState(ground);
        var point = Vec3.atBottomCenterOf(ground.above());
        var seen = new HashSet<Integer>();
        var golem = EntityType.IRON_GOLEM.create(level);
        golem.setNoAi(true);
        golem.setNoGravity(true);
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
                        var missile = tube.getChamberedType();
                        helper.assertTrue(missile.getRegistryKey().toString().equals("arms_core:regular_pod_missile")
                                        && missile.getSeeker() == BallisticProjectileType.Seeker.IDEAL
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
                .thenExecuteAfter(2, () -> {
                    level.setBlockAndUpdate(ground, Blocks.STONE.defaultBlockState());
                    var player = (Player) core.getHost().getHostEntity();
                    Vec3 eye = player.getEyePosition();
                    Vec3 direction = point.subtract(eye).normalize();
                    var hit = ArmAim.trace(player, eye, eye.add(direction.scale(ArmAim.VIEW_RANGE)));
                    helper.assertTrue(hit.getType() == HitResult.Type.BLOCK && hit.getLocation().distanceTo(point) < .01,
                            "手瞄应命中地面标记 " + hit.getLocation());
                    press(helper, core, POD_MASK, direction);
                })
                .thenWaitUntil(() -> helper.assertTrue(station.getAllBoundLaunchers().getFirst().getLastDischarge() != null,
                        "等待第一管真正出膛"))
                .thenExecuteAfter(8, () -> {
                    var tubes = station.getAllBoundLaunchers();
                    helper.assertTrue(tubes.stream().filter(t -> t.getLastDischarge() != null).count() == 1,
                            "按住第四槽不得连续轮射");
                    helper.assertTrue(!tubes.getFirst().hasRoundToFire(), "第一管应处于独立装填期");
                    press(helper, core, 0, forward.scale(-1));
                });

        // 第一管先向上离架，转移准星后应向地面固定点俯冲。
        verifyFlight(helper, sequence, core, seen, () -> point);
        Vec3 sky = new Vec3(0, 1, 0);
        sequence.thenExecuteAfter(2, () -> press(helper, core, POD_MASK, sky))
                .thenWaitUntil(() -> helper.assertTrue(station.getAllBoundLaunchers().get(1).getLastDischarge() != null,
                        "等待第二管对空出膛"))
                .thenExecute(() -> press(helper, core, 0, forward))
                .thenIdle(4);
        verifyFlight(helper, sequence, core, seen, () -> null);

        // 第三管使用宿主的真实传感器锁定，目标在手瞄射程外，并在清锁后移位。
        sequence.thenExecute(() -> {
                    golem.setPos(x + 3, 184, 85);
                    helper.assertTrue(level.addFreshEntity(golem), "加入远处活动目标");
                    host.targetLock().lockTarget(TargetIdentity.of(EntityTarget.of(golem)));
                    helper.assertTrue(host.targetLock().target() == EntityTarget.of(golem)
                                    && golem.position().distanceTo(core.getHost().getHostEntity().position()) > ArmAim.VIEW_RANGE,
                            "主锁应能取得手瞄射程外的目标");
                    press(helper, core, POD_MASK, forward);
                })
                .thenWaitUntil(() -> helper.assertTrue(station.getAllBoundLaunchers().get(2).getLastDischarge() != null,
                        "等待第三管带锁出膛"))
                .thenExecute(() -> {
                    host.targetLock().clear();
                    press(helper, core, 0, sky);
                    golem.setPos(x + 9, 184, 85);
                }).thenIdle(5);
        verifyFlight(helper, sequence, core, seen, () -> golem.getBoundingBox().getCenter());
        sequence.thenWaitUntil(() -> helper.assertTrue(golem.getHealth() < golem.getMaxHealth(),
                        "第三枚应转弯并命中移位后的目标"))
                .thenExecute(() -> {
                    golem.discard();
                    level.setBlockAndUpdate(ground, saved);
                });

        for (int i = 3; i < TUBES; i++) {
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
                    for (var pos : forced) level.setChunkForced(pos.x, pos.z, false);
                    physics.submitImmediateTask(PPhase.ALL, () -> {
                        if (floor.isInWorld()) physics.getWorld().removeCollisionObject(floor);
                        return null;
                    });
                }).thenSucceed();
    }

    /** 物理步末的目标与飞行方向，只把值交给服务端断言。 */
    private record Flight(Vec3 target, float up, float forward) {}

    /** 在物理步末按弹丸身份检查本次新出膛的导弹，不跨步持有数组行号。 */
    private static void verifyFlight(GameTestHelper helper, GameTestSequence sequence, ArmsCore core,
                                     Set<Integer> seen, Supplier<Vec3> aim) {
        var physics = SparkLevel.getPhysicsLevel(helper.getLevel());
        var done = new CompletableFuture<Flight>();
        sequence.thenExecute(() -> {
            var shooter = core.getHost().getHostEntity();
            var pm = ObjectManager.getOrCreateProjectileManager(helper.getLevel());
            physics.submitImmediateTaskFuture(PPhase.POST, () -> {
                for (int i = 0; i < pm.count; i++) {
                    if (!(pm.getProjectile(pm.objId[i]) instanceof BallisticProjectile round)
                            || round.getOwner() != shooter || !seen.add(pm.objId[i])) continue;
                    Vec3 target = new Vec3(pm.targetX[i], pm.targetY[i], pm.targetZ[i]);
                    done.complete(new Flight(target, pm.velY[i], pm.velZ[i]));
                    return null;
                }
                return null;
            }).whenComplete((ignored, error) -> {
                if (error == null) done.complete(null);
                else done.completeExceptionally(error);
            });
        }).thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待检查导弹飞行状态"))
                .thenExecute(() -> {
                    var flight = done.join();
                    helper.assertTrue(flight != null, "未找到本次出膛的导弹");
                    var expected = aim.get();
                    if (expected == null) {
                        helper.assertTrue(Double.isNaN(flight.target.x) && flight.up > 0, "瞄空应直出 " + flight);
                    } else {
                        helper.assertTrue(flight.target.distanceTo(expected) < .05 && flight.forward > 0,
                                "导弹应转向 " + expected + "，实际 " + flight);
                    }
                });
    }

    private static void press(GameTestHelper helper, ArmsCore core, int mask, Vec3 look) {
        var player = (Player) core.getHost().getHostEntity();
        helper.assertTrue(core.getControllerSubsystem().acceptServerWeaponInput(player, mask, look), "战斗模式接受肩巢输入");
    }
}
