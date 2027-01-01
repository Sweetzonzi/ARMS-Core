package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.authlib.GameProfile;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.ArmAim;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 验证中枢的操作权、世界点与观察输入。所有目标访问都在服务端主线程执行。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public class MechaTargetLockGameTest {

    private enum Release { TRANSFER, RANGE, DISABLE, DESTROY }

    @GameTest(template = "empty_platform", batch = "armsTargetLock")
    public static void combatAimPassesThroughTallGrass(GameTestHelper helper) {
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var grass = new BlockPos(2, 1, 1);
        var wall = new BlockPos(2, 2, 4);
        helper.setBlock(grass.below(), Blocks.DIRT);
        DoublePlantBlock.placeAt(helper.getLevel(), Blocks.TALL_GRASS.defaultBlockState(),
                helper.absolutePos(grass), Block.UPDATE_ALL);
        helper.setBlock(wall, Blocks.STONE);

        // 射线穿过高草丛上半部，目标的头部与石墙在同一条线上。
        Vec3 eye = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 2, 0))).add(0, .25, 0);
        player.setPos(eye.subtract(0, player.getEyeHeight(), 0));
        Vec3 end = Vec3.atBottomCenterOf(helper.absolutePos(wall)).add(0, .25, 0);
        Vec3 look = end.subtract(eye).normalize();
        var explore = ArmAim.trace(player, eye, end, OperatorMode.EXPLORE);
        helper.assertTrue(explore instanceof BlockHitResult block
                        && block.getBlockPos().equals(helper.absolutePos(grass.above())),
                "探索应选中高草丛");
        helper.assertTrue(ArmAim.aimPoint(player, look).distanceToSqr(end.subtract(look.scale(.5))) < 1e-8,
                "战斗手瞄应穿过高草丛停在石墙表面");

        var cow = helper.spawn(EntityType.COW, 2, 1, 3);
        var combat = ArmAim.trace(player, eye, end, OperatorMode.COMBAT);
        helper.assertTrue(combat instanceof EntityHitResult hit && hit.getEntity() == cow,
                "战斗应选中草后、墙前的实体");
        var cover = new BlockPos(2, 2, 2);
        helper.setBlock(cover, Blocks.STONE);
        var blocked = ArmAim.trace(player, eye, end, OperatorMode.COMBAT);
        helper.assertTrue(blocked instanceof BlockHitResult block && block.getBlockPos().equals(helper.absolutePos(cover)),
                "实体前的石墙应遮挡战斗射线");
        helper.succeed();
    }

    @GameTest(template = "empty_platform", batch = "armsTargetLock", timeoutTicks = 300)
    public static void changingPilotClearsLock(GameTestHelper helper) {
        verifyLock(helper, Release.TRANSFER);
    }

    @GameTest(template = "empty_platform", batch = "armsTargetLock", timeoutTicks = 300)
    public static void leavingEyeRangeClearsLock(GameTestHelper helper) {
        verifyLock(helper, Release.RANGE);
    }

    @GameTest(template = "empty_platform", batch = "armsTargetLock", timeoutTicks = 300)
    public static void disablingControllerClearsLock(GameTestHelper helper) {
        verifyLock(helper, Release.DISABLE);
    }

    @GameTest(template = "empty_platform", batch = "armsTargetLock", timeoutTicks = 300)
    public static void destroyingControllerClearsLock(GameTestHelper helper) {
        verifyLock(helper, Release.DESTROY);
    }

    @GameTest(template = "empty_platform", batch = "armsTargetLock", timeoutTicks = 300)
    public static void explorationKeepsContactsWithoutLockOrPreview(GameTestHelper helper) {
        var level = helper.getLevel();
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular"), new Transform());
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        // 跨刻时驾驶员会跟随物理机体，敌怪和机体都放在测试结构所在的已加载区块。
        var anchor = helper.absolutePos(new BlockPos(2, 8, 2));
        player.setPos(anchor.getX(), 179, anchor.getZ());
        ArmsCore.bindHostOf(player, core);
        var enemy = EntityType.HUSK.create(level);
        if (enemy == null) throw new AssertionError("无法创建敌对目标");
        enemy.setNoGravity(true);
        enemy.setNoAi(true);
        enemy.setPos(player.position().add(4, 0, 0));
        var target = EntityTarget.of(enemy);
        var host = core.getControllerSubsystem();
        var lock = host.targetLock();
        var entered = enterCombat(core, new Vector3f(anchor.getX(), 180, anchor.getZ()));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entered.isDone(), "等待中枢入世"))
                .thenExecute(() -> {
                    entered.join();
                    helper.assertTrue(level.addFreshEntity(player) && level.addFreshEntity(enemy), "登记玩家和敌怪");
                    helper.assertTrue(MechaCoreRegistry.addServer(core, player.getId()), "登记常规型机体");
                    lock.updateContacts(player.getEyePosition(), target.point(1).subtract(player.getEyePosition()));
                    helper.assertTrue(lock.getNextCandidate() == target && lock.canUseLockKey(),
                            "战斗时允许预览和手选，模式 " + core.getOperatorMode() + "，观察者 " + player.position()
                                    + "，目标 " + enemy.position() + "，可观测 " + host.canHoldTargetLock()
                                    + "，接触 " + lock.getContacts());
                    lock.lockTarget(TargetIdentity.of(target), true);
                    helper.assertTrue(lock.target() == target, "战斗时应自动锁定敌怪");
                    core.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.getOperatorMode() == OperatorMode.EXPLORE, "等待探索模式"))
                .thenExecuteAfter(2, () -> {
                    try {
                        helper.assertTrue(lock.target() == null && lock.getHoldRange() == 0, "退出战斗应释放原锁");
                        lock.updateContacts(player.getEyePosition(), target.point(1).subtract(player.getEyePosition()));
                        helper.assertTrue(lock.getContacts().contains(target) && lock.isIdentified(target),
                                "探索模式应保留发现和识别，观察者 " + player.position() + "，目标 " + enemy.position()
                                        + "，可观测 " + host.canHoldTargetLock() + "，接触 " + lock.getContacts());
                        helper.assertTrue(lock.getLockCandidates().isEmpty() && lock.getNextCandidate() == null
                                && !lock.canUseLockKey(), "探索模式不提供可锁目标、NEXT 或锁定键操作");
                        lock.lockTarget(TargetIdentity.of(target));
                        lock.lockTarget(TargetIdentity.of(target), true);
                        helper.assertTrue(lock.target() == null && !host.canAutoAcquireTarget(target),
                                "探索模式拒绝手选和迟到的自动请求");
                    } finally {
                        ArmsCore.bindHostOf(player, null);
                        MechaCoreRegistry.removeServer(core);
                        enemy.discard();
                        player.discard();
                    }
                }).thenSucceed();
    }

    /** 观察方向一直朝 +Z。目标在准星两侧移动，清锁后再核对手瞄。 */
    @GameTest(template = "empty_platform", batch = "armsTargetLock", timeoutTicks = 600)
    public static void rightArmFollowsWeaponLockAndReturnsToSight(GameTestHelper helper) {
        var level = helper.getLevel();
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "gametest_ik_regular"), new Transform());
        // 驾驶员在旁观客户端是非本地玩家。GameTestHelper.makeMockPlayer 固定返回本地玩家。
        var player = new Player(level, BlockPos.ZERO, 0, new GameProfile(UUID.randomUUID(), "arms-observed")) {
            @Override public boolean isSpectator() { return false; }
            @Override public boolean isCreative() { return false; }
        };
        var cow = new Cow(EntityType.COW, level);
        cow.setNoGravity(true);
        cow.setNoAi(true);
        var look = new Vec3(0, 0, 1);
        var host = core.getControllerSubsystem();
        var entered = new CompletableFuture<Void>();
        var first = new CompletableFuture<Void>();
        var moved = new CompletableFuture<Void>();
        var manual = new CompletableFuture<Void>();
        var resumed = new CompletableFuture<Void>();
        var cleared = new CompletableFuture<Void>();
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(8, 180, 5));
                entered.complete(null);
            } catch (Throwable failure) {
                entered.completeExceptionally(failure);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entered.isDone(), "等待跟瞄机体入世"))
                .thenExecute(() -> {
                    entered.join();
                    player.setPos(8, 179, 5);
                    helper.assertTrue(level.addFreshEntity(player), "登记驾驶员");
                    ArmsCore.bindHostOf(player, core);
                    helper.assertTrue(MechaCoreRegistry.addServer(core, player.getId()), "登记机体");
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder().lookWorld(look).aiming(true).build());
                })
                .thenWaitUntil(() -> helper.assertTrue(core.getLogicState() != null, "等待首次物理步消费换驾重置"))
                .thenExecute(() -> core.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE))
                .thenWaitUntil(() -> helper.assertTrue(core.getOperatorMode() == OperatorMode.COMBAT, "等待战斗模式"))
                .thenExecute(() -> {
                    cow.setPos(10, 179.5, 11);
                    helper.assertTrue(level.addFreshEntity(cow), "放置偏离观察射线的目标");
                    helper.assertTrue(!host.canAutoAcquireTarget(EntityTarget.of(cow)), "不能自动锁定普通动物");
                    // 模拟旁观端处理驾驶员的广播，锁定点按独立的同步路径生效。
                    host.applyWeaponInputFromSync(player.getId(), 0b1111, look.reverse());
                    core.tickBody();
                    helper.assertTrue(!host.hasWeaponInput() && host.getWeaponTriggerMask() == 0
                            && host.getWeaponDirection().equals(look.reverse()), "旁观者保留手瞄朝向且不接管扳机");
                    host.targetLock().lockTarget(TargetIdentity.of(EntityTarget.of(cow)));
                    helper.assertTrue(host.targetLock().point(1) != null, "应锁定侧前方目标");
                    core.tickBody();
                    var expected = host.targetLock().point(1).subtract(player.getEyePosition());
                    helper.assertTrue(host.getWeaponDirection().distanceToSqr(expected) < 1e-6, "旁观跟瞄使用本端锁定点");
                    host.clearWeaponInputFromSync();
                    helper.assertTrue(host.getWeaponDirection().equals(Vec3.ZERO), "撤销广播应清除旁观持枪方向");
                    helper.assertTrue(host.acceptServerWeaponInput(player, 0, look), "接受主武器手瞄输入");
                    sampleArm(core, EntityTarget.of(cow).point(1), first);
                })
                .thenWaitUntil(() -> helper.assertTrue(first.isDone(), "等待首次跟瞄"))
                .thenExecute(() -> {
                    first.join();
                    cow.setPos(6, 179.5, 11);
                    sampleArm(core, EntityTarget.of(cow).point(1), moved);
                })
                .thenWaitUntil(() -> helper.assertTrue(moved.isDone(), "等待跟随移动目标"))
                .thenExecute(() -> {
                    moved.join();
                    host.setWeaponTrackingEnabled(false);
                    helper.assertTrue(host.targetLock().target() == EntityTarget.of(cow), "手瞄应保留锁定身份");
                    sampleArm(core, ArmAim.aimPoint(player, look), manual);
                })
                .thenWaitUntil(() -> helper.assertTrue(manual.isDone(), "等待带锁手瞄"))
                .thenExecute(() -> {
                    manual.join();
                    host.setWeaponTrackingEnabled(true);
                    sampleArm(core, EntityTarget.of(cow).point(1), resumed);
                })
                .thenWaitUntil(() -> helper.assertTrue(resumed.isDone(), "等待武器恢复跟踪"))
                .thenExecute(() -> {
                    resumed.join();
                    host.targetLock().clear();
                    sampleArm(core, ArmAim.aimPoint(player, look), cleared);
                })
                .thenWaitUntil(() -> helper.assertTrue(cleared.isDone(), "等待恢复手瞄"))
                .thenExecute(() -> {
                    try {
                        cleared.join();
                        verifyCombatAcquisition(helper, core, player);
                        helper.assertTrue(look.equals(core.getMechaControl().getConditionSnapshot().lookWorld()),
                                "切换目标不得改变玩家视线");
                    } finally {
                        ArmsCore.bindHostOf(player, null);
                        MechaCoreRegistry.removeServer(core);
                        cow.discard();
                        player.discard();
                    }
                }).thenSucceed();
    }

    /** 服务端主线程验证迟到的自动请求、归属过滤和连续扳机下的失锁。 */
    private static void verifyCombatAcquisition(GameTestHelper helper, ArmsCore core, Player player) {
        var host = core.getControllerSubsystem();
        var lock = host.targetLock();
        var first = EntityType.ZOMBIE.create(helper.getLevel());
        var second = EntityType.ZOMBIE.create(helper.getLevel());
        var third = EntityType.ZOMBIE.create(helper.getLevel());
        if (first == null || second == null || third == null) throw new AssertionError("无法创建敌对目标");
        try {
            first.setPos(player.position().add(0, 0, 3));
            second.setPos(player.position().add(1, 0, 4));
            third.setPos(player.position().add(-1, 0, 4));
            helper.assertTrue(helper.getLevel().addFreshEntity(first) && helper.getLevel().addFreshEntity(second)
                    && helper.getLevel().addFreshEntity(third), "登记三个敌对目标");
            var a = EntityTarget.of(first);
            var b = EntityTarget.of(second);
            helper.assertTrue(host.acceptServerWeaponInput(player, 0b1111, new Vec3(0, 0, 1)), "接受四路扳机");
            lock.lockTarget(TargetIdentity.of(a));
            helper.assertTrue(lock.target() == a && host.canAutoAcquireTarget(b), "手选 A 时 B 也符合自动获取条件");
            lock.lockTarget(TargetIdentity.of(b), true);
            helper.assertTrue(lock.target() == a, "迟到的自动请求不能替换已有锁定");
            host.setWeaponTrackingEnabled(false);
            helper.assertTrue(lock.target() == a && host.getWeaponTriggerMask() == 0b1111, "手瞄保留目标与持续扳机");
            first.discard();
            lock.tick();
            helper.assertTrue(lock.target() == null && host.getWeaponTriggerMask() == 0b1111, "目标消失不松扳机");
            host.setWeaponTrackingEnabled(true);
            lock.lockTarget(TargetIdentity.of(b), true);
            helper.assertTrue(lock.target() == b && host.getWeaponTriggerMask() == 0b1111,
                    "空锁允许自动重获 B，四路扳机必须保持原值");
            second.discard();
            lock.tick();
            var c = EntityTarget.of(third);
            lock.lockTarget(TargetIdentity.of(c), true);
            helper.assertTrue(lock.target() == c && host.getWeaponTriggerMask() == 0b1111,
                    "连续击毁后应立即重获 C，不能等待上一目标的重试间隔");
        } finally {
            first.discard();
            second.discard();
            third.discard();
        }
    }

    private static void sampleArm(ArmsCore core, Vec3 expected, CompletableFuture<Void> result) {
        core.tickBody();
        var eye = ((Player) core.getHost().getHostEntity()).getEyePosition();
        var held = core.getControllerSubsystem().getWeaponDirection();
        if (held.normalize().dot(expected.subtract(eye).normalize()) < .999) {
            throw new AssertionError("持枪方向未跟随锁定或手瞄 " + held + "，期望 " + expected.subtract(eye));
        }
        var weapon = core.getControllerSubsystem().getMainWeapons().getFirst().controller();
        SparkLevel.getPhysicsLevel(core.getLevel()).submitImmediateTask(PPhase.ALL, () -> {
            try {
                for (int i = 0; i < 25; i++) core.prePhysicsTick(.01f);
                var command = weapon.getTargetPosition();
                // 无地面支撑的探针会下落，允许主线程更新手瞄眼位和物理步之间的少量位移。
                if (command == null || command.distanceToSqr(expected) > .25) {
                    throw new AssertionError("武器指向与预期不符 " + command + "，预期 " + expected);
                }
                RegularFrameGameTest.checkMuzzleDirection(core, command);
                result.complete(null);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
            return null;
        });
    }

    private static void verifyLock(GameTestHelper helper, Release release) {
        var level = helper.getLevel();
        var frame = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame, new Transform());
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        Vec3 feet = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 8, 2)));
        player.setPos(feet);
        ArmsCore.bindHostOf(player, core);
        // 物理探针与玩家眼位故意分离。传感器若误用探针位置，近处的实体就无法被获取。
        var entered = enterCombat(core, new Vector3f(32f + 8f * release.ordinal(), 180f, 12f));
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entered.isDone(), "等待中枢入世"))
                .thenExecute(() -> {
                    try {
                        entered.join();
                        helper.assertTrue(core.getOperatorMode() == OperatorMode.COMBAT, "中枢应进入战斗模式");
                        helper.assertTrue(MechaCoreRegistry.addServer(core, player.getId()), "登记常规型机体");
                        checkTarget(helper, core, player, feet, release);
                    } finally {
                        ArmsCore.bindHostOf(player, null);
                        if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
                    }
                }).thenSucceed();
    }

    /** 在物理线程先消费换驾重置，再切入战斗。各用例指定独立的控制器中心。 */
    private static CompletableFuture<Void> enterCombat(ArmsCore core, Vector3f center) {
        var entered = new CompletableFuture<Void>();
        SparkLevel.getPhysicsLevel(core.getLevel()).submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(center);
                core.prePhysicsTick(.01f);
                core.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
                core.prePhysicsTick(.01f);
                entered.complete(null);
            } catch (Throwable failure) {
                entered.completeExceptionally(failure);
            }
            return null;
        });
        return entered;
    }

    private static void checkTarget(GameTestHelper helper, ArmsCore core, Player player, Vec3 feet, Release release) {
        var other = helper.makeMockPlayer(GameType.SURVIVAL);
        var cow = new Cow(EntityType.COW, helper.getLevel());
        other.setPos(feet);
        cow.setPos(feet.add(3, 0, 0));
        try {
            var host = core.getControllerSubsystem();
            helper.assertTrue(host.isControlledBy(player) && !host.isControlledBy(other)
                    && player.getEyePosition().equals(host.targetLockAnchor()), "只有当前玩家有操作权，原点应为其眼位");
            helper.assertTrue(host.isOwnTarget(EntityTarget.of(player))
                    && host.getSubPart().hitBoxes.values().stream().allMatch(host::isOwnTarget), "应排除自身和本机命中框");
            helper.assertTrue(helper.getLevel().addFreshEntity(cow), "放置侧面目标");
            var input = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(-1, 0))
                    .facingWorld(new WorldDirection(0, 1)).lookWorld(new Vec3(0, 0, 1)).interacting(true).build();
            core.writeConditionSnapshot(input);
            var target = EntityTarget.of(cow);
            var lock = host.targetLock();
            lock.lockTarget(TargetIdentity.of(target));
            Vec3 initial = lock.point(1);
            helper.assertTrue(initial != null && initial.equals(target.point(1)), "侧面目标应能通过虚拟观察者获取");
            cow.setPos(feet.add(4, 0, 0));
            host.onTick();
            helper.assertTrue(target.point(1).equals(lock.point(1)) && !initial.equals(lock.point(1)),
                    "没有新输入时，世界点应跟随目标");
            helper.assertTrue(core.getMechaControl().getConditionSnapshot().equals(input),
                    "跟踪不能覆盖移动、精瞄、观察或交互输入");
            switch (release) {
                case TRANSFER -> {
                    host.setWeaponTrackingEnabled(false);
                    ArmsCore.bindHostOf(other, core);
                    helper.assertTrue(host.isWeaponTrackingEnabled(), "驾驶员交接不继承手瞄开关");
                    helper.assertTrue(!host.isControlledBy(player) && host.isControlledBy(other), "交接后旧玩家无操作权");
                }
                case RANGE -> {
                    player.setPos(feet.add(-lock.getHoldRange(), 0, 0));
                    host.onTick();
                }
                case DISABLE -> host.setActive(false);
                case DESTROY -> {
                    host.setDurability(0);
                    host.onTick();
                }
            }
            helper.assertTrue(lock.point(1) == null && lock.getHoldRange() == 0,
                    "应清除锁定和保持距离 " + release + "，实际 " + lock.point(1) + " / " + lock.getHoldRange());
        } finally {
            ArmsCore.bindHostOf(other, null);
            cow.discard();
        }
    }
}
