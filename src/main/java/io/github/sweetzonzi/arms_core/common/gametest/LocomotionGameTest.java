package io.github.sweetzonzi.arms_core.common.gametest;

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
import io.github.sweetzonzi.arms_core.common.part.RootBonePose;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMolangContext;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.EVENT_TOGGLE_DRIVE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.LOCOMOTION_MODES;

/** 用完整装配验证逐侧失效、整机查询和控制器水平交接。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class LocomotionGameTest {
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
                // 输入许可取上一步的着地结果，先让控制器在临时平面上完成支撑探测。
                controller.prePhysicsTick(0.01f);
                if (!controller.isOnGround()) throw new AssertionError("未检测到测试平面");
                control.postEvent(MechaEvent.TOGGLE_DRIVE);
                core.prePhysicsTick(0.01f);
                if (control.getCurrentLocomotionMode() != LocomotionMode.DRIVE) throw new AssertionError("未进入行驶 " + control.snapshotLogicState());
                // 将根放进弹簧行程内，校验写入锚点的目标高度，避免只测到行程钳制。
                var constraint = Objects.requireNonNull(core.getBodyPhysics()).rootConstraint();
                var pose = new RootBonePose().sample(core.getRootSubPart());
                float offset = control.getLocomotion().supportOffsetY(LocomotionMode.DRIVE, pose.getRotation(), core.getControlAttr().height() / 2f);
                float targetY = controller.getPhysicsLocation(null).y + offset;
                if (!Float.isFinite(targetY)) throw new AssertionError("行驶时缺少轮底支撑");
                root.setPhysicsLocation(new Vector3f(48f, targetY + 0.03f, 12f));
                control.updateRootConstraint(constraint);
                if (!(Math.abs(constraint.anchor().getPhysicsLocation(null).y - targetY) < 0.0001f)) {
                    throw new AssertionError("根约束未使用轮底高度");
                }
                root.setLinearVelocity(new Vector3f(3f, 2f, -1f));
                core.postPhysicsTick();
                var velocity = controller.getLinearVelocity(null);
                if (velocity.x != 3f || velocity.z != -1f || velocity.y == 2f) throw new AssertionError("行驶跟随轴错误");
                control.postEvent(MechaEvent.TOGGLE_DRIVE);
                core.prePhysicsTick(0.01f);
                if (control.getCurrentLocomotionMode() != LocomotionMode.WALK) throw new AssertionError("未返回步行");
                root.setLinearVelocity(Vector3f.ZERO);
                core.postPhysicsTick();
                if (controller.getLinearVelocity(null).x != 3f) throw new AssertionError("步行仍在跟随躯干");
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
                .thenExecute(done::join).thenSucceed();
    }
}
