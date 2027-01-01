package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.gas.GameplayTagContainer;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.joints.JointEnd;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.ArmAim;
import io.github.sweetzonzi.arms_core.common.control.JointTargetPose;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.MechaRootConstraint;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaModelPreset;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimGroups;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPresenter;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPreset;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMolangContext;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMotionInputs;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyAssembly;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.arms_core.common.part.RootBonePose;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrameModule;
import io.github.sweetzonzi.arms_core.network.payload.ArmsAssemblySyncPayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreCreatePayload;
import io.github.sweetzonzi.machine_max.common.control.ServoControl;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AssemblyIK;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.JointDriverSubsystem;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.netty.buffer.Unpooled;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 验证常规型的身体组装、共用动作集、站姿和被动关节回正。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RegularFrameGameTest {
    /**
     * 服务端主线程验证混装机体的初值与多批增量按字段合并。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void assemblySyncIncludesMixedPartsAndPendingChanges(GameTestHelper helper) {
        var level = helper.getLevel();
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_wheel"), new Transform());
        var members = core.getPartMap().values().stream().flatMap(part -> part.subParts.values().stream()).toList();
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            members.forEach(ObjectManager::addDestroyableObject);
            var root = core.getRootSubPart();
            var point = members.stream().filter(member -> member.getConnector(0) != null
                    && member.getConnector(0).getIntegrity() > 0).findFirst().orElseThrow().getConnector(0);
            float integrity = point.getIntegrity();
            root.part.setStaleness(0.5f);
            point.changeIntegrity(-integrity / 2);
            float initial = root.getDurability();
            root.setDurability(initial * 0.5f);
            var packet = ArmsAssemblySyncPayload.collectChanges(core, ArmsCoreCreatePayload.NO_HOST_ENTITY,
                    List.of(MotionEvent.JUMP), false);
            var common = packet.common();
            ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, packet);
            var decoded = ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer);
            helper.assertTrue(decoded.equals(packet) && !buffer.isReadable(), "机体、子件与跳跃事件应在同一个包中完整往返");
            helper.assertTrue(common.entries().size() == members.size() && members.stream().allMatch(member ->
                    common.entries().stream().anyMatch(entry -> entry.id() == member.getId())), "机体包必须覆盖全部子件");
            var initialHead = new net.minecraft.core.Rotations(0f, 30f, 0f);
            var pending = new ArmsAssemblySyncPayload.Pending(List.of(
                    DataValue.create(ArmsCore.DATA_HEAD, initialHead),
                    DataValue.create(ArmsCore.DATA_ENERGY, 2f)));
            pending.merge(decoded);
            point.changeIntegrity(-integrity);
            var connector = ArmsAssemblySyncPayload.collectChanges(core, packet.entityId(), List.of(), false);
            helper.assertTrue(connector.common().repeatPose() && connector.common().entries().size() == 1
                            && connector.common().entries().getFirst().connectors().size() == 1,
                    "机体静止时单独变化的连接点也应随子件到达");
            pending.merge(connector);
            core.getSyncedData().set(ArmsCore.DATA_ENERGY, 17f);
            var idle = ArmsAssemblySyncPayload.collectChanges(core, packet.entityId(), List.of(MotionEvent.LAND), false);
            helper.assertTrue(idle.common().repeatPose() && idle.common().entries().isEmpty()
                            && idle.dirty().size() == 1 && idle.dirty().getFirst().id() == ArmsCore.DATA_ENERGY.id(),
                    "身体与核心静止时仍发送能量和落地事件");
            buffer.clear();
            ArmsAssemblySyncPayload.STREAM_CODEC.encode(buffer, idle);
            var repeat = ArmsAssemblySyncPayload.STREAM_CODEC.decode(buffer);
            helper.assertTrue(repeat.equals(idle) && !buffer.isReadable(), "复用标志和动作应完整往返");
            pending.merge(repeat);
            core.getSyncedData().set(ArmsCore.DATA_ENERGY, 0f);
            root.setDurability(initial);
            point.changeIntegrity(integrity);
            root.part.setStaleness(0f);
            pending.apply(core);
            helper.assertTrue(core.getSyncedData().get(ArmsCore.DATA_HEAD).equals(initialHead),
                    "等待期间未收到增量的头部朝向应保留生成初值");
            helper.assertTrue(initial > 0 && root.getDurability() == initial * 0.5f
                            && root.part.getStaleness() == 0.5f && point.getIntegrity() == 0f
                            && core.getSyncedData().get(ArmsCore.DATA_ENERGY) == 17f && repeat.applyTo(core),
                    "等待定义期间按字段保留耐久、做旧和最后一次连接点变化");
            var look = new net.minecraft.core.Rotations(0f, 90f, 0f);
            core.getSyncedData().set(ArmsCore.DATA_HEAD, look);
            var head = ArmsAssemblySyncPayload.collectChanges(core, packet.entityId(), List.of(), false);
            helper.assertTrue(head.common().repeatPose() && head.dirty().stream().anyMatch(value ->
                    value.id() == ArmsCore.DATA_HEAD.id() && value.value().equals(look)), "转头可随复用标志发送");
            core.getSyncedData().set(ArmsCore.DATA_YAW, look);
            var turn = ArmsAssemblySyncPayload.collectChanges(core, packet.entityId(), List.of(), false);
            helper.assertTrue(!turn.common().repeatPose() && turn.common().entries().size() == members.size()
                    && ArmsCore.containsPose(turn.dirty()), "仅核心转向也必须带全体位姿");
            var reset = ArmsAssemblySyncPayload.collectChanges(core, packet.entityId(), List.of(), true);
            helper.assertTrue(!reset.common().repeatPose() && reset.common().entries().size() == members.size()
                    && ArmsCore.containsPose(reset.dirty()), "复位应同时重建核心和身体位姿");
            helper.assertTrue(!new ArmsAssemblySyncPayload(packet.entityId(), repeat.common(), turn.dirty(),
                    List.of(), false).applyTo(core), "复用包不能携带核心位姿");
            var progress = new AssemblySync.Progress(0.5f, 0, true);
            var invalid = new AssemblySync.Entry(root.getId(), List.of(), List.of(), null, progress);
            helper.assertTrue(!new AssemblySync(core.getAssemblyId(), List.of(invalid))
                    .applyTo(core, core.getSyncedData(), List.of()), "机体专属部件不能接收普通部件制造状态");
            helper.succeed();
        } finally {
            buffer.release();
            members.forEach(ObjectManager::removeDestroyableObject);
            core.disposeBody();
        }
    }

    /** 同一次起跳广播中，无本地动画的部件应使用标准集，常规型应保留含小腿甲的本地动作。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 300)
    public static void humanoidAnimationFallback(GameTestHelper helper) {
        var level = helper.getLevel();
        var bare = ArmsCore.fromFrame(level, UUID.randomUUID(), ArmsCore.DEFAULT_FRAME_ID, new Transform());
        var regular = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_wheel"), new Transform());
        var standard = OAnimationSet.getOrEmpty(MechaModelPreset.HUMANOID_ANIMATIONS);
        var local = regular.getCorePart().getAnimController().getOriginAnimations();
        var done = new CompletableFuture<Void>();
        var physics = SparkLevel.getPhysicsLevel(level);
        physics.submitImmediateTask(PPhase.ALL, () -> {
            try {
                // 只挂两个部件，排除 AllBody 的中央动画集对回退判据的干扰。
                var variables = new StateVariableContainer();
                MechaStateActions.writePostureFlags(variables, Posture.AIR);
                variables.set(MechaStateVariableKeys.AIR_CONFIRMED, true);
                MechaStateActions.writeVerticalFlags(variables, Vertical.JUMP_BOOST);
                var presenter = new MechaAnimPresenter(variables, new GameplayTagContainer());
                presenter.attach(List.of(bare.getCorePart(), regular.getCorePart()));
                presenter.progress(1f / physics.getTps());
                // 动画入层是排队任务，等两个目标都完成入层再按对象身份检查来源。
                physics.submitImmediateTask(PPhase.ALL, () -> {
                    try {
                        checkJumpSource(bare.getCorePart(), standard);
                        checkJumpSource(regular.getCorePart(), local);
                        checkAirLoop(bare.getCorePart(), standard);
                        checkAirLoop(regular.getCorePart(), local);
                        done.complete(null);
                    } catch (RuntimeException | Error error) {
                        done.completeExceptionally(error);
                    }
                    return null;
                });
            } catch (RuntimeException | Error error) {
                done.completeExceptionally(error);
            }
            return null;
        });
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待起跳动画入层"))
                .thenExecute(() -> {
                    try {
                        done.join();
                    } finally {
                        bare.disposeBody();
                        regular.disposeBody();
                    }
                }).thenSucceed();
    }

    /** 按引擎实际采样检查循环接缝。首个关键帧晚于零时刻时，首尾关键帧值相等也可能跳变。 */
    private static void checkAirLoop(AbstractPart<?> part, OAnimationSet set) {
        for (var name : List.of("jump", "fly", "drive_idle_jump_loop")) {
            var clip = set.getAnimation(name);
            if (clip == null) continue;
            var instance = new AnimInstance(part, clip);
            instance.setTime(clip.getAnimationLength());
            if (instance.getTypedTime() != 0f) throw new AssertionError(name + " 应循环播放");
            for (var entry : clip.getBones().entrySet()) {
                var track = entry.getValue();
                var last = track.getAnimRotAt(clip.getAnimationLength(), instance);
                var first = track.getAnimRotAt(instance.getTypedTime(), instance);
                if (last.distance(first) > 1e-4f) {
                    throw new AssertionError(name + " " + entry.getKey() + " 循环处旋转跳变 " + last + " → " + first);
                }
            }
        }
    }

    /** 同名动作只应有一份实例，不能把标准动作叠加到部件动作上。 */
    private static void checkJumpSource(AbstractPart<?> part, OAnimationSet expected) {
        var layer = part.getAnimController().getLayers().get(MechaAnimGroups.LOCOMOTION);
        if (layer == null || layer.snapshotAnimations().size() != 1
                || layer.snapshotAnimations().iterator().next().getOrigin() != expected.getValidAnimation("jump")) {
            throw new AssertionError(part.uuid + " 起跳动作来源不符");
        }
    }

    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 3000)
    public static void regularFramesAssemble(GameTestHelper helper) {
        var ordinary = checkFrame(helper, "regular", false);
        var wheels = checkFrame(helper, "regular_wheel", true);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ordinary.isDone() && wheels.isDone(),
                        "等待常规型关节回正和卸载，物理步 " + SparkLevel.getPhysicsLevel(helper.getLevel()).getTickCount()))
                .thenExecute(() -> {
                    double plainKnee = ordinary.join();
                    double wheelKnee = wheels.join();
                    helper.assertTrue(plainKnee < -1.0 && wheelKnee < -1.0 && Math.abs(plainKnee - wheelKnee) < 0.05,
                            "普通腿与轮足在 run 首帧应给出一致的向后屈膝目标，plain=" + plainKnee + "° wheel=" + wheelKnee + "°");
                })
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 300)
    public static void regularDriveRootPose(GameTestHelper helper) {
        var walk = sampleDrivePose(helper, "drive_walk", 28f);
        var run = sampleDrivePose(helper, "drive_run", 32f);
        var sprint = sampleDrivePose(helper, "drive_sprint", 36f);
        var idle = sampleDrivePose(helper, "drive_idle", 40f);
        var done = CompletableFuture.allOf(idle, walk, run, sprint);
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待轮足首帧采样和卸载"))
                .thenExecute(() -> {
                    float idleY = idle.join();
                    float walkY = walk.join();
                    float runY = run.join();
                    float sprintY = sprint.join();
                    helper.assertTrue(sprintY < idleY && walkY < idleY && runY < walkY,
                            "行驶高速姿态应相对静止压低支撑根高，idle=" + idleY
                                    + " walk=" + walkY + " run=" + runY + " sprint=" + sprintY);
                }).thenSucceed();
    }

    private static CompletableFuture<Float> sampleDrivePose(GameTestHelper helper, String clip, float x) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_wheel");
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        var result = new CompletableFuture<Float>();
        try {
            enterFirstFrame(driverAt(core, "waist_socket"), clip);
            for (String side : List.of("left", "right")) {
                enterFirstFrame(driverAt(core, side + "_wheel_knee_socket"), clip);
            }
            var level = SparkLevel.getPhysicsLevel(helper.getLevel());
            level.submitImmediateTask(PPhase.ALL, () -> {
                try {
                    core.enterPhysicsSpace(new Vector3f(x, 180f, 12f));
                    core.getPartMap().values().forEach(part -> part.onPrePhysicsTick());
                    if (!clip.equals("drive_idle")) checkDriveTarget(core, clip);
                    float supportOffset = checkWheelSupport(core, clip);
                    if (!clip.equals("drive_idle")) checkDriveLean(core, clip, 1f / level.getTps());
                    core.getCorePart().getAnimController().stopAllAnimation();
                    // Stop 与检查排在同一物理队列。退出过渡结束后，下一步应回到绑定姿态。
                    level.submitImmediateTask(PPhase.ALL, () -> {
                        try {
                            core.getCorePart().onPrePhysicsTick();
                            var base = MechaRootConstraint.bodyTarget(core.getBody().getTransform(null),
                                    core.getBody().syncState().offsetY());
                            var target = MyMath.combine(new RootBonePose().sample(core.getRootSubPart()), base, new Transform());
                            if (core.getCorePart().getAnimController().isPlayingAnim()
                                    || !(base.getTranslation().distance(target.getTranslation()) < 1e-5f)
                                    || !(Math.abs(MyQuaternion.dot(base.getRotation(), target.getRotation())) > 0.999999)) {
                                throw new AssertionError(clip + " 退出后根姿态未复位");
                            }
                            result.complete(supportOffset);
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
        } catch (RuntimeException | Error error) {
            result.completeExceptionally(error);
        }
        return result.handle((ignored, error) -> core.disposeBody())
                .thenCompose(released -> released).thenApply(ignored -> result.join());
    }

    private static float checkWheelSupport(ArmsCore core, String clip) {
        for (String side : List.of("left", "right")) {
            driverAt(core, side + "_hip_socket").onPostAnimationPhysicsTick();
            driverAt(core, side + "_wheel_knee_socket").onPostAnimationPhysicsTick();
        }
        var root = core.getRootSubPart();
        var rotation = new RootBonePose().sample(root).getRotation();
        var assembly = core.getMechaControl().getLocomotion();
        float halfHeight = core.getControlAttr().height() / 2f;
        float offset = assembly.supportOffsetY(LocomotionMode.DRIVE, rotation, halfHeight);
        if (!Float.isFinite(offset) || !(offset < 0f && offset > -halfHeight)) {
            throw new AssertionError(clip + " 相对根高度应在 (-halfHeight, 0) 内，实际 " + offset);
        }
        return offset;
    }

    /** 固定动画时间与目标偏航，验证压弯速率限幅、单调性、符号方向、左右对称与饱和上限。 */
    private static void checkDriveLean(ArmsCore core, String clip, float dt) {
        var root = core.getRootSubPart();
        var torso = core.getCorePart();
        var inputs = new MechaMotionInputs(torso.getMechaMolangContext());
        var pose = new RootBonePose();
        var inverseStraight = pose.sample(root).getRotation().inverse();
        var savedAngular = root.body.getAngularVelocity(null);
        var savedLinear = core.getBody().getLinearVelocity(null);
        var left = driverAt(core, "left_wheel_knee_socket");
        var right = driverAt(core, "right_wheel_knee_socket");
        double straightKnees = kneeBend(right) - kneeBend(left);
        float g = 9.80665f;
        record Sample(double lean, double roll, double kneeDelta) {}
        java.util.function.BiFunction<Float, Float, Sample> settle = (speed, rightRadPerSec) -> {
            core.getBody().setLinearVelocity(new Vector3f(0, 0, speed));
            root.body.setAngularVelocity(new Vector3f(0, -rightRadPerSec, 0));
            for (int i = 0; i < Math.ceil(1f / dt); i++) {
                double before = torso.getMechaMolangContext().queryDriveLean();
                inputs.updateServerInputs(core.getBody(), root.body, dt, false);
                double after = torso.getMechaMolangContext().queryDriveLean();
                if (Math.abs(after - before) > 150 * dt + 1e-5) {
                    throw new AssertionError(clip + " 压弯变化过快 " + before + "° → " + after + "°");
                }
            }
            var source = torso.getMechaMolangContext();
            for (var part : core.getPartMap().values()) {
                if (part.getMolangContext() instanceof MechaMolangContext context) context.copyCoreValuesFrom(source);
                part.onPrePhysicsTick();
            }
            var delta = pose.sample(root).getRotation().mult(inverseStraight);
            double roll = Math.toDegrees(2 * Math.atan2(delta.getZ(), delta.getW()));
            double kneeDelta = kneeBend(right) - kneeBend(left) - straightKnees;
            return new Sample(source.queryDriveLean(), roll, kneeDelta);
        };
        try {
            // 原地转向与直线高速均不压弯
            for (var zero : List.of(settle.apply(0f, 2f), settle.apply(10f, 0f))) {
                if (!(Math.abs(zero.lean()) < 0.05 && Math.abs(zero.roll()) < 0.05 && Math.abs(zero.kneeDelta()) < 0.1)) {
                    throw new AssertionError(clip + " 无横向加速度时不应压弯：" + zero);
                }
            }
            // 同速增大角速度：压弯、躯干侧倾、双膝差均按正确方向单调增长，高速高角速度饱和于 45°
            Sample gentleRight = settle.apply(g, 0.5f);
            Sample strongRight = settle.apply(g, 1.0f);
            Sample maxRight = settle.apply(g, 3.0f);
            Sample gentleLeft = settle.apply(g, -0.5f);
            Sample maxLeft = settle.apply(g, -3.0f);
            if (!(gentleRight.lean() > 0 && strongRight.lean() > gentleRight.lean()
                    && Math.abs(maxRight.lean() - 45.0) < 0.05
                    && gentleRight.roll() < 0 && strongRight.roll() < gentleRight.roll()
                    && maxRight.roll() < strongRight.roll()
                    && gentleRight.kneeDelta() > 0 && strongRight.kneeDelta() > gentleRight.kneeDelta()
                    && maxRight.kneeDelta() > strongRight.kneeDelta())) {
                throw new AssertionError(clip + " 右转压弯方向或单调性异常：" + gentleRight + " / " + strongRight + " / " + maxRight);
            }
            // 左右对称：反向转向使压弯量、根侧倾与双膝屈曲差对称反号
            if (!(Math.abs(gentleLeft.lean() + gentleRight.lean()) < 0.05
                    && Math.abs(gentleLeft.roll() + gentleRight.roll()) < 0.05
                    && Math.abs(gentleLeft.kneeDelta() + gentleRight.kneeDelta()) < 0.1
                    && Math.abs(maxLeft.lean() + 45.0) < 0.05
                    && Math.abs(maxLeft.roll() + maxRight.roll()) < 0.05
                    && Math.abs(maxLeft.kneeDelta() + maxRight.kneeDelta()) < 0.1)) {
                throw new AssertionError(clip + " 左右压弯不对称：" + gentleLeft + " vs " + gentleRight);
            }
        } finally {
            core.getBody().setLinearVelocity(savedLinear);
            root.body.setAngularVelocity(savedAngular);
        }
    }

    private static double kneeBend(JointDriverSubsystem driver) {
        driver.onPostAnimationPhysicsTick();
        return -Math.toDegrees(driver.connector.animationTarget(3));
    }

    private static void checkDriveTarget(ArmsCore core, String clip) {
        var base = MechaRootConstraint.bodyTarget(core.getBody().getTransform(null),
                core.getBody().syncState().offsetY());
        var target = MyMath.combine(new RootBonePose().sample(core.getRootSubPart()), base, new Transform());
        var q = base.getRotation().inverse().mult(target.getRotation());
        var body = new Quaternionf(q.getX(), q.getY(), q.getZ(), q.getW());
        if (!(base.getTranslation().distance(target.getTranslation()) > 1e-3f
                || Math.abs(MyQuaternion.dot(base.getRotation(), target.getRotation())) < 0.9999f)) {
            throw new AssertionError(clip + " 首帧采样应相对绑定姿态产生根位姿变化");
        }
        // 腰、颈取真实伺服目标，核对合成后的头部前向有限且未倒仰。
        for (var socket : List.of("waist_socket", "neck_socket")) {
            var driver = driverAt(core, socket);
            driver.onPostAnimationPhysicsTick();
            var joint = driver.connector.joint;
            body.rotateZYX(joint.get(MotorParam.ServoTarget, 5), -joint.get(MotorParam.ServoTarget, 4),
                    joint.get(MotorParam.ServoTarget, 3));
        }
        var forward = body.transform(new org.joml.Vector3f(0, 0, -1));
        double pitch = Math.toDegrees(Math.asin(Math.clamp(forward.y, -1f, 1f)));
        if (!Double.isFinite(pitch) || Math.abs(pitch) > 45.0) {
            throw new AssertionError(clip + " 头部俯仰目标超出合理范围：" + pitch + "°");
        }
    }

    private static CompletableFuture<Double> checkFrame(GameTestHelper helper, String name, boolean wheeled) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, name);
        var frame = ArmsFrameModule.INSTANCE.get(false, id);
        helper.assertTrue(frame != null, id + " 未发布");
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        try {
            var parts = core.getPartMap().values();
            var bodies = parts.stream().flatMap(part -> part.subParts.values().stream()).toList();
            helper.assertTrue(parts.size() == 5 && core.getBodyLinks().size() == 4
                            && bodies.size() == (wheeled ? 13 : 11)
                            && core.getCorePart().rootSubPart.name.equals("abdomen"),
                    id + " 应以腹部为锚点，双臂和双腿经肩、髋接入躯干");
            helper.assertTrue(core.getSubsystemController().getAllSubsystems().stream()
                            .filter(JointDriverSubsystem.class::isInstance).count() == 10,
                    id + " 应有腰、颈、双肩、双肘、双髋和双膝驱动");
            var controller = core.getControllerSubsystem();
            var runtime = core.getMechaControl();
            helper.assertTrue(core.getRootSubPart() == core.getCorePart().subParts.get("abdomen")
                            && runtime == controller.getRuntime()
                            && runtime.getLocomotion().reference() == core.getRootSubPart()
                            && runtime.getAttr() == core.getControlAttr(),
                    id + " 的运动参考根应是选中中枢的安装宿主，且运行时只由该中枢持有");
            long joints = bodies.stream().flatMap(body -> body.connectors.values().stream())
                    .map(connector -> connector.joint).filter(Objects::nonNull).distinct().count();
            helper.assertTrue(joints == bodies.size() - 1, id + " 身体关节数量与刚体数量不符");
            int expected = LocomotionMode.WALK.bit() | (wheeled ? LocomotionMode.DRIVE.bit() : 0);
            helper.assertTrue(core.getAvailableLocomotionModes() == expected, id + " 行动能力与腿部不符");
            var bones = bodies.stream().flatMap(body -> body.getBones().keySet().stream()).toList();
            helper.assertTrue(bones.stream().distinct().count() == bones.size(), id + " 存在多个刚体共用的可见骨骼");
            for (var side : List.of("Left", "Right")) {
                helper.assertTrue(bones.contains(side + "LowerLeg") != wheeled
                                && bones.contains(side + "LowerLegArmor") == wheeled
                                && bones.contains(side + "LegArmor") == wheeled,
                        id + " 大腿侧甲或小腿分支显隐有误");
            }
            for (var part : parts) {
                var set = part.getAnimController().getOriginAnimations();
                for (var clip : List.of("idle", "walk", "walk_left", "walk_right", "walk_back", "run", "sprint",
                        "drive_idle", "drive_walk", "drive_run", "drive_sprint",
                        "drive_idle_jump_start", "drive_idle_jump_loop", "drive_idle_jump_end")) {
                    helper.assertTrue(set != null && set.getAnimation(clip) != null, id + " 缺少动作 " + clip);
                }
            }
            var standard = OAnimationSet.getOrEmpty(MechaModelPreset.HUMANOID_ANIMATIONS);
            var local = core.getCorePart().getAnimController().getOriginAnimations();
            for (var clip : List.of("idle", "walk", "run", "jump", "fly", "sneak", "sneaking",
                    "elytra_fly", "swim", "swim_stand")) {
                var base = standard.getValidAnimation(clip).getBones();
                var adapted = local.getValidAnimation(clip).getBones();
                for (var side : List.of("Left", "Right")) {
                    var shin = side + "LowerLeg";
                    helper.assertTrue(base.containsKey(shin) && adapted.containsKey(shin)
                                    && adapted.containsKey(shin + "Armor") && adapted.containsKey(side + "Foot"),
                            id + " 的 " + clip + " 缺少 " + side + " 腿部轨道");
                }
            }
            var assembly = core.getMechaControl().getLocomotion();
            var rotation = new com.jme3.math.Quaternion();
            float walkY = assembly.supportOffsetY(LocomotionMode.WALK, rotation, MechaBodyPreset.HALF_TOTAL);
            float driveY = assembly.supportOffsetY(LocomotionMode.DRIVE, rotation, MechaBodyPreset.HALF_TOTAL);
            helper.assertTrue(Float.isFinite(walkY) && (wheeled ? walkY == driveY : Float.isNaN(driveY)),
                    id + " 支撑项未按模式绑定");
            var result = sampleKneeAndRelease(helper, core, wheeled);
            return result.handle((angle, failure) -> core.disposeBody())
                    .thenCompose(released -> released).thenApply(ignored -> result.join());
        } catch (RuntimeException | Error error) {
            core.disposeBody();
            throw error;
        }
    }

    /** 在同一物理任务内隔离求解器，直接核对抬臂时送入 Bullet 的肩、肘力矩及离地释放。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 300)
    public static void supportedArmCompensatesGravityEveryStep(GameTestHelper helper) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        var shoulder = driverAt(core, "right_shoulder_socket");
        var elbow = driverAt(core, "right_elbow_socket");
        enterFirstFrame(shoulder, "run");
        enterFirstFrame(elbow, "run");
        var result = new CompletableFuture<Void>();
        var physics = SparkLevel.getPhysicsLevel(helper.getLevel());
        physics.submitImmediateTask(PPhase.ALL, () -> {
            var floor = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(2, .5f, 2)), 0f);
            floor.setCollisionGroup(CollisionGroups.TERRAIN);
            try {
                core.enterPhysicsSpace(new Vector3f(160, 180, 12));
                core.prePhysicsTick(.01f);
                var upper = shoulder.connector.joint.getBodyB();
                var lower = elbow.connector.joint.getBodyB();
                floor.setPhysicsLocation(core.getBody().getPhysicsLocation(null)
                        .addLocal(0, -core.getControlAttr().height() * .5f - .5f, 0));
                physics.getWorld().addCollisionObject(floor);
                var root = Objects.requireNonNull(core.getBodyPhysics()).rootConstraint();
                Runnable step = () -> {
                    upper.clearForces();
                    lower.clearForces();
                    core.prePhysicsTick(.01f);
                };
                // 动画目标固定。测初始姿态，再绕肩抬起整条手臂并保持两步。
                step.run();
                checkGravityTorque(elbow, lower);
                checkGravityTorque(shoulder, upper, lower);
                var pivot = worldPivotB(shoulder.connector.joint);
                var lift = new Quaternion().fromAngleNormalAxis((float) Math.PI / 2, Vector3f.UNIT_X);
                for (var body : List.of(upper, lower)) {
                    var arm = body.getPhysicsLocation(null).subtractLocal(pivot);
                    body.setPhysicsLocation(MyQuaternion.rotate(lift, arm, arm).addLocal(pivot));
                    body.setPhysicsRotation(lift.mult(body.getPhysicsRotation(null)));
                }
                for (int i = 0; i < 2; i++) {
                    step.run();
                    if (!root.isSupporting()) throw new AssertionError("根约束未承重");
                    checkGravityTorque(elbow, lower);
                    checkGravityTorque(shoulder, upper, lower);
                }
                // 被动前臂的自重仍由肩承担。
                elbow.setActive(false);
                step.run();
                if (lower.totalAppliedTorque(null).lengthSquared() > 1e-8f) {
                    throw new AssertionError("肘部驱动释放后仍在施力");
                }
                checkGravityTorque(shoulder, upper, lower);
                elbow.setActive(true);
                floor.setPhysicsLocation(new Vector3f(160, 160, 12));
                step.run();
                if (root.isSupporting() || upper.totalAppliedTorque(null).lengthSquared() > 1e-8f
                        || lower.totalAppliedTorque(null).lengthSquared() > 1e-8f) {
                    throw new AssertionError("离地后应停止重力补偿");
                }
                result.complete(null);
            } catch (RuntimeException | Error error) {
                result.completeExceptionally(error);
            } finally {
                if (floor.isInWorld()) physics.getWorld().removeCollisionObject(floor);
            }
            return null;
        });
        var done = result.handle((ignored, error) -> core.disposeBody())
                .thenCompose(released -> released).thenApply(ignored -> result.join());
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待重力补偿检查和卸载"))
                .thenExecute(done::join).thenSucceed();
    }

    private static Vector3f worldPivotB(New6Dof joint) {
        var b = joint.getBodyB();
        var offset = joint.getFrameTransform(JointEnd.B, null).getTranslation();
        return MyQuaternion.rotate(b.getPhysicsRotation(null), offset, offset).addLocal(b.getPhysicsLocation(null));
    }

    /** 直接对各段重力取矩。累加子树收到的力矩时，内部关节的作用与反作用相消。 */
    private static void checkGravityTorque(JointDriverSubsystem driver, PhysicsRigidBody... bodies) {
        var pivot = worldPivotB(driver.connector.joint);
        var expected = new Vector3f();
        var applied = new Vector3f();
        for (var body : bodies) {
            var weight = body.getGravity(null).multLocal(body.getMass());
            expected.addLocal(pivot.subtract(body.getPhysicsLocation(null)).cross(weight));
            applied.addLocal(body.totalAppliedTorque(null));
        }
        if (!(expected.length() > .5f && applied.distance(expected) < .002f)) {
            throw new AssertionError(driver.connector.name + " 重力补偿应为 " + expected + " 实际 " + applied);
        }
    }

    /** 采样左膝和左肘的 run 首帧，检查轮足髋部目标，释放驱动后核对自然姿态。 */
    private static CompletableFuture<Double> sampleKneeAndRelease(GameTestHelper helper, ArmsCore core, boolean wheeled) {
        var knee = driverAt(core, wheeled ? "left_wheel_knee_socket" : "left_knee_socket");
        var hip = driverAt(core, "left_hip_socket");
        var elbow = driverAt(core, "left_elbow_socket");
        enterFirstFrame(elbow, "run");
        enterFirstFrame(knee, "run");
        if (wheeled) enterFirstFrame(hip, "drive_idle");
        var result = new CompletableFuture<Double>();
        // 与 enter 同一队列，确保先处理启动事件，再采样首帧和关节目标。
        var physics = SparkLevel.getPhysicsLevel(helper.getLevel());
        physics.submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(wheeled ? 20f : 24f, 180f, 12f));
                // 独立量取刚体碰撞盒最低点与控制器底面，核对初次布放按实际支撑几何对齐。
                double lowest = core.getPartMap().values().stream()
                        .flatMap(part -> part.subParts.values().stream())
                        .mapToDouble(sub -> sub.body.boundingBox(null).getMin(null).y).min().orElseThrow();
                double footGap = lowest - (core.getBody().getPhysicsLocation(null).y - MechaBodyPreset.HALF_TOTAL);
                // Bullet 碰撞体边界含约 4 cm 的接触边距，独立读数按同一量级留出容差。
                if (Math.abs(footGap) > 0.05f) {
                    throw new AssertionError((wheeled ? "轮足" : "普通腿") + " 初次布放足底/轮底高度偏差 " + footGap + " m");
                }
                checkElbowDrive(elbow);
                double angle = driveAndRelease(knee, 1)[0];
                if (wheeled) {
                    // drive_idle 的左髋三轴均应给出有限非零伺服目标
                    double[] target = driveAndRelease(hip, 3);
                    if (!(Double.isFinite(target[0]) && Double.isFinite(target[1]) && Double.isFinite(target[2])
                            && Math.abs(target[0]) > 1.0 && Math.abs(target[1]) > 1.0 && Math.abs(target[2]) > 1.0)) {
                        throw new AssertionError("轮足左髋三轴目标异常 " + java.util.Arrays.toString(target));
                    }
                }

                // 单独测量弹簧回正。核心固定，肢体不受重力，也不推进新的动画。
                core.getPartMap().values().forEach(part -> part.subParts.values().forEach(
                        sub -> sub.body.setGravity(Vector3f.ZERO)));
                physics.submitDelayedTask(PPhase.POST, Math.round(5.5f * physics.getTps()), () -> {
                    try {
                        checkPassivePose(core, wheeled);
                        result.complete(angle);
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
        return result;
    }

    /** 低持枪不干预，出膛后在腰射姿态下跟瞄。 */
    @GameTest(template = "empty_platform", batch = "armsAim", timeoutTicks = 400)
    public static void rightArmUsesCombatPose(GameTestHelper helper) {
        checkCombatAim(helper, "gametest_ik_regular", 76, new Vec3(0, .1, 1), false, CombatPose.HIP);
    }

    /** 正后方腰射时默认素体用持枪动画独立驱动肩肘，开火后回到同一持枪方向。 */
    @GameTest(template = "empty_platform", batch = "armsAim", timeoutTicks = 400)
    public static void regularFiresBehindWithoutArmIk(GameTestHelper helper) {
        checkCombatAim(helper, "regular", 108, new Vec3(0, 0, -1), false, CombatPose.HIP);
    }

    /** 轮足与双足使用同一套持枪采样，俯仰目标由观察方向提供。 */
    @GameTest(template = "empty_platform", batch = "armsAim", timeoutTicks = 400)
    public static void wheelAimsWithoutArmIk(GameTestHelper helper) {
        checkCombatAim(helper, "gametest_ik_off_regular_wheel", 116, new Vec3(0, 1, 1), false, CombatPose.AIM);
    }

    /** 双足和轮足精瞄都以手部跟瞄补偿动画剩余误差。 */
    @GameTest(template = "empty_platform", batch = "armsAim", timeoutTicks = 400)
    public static void regularAssistsAimTowardLeft(GameTestHelper helper) {
        checkCombatAim(helper, "regular", 124, new Vec3(1, 0, .2), false, CombatPose.AIM);
    }

    @GameTest(template = "empty_platform", batch = "armsAim", timeoutTicks = 400)
    public static void wheelAssistsAimTowardRight(GameTestHelper helper) {
        checkCombatAim(helper, "regular_wheel", 132, new Vec3(-1, 0, .2), false, CombatPose.AIM);
    }

    /** 平视远处时验证持枪层及素体选用的瞄准方式。 */
    @GameTest(template = "empty_platform", batch = "armsAim", timeoutTicks = 400)
    public static void regularHoldsGunOnLevelSightLine(GameTestHelper helper) {
        checkCombatAim(helper, "gametest_ik_regular", 100, new Vec3(0, 0, 1), false, CombatPose.AIM);
    }

    /** 近处斜向目标能区分从肩和从炮口出发的两条射线。 */
    @GameTest(template = "empty_platform", batch = "armsAim", timeoutTicks = 400)
    public static void wheelArmUsesCombatPoseNearBlock(GameTestHelper helper) {
        checkCombatAim(helper, "gametest_ik_regular_wheel", 92, new Vec3(-.4, -.25, 1), true, CombatPose.AIM);
    }

    private static void checkCombatAim(GameTestHelper helper, String frame, int x, Vec3 look, boolean near,
                                       CombatPose expected) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, frame);
        var arm = Objects.requireNonNull(ArmsFrameModule.INSTANCE.get(false, id)).aimArm().orElseThrow();
        float weight = arm.weights().weight(expected);
        boolean ik = weight > 0;
        boolean assist = ik && weight < 1;
        if (frame.startsWith("gametest_ik_off_")) helper.assertTrue(!arm.ik(), "纯动画夹具应关闭肩肘 IK");
        else if (frame.startsWith("gametest_ik_")) helper.assertTrue(weight == 1, "跟瞄夹具应使用完整权重");
        else helper.assertTrue(arm.weights().hip() == 0 && arm.weights().aim() > 0 && arm.weights().aim() < 1,
                    frame + " 应保留腰射动画并仅辅助精瞄");
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        var player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.setPos(x, 179, 12);
        ArmsCore.bindHostOf(player, core);
        var input = MechaConditionSnapshot.builder().lookWorld(look.normalize()).aiming(false).build();
        core.writeConditionSnapshot(input);
        var level = SparkLevel.getPhysicsLevel(helper.getLevel());
        var prepared = new CompletableFuture<Void>();
        var raised = new CompletableFuture<Vec3>();
        var aimed = new CompletableFuture<Void>();
        var exited = new CompletableFuture<Void>();
        var released = new CompletableFuture<Void>();
        var disposed = released.handle((ok, error) -> core.disposeBody()).thenCompose(future -> future);
        level.submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(x, 180, 12));
                // 首步发布初始逻辑快照并落稳姿态，随后投递战斗模式切换。
                for (int i = 0; i < 3; i++) core.prePhysicsTick(.01f);
                core.getMechaControl().postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
                for (int i = 0; i < 3; i++) core.prePhysicsTick(.01f);
                if (core.getOperatorMode() != OperatorMode.COMBAT) {
                    throw new AssertionError("中枢未进入战斗模式：" + core.getOperatorMode()
                            + "，快照=" + core.getLogicState());
                }
                prepared.complete(null);
            } catch (Throwable error) {
                prepared.completeExceptionally(error);
            }
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(prepared.isDone(), "等待进入战斗模式"))
                .thenExecute(() -> {
                    prepared.join();
                    // 近靶仅存在于主线程采样时，物理线程消费同一份命中点快照。
                    var eye = player.getEyePosition();
                    Vec3 sight;
                    if (near) {
                        var block = BlockPos.containing(eye.add(look.scale(2)));
                        var world = helper.getLevel();
                        helper.assertTrue(world.isEmptyBlock(block), "近靶须放在空处");
                        try {
                            world.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
                            sight = ArmAim.aimPoint(player, input.lookWorld());
                            helper.assertTrue(sight.distanceTo(eye) < 3, "瞄准射线未碰到近靶");
                            core.tickBody();
                        } finally {
                            world.removeBlock(block, false);
                        }
                    } else {
                        sight = eye.add(input.lookWorld().scale(ArmAim.VIEW_RANGE));
                        core.tickBody();
                    }
                    level.submitImmediateTask(PPhase.ALL, () -> {
                        try {
                            var shoulder = driverAt(core, "right_shoulder_socket");
                            var elbow = driverAt(core, "right_elbow_socket");
                            for (int i = 0; i < 30; i++) core.prePhysicsTick(.01f);
                            checkHoldGun(core, MechaAnimPreset.READY);
                            checkAimContribution(shoulder, false);
                            checkAimContribution(elbow, false);
                            if (assist && LocomotionMode.DRIVE.availableIn(core.getLogicState().availableModes())) {
                                core.postEvent(MechaEvent.TOGGLE_DRIVE);
                            }
                            if (expected == CombatPose.HIP) core.getMechaControl().onMainWeaponShot();
                            else core.writeConditionSnapshot(input.toBuilder().aiming(true).build());
                            core.prePhysicsTick(.01f);
                            raised.complete(sight);
                        } catch (Throwable error) {
                            raised.completeExceptionally(error);
                        }
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(raised.isDone(), "等待举枪和姿态切换"))
                .thenExecute(() -> {
                    var sight = raised.join();
                    // 仅精瞄时开启的手臂在收到精瞄输入后才采样手瞄点。
                    if (ik && arm.weights().hip() == 0) core.tickBody();
                    level.submitImmediateTask(PPhase.ALL, () -> {
                        try {
                            double before = core.getBody().getCurrentYaw();
                            checkRaisedArm(core, expected, sight, weight);
                            if (assist && LocomotionMode.DRIVE.availableIn(core.getLogicState().availableModes())) {
                                if (core.getMechaControl().getCurrentLocomotionMode() != LocomotionMode.DRIVE
                                        || Math.abs(core.getBody().getCurrentYaw() - before) > 1e-5) {
                                    throw new AssertionError("轮足精瞄不应驱动车头转向");
                                }
                            }
                            if (assist) {
                                core.writeConditionSnapshot(input);
                                core.getMechaControl().onMainWeaponShot();
                                core.prePhysicsTick(.01f);
                                if (core.getLogicState().combatPose() != CombatPose.HIP) {
                                    throw new AssertionError("精瞄松开并出膛时应切到腰射");
                                }
                                checkAimContribution(driverAt(core, "right_shoulder_socket"), false);
                                checkAimContribution(driverAt(core, "right_elbow_socket"), false);
                            }
                            aimed.complete(null);
                        } catch (Throwable error) {
                            aimed.completeExceptionally(error);
                        }
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(aimed.isDone(), "等待右臂战斗跟瞄姿态"))
                .thenExecute(() -> {
                    aimed.join();
                    core.getMechaControl().postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
                    level.submitImmediateTask(PPhase.ALL, () -> {
                        try {
                            core.prePhysicsTick(.01f);
                            if (core.getOperatorMode() != OperatorMode.EXPLORE) {
                                throw new AssertionError("中枢未退出战斗模式：" + core.getOperatorMode());
                            }
                            exited.complete(null);
                        } catch (Throwable error) {
                            exited.completeExceptionally(error);
                        }
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(exited.isDone(), "等待退出战斗模式"))
                .thenExecute(() -> {
                    exited.join();
                    // 全量精瞄使用渐出，辅助精瞄用例已切到纯动画腰射。
                    core.tickBody();
                    level.submitImmediateTask(PPhase.ALL, () -> {
                        try {
                            var shoulder = driverAt(core, "right_shoulder_socket");
                            var shoulderStart = aimTargets(shoulder);
                            core.prePhysicsTick(.01f);
                            checkAimDrive(shoulder, shoulderStart, weight == 1 && expected == CombatPose.AIM);
                            for (int i = 0; i < 29; i++) core.prePhysicsTick(.01f);
                            checkHoldGun(core, null);
                            checkAimContribution(driverAt(core, "right_shoulder_socket"), false);
                            checkAimContribution(driverAt(core, "right_elbow_socket"), false);
                            released.complete(null);
                        } catch (Throwable error) {
                            released.completeExceptionally(error);
                        }
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(disposed.isDone(), "等待战斗跟瞄退出和身体卸载"))
                .thenExecute(() -> {
                    ArmsCore.bindHostOf(player, null);
                    disposed.join();
                    released.join();
                })
                .thenSucceed();
    }

    private static void checkRaisedArm(ArmsCore core, CombatPose expected, Vec3 sight, float weight) {
        var shoulder = driverAt(core, "right_shoulder_socket");
        var elbow = driverAt(core, "right_elbow_socket");
        boolean ik = weight > 0;
        double assisted = Double.NaN;
        // 腰射用例等开火动作播完，精瞄用例等持枪混合和跟瞄渐入结束。
        for (int i = 0; i < 39; i++) core.prePhysicsTick(.01f);
        var shoulderStart = aimTargets(shoulder);
        var elbowStart = aimTargets(elbow);
        core.prePhysicsTick(.01f);
        if (core.getLogicState().combatPose() != expected) {
            throw new AssertionError("持枪姿态未进入 " + expected);
        }
        if (ik) {
            checkHoldGun(core, expected == CombatPose.AIM ? MechaAnimPreset.AIM : MechaAnimPreset.HIP);
            if (weight == 1) checkMuzzleDirection(core, sight);
            else assisted = muzzleError(core, sight, false);
        } else {
            checkHoldGun(core, expected == CombatPose.AIM ? MechaAnimPreset.AIM : MechaAnimPreset.HIP_BACK);
            var context = (MechaMolangContext) core.getCorePart().getMolangContext();
            if (expected == CombatPose.AIM && Math.abs(context.queryAimPitch() - 45) > .01
                    || expected == CombatPose.HIP && Math.abs(context.queryAimYaw()) < 179) {
                throw new AssertionError("持枪采样角错误 " + context.queryAimPitch() + " / " + context.queryAimYaw());
            }
        }
        checkAimDrive(shoulder, shoulderStart, ik);
        checkAimDrive(elbow, elbowStart, ik);
        if (ik && weight < 1) {
            // 两个驱动器都已单独重采样，此时读到的是同一物理步去掉 IK 的动画目标。
            double animated = muzzleError(core, sight, false);
            if (!(assisted < animated && assisted > 0.05 * animated)) {
                throw new AssertionError("部分跟瞄应减小偏差并保留动画贡献，动画 " + animated + "°，辅助 " + assisted + "°");
            }
        }
        checkAimContribution(driverAt(core, "left_shoulder_socket"), false);
        checkAimContribution(driverAt(core, "left_elbow_socket"), false);
        checkAimContribution(driverAt(core, "waist_socket"), false);
        if (!ik && expected == CombatPose.AIM) checkAimLead(core);
        if (expected == CombatPose.HIP) {
            // 仍处于战斗模式，主线程的观察点也仍有效。腰射结束本身必须释放 IK。
            for (int i = 0; i < 80; i++) core.prePhysicsTick(.01f);
            if (core.getOperatorMode() != OperatorMode.COMBAT || core.getLogicState().combatPose() != CombatPose.READY) {
                throw new AssertionError("腰射结束后未恢复战斗低持枪");
            }
            checkAimContribution(shoulder, false);
            checkAimContribution(elbow, false);
        }
    }

    /** 物理线程在两次 Bullet 步进之间切换精瞄朝向，根刚体静止时腰关节目标应立即跟随。 */
    private static void checkAimLead(ArmsCore core) {
        var input = core.getMechaControl().getConditionSnapshot();
        var waist = driverAt(core, "waist_socket").connector;
        var context = (MechaMolangContext) core.getCorePart().getMolangContext();
        float base = (float) context.queryAimYaw();
        double first = Double.NaN;
        for (float offset : new float[]{-20, 20}) {
            var facing = WorldDirection.relative(base - offset, 1, 0);
            core.writeConditionSnapshot(input.toBuilder().facingWorld(facing)
                    .lookWorld(new Vec3(facing.x(), 0, facing.z())).build());
            core.prePhysicsTick(.01f);
            double target = Math.toDegrees(waist.animationTarget(4));
            if (!(Math.abs(context.queryAimYaw() - offset) < .01 && Double.isFinite(target))) {
                throw new AssertionError("精瞄未按根刚体求偏航 " + context.queryAimYaw() + "，腰关节目标 " + target);
            }
            if (offset < 0) first = target;
            else if (!(Math.abs(Math.abs(target - first) - 40) < 1)) {
                throw new AssertionError("腰关节未跟随精瞄转向 " + first + " / " + target);
            }
        }
        core.writeConditionSnapshot(input);
    }

    /** 验证两段驱动采样的实际持枪层，避免测试手工播放的动画掩盖表现图接线错误。 */
    private static void checkHoldGun(ArmsCore core, @org.jetbrains.annotations.Nullable String expected) {
        boolean active = expected != null;
        for (var socket : List.of("right_shoulder_socket", "right_elbow_socket")) {
            var controller = driverAt(core, socket).connector.subPart.part.getAnimController();
            var layer = controller.getLayers().get(MechaAnimGroups.HOLD_GUN);
            var instances = layer == null ? List.<AnimInstance>of() : layer.snapshotAnimations();
            if (MechaAnimPreset.HIP.equals(expected) || MechaAnimPreset.HIP_BACK.equals(expected)) {
                if (instances.size() != 5) throw new AssertionError(socket + " 应绑定左右两条腰射路径");
                instances = instances.stream().filter(a -> a.getCurrentWeight() != 0f).toList();
            }
            if (instances.size() != (active ? 1 : 0)) {
                throw new AssertionError(socket + " 持枪层状态不符，预期激活=" + active + "，实际=" + instances);
            }
            if (!active) continue;
            var clip = instances.getFirst();
            if (clip.getOrigin() != controller.getOriginAnimations().getValidAnimation(expected)
                    || clip.getCurrentWeight() != 1f) {
                throw new AssertionError(socket + " 应使用满权重的本地持枪片段，实际权重=" + clip.getCurrentWeight());
            }
        }
    }

    /** 从驱动目标重建肘到手的方向，以实际枪口为射线起点。独立于 IK 定位器和发射器修正。 */
    static void checkMuzzleDirection(ArmsCore core, Vec3 sight) {
        muzzleError(core, sight, true);
    }

    /** 物理线程按关节目标还原炮口射线。全量跟瞄同时校验屈肘和指向，返回角误差（度）。 */
    private static double muzzleError(ArmsCore core, Vec3 sight, boolean full) {
        var shoulder = driverAt(core, "right_shoulder_socket").connector;
        var elbow = driverAt(core, "right_elbow_socket").connector;
        var hand = elbow.attachedConnector.subPart;
        var chest = SparkMathKt.toMatrix4f(shoulder.subPart.body.getTransform(null));
        var pivot = chest.transformPosition(SparkMathKt.toVector3f(
                shoulder.joint.getFrameTransform(JointEnd.A, null).getTranslation()));
        var upper = new org.joml.Matrix4f();
        var lower = new org.joml.Matrix4f();
        var pose = new JointTargetPose();
        pose.compose(chest, shoulder.joint, shoulder, true, upper);
        pose.compose(upper, elbow.joint, elbow, true, lower);
        var bone = hand.getBones().get("RightHandLocator");
        var local = bone.applyTransformToLocal(new org.joml.Matrix4f().translation(bone.getPivot().toVector3f()),
                hand.getBones().get(hand.attr.startBone)).getTranslation(new org.joml.Vector3f());
        hand.attr.getInverseMassCenterMatrix().transformPosition(local.mul(hand.attr.getScale()));
        var elbowPoint = upper.transformPosition(SparkMathKt.toVector3f(
                elbow.joint.getFrameTransform(JointEnd.A, null).getTranslation()));
        var upperAxis = new org.joml.Vector3f(elbowPoint).sub(pivot);
        var lowerAxis = lower.transformPosition(local).sub(elbowPoint);
        double bend = Math.toDegrees(upperAxis.angle(lowerAxis));
        var muzzle = lower.mul(SparkMathKt.toMatrix4f(hand.getLocatorLocalTransform("shotgun_muzzle")));
        var origin = muzzle.getTranslation(new org.joml.Vector3f());
        var forward = lowerAxis.normalize();
        double error = Math.toDegrees(forward.angle(sight.toVector3f().sub(origin)));
        ARMS.LOGGER.info("ArmAim {} distance={} errorDeg={} bendDeg={}", core.getLogicState().combatPose(),
                sight.toVector3f().distance(origin), error, bend);
        if (full && !(error < 1 && bend > 20 && bend < 80)) {
            throw new AssertionError("右臂跟瞄偏角 " + error + "°，屈肘 " + bend + "°，小臂轴 " + forward + "，期望 " + sight.toVector3f().sub(origin).normalize());
        }
        return error;
    }

    /** 物理线程在推进动画前保留关节原生目标，供下一步校验速度前馈。 */
    private static float[] aimTargets(JointDriverSubsystem driver) {
        float[] targets = new float[6];
        for (int axis = 0; axis < targets.length; axis++) targets[axis] = driver.connector.animationTarget(axis);
        return targets;
    }

    /**
     * 物理线程核对精瞄修正。弹簧跟随限位后的姿态，伺服按相邻两步的目标速度提前。
     *
     * @param driver 当前关节驱动器
     * @param previous 步首六轴目标，单位为米或弧度
     */
    private static void checkAimDrive(JointDriverSubsystem driver, float[] previous, boolean aimIk) {
        var socket = driver.connector;
        var joint = socket.joint;
        var physics = driver.getPhysicsLevel();
        float dt = 1f / physics.getTps();
        float steps = ServoControl.leadSteps(physics.getWorld().getSolverInfo().jointErp());
        for (var entry : driver.attr.staticAttribute.axes.entrySet()) {
            var config = entry.getValue();
            int axis = entry.getKey().getValue();
            float target = socket.animationTarget(axis);
            float low = joint.get(MotorParam.LowerLimit, axis);
            float high = joint.get(MotorParam.UpperLimit, axis);
            if (!Float.isFinite(target) || low <= high && (target < low || target > high)
                    || config.spring() && target != joint.get(MotorParam.Equilibrium, axis)) {
                throw new AssertionError("精瞄指令未正确写入 " + socket.name + " " + axis + " " + target);
            }
            if (config.maxForce() > 0f) {
                float speed = axis < 3 ? config.maxSpeed() : (float) Math.toRadians(config.maxSpeed());
                float servo = ServoControl.sampledTarget(previous[axis], target, axis >= 3, speed * dt, steps, low, high);
                float actual = joint.get(MotorParam.ServoTarget, axis);
                if (actual != servo) {
                    throw new AssertionError(socket.name + " 轴 " + axis + " 预期伺服 " + servo + "，实际 " + actual);
                }
            }
        }
        checkAimContribution(driver, aimIk);
    }

    /** 物理线程在 IK 任务结束后单独采样动画，对照本步是否有精瞄修正。 */
    private static void checkAimContribution(JointDriverSubsystem driver, boolean expected) {
        var socket = driver.connector;
        float[] values = aimTargets(driver);
        driver.onPostAnimationPhysicsTick();
        boolean changed = false;
        for (var key : driver.attr.staticAttribute.axes.keySet()) {
            int axis = key.getValue();
            float raw = socket.animationTarget(axis);
            changed |= Float.isFinite(values[axis]) != Float.isFinite(raw) || Math.abs(values[axis] - raw) > 1e-4f;
        }
        if (changed != expected || socket.subPart.part.getAnimController().getRequireFullPose()) {
            throw new AssertionError(socket.name + " 预期 IK 修正 " + expected + "，实际 " + changed);
        }
    }

    /** 无动画贡献时，两条独立分支分别接管。漏交下一步的任务必须归还驱动和 LOD。 */
    @GameTest(template = "empty_platform", batch = "armsAim", timeoutTicks = 300)
    public static void positionTasksReleaseIndependently(GameTestHelper helper) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_wheel"), new Transform());
        var result = new CompletableFuture<Void>();
        SparkLevel.getPhysicsLevel(helper.getLevel()).submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(84, 180, 12));
                var controller = core.getSubsystemController();
                var left = driverAt(core, "left_shoulder_socket").connector;
                var right = driverAt(core, "right_shoulder_socket").connector;
                var l = driverAt(core, "left_elbow_socket").connector;
                var r = driverAt(core, "right_elbow_socket").connector;
                var point = new org.joml.Vector3f();
                float spring = l.joint.get(MotorParam.Equilibrium, 3);
                boolean servo = l.joint.isServoEnabled(3);
                var first = Objects.requireNonNull(controller.ik().bindPosition(left, l.attachedConnector.subPart, point));
                var second = Objects.requireNonNull(controller.ik().bindPosition(right, r.attachedConnector.subPart, point));
                if (controller.ik().bindPosition(left, r.attachedConnector.subPart, point) != null) {
                    throw new AssertionError("不能从左肩接管右臂");
                }
                for (int step = 0; step < 3; step++) {
                    controller.prePhysicsTick();
                    if (step == 0) first.submitPosition(new org.joml.Vector3f(first.origin()).add(0, -.1f, -.25f));
                    if (step < 2) second.submitPosition(new org.joml.Vector3f(second.origin()).add(0, -.1f, -.25f));
                    var torso = core.getCorePart().getAnimController();
                    if (torso.getRequireFullPose() != (step < 2)) throw new AssertionError("躯干采样请求错误");
                    core.getPartMap().values().forEach(AbstractPart::onPrePhysicsTick);
                    controller.postAnimationPhysicsTick();
                    if (Float.isFinite(left.animationTarget(3)) != (step == 0)
                            || Float.isFinite(l.animationTarget(3)) != (step == 0)
                            || Float.isFinite(right.animationTarget(3)) != (step < 2)
                            || Float.isFinite(r.animationTarget(3)) != (step < 2)
                            || torso.getRequireFullPose()) {
                        throw new AssertionError("独立分支接管或释放异常，步 " + step);
                    }
                }
                if (l.joint.get(MotorParam.Equilibrium, 3) != spring || l.joint.isServoEnabled(3) != servo) {
                    throw new AssertionError("纯 IK 退出后没有恢复肘关节预设");
                }
                // enter() 将启动事件放入物理队列，采样任务排在事件之后才能读到动画。
                enterFirstFrame(driverAt(core, "left_elbow_socket"), "run");
                SparkLevel.getPhysicsLevel(helper.getLevel()).submitImmediateTask(PPhase.ALL, () -> {
                    try {
                        var ik = controller.ik();
                        var end = r.attachedConnector.subPart;
                        if (ik.bindPose(right, end, point, new Quaternionf(0, 0, 0, 0)) != null
                                || ik.bindPose(left, end, point, new Quaternionf()) != null) {
                            throw new AssertionError("位姿链须拒绝零四元数和跨臂绑定");
                        }
                        var local = new Quaternionf().rotationXYZ(.3f, -.4f, .1f);
                        var pose = Objects.requireNonNull(ik.bindPose(right, end, point, new Quaternionf(local)));
                        checkPosePhases(core, first, pose, local);
                        result.complete(null);
                    } catch (Throwable error) {
                        result.completeExceptionally(error);
                    }
                    return null;
                });
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
            return null;
        });
        var disposed = result.handle((ok, error) -> core.disposeBody()).thenCompose(future -> future);
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(disposed.isDone(), "等待双臂释放和身体卸载"))
                .thenExecute(() -> {
                    disposed.join();
                    result.join();
                }).thenSucceed();
    }

    /** 同一组链连续两步采样。首步只驱动左臂，次步仅采样动画并跳过求解。 */
    private static void checkPosePhases(ArmsCore core, AssemblyIK.Chain first, AssemblyIK.Chain second, Quaternionf local) {
        var controller = core.getSubsystemController();
        var ik = controller.ik();
        var torso = core.getCorePart().getAnimController();
        var left = driverAt(core, "left_shoulder_socket").connector;
        var right = driverAt(core, "right_shoulder_socket").connector;
        var elbow = driverAt(core, "left_elbow_socket");
        SkeletonInstance previous = null;
        var base = new org.joml.Matrix4f();
        for (int step = 0; step < 2; step++) {
            controller.prePhysicsTick();
            try {
                first.requestPose();
                second.requestPose();
                if (first.binding() != null || second.binding() != null) {
                    throw new AssertionError("采样前不能使用上一步的绑定");
                }
                core.getPartMap().values().forEach(AbstractPart::onPrePhysicsTick);
                var rig = Objects.requireNonNull(ik.sample());
                if (previous != null && previous != rig) throw new AssertionError("固定链集应复用 Spark 骨架");
                previous = rig;
                var arm = Objects.requireNonNull(first.binding());
                var other = Objects.requireNonNull(second.binding());
                var orientation = other.getEffector().getLocal().getNormalizedRotation(new Quaternionf());
                if (Math.abs(arm.getEffector().getLocal().getNormalizedRotation(new Quaternionf()).w) < .99999f
                        || Math.abs(orientation.dot(local)) < .99999f) {
                    throw new AssertionError("混合绑定丢失默认或显式局部朝向");
                }
                int tip = arm.getEffector().getNode();
                base.set(rig.getBasePose().global(tip));
                float before = left.animationTarget(3);
                if (step == 0) {
                    rig.submitPosition(arm, new org.joml.Vector3f(first.origin()).add(0, -.1f, -.25f));
                    rig.solve();
                }
                if (!base.equals(rig.getBasePose().global(tip))
                        || Float.compare(before, left.animationTarget(3)) != 0
                        || rig.hasContribution(arm.node(0)) != (step == 0)
                        || rig.hasContribution(other.node(0))) {
                    throw new AssertionError("求解污染基础姿态、提前写驱动或串用了目标");
                }
                controller.applyAnimationTargets();
                if (Float.isFinite(left.animationTarget(3)) != (step == 0)
                        || Float.isFinite(right.animationTarget(3)) || !torso.getRequireFullPose()) {
                    throw new AssertionError("独立提交驱动异常");
                }
                if (step == 1) {
                    float angle = rig.getBasePose().coordinates(arm.node(1))[first.coordinateSlot(1, 3)];
                    if (!(Math.abs(elbow.connector.animationTarget(3) - angle) < 1e-6f)) {
                        throw new AssertionError("跳过 IK 求解时肘关节应跟随本步动画，期望 " + angle
                                + "，驱动 " + elbow.connector.animationTarget(3));
                    }
                }
            } finally {
                ik.finish();
            }
            if (first.binding() != null || second.binding() != null || torso.getRequireFullPose()) {
                throw new AssertionError("物理步结束时未释放绑定或采样请求");
            }
        }
    }

    private static JointDriverSubsystem driverAt(ArmsCore core, String socket) {
        return core.getSubsystemController().getAllSubsystems().stream()
                .filter(JointDriverSubsystem.class::isInstance).map(JointDriverSubsystem.class::cast)
                .filter(d -> d.connector.name.equals(socket)).findFirst().orElseThrow();
    }

    private static void enterFirstFrame(JointDriverSubsystem driver, String name) {
        var part = driver.connector.subPart.part;
        var clip = new AnimInstance(part, part.getAnimController().getOriginAnimations().getAnimation(name));
        clip.setInTransitionTime(0f);
        clip.setOutTransitionTime(0f);
        clip.setSpeed(0f);
        clip.enter();
    }

    /** 物理线程检查动画弹簧与伺服共用目标，松手后各轴回到安装预设。 */
    private static void checkElbowDrive(JointDriverSubsystem driver) {
        var mount = driver.connector;
        var joint = mount.joint;
        var params = List.of(MotorParam.Equilibrium, MotorParam.Stiffness, MotorParam.Damping,
                MotorParam.LowerLimit, MotorParam.UpperLimit);
        float[][] preset = new float[3][params.size()];
        for (int i = 0; i < 3; i++) {
            var motor = joint.getRotationMotor(i);
            if (!motor.isStiffnessLimited() || !motor.isDampingLimited()) {
                throw new AssertionError("肘部预设未启用 Bullet 弹簧限幅");
            }
            for (int p = 0; p < params.size(); p++) preset[i][p] = joint.get(params.get(p), 3 + i);
        }
        mount.subPart.part.onPrePhysicsTick();
        driver.onPostAnimationPhysicsTick();
        for (var entry : driver.attr.staticAttribute.axes.entrySet()) {
            int axis = entry.getKey().getValue();
            var config = entry.getValue();
            var motor = joint.getRotationMotor(axis - 3);
            float target = mount.animationTarget(axis);
            boolean servo = config.maxForce() > 0f;
            if (!Float.isFinite(target) || !joint.isSpringEnabled(axis)
                    || !motor.isStiffnessLimited() || !motor.isDampingLimited()
                    || joint.isMotorEnabled(axis) != servo || joint.isServoEnabled(axis) != servo
                    || joint.get(MotorParam.Equilibrium, axis) != target) {
                throw new AssertionError("肘部跟随目标或驱动模式异常 " + entry.getKey());
            }
            if (servo && (joint.get(MotorParam.ServoTarget, axis) != target
                    || joint.get(MotorParam.MaxMotorForce, axis) != config.maxForce()
                    || joint.get(MotorParam.TargetVelocity, axis) != (float) Math.toRadians(config.maxSpeed()))) {
                throw new AssertionError("肘部伺服目标或上限异常 " + entry.getKey());
            }
            float k = config.stiffness().map(v -> (float) Math.toDegrees(v)).orElse(preset[axis - 3][1]);
            float d = config.damping().map(v -> (float) Math.toDegrees(v)).orElse(preset[axis - 3][2]);
            if (joint.get(MotorParam.Stiffness, axis) != k || joint.get(MotorParam.Damping, axis) != d) {
                throw new AssertionError("肘部弹簧系数异常 " + entry.getKey());
            }
        }
        driver.setActive(false);
        driver.onPostAnimationPhysicsTick();
        for (int i = 0; i < 3; i++) {
            int axis = 3 + i;
            if (!Float.isNaN(mount.animationTarget(axis)) || !joint.isSpringEnabled(axis)
                    || joint.isMotorEnabled(axis) || joint.isServoEnabled(axis)) {
                throw new AssertionError("肘部释放异常 " + axis);
            }
            for (int p = 0; p < params.size(); p++) {
                if (joint.get(params.get(p), axis) != preset[i][p]) {
                    throw new AssertionError("肘部未恢复 " + axis + " " + params.get(p));
                }
            }
        }
    }

    private static double[] driveAndRelease(JointDriverSubsystem driver, int axes) {
        var joint = driver.connector.joint;
        driver.connector.subPart.part.onPrePhysicsTick();
        driver.onPostAnimationPhysicsTick();
        double[] target = new double[axes];
        for (int i = 0; i < axes; i++) {
            if (!joint.isServoEnabled(3 + i)) throw new AssertionError(driver.name + " 未接管旋转轴 " + i);
            target[i] = Math.toDegrees(joint.get(MotorParam.ServoTarget, 3 + i));
        }
        driver.setActive(false);
        driver.onPostAnimationPhysicsTick();
        for (int i = 0; i < axes; i++) {
            if (joint.isMotorEnabled(3 + i) || joint.isServoEnabled(3 + i)) {
                throw new AssertionError(driver.name + " 未释放旋转轴 " + i);
            }
        }
        return target;
    }

    private static void checkPassivePose(ArmsCore core, boolean wheeled) {
        var joints = new HashMap<String, New6Dof>();
        core.getPartMap().values().forEach(part -> part.subParts.values().forEach(sub ->
                sub.connectors.forEach((name, socket) -> {
                    if (name.endsWith("_socket")) joints.put(name, socket.joint);
                })));
        checkReturnsToEquilibrium(joints, "waist_socket", 3);
        checkReturnsToEquilibrium(joints, "neck_socket", 3);
        String kneeSuffix = wheeled ? "_wheel_knee_socket" : "_knee_socket";
        for (var side : List.of("left", "right")) {
            checkReturnsToEquilibrium(joints, side + "_shoulder_socket", 3);
            checkReturnsToEquilibrium(joints, side + "_elbow_socket", 3);
            checkReturnsToEquilibrium(joints, side + "_hip_socket", 3);
            checkReturnsToEquilibrium(joints, side + kneeSuffix, 2);
            if (wheeled) {
                var axle = joints.get(side + "_wheel_socket");
                if (axle.isSpringEnabled(3) || axle.get(MotorParam.LowerLimit, 3) <= axle.get(MotorParam.UpperLimit, 3)) {
                    throw new AssertionError(side + " 轮轴应自由旋转");
                }
            }
        }
        // 左右对称关节配置的平衡角：X 同向，Y/Z 互为相反数
        for (var suffix : List.of("_shoulder_socket", "_elbow_socket", "_hip_socket", kneeSuffix)) {
            int axes = suffix.equals(kneeSuffix) ? 2 : 3;
            var left = Objects.requireNonNull(joints.get("left" + suffix));
            var right = Objects.requireNonNull(joints.get("right" + suffix));
            for (int i = 0; i < axes; i++) {
                float l = left.get(MotorParam.Equilibrium, 3 + i);
                float r = right.get(MotorParam.Equilibrium, 3 + i);
                float expected = i == 0 ? l : -l;
                if (Math.abs(r - expected) > 1e-4f) {
                    throw new AssertionError(suffix + " 轴 " + i + " 左右平衡角不对称：" + l + " vs " + r);
                }
            }
        }
    }

    private static void checkReturnsToEquilibrium(Map<String, New6Dof> joints, String socket, int axes) {
        var joint = Objects.requireNonNull(joints.get(socket), socket);
        if (joint.getRotationOrder() != RotationOrder.XYZ || !joint.checkRotationOrder()) {
            throw new AssertionError(socket + " 应按 Bullet XYZ 分解");
        }
        if (axes == 2 && (joint.get(MotorParam.LowerLimit, 5) != 0
                || joint.get(MotorParam.UpperLimit, 5) != 0 || joint.isSpringEnabled(5))) {
            throw new AssertionError(socket + " 膝关节 Z 轴应锁定");
        }
        var angles = joint.getAngles(null);
        for (int i = 0; i < axes; i++) {
            int axis = 3 + i;
            double equilibrium = Math.toDegrees(joint.get(MotorParam.Equilibrium, axis));
            double actual = Math.toDegrees(angles.get(i));
            if (!joint.isSpringEnabled(axis) || !(joint.get(MotorParam.Stiffness, axis) > 0)
                    || !(joint.get(MotorParam.Damping, axis) > 0) || joint.isMotorEnabled(axis)
                    || !Double.isFinite(equilibrium) || !(Math.abs(actual - equilibrium) < 3)) {
                throw new AssertionError(socket + " 轴 " + i + " 未回到自身配置的平衡角 "
                        + equilibrium + "°，实测 " + actual + "°");
            }
        }
    }

    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void mixedLegsShareHipSockets(GameTestHelper helper) {
        var plain = ArmsFrameModule.INSTANCE.get(false, ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular"));
        var wheels = ArmsFrameModule.INSTANCE.get(false, ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_wheel"));
        for (String side : List.of("left_leg", "right_leg")) {
            var parts = new HashMap<>(plain.parts());
            parts.put(side, wheels.parts().get(side));
            var mixed = new ArmsFrame(plain.core(), parts, plain.connections(), plain.autoHeadRotation(),
                    plain.locomotion());
            var body = ArmsBodyAssembly.create(helper.getLevel(), mixed, new Transform());
            try {
                long wheelCount = body.parts().stream().filter(part -> part.subParts.containsKey("wheel")).count();
                helper.assertTrue(wheelCount == 1 && body.links().size() == 4, side + " 单侧轮足装配失败");
            } finally {
                body.parts().forEach(AbstractPart::discardUnattached);
            }
        }
        helper.succeed();
    }
}
