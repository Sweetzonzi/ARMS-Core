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
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.level.GameType;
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

    private static void verifyLock(GameTestHelper helper, Release release) {
        var level = helper.getLevel();
        var frame = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), frame, new Transform());
        // 物理探针与玩家眼位故意分离。传感器若误用探针位置，近处的实体就无法被获取。
        var entered = new CompletableFuture<Void>();
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(32f + 8f * release.ordinal(), 180f, 12f));
                entered.complete(null);
            } catch (Throwable failure) {
                entered.completeExceptionally(failure);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(entered.isDone(), "等待中枢入世"))
                .thenExecute(() -> {
                    try {
                        entered.join();
                        checkTarget(helper, core, release);
                    } finally {
                        if (!MechaCoreRegistry.removeServer(core)) core.disposeBody();
                    }
                }).thenSucceed();
    }

    private static void checkTarget(GameTestHelper helper, ArmsCore core, Release release) {
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        var other = helper.makeMockPlayer(GameType.SURVIVAL);
        var cow = new Cow(EntityType.COW, helper.getLevel());
        Vec3 feet = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 8, 2)));
        player.setPos(feet);
        other.setPos(feet);
        cow.setPos(feet.add(3, 0, 0));
        try {
            ArmsCore.bindHostOf(player, core);
            helper.assertTrue(MechaCoreRegistry.addServer(core, player.getId()), "登记常规型机体");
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
                    ArmsCore.bindHostOf(other, core);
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
            ArmsCore.bindHostOf(player, null);
            ArmsCore.bindHostOf(other, null);
            cow.discard();
        }
    }
}
