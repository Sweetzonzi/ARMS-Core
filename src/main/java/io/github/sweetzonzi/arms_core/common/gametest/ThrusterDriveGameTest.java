package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaJumpAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterSubsystem;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.CompletableFuture;

/** 白闪的物理线程验收。以真实设备交付、状态与动画定位器为判据。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ThrusterDriveGameTest {
    private static final double STEP_SECONDS = .01;

    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void airborneDrive(GameTestHelper helper) {
        scenario(helper, 64, false, ThrusterDriveGameTest::airborne);
    }

    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void supportedJump(GameTestHelper helper) {
        scenario(helper, 90, true, ThrusterDriveGameTest::jump);
    }

    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void supportedDodge(GameTestHelper helper) {
        scenario(helper, 112, true, core -> {
            var control = core.getMechaControl();
            control.postDodge(new WorldDirection(0, 1));
            core.prePhysicsTick(STEP_SECONDS);
            if (control.getCurrentLocomotionMode() != LocomotionMode.SLIDE)
                throw new AssertionError("地面闪避应在蹬地当步切入滑行");
            var jets = core.getSubsystemController().getThrusters();
            if (!core.getBody().isInvulnerable() || jets.stream().noneMatch(j -> j.deliveredImpulse() > 0))
                throw new AssertionError("承重闪避应叠加喷口点火");
            float lift = core.getBody().getLinearVelocity(null).y;
            if (lift <= 0) throw new AssertionError("水平辅助不能抹掉斜向蹬地的抬升");
            control.postDodge(new WorldDirection(1, 0));
            core.prePhysicsTick(STEP_SECONDS);
            if (jets.stream().anyMatch(j -> j.name.endsWith("_side") && j.deliveredImpulse() > 0))
                throw new AssertionError("整机冷却中不能由空闲侧推再次起步");
            if (control.getCurrentGait() != Gait.DODGE
                    || !"dash_F".equals(control.getPresentation().snapshotStates().get("presentation.dodge")))
                throw new AssertionError("斜向离地应保留前闪片段 " + control.getPresentation().snapshotStates());
        });
    }

    /**
     * 主线程装配白闪，物理线程检查直行时慢走与常速各自使用的步态片段。
     *
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void forwardWalkClips(GameTestHelper helper) {
        scenario(helper, 445, true, core -> {
            var control = core.getMechaControl();
            var forward = new WorldDirection(0, 1);
            for (var gait : List.of(Gait.CREEP, Gait.JOG, Gait.CREEP)) {
                core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(forward)
                        .tryWalk(gait == Gait.CREEP).build());
                core.prePhysicsTick(STEP_SECONDS);
                var clip = control.getPresentation().walkClip();
                String expected = gait == Gait.CREEP ? "walk" : "run";
                if (control.getCurrentLocomotionMode() != LocomotionMode.WALK || control.getCurrentGait() != gait
                        || !expected.equals(clip))
                    throw new AssertionError("直行 " + gait + " 应播放 " + expected + "，实际为 "
                            + control.getCurrentLocomotionMode() + "/" + control.getCurrentGait() + "/" + clip);
            }
        });
    }

    /**
     * 主线程安排地面试验，物理线程验证冲刺换形、足迹释放、前推、制动和手动切换。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void groundSlide(GameTestHelper helper) {
        scenario(helper, 139, true, core -> {
            var control = core.getMechaControl();
            var assembly = control.getLocomotion();
            var jets = core.getSubsystemController().getThrusters();
            if (control.getCurrentLocomotionMode() != LocomotionMode.WALK
                    || (assembly.gaitMask(LocomotionMode.WALK) & Gait.SPRINT.bit()) != 0)
                throw new AssertionError("白闪初始步行只提供慢走和常速档");
            var forward = new WorldDirection(0, 1);
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(forward).trySprint(true).build());
            core.prePhysicsTick(STEP_SECONDS);
            var state = control.snapshotLogicState();
            if (state.locomotionMode() != LocomotionMode.SLIDE || state.gait() != Gait.SPRINT)
                throw new AssertionError("冲刺首步应进入滑行冲刺 " + state.locomotionMode() + "/" + state.gait());
            if (jets.stream().noneMatch(j -> j.deliveredImpulse() > 0))
                throw new AssertionError("滑行冲刺应有喷口交付");
            if (!assembly.debugWalkFootprints().isEmpty())
                throw new AssertionError("滑行不能调度迈步");
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(forward).build());
            for (int i = 0; i < 4; i++) core.prePhysicsTick(STEP_SECONDS);
            if (control.getCurrentLocomotionMode() != LocomotionMode.SLIDE
                    || jets.stream().noneMatch(j -> j.deliveredImpulse() > 0))
                throw new AssertionError("普通移动应保留滑行和持续推力");
            if (!core.getBody().isSupported() || core.getBody().getLastAppliedForce().z >= 0)
                throw new AssertionError("承重滑行需要被动阻力 " + core.getBody().getLastAppliedForce());
            var calves = jets.stream().filter(j -> j.name.endsWith("_calf")).toList();
            if (calves.isEmpty() || calves.stream().anyMatch(j -> j.deliveredImpulse() <= 0))
                throw new AssertionError("普通前滑需要小腿喷口共同推进");
            core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
            core.prePhysicsTick(STEP_SECONDS);
            if (control.getCurrentLocomotionMode() != LocomotionMode.SLIDE)
                throw new AssertionError("松键不能自动退出滑行");
            var reverse = jets.stream().filter(j -> j.name.endsWith("_retro")).toList();
            if (reverse.stream().noneMatch(j -> j.name.contains("jet_thigh_"))
                    || reverse.stream().anyMatch(j -> j.deliveredImpulse() <= 0))
                throw new AssertionError("前滑松键应由大腿和小腿的反推喷口共同制动");
            core.postEvent(MechaEvent.TOGGLE_DRIVE);
            core.prePhysicsTick(STEP_SECONDS);
            if (control.getCurrentLocomotionMode() != LocomotionMode.WALK)
                throw new AssertionError("手动切换应回到步行");
            core.postEvent(MechaEvent.TOGGLE_DRIVE);
            core.prePhysicsTick(STEP_SECONDS);
            if (control.getCurrentLocomotionMode() != LocomotionMode.SLIDE)
                throw new AssertionError("手动切换应进入滑行");
            jump(core);
        });
    }

    /**
     * 主线程安排滑行试验，物理线程检查小腿前推和折叠 WB 起跳点火的分工。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void slideJump(GameTestHelper helper) {
        scenario(helper, 165, true, core -> {
            var forward = new WorldDirection(0, 1);
            core.postEvent(MechaEvent.TOGGLE_DRIVE);
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(forward).build());
            for (int i = 0; i < 12; i++) core.prePhysicsTick(STEP_SECONDS);
            var calves = core.getSubsystemController().getThrusters().stream()
                    .filter(j -> j.name.endsWith("_calf")).toList();
            if (calves.isEmpty() || calves.stream().anyMatch(j -> j.deliveredImpulse() <= 0))
                throw new AssertionError("起跳前需要正在推进的小腿喷口");
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(forward).jumpPressed(true).build());
            core.prePhysicsTick(STEP_SECONDS);
            checkJumpIgnition(core);
        });
    }

    /**
     * 主线程安排反向闪避，物理线程检查反推点火和前推互斥。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void reverseDodge(GameTestHelper helper) {
        scenario(helper, 189, false, core -> {
            core.getMechaControl().postDodge(new WorldDirection(0, -1));
            core.prePhysicsTick(STEP_SECONDS);
            var jets = core.getSubsystemController().getThrusters();
            var reverse = jets.stream().filter(j -> j.name.endsWith("_retro")).toList();
            if (reverse.isEmpty() || reverse.stream().anyMatch(j -> !fired(j)))
                throw new AssertionError("后闪应点燃朝前排气的腿部喷口");
            if (jets.stream().anyMatch(j -> (j.name.endsWith("_calf") || j.name.contains("jet_back_"))
                    && fired(j)))
                throw new AssertionError("后闪不能点燃向前推进的喷口");
        });
    }

    /**
     * 主线程创建对称机体，物理线程检查纵向滑行、制动与侧移时肩部喷口的分工。
     *
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void directionalThrust(GameTestHelper helper) {
        scenario(helper, 214, true, core -> {
            var jets = core.getSubsystemController().getThrusters();
            var sides = jets.stream().filter(j -> j.name.endsWith("_side")).toList();
            if (sides.size() < 2) throw new AssertionError("需要两侧姿态喷口");
            core.postEvent(MechaEvent.TOGGLE_DRIVE);
            var forward = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).build();
            var reverse = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, -1)).build();
            for (var command : List.of(forward, MechaConditionSnapshot.EMPTY, reverse)) {
                core.writeConditionSnapshot(command);
                for (int i = 0; i < 8; i++) {
                    core.prePhysicsTick(STEP_SECONDS);
                    if (sides.stream().filter(j -> j.deliveredImpulse() > 0).count() > 1)
                        throw new AssertionError("纵向驱动或制动不应让两侧肩喷对冲");
                }
                if (command == forward && jets.stream().noneMatch(j -> j.name.contains("jet_back_")
                        && j.deliveredImpulse() > 0)) throw new AssertionError("前滑需要背部主推");
                if (command == reverse && jets.stream().noneMatch(j -> j.name.endsWith("_retro")
                        && j.deliveredImpulse() > 0)) throw new AssertionError("后滑需要反推喷口");
            }
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(new WorldDirection(1, 0)).build());
            core.prePhysicsTick(STEP_SECONDS);
            if (sides.stream().filter(j -> j.deliveredImpulse() > 0).count() != 1)
                throw new AssertionError("侧移应使用一侧肩喷");
        });
    }

    /**
     * 主线程安排姿态试验，物理线程在关节求解前检查两种转向的实际角速度增量与质心平移。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void turnInPlace(GameTestHelper helper) {
        scenario(helper, 239, false, core -> {
            var jets = core.getSubsystemController().getThrusters();
            var root = core.getRootSubPart().body;
            var right = MechaConditionSnapshot.builder().facingWorld(new WorldDirection(1, 0)).build();
            core.writeConditionSnapshot(right);
            core.prePhysicsTick(STEP_SECONDS);
            if (jets.stream().anyMatch(j -> j.deliveredImpulse() > 0))
                throw new AssertionError("步行未授权持续喷口");
            core.postEvent(MechaEvent.TOGGLE_DRIVE);
            for (int sign : new int[]{1, -1}) {
                core.writeConditionSnapshot(MechaConditionSnapshot.builder()
                        .facingWorld(new WorldDirection(sign, 0)).build());
                var omega = root.getAngularVelocity(null);
                core.prePhysicsTick(STEP_SECONDS);
                var delta = root.getAngularVelocity(null).subtractLocal(omega);
                if (jets.stream().noneMatch(j -> j.deliveredImpulse() > 0) || !(sign * delta.y > 1e-4))
                    throw new AssertionError("转向时喷口应实际按目标方向改变角速度 " + sign + " " + delta);
                var velocity = core.getBody().getLinearVelocity(null);
                if (velocity.length() > 1e-4)
                    throw new AssertionError("原地转身不能带动整机平移 " + velocity);
            }
            // 仅开放过质心的肩喷时，偏航需求应由根伺服承担。
            jets.forEach(j -> j.setActive(j.name.endsWith("_side")));
            var before = root.getAngularVelocity(null);
            core.writeConditionSnapshot(right);
            core.prePhysicsTick(STEP_SECONDS);
            if (root.getAngularVelocity(null).subtractLocal(before).length() > 1e-5
                    || jets.stream().anyMatch(j -> j.deliveredImpulse() > 0))
                throw new AssertionError("仅有肩喷时不能靠差动或辅助凭空转向");
        });
    }

    /**
     * 主线程安排滑行转弯，物理线程检查朝向目标与移动意图可以彼此独立。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void steerWhileSliding(GameTestHelper helper) {
        scenario(helper, 290, true, core -> {
            var root = core.getRootSubPart().body;
            var forward = new WorldDirection(0, 1);
            core.postEvent(MechaEvent.TOGGLE_DRIVE);
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(forward).build());
            core.prePhysicsTick(STEP_SECONDS);
            var before = root.getAngularVelocity(null);
            var speed = core.getBody().getLinearVelocity(null).z;
            core.writeConditionSnapshot(MechaConditionSnapshot.builder()
                    .moveWorld(forward).facingWorld(new WorldDirection(1, 0)).build());
            core.prePhysicsTick(STEP_SECONDS);
            var after = root.getAngularVelocity(null);
            var velocity = core.getBody().getLinearVelocity(null);
            if (!(after.y > before.y && velocity.z > speed && speed > 0) || Math.abs(velocity.x) > 1e-4)
                throw new AssertionError("转向喷口应在保留前滑加速的同时提供偏航力矩 " + after + " " + velocity);
        });
    }

    /**
     * 主线程安排偏载试验，物理线程只保留一台背部喷口，验证平移和瞬时点火的补偿。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void asymmetricThrust(GameTestHelper helper) {
        scenario(helper, 266, false, core -> {
            var jets = core.getSubsystemController().getThrusters();
            var main = jets.stream().filter(j -> j.name.contains("jet_back_")).findFirst().orElseThrow();
            jets.forEach(j -> j.setActive(j == main));
            var root = core.getRootSubPart().body;
            var forward = new WorldDirection(0, 1);
            core.postEvent(MechaEvent.TOGGLE_DRIVE);
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(forward).facingWorld(forward).build());
            for (int i = 0; i < 4; i++) {
                if (i == 1) core.getMechaControl().postDodge(forward);
                core.prePhysicsTick(STEP_SECONDS);
                if (i == 0 && main.deliveredImpulse() <= 0) throw new AssertionError("单侧主推应提供平移");
                if (i == 1 && !fired(main)) throw new AssertionError("单侧主推应能点火");
                var omega = root.getAngularVelocity(null);
                var velocity = core.getBody().getLinearVelocity(null);
                if (omega.length() > 1e-4 || Math.abs(velocity.x) > 1e-4 || Math.abs(velocity.y) > 1e-4
                        || !(velocity.z > 0))
                    throw new AssertionError("偏载补偿应保留前推并消除非预期转动与侧移 " + i + " " + omega + " " + velocity);
            }
        });
    }

    /**
     * 主线程创建独立装配，物理线程在近原点环境内检查每一步，卸载后才通知测试框架。
     * @param helper 当前测试场景
     * @param x 测试机初始横坐标，单位为米
     * @param ground 是否在机体下方布置支撑面
     * @param exercise 在物理线程中执行的动作和检查
     */
    private static void scenario(GameTestHelper helper, float x, boolean ground, Consumer<ArmsCore> exercise) {
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(),
                ResourceLocation.parse("arms_core:white_glint"), new Transform());
        var result = new CompletableFuture<Void>();
        var level = SparkLevel.getPhysicsLevel(helper.getLevel());
        Runnable sample = () -> level.submitImmediateTask(PPhase.ALL, () -> {
            var floor = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(3, .5f, 3)), 0f);
            try {
                var control = core.getMechaControl();
                var jets = core.getSubsystemController().getThrusters();
                for (int i = 0; i < 16; i++) core.prePhysicsTick(STEP_SECONDS);
                if (!control.hasThrusters() || core.getBody().isSupported()) throw new AssertionError("需要空中喷口机体");
                if (jets.stream().anyMatch(j -> j.deliveredImpulse() != 0)) throw new AssertionError("空闲不能主动推进");
                if (ground) {
                    floor.setCollisionGroup(CollisionGroups.TERRAIN);
                    floor.setPhysicsLocation(core.getBody().getPhysicsLocation(null)
                            .addLocal(0, -core.getControlAttr().height() * .5f - .5f, 0));
                    level.getWorld().addCollisionObject(floor);
                    for (int i = 0; i < 8; i++) core.prePhysicsTick(STEP_SECONDS);
                    if (!core.getBody().isSupported()) throw new AssertionError("地面动作需要承重");
                }
                exercise.accept(core);
                result.complete(null);
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            } finally {
                if (floor.isInWorld()) level.getWorld().removeCollisionObject(floor);
            }
            return null;
        });
        level.submitImmediateTask(PPhase.ALL, () -> {
            try {
                core.enterPhysicsSpace(new Vector3f(x, 175, 64));
                // 常驻片段入场也排入物理任务队列，待它们入场后再采样动画定位器。
                core.prePhysicsTick(STEP_SECONDS);
                sample.run();
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
            return null;
        });
        var done = result.handle((ignored, error) -> core.disposeBody())
                .thenCompose(released -> released).thenApply(ignored -> result.join());
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待喷口控制及卸载"))
                .thenExecute(() -> {
                    try { done.join(); }
                    catch (java.util.concurrent.CompletionException ex) { helper.fail(ex.getCause().toString()); }
                }).thenSucceed();
    }

    /**
     * 物理线程按型号的起步冲量核对单步交付量。纯冲量点火没有持续燃烧标记。
     * @param jet 待核对的白闪喷口
     * @return 实发量覆盖起步冲量且超过本步最大连续推进量时为真
     */
    private static boolean fired(ThrusterSubsystem jet) {
        var model = jet.installation().getStaticAttribute();
        return jet.deliveredImpulse() > model.getMaxThrust() * STEP_SECONDS
                && jet.deliveredImpulse() >= model.getIgnition().orElseThrow().impulse();
    }

    /**
     * 物理线程核对静止和移动起跳的点火分工。
     * @param core 当步已蹬地的白闪
     * @return 参与助推的折叠 WB，缺少设备或点火失败时抛出断言错误
     */
    private static List<ThrusterSubsystem> checkJumpIgnition(ArmsCore core) {
        var jets = core.getSubsystemController().getThrusters();
        var lift = jets.stream().filter(j -> j.name.endsWith("_fold")).toList();
        if (lift.isEmpty() || lift.stream().anyMatch(j -> !fired(j)))
            throw new AssertionError("起跳首步折叠 WB 需要实际点火");
        if (jets.stream().anyMatch(j -> j.name.endsWith("_calf") && fired(j)))
            throw new AssertionError("起跳不能点燃小腿前推");
        return lift;
    }

    /**
     * 物理线程比较点火步、按住和松键后的设备实发量。
     * @param core 已承重且具备跳跃能力的白闪
     */
    private static void jump(ArmsCore core) {
        core.writeConditionSnapshot(MechaConditionSnapshot.builder().jumpPressed(true).build());
        core.prePhysicsTick(STEP_SECONDS);
        var lift = checkJumpIgnition(core);
        double start = lift.stream().mapToDouble(j -> j.deliveredImpulse()).sum();
        if (start <= 0) throw new AssertionError("实际起跳需要折叠 WB 交付冲量");
        core.prePhysicsTick(STEP_SECONDS);
        double held = lift.stream().mapToDouble(j -> j.deliveredImpulse()).sum();
        if (!(held > 0 && start > held)) throw new AssertionError("按住应持续助推且不能重复点火");
        core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
        core.prePhysicsTick(STEP_SECONDS);
        if (lift.stream().anyMatch(j -> j.deliveredImpulse() > 0))
            throw new AssertionError("松开应停止助推");
    }

    /** 物理线程检查空中拒绝、重试、续燃和两组互斥的展开授权。 */
    private static void airborne(ArmsCore core) {
        var control = core.getMechaControl();
        var jets = core.getSubsystemController().getThrusters();
        var forward = new WorldDirection(0, 1);
        var sprint = MechaConditionSnapshot.builder().moveWorld(forward).trySprint(true).build();
        // 仅留下背向目标的喷口，失败后立即重试，检查没有动作、无敌或冷却残留。
        jets.forEach(j -> j.setActive(j.name.endsWith("_retro")));
        control.postDodge(forward);
        core.prePhysicsTick(STEP_SECONDS);
        if (control.getCurrentGait() == Gait.DODGE || core.getBody().isInvulnerable()
                || jets.stream().anyMatch(j -> j.deliveredImpulse() > 0))
            throw new AssertionError("反向设备不能授予空中闪避");
        jets.forEach(j -> j.setActive(true));
        core.writeConditionSnapshot(sprint);
        for (int i = 0; i < 3; i++) core.prePhysicsTick(STEP_SECONDS);
        if (jets.stream().noneMatch(j -> j.name.endsWith("_fold") && j.deliveredImpulse() > 0))
            throw new AssertionError("收拢冲刺应使用折叠喷口 " + control.getCurrentGait());
        if (jets.stream().anyMatch(j -> j.name.contains("_open_") && j.deliveredImpulse() != 0))
            throw new AssertionError("展开面未获授权");
        if (Math.abs(core.getBody().getLinearVelocity(null).y) > 1e-4)
            throw new AssertionError("水平冲刺不能改变整机竖直动量");
        control.postDodge(forward);
        core.prePhysicsTick(STEP_SECONDS);
        if (control.getCurrentGait() != Gait.DODGE || !core.getBody().isInvulnerable()
                || jets.stream().noneMatch(j -> j.getPresentationValue("igniting") > 0))
            throw new AssertionError("空中点火应获得一次闪避窗口");
        core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
        for (int i = 0; i < 12; i++) {
            core.prePhysicsTick(STEP_SECONDS);
            if (Math.abs(core.getBody().getLinearVelocity(null).y) > 1e-4)
                throw new AssertionError("续燃不能造成额外爬升");
        }
        for (int i = 0; i < 38; i++) core.prePhysicsTick(STEP_SECONDS);
        core.postEvent(MechaEvent.TOGGLE_FLY);
        core.writeConditionSnapshot(sprint);
        core.prePhysicsTick(STEP_SECONDS);
        if (control.getCurrentLocomotionMode() != LocomotionMode.HOVER) throw new AssertionError("需要悬浮能力");
        for (int i = 0; i < 10; i++) core.prePhysicsTick(STEP_SECONDS);
        if (jets.stream().anyMatch(j -> j.name.contains("_wb_") && j.deliveredImpulse() > 0))
            throw new AssertionError("展开中 WB 必须保持关闭");
        for (int i = 0; i < Math.ceil(core.getControlAttr().locomotion().hoverDeploymentTime() / STEP_SECONDS); i++)
            core.prePhysicsTick(STEP_SECONDS);
        if (jets.stream().noneMatch(j -> j.name.contains("_open_") && j.deliveredImpulse() > 0))
            throw new AssertionError("展开到位后应有展开面出力");
        if (jets.stream().anyMatch(j -> j.name.endsWith("_fold") && j.deliveredImpulse() != 0))
            throw new AssertionError("展开后应禁用折叠面");
        if (control.snapshotLogicState().hoverDeployment() != 1f)
            throw new AssertionError("客户端首次跟踪需要完整展开读数");
        core.postEvent(MechaEvent.TOGGLE_FLY);
        core.prePhysicsTick(STEP_SECONDS);
        if (control.getCurrentLocomotionMode() != LocomotionMode.SLIDE)
            throw new AssertionError("退出飞行应恢复滑行");
        if (jets.stream().anyMatch(j -> j.name.contains("_wb_") && j.deliveredImpulse() != 0))
            throw new AssertionError("收拢途中 WB 必须保持关闭");
    }

    /**
     * 主线程安排起跳，物理线程逐步检查腿部蹬伸到持续推进的交接与再次按键。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void sustainedAirBoost(GameTestHelper helper) {
        scenario(helper, 316, true, core -> {
            var control = core.getMechaControl();
            var hold = MechaConditionSnapshot.builder().jumpPressed(true).build();
            core.writeConditionSnapshot(hold);
            core.prePhysicsTick(STEP_SECONDS);
            var lift = checkJumpIgnition(core);
            double weight = core.getTopology().nodes().stream().flatMap(p -> p.subParts.values().stream())
                    .filter(p -> p.body.isDynamic()).mapToDouble(p -> -p.body.getGravity(null).y * p.body.getMass()).sum();
            var body = core.getBody();
            boolean extended = false;
            for (int i = 0; i < Math.ceil(MechaJumpAttr.T_BOOST_MAX / STEP_SECONDS) + 3; i++) {
                float before = body.getLinearVelocity(null).y;
                core.prePhysicsTick(STEP_SECONDS);
                var state = control.snapshotLogicState();
                if (state.vertical() == Vertical.JUMP_BOOST) extended = true;
                else if (!extended || state.vertical() != Vertical.AIR_BOOST)
                    throw new AssertionError("起跳助推应直接交接空中推进 " + state.vertical());
                else if ((body.getLinearVelocity(null).y - before) * body.getControllerMass() <= weight * STEP_SECONDS)
                    throw new AssertionError("持续推进交付的上升冲量必须超过同一步的重力冲量");
                if (lift.stream().anyMatch(j -> j.deliveredImpulse() <= 0 || fired(j)))
                    throw new AssertionError("长按交接期间每步都需持续出力，只有蹬地首步允许点火");
            }
            if (control.snapshotLogicState().vertical() != Vertical.AIR_BOOST)
                throw new AssertionError("蹬伸窗口到期后应由喷口爬升");
            core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
            core.prePhysicsTick(STEP_SECONDS);
            if (control.snapshotLogicState().vertical() != Vertical.FALL
                    || lift.stream().anyMatch(j -> j.deliveredImpulse() > 0))
                throw new AssertionError("静止松键应进入无动力飞行");
            core.writeConditionSnapshot(hold);
            core.prePhysicsTick(STEP_SECONDS);
            if (control.snapshotLogicState().vertical() != Vertical.AIR_BOOST
                    || control.getCurrentLocomotionMode() != LocomotionMode.WALK
                    || lift.stream().anyMatch(j -> j.deliveredImpulse() <= 0 || fired(j)))
                throw new AssertionError("空中再按应恢复持续推力，保持步行模式且不重复点火");
            lift.forEach(j -> j.setActive(false));
            core.prePhysicsTick(STEP_SECONDS);
            if (control.snapshotLogicState().vertical() != Vertical.FALL)
                throw new AssertionError("失去升力喷口后应回到无动力飞行");
        });
    }

    /**
     * 主线程安排白闪下落，物理线程逐步施加重力冲量，检查折叠喷口限速、松键和失能。
     * @param helper 当前空中测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void controlledDescent(GameTestHelper helper) {
        scenario(helper, 420, false, core -> {
            var parts = core.getTopology().nodes().stream().flatMap(p -> p.subParts.values().stream())
                    .map(p -> p.body).filter(PhysicsRigidBody::isDynamic).toList();
            var jets = core.getSubsystemController().getThrusters().stream()
                    .filter(j -> j.name.endsWith("_fold")).toList();
            var control = core.getMechaControl();
            var down = MechaConditionSnapshot.builder().tryCrouch(true).build();
            float target = core.getControlAttr().locomotion().descentAssistSpeed();
            var impulse = new Vector3f();
            for (var part : parts) part.applyCentralImpulse(impulse.set(0, -2 * target * part.getMass(), 0));
            // 逻辑树读取上一步的质心速度，先让无输入的控制器采样外部冲量。
            core.prePhysicsTick(STEP_SECONDS);
            if (control.snapshotLogicState().vertical() != Vertical.FALL || core.getBody().getLinearVelocity(null).y >= -target)
                throw new AssertionError("缓降测试需要超过目标落速的自由落体");
            core.writeConditionSnapshot(down);
            for (int i = 0; i < 160; i++) {
                core.prePhysicsTick(STEP_SECONDS);
                if (control.snapshotLogicState().vertical() != Vertical.DESCENT_ASSIST
                        || control.getCurrentLocomotionMode() != LocomotionMode.WALK)
                    throw new AssertionError("下落时应在步行模式缓降，步数 " + i + "，垂直状态 " + control.snapshotLogicState().vertical());
                if (jets.stream().noneMatch(j -> j.deliveredImpulse() > 0) || jets.stream().anyMatch(ThrusterDriveGameTest::fired))
                    throw new AssertionError("缓降需要折叠喷口的持续推力，禁止点火");
                for (var part : parts) {
                    part.applyCentralImpulse(part.getGravity(impulse).multLocal((float) (part.getMass() * STEP_SECONDS)));
                }
            }
            double momentum = 0, mass = 0;
            for (var part : parts) {
                momentum += part.getLinearVelocity(impulse).y * part.getMass();
                mass += part.getMass();
            }
            if (Math.abs(momentum / mass + target) > .05)
                throw new AssertionError("缓降竖直动量未收敛到目标 " + momentum / mass + " m/s");
            core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
            core.prePhysicsTick(STEP_SECONDS);
            if (control.snapshotLogicState().vertical() != Vertical.FALL || jets.stream().anyMatch(j -> j.deliveredImpulse() > 0))
                throw new AssertionError("松开下降键应恢复自由落体");
            core.writeConditionSnapshot(down);
            core.postEvent(MechaEvent.TOGGLE_FLY);
            core.prePhysicsTick(STEP_SECONDS);
            if (control.snapshotLogicState().vertical() != Vertical.HOVER)
                throw new AssertionError("悬浮时下降应交给悬浮驱动");
            core.postEvent(MechaEvent.TOGGLE_FLY);
            core.prePhysicsTick(STEP_SECONDS);
            core.prePhysicsTick(STEP_SECONDS);
            if (control.snapshotLogicState().vertical() != Vertical.DESCENT_ASSIST)
                throw new AssertionError("按住下降键离开悬浮后应在空中接续缓降");
            jets.forEach(j -> j.setActive(false));
            core.prePhysicsTick(STEP_SECONDS);
            if (control.snapshotLogicState().vertical() != Vertical.FALL)
                throw new AssertionError("失去升力喷口时不能请求缓降");
        });
    }

    /**
     * 主线程安排松油滑翔，物理线程按整机重量检查模式切入、持续及退出当步的补偿冲量。
     * 场景手动调用求解前回调，未进行重力积分，质心动量变化只包含控制器交付量。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void flightGravity(GameTestHelper helper) {
        scenario(helper, 370, false, core -> {
            var body = core.getBody();
            var control = core.getMechaControl();
            var parts = core.getTopology().nodes().stream().flatMap(p -> p.subParts.values().stream())
                    .map(p -> p.body).filter(PhysicsRigidBody::isDynamic).toList();
            var gravity = parts.stream().map(p -> p.getGravity(null)).toList();
            double weight = parts.stream().mapToDouble(p -> -p.getGravity(null).y * p.getMass()).sum();
            float scale = core.getControlAttr().locomotion().flight().orElseThrow().gravityScale();
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().flightView(new Vec3(0, 0, 1)).build());
            core.postEvent(MechaEvent.TOGGLE_FLIGHT);
            for (int i = 0; i < 5; i++) {
                boolean flying = i < 4;
                if (!flying) core.postEvent(MechaEvent.TOGGLE_FLIGHT);
                float before = body.getLinearVelocity(null).y;
                core.prePhysicsTick(STEP_SECONDS);
                if ((control.getCurrentLocomotionMode() == LocomotionMode.FLIGHT) != flying)
                    throw new AssertionError("飞行切换必须在当步生效");
                if (core.getSubsystemController().getThrusters().stream().anyMatch(j -> j.deliveredImpulse() > 0))
                    throw new AssertionError("松油滑翔不得调用喷口补偿重力");
                double actual = (body.getLinearVelocity(null).y - before) * body.getControllerMass();
                double expected = flying ? weight * (1 - scale) * STEP_SECONDS : 0;
                if (Math.abs(actual - expected) > 1e-4)
                    throw new AssertionError("整机重力补偿冲量 " + actual + "，预期 " + expected);
                for (int j = 0; j < parts.size(); j++) {
                    if (!gravity.get(j).equals(parts.get(j).getGravity(null)))
                        throw new AssertionError("重力补偿必须保留各刚体的重力属性");
                }
            }
        });
    }

    /**
     * 主线程准备直线飞行，物理线程给整机施加持续的横向与竖向偏载，检查质心航迹能否恢复。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void flightTrim(GameTestHelper helper) {
        scenario(helper, 395, false, core -> {
            var front = new WorldDirection(0, 1);
            core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(front).facingWorld(front)
                    .flightView(new Vec3(0, 0, 1)).build());
            core.postEvent(MechaEvent.TOGGLE_FLIGHT);
            int deploy = (int) Math.ceil(core.getControlAttr().locomotion().hoverDeploymentTime() / STEP_SECONDS);
            for (int i = 0; i <= deploy; i++) stepFlight(core);
            var bodies = core.getTopology().nodes().stream().flatMap(p -> p.subParts.values().stream())
                    .map(p -> p.body).filter(PhysicsRigidBody::isDynamic).toList();
            var impulse = new Vector3f();
            for (int i = 0; i < 200; i++) {
                stepFlight(core);
                for (var body : bodies) {
                    body.applyCentralImpulse(impulse.set(2, -3, 0).multLocal((float) (body.getMass() * STEP_SECONDS)));
                }
            }
            // 汇总各刚体动量，排除关节内力对单个部件的影响。
            var momentum = new Vector3f();
            for (var body : bodies) momentum.addLocal(body.getLinearVelocity(impulse).multLocal(body.getMass()));
            if (!(momentum.z > 0) || Math.hypot(momentum.x, momentum.y) > core.getBody().getControllerMass() * .1)
                throw new AssertionError("持续偏载下应保持前推并消除航迹偏差 " + momentum);
        });
    }

    /**
     * 服务端主线程安排空中交接，物理线程验证模式、作动量和喷口出力。
     * @param helper 本次测试的场景与完成条件
     */
    @GameTest(template = "empty_platform", batch = "armsThruster", timeoutTicks = 300)
    public static void flightControl(GameTestHelper helper) {
        scenario(helper, 342, false, core -> {
            var control = core.getMechaControl();
            var jets = core.getSubsystemController().getThrusters();
            var front = new WorldDirection(0, 1);
            var forward = MechaConditionSnapshot.builder().moveWorld(front).facingWorld(front)
                    .flightView(new Vec3(0, 0, 1)).build();
            core.writeConditionSnapshot(forward);
            core.postEvent(MechaEvent.TOGGLE_FLIGHT);
            stepFlight(core);
            if (control.getCurrentLocomotionMode() != LocomotionMode.FLIGHT
                    || control.snapshotLogicState().vertical() != Vertical.FLY)
                throw new AssertionError("飞行接管与空中动作应在同一物理步生效");
            int deploy = (int) Math.ceil(core.getControlAttr().locomotion().hoverDeploymentTime() / STEP_SECONDS);
            boolean open = false;
            for (int i = 0; i <= deploy + 2; i++) {
                stepFlight(core);
                float extension = control.snapshotLogicState().hoverDeployment();
                for (var jet : jets) {
                    if (jet.deliveredImpulse() <= 0) continue;
                    if (jet.name.endsWith("_fold") && extension > 0) throw new AssertionError("展开时收拢面应关闭");
                    if (jet.name.contains("_open_")) {
                        if (extension < 1) throw new AssertionError("机构到位后才可启用展开面");
                        open = true;
                    }
                }
            }
            if (!open) throw new AssertionError("飞行前推应调度已展开的主推");
            core.writeConditionSnapshot(forward.toBuilder().flightView(new Vec3(-1, 0, 1)).build());
            stepFlight(core);
            var turn = control.snapshotLogicState().flightInput();
            if (!(turn.getY() > 0 && turn.getZ() > 0)) throw new AssertionError("向右转弯时应请求右偏航和右滚转");
            core.writeConditionSnapshot(forward.toBuilder().moveWorld(WorldDirection.NONE)
                    .flightView(new Vec3(-1, 0, 1)).build());
            stepFlight(core);
            if (jets.stream().anyMatch(jet -> jet.deliveredImpulse() > 0))
                throw new AssertionError("前推转滑翔的当步必须释放连续推力");
            if (control.snapshotLogicState().flightInput().getY() <= 0)
                throw new AssertionError("跟随视线滑翔时机头应继续响应转向");
            core.writeConditionSnapshot(forward.toBuilder().moveWorld(new WorldDirection(0, -1)).build());
            for (int i = 0; i < 100; i++) stepFlight(core);
            double along = 0;
            var axis = new Vector3f();
            // 此处没有引擎积分，打开动力学采样窗口读取同一姿态的轴线及最近一次交付量。
            var controller = core.getSubsystemController();
            controller.beginPhysicsStep(core, STEP_SECONDS);
            try {
                for (var jet : jets) {
                    jet.worldAxis(axis);
                    along += jet.deliveredImpulse() * axis.z;
                }
            } finally {
                controller.endPhysicsStep();
            }
            if (!(along < 0)) throw new AssertionError("反推时合冲量应朝后，实际纵向冲量 " + along);
            core.postEvent(MechaEvent.TOGGLE_FLY);
            stepFlight(core);
            var state = control.snapshotLogicState();
            if (state.vertical() != Vertical.HOVER || state.hoverDeployment() != 1 || state.flightInput().getZ() != 0)
                throw new AssertionError("悬浮接管时应维持展开状态并释放飞行舵量");
        });
    }

    /**
     * 物理线程在手动连续驱动飞控的场景中积分各刚体重力，平衡每步控制器交付的支撑冲量。
     * @param core 本次空中试验的机体
     */
    private static void stepFlight(ArmsCore core) {
        core.prePhysicsTick(STEP_SECONDS);
        var impulse = new Vector3f();
        for (var part : core.getTopology().nodes()) {
            for (var sub : part.subParts.values()) {
                var body = sub.body;
                if (!body.isDynamic()) continue;
                body.applyCentralImpulse(body.getGravity(impulse).multLocal((float) (body.getMass() * STEP_SECONDS)));
            }
        }
    }
}
