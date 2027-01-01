package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.shapes.CollisionShape;
import com.jme3.math.Vector3f;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import lombok.Getter;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.ENERGY;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.GAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MechaControl 接线测试：验证旁路观测/反向控制门控、事件 latch、ENERGY 初始化。
 * <p>
 * 只调用 {@code frameLogic}（不触碰 KCC 物理积分与 native rayTest），
 * 但 MechaCharacter / PhysicsSpace 构造本身需要 jme3 native 库可加载
 * （NeoForge unitTest 运行时提供）。
 *
 * @author Sweetzonzi
 */
class MechaControlTest {

    private static final float DT = 1f / 20f;

    /** 测试共享物理空间（frameLogic 不实际使用，仅满足 KCC 构造） */
    private static PhysicsSpace physicsSpace;

    private RecordingMechaCharacter kcc;
    private MechaControl control;
    /** 独立逻辑测试注入的当步可用模式。 */
    private int available;

    @BeforeAll
    static void createSharedPhysicsSpace() {
        physicsSpace = new PhysicsSpace(
                new Vector3f(-1000f, -1000f, -1000f),
                new Vector3f(1000f, 1000f, 1000f));
    }

    @BeforeEach
    void setUp() {
        kcc = new RecordingMechaCharacter(MechaBodyPreset.newBodyShape(), physicsSpace);
        kcc.pushOff.add(VirtualCharacterRig.LEG);
        kcc.pushOff.add(VirtualCharacterRig.LEG);
        available = LocomotionMode.WALK.bit();
        control = new MechaControl(MechaControlAttr.DEFAULT, kcc, () -> available);
    }

    @Test
    void headTracksInBodySpaceAndClampsVerticalLook() {
        var head = MechaControl.solveHead(170, new Vec3(1, 0, -1).normalize(), Vec3.ZERO);
        assertEquals(55, head.getY(), .001);
        assertEquals(-45, MechaControl.solveHead(120, new Vec3(0, 1, 0), Vec3.ZERO).getX(), .001);
        assertEquals(50, MechaControl.solveHead(0, new Vec3(0, -1, 0), Vec3.ZERO).getX(), .001);
        assertEquals(0, MechaControl.solveHead(0, new Vec3(1, 0, 0), Vec3.ZERO).getY(), .001);
        var back = new Vec3(0, 0, -1);
        assertEquals(0, MechaControl.solveHead(0, back, Vec3.ZERO).getY(), .001);
        assertEquals(-45, MechaControl.solveHead(0, back, new Vec3(1, 0, 1).normalize()).getY(), .001);
    }

    @Test
    void lookAnglesStayUnclampedRelativeToBodyAndWrapAcrossBack() {
        var look = MechaControl.solveLook(0f, new Vec3(-1, 0, 0));
        assertEquals(-90, look.getY(), .001, "面南看西（向右）时原始偏航为 -90°，不截断到 YSM 的 -85°");
        assertEquals(0, look.getX(), .001);

        var left = MechaControl.solveLook(0f, new Vec3(1, 0, 0));
        assertEquals(90, left.getY(), .001, "面南看东（向左）时原始偏航为 +90°");

        var bodyWest = MechaControl.solveLook(90f, new Vec3(0, 0, 1));
        assertEquals(90, bodyWest.getY(), .001, "机体基准世界偏航参与相对角计算");

        var backRight = MechaControl.solveLook(0f, new Vec3(-1, 0, -1).normalize());
        assertEquals(-135, backRight.getY(), .001, "侧后方原始偏航越过 YSM 限幅仍保留数值");

        var backLeft = MechaControl.solveLook(0f, new Vec3(1, 0, -1).normalize());
        assertEquals(135, backLeft.getY(), .001);

        var wrapped = MechaControl.solveLook(170f, new Vec3(1, 0, 0));
        assertEquals(-100, wrapped.getY(), .001, "跨正后方取最短相对角而不是累积偏航差");

        var up = MechaControl.solveLook(0f, new Vec3(0, 1, 0));
        assertEquals(90, up.getX(), .001, "俯仰向上为正");
        assertEquals(0, up.getY(), .001, "竖直观察没有水平偏航");

        var down = MechaControl.solveLook(0f, new Vec3(0, -1, 0));
        assertEquals(-90, down.getX(), .001);
        var rest = MechaControl.solveLook(0f, Vec3.ZERO);
        assertEquals(0, rest.getX(), .001);
        assertEquals(0, rest.getY(), .001);
    }

    @Test
    void interactionTurnsOnlyBeyondHeadRangeAndReleasesMovement() {
        var input = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1))
                .lookWorld(new Vec3(-1, 0, 0)).build();
        control.applyConditionSnapshot(input);
        control.frameLogic(DT);
        assertEquals(0, kcc.getCurrentYaw(), .001);
        control.applyConditionSnapshot(input.toBuilder().interacting(true).build());
        control.frameLogic(DT);
        assertEquals(90, Math.toDegrees(kcc.getCurrentYaw()), .001);
        assertEquals(0, control.getHeadRotation().getY(), .001);
        control.applyConditionSnapshot(input.toBuilder().interacting(true).lookWorld(new Vec3(-1, 0, 1)).build());
        control.frameLogic(DT);
        assertEquals(45, Math.toDegrees(kcc.getCurrentYaw()), .001);
        control.applyConditionSnapshot(input);
        control.frameLogic(DT);
        assertEquals(0, kcc.getCurrentYaw(), .001);
        control.applyConditionSnapshot(input.toBuilder().interacting(true).lookWorld(new Vec3(-1, 0, 1)).build());
        control.frameLogic(DT);
        assertEquals(0, kcc.getCurrentYaw(), .001);
        assertEquals(45, control.getHeadRotation().getY(), .001);
    }

    @Test
    void invalidLookNeverReachesAnimation() {
        var input = MechaConditionSnapshot.builder().lookWorld(new Vec3(Double.NaN, 0, 0))
                .glanceWorld(new Vec3(0, Double.POSITIVE_INFINITY, 0)).build();
        assertEquals(Vec3.ZERO, input.lookWorld());
        assertEquals(Vec3.ZERO, input.glanceWorld());
    }

    @Test
    void cycleOnlyOncePerBatchAndPublishModeAndCapabilityOnlyChanges() {
        control.frameLogic(DT);
        var initial = control.snapshotLogicState();
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        assertSame(initial, control.snapshotLogicStateIfChanged(initial));
        available = 3;
        control.frameLogic(DT);
        var fitted = control.snapshotLogicStateIfChanged(initial);
        assertEquals(3, fitted.availableModes());
        assertEquals(LocomotionMode.WALK, fitted.locomotionMode());
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        var driving = control.snapshotLogicStateIfChanged(fitted);
        assertEquals(LocomotionMode.DRIVE, driving.locomotionMode());
        assertEquals(fitted.gait(), driving.gait());
        control.frameLogic(DT);
        assertSame(driving, control.snapshotLogicStateIfChanged(driving));
        available = 1;
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
    }

    @Test
    void m18SprintAndDodgeHandOffOnceAndPublishTheCorrectGaitAndDirection() throws IOException {
        try (var stream = getClass().getResourceAsStream("/spark_modules/arms_core.builtin/arms_core/arms_frames/m18_exosuit.json")) {
            var json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            var frame = ArmsFrame.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
            available = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit();
            control = new MechaControl(MechaControlAttr.forCharacter(frame.locomotion()), kcc, () -> available);
        }
        control.getVariables().set(MechaStateVariableKeys.WALK_GEARS, Gait.CREEP.bit() | Gait.JOG.bit());
        var sprint = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).trySprint(true).build();
        control.applyConditionSnapshot(sprint);
        control.applyConditionSnapshot(sprint);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        assertEquals(Gait.SPRINT, control.getCurrentGait());

        kcc.supportedForTest = false;
        kcc.coyoteForTest = true;
        control.postDodge(new WorldDirection(1, 0));
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        assertEquals(Gait.SPRINT, control.getCurrentGait());
        assertFalse(control.getVariables().get(MechaStateVariableKeys.EVENT_DODGE));
        assertEquals(0, kcc.dodgeImpulses);
        kcc.supportedForTest = true;
        control.frameLogic(DT);
        assertEquals(0, kcc.dodgeImpulses, "拒绝的闪避不可延迟到落地重放");

        control.postDodge(new WorldDirection(1, 0));
        control.frameLogic(DT);
        var dodge = control.snapshotLogicState();
        assertEquals(LocomotionMode.WALK, dodge.locomotionMode());
        assertEquals(Gait.DODGE, dodge.gait());
        assertEquals(DodgeDirection.LEFT, dodge.dodgeDirection());
        control.postDodge(new WorldDirection(-1, 0));
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        for (int i = 0; i < 12; i++) {
            control.applyConditionSnapshot(sprint);
            control.frameLogic(DT);
            assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
        }
        assertEquals(1, kcc.dodgeImpulses);
        assertEquals(Gait.JOG, control.getCurrentGait());

        // 两个输入包落在同一物理步内，新的请求仍可切换。持续冲刺不能夺回手动选择。
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.applyConditionSnapshot(sprint);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
    }

    @Test
    void walkRequestChoosesFirstAvailableTargetEvenWhenBothModesCanCreep() {
        var config = ArmsFrame.Locomotion.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"walk":{"transitions":[{"slide":"event.walk"},{"drive":"event.walk"}]},
                 "drive":{"transitions":[{"walk":"event.walk"}]}}
                """)).getOrThrow();
        available = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit();
        control = new MechaControl(MechaControlAttr.forCharacter(config), kcc, () -> available);
        var walk = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).tryWalk(true).build();
        control.applyConditionSnapshot(walk);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        assertEquals(Gait.CREEP, control.getCurrentGait());
        control.applyConditionSnapshot(walk.toBuilder().build());
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
    }

    @Test
    void sprintEdgeDoesNotWaitForPowerOrReplayAfterDisabledControlOrPureSteering() {
        var config = ArmsFrame.Locomotion.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"walk":{"transitions":[{"drive":"event.sprint"}]}}
                """)).getOrThrow();
        control = new MechaControl(MechaControlAttr.forCharacter(config), kcc, () -> available);
        var forward = new WorldDirection(0, 1);
        var sprint = MechaConditionSnapshot.builder().moveWorld(forward).facingWorld(forward).trySprint(true).build();
        control.applyConditionSnapshot(sprint);
        control.frameLogic(DT);
        available |= LocomotionMode.DRIVE.bit();
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.applyConditionSnapshot(sprint);
        control.beginPhysicsStep(DT, false, ControllerState.DISABLED);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.applyConditionSnapshot(sprint.toBuilder().moveWorld(new WorldDirection(1, 0)).build());
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
    }

    @Test
    void walkAndDriveUseTheirOwnGearSetInThePublishedSwitchStep() {
        available = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit();
        var variables = control.getLogicStateMachine().getVariables();
        variables.set(MechaStateVariableKeys.WALK_GEARS, Gait.CREEP.bit());
        var forward = new WorldDirection(0, 1);
        var move = MechaConditionSnapshot.builder().moveWorld(forward).facingWorld(forward).build();
        control.applyConditionSnapshot(move);
        control.frameLogic(DT);
        assertEquals(Gait.CREEP, control.getCurrentGait());
        control.applyConditionSnapshot(move.toBuilder().trySprint(true).build());
        control.frameLogic(DT);
        assertEquals(Gait.CREEP, control.getCurrentGait());
        assertEquals(forward, kcc.getMoveIntent());

        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        assertEquals(Gait.JOG, control.getCurrentGait());
        control.frameLogic(DT);
        var sprinting = control.snapshotLogicState();
        assertEquals(Gait.SPRINT, sprinting.gait());

        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        var walking = control.snapshotLogicStateIfChanged(sprinting);
        assertEquals(LocomotionMode.WALK, walking.locomotionMode());
        assertEquals(Gait.CREEP, walking.gait());
        assertEquals("creep", control.snapshotMachineStates().get("logic.stand_gait"));
        assertTrue(variables.get(MechaStateVariableKeys.IS_CREEPING));
        assertFalse(variables.get(MechaStateVariableKeys.IS_SPRINTING_G));
    }

    @Test
    void cameraDriveSelectsReverseOnTheFirstAimStepAndReleasesItWithAim() {
        available |= LocomotionMode.DRIVE.bit();
        var rearLeft = WorldDirection.relative(0, -1, 1);
        var drive = MechaConditionSnapshot.builder().moveWorld(rearLeft).driveLongitudinal(-1)
                .aiming(true).lookWorld(new Vec3(0, 1, 0)).build();
        control.applyConditionSnapshot(drive);
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        assertEquals(-135, Math.toDegrees(kcc.getCurrentYaw()), 1e-4);

        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.frameLogic(DT);
        assertEquals(45, Math.toDegrees(kcc.getCurrentYaw()), 1e-4);
        assertEquals(rearLeft, kcc.getMoveIntent());
        control.applyConditionSnapshot(drive.toBuilder().moveWorld(WorldDirection.NONE)
                .lookWorld(new Vec3(-1, 0, 0)).build());
        control.frameLogic(DT);
        assertEquals(45, Math.toDegrees(kcc.getCurrentYaw()), 1e-4);

        control.applyConditionSnapshot(drive.toBuilder().aiming(false).build());
        control.frameLogic(DT);
        assertEquals(-135, Math.toDegrees(kcc.getCurrentYaw()), 1e-4);
        control.applyConditionSnapshot(drive.toBuilder().facingWorld(rearLeft).build());
        control.frameLogic(DT);
        assertEquals(-135, Math.toDegrees(kcc.getCurrentYaw()), 1e-4);
    }

    @Test
    void oppositeAimInputsReverseWheelThrottleWithoutChangingTheSteeringTarget() {
        available = LocomotionMode.DRIVE.bit();
        var ahead = MechaConditionSnapshot.builder().aiming(true).driveLongitudinal(1)
                .moveWorld(WorldDirection.relative(0, 1, -1)).build();
        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.applyConditionSnapshot(ahead);
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        assertEquals(Math.sqrt(.5), kcc.throttle, 1e-5);
        assertEquals(45, Math.toDegrees(kcc.getCurrentYaw()), 1e-4);

        var back = ahead.toBuilder().driveLongitudinal(-1).moveWorld(WorldDirection.relative(0, -1, 1)).build();
        control.applyConditionSnapshot(back);
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(-1, kcc.throttle, 1e-5);
        assertEquals(45, Math.toDegrees(kcc.getCurrentYaw()), 1e-4);
        control.applyConditionSnapshot(back.toBuilder().moveWorld(WorldDirection.NONE).build());
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(0, kcc.throttle);
        assertEquals(45, Math.toDegrees(kcc.getCurrentYaw()), 1e-4);
    }

    @Test
    void lateralInputSwitchesBetweenSteeringAndWalkingWithoutWaitingForAnotherInput() {
        available = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit();
        control.getLogicStateMachine().getVariables().set(MechaStateVariableKeys.WALK_GEARS, Gait.CREEP.bit());
        applyInput(0, 1);
        control.frameLogic(DT);
        assertEquals(Gait.CREEP, control.getCurrentGait());
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        assertEquals(Gait.IDLE, control.getCurrentGait());
        assertTrue(control.canMove());

        available = LocomotionMode.WALK.bit();
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
        assertEquals(Gait.CREEP, control.getCurrentGait());
        assertTrue(kcc.getMoveIntent().present());
    }

    @Test
    void runningGearLossClearsItsWheelWeightAndDeniedSprintCutsThrottleEvenInBypass() {
        available = LocomotionMode.DRIVE.bit();
        var variables = control.getLogicStateMachine().getVariables();
        var forward = new WorldDirection(0, 1);
        var sprint = MechaConditionSnapshot.builder().moveWorld(forward).facingWorld(forward).trySprint(true).build();
        control.applyConditionSnapshot(sprint);
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertTrue(kcc.wheelWeights[1] > 0 && kcc.wheelWeights[2] > 0);
        variables.set(MechaStateVariableKeys.DRIVE_GEARS, Gait.CREEP.bit());
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(Gait.CREEP, control.getCurrentGait());
        assertTrue(kcc.wheelWeights[0] > 0);
        assertEquals(0, kcc.wheelWeights[1]);
        assertEquals(0, kcc.wheelWeights[2]);

        variables.set(MechaStateVariableKeys.DRIVE_GEARS, Gait.SPRINT.bit());
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(Gait.SPRINT, control.getCurrentGait());
        assertEquals(1f, kcc.throttle);
        variables.set(ENERGY, 0f);
        control.setBypassObservation(true);
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(Gait.IDLE, control.getCurrentGait());
        assertFalse(kcc.getMoveIntent().present());
        assertEquals(0f, kcc.throttle);
        assertTrue(control.canJump());
    }

    @Test
    void standingSlowWalkWorksAcrossGroundModesAndDodgeExitsToJog() {
        available = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit();
        var forward = new WorldDirection(0, 1);
        var move = MechaConditionSnapshot.builder().moveWorld(forward).facingWorld(forward).build();
        control.applyConditionSnapshot(move.toBuilder().tryWalk(true).build());
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
        assertEquals(Posture.STAND, control.getCurrentPosture());
        assertEquals(Gait.CREEP, control.getCurrentGait());

        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        assertEquals(Posture.STAND, control.getCurrentPosture());
        assertEquals(Gait.CREEP, control.getCurrentGait());

        control.applyConditionSnapshot(move);
        control.postEvent(MechaEvent.DODGE);
        control.frameLogic(DT);
        assertEquals(Gait.DODGE, control.getCurrentGait());
        for (int i = 0; i < 10; i++) control.frameLogic(DT);
        assertEquals(Gait.JOG, control.getCurrentGait());
    }

    @Test
    void hoverInterpolatesMoveAndFacingIndependentlyAcrossTheYawSeam() {
        available |= LocomotionMode.HOVER.bit();
        var start = MechaConditionSnapshot.builder().moveWorld(WorldDirection.relative(175, 1, 0))
                .facingWorld(WorldDirection.relative(50, 1, 0)).build();
        control.applyConditionSnapshot(start);
        control.postEvent(MechaEvent.TOGGLE_FLY);
        control.frameLogic(.01f);
        assertEquals(LocomotionMode.HOVER, control.getCurrentLocomotionMode());
        assertEquals(start.moveWorld(), kcc.getMoveIntent());
        var end = start.toBuilder().moveWorld(WorldDirection.relative(-175, 1, 0))
                .facingWorld(WorldDirection.relative(30, 1, 0)).build();
        for (int i = 1; i <= 5; i++) {
            control.applyConditionSnapshot(end);
            control.frameLogic(.01f);
            var expected = WorldDirection.relative(175 + 2 * i, 1, 0);
            assertEquals(expected.x(), kcc.getMoveIntent().x(), 1e-5);
            assertEquals(expected.z(), kcc.getMoveIntent().z(), 1e-5);
            assertEquals(50 - 4 * i, Math.toDegrees(kcc.getCurrentYaw()), .001);
        }
        assertEquals(end.moveWorld(), kcc.getMoveIntent());
    }

    @Test
    void slideRetargetsFromCurrentAngleAndSnapsOnReleaseReversalAndWarp() {
        available |= LocomotionMode.SLIDE.bit();
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        var start = MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).build();
        control.applyConditionSnapshot(start);
        control.frameLogic(.01f);
        assertEquals(LocomotionMode.SLIDE, control.getCurrentLocomotionMode());
        control.applyConditionSnapshot(start.toBuilder().moveWorld(WorldDirection.relative(20, 1, 0)).build());
        control.frameLogic(.025f);
        assertEquals(10, kcc.getMoveIntent().yawDegrees(), .001);
        control.applyConditionSnapshot(start.toBuilder().moveWorld(WorldDirection.relative(5, 1, 0)).build());
        control.frameLogic(.01f);
        assertEquals(9, kcc.getMoveIntent().yawDegrees(), .001);
        assertEquals(9, Math.toDegrees(kcc.getCurrentYaw()), .001);
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.frameLogic(.01f);
        assertEquals(WorldDirection.NONE, kcc.getMoveIntent());
        control.applyConditionSnapshot(start);
        control.frameLogic(.01f);
        assertEquals(start.moveWorld(), kcc.getMoveIntent());
        var diagonal = WorldDirection.relative(45, 1, 0);
        control.applyConditionSnapshot(start.toBuilder().moveWorld(diagonal).build());
        control.frameLogic(.01f);
        assertEquals(diagonal, kcc.getMoveIntent());
        var back = new WorldDirection(0, -1);
        control.applyConditionSnapshot(start.toBuilder().moveWorld(back).build());
        control.frameLogic(.01f);
        assertEquals(back, kcc.getMoveIntent());
        var warp = WorldDirection.relative(168, 1, 0);
        control.applyConditionSnapshot(start.toBuilder().moveWorld(warp).build());
        control.beginPhysicsStep(.01f, true, ControllerState.ACTIVE);
        assertEquals(warp, kcc.getMoveIntent());
    }

    @Test
    void groundEffectTakesOffFromContactAndLosesHoverWhenOnlyHorizontalBoostRemains() {
        var codec = LocomotionAttr.FIELDS.codec();
        var cushion = codec.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"locomotion":{"hover":{"ground_effect_force":2000,"ground_effect_height":2}}}
                """)).getOrThrow();
        var booster = codec.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"locomotion":{"hover":{"max_force":400}}}
                """)).getOrThrow();
        available |= cushion.mask() | booster.mask();
        control.postEvent(MechaEvent.TOGGLE_FLY);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.HOVER, control.getCurrentLocomotionMode());
        assertEquals(1, kcc.getHoverLift());

        kcc.groundForTest = kcc.supportedForTest = false;
        control.frameLogic(DT);
        assertEquals(LocomotionMode.HOVER, control.getCurrentLocomotionMode());
        assertEquals(0, kcc.getHoverLift());

        available = LocomotionMode.WALK.bit() | booster.mask();
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
    }

    @Test
    void hoverRequiresCreativeGrantAndConsumesJumpUntilReleased() {
        kcc.supportedForTest = false;
        control.postEvent(MechaEvent.TOGGLE_FLY);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
        control.setCreativeFlight(true);
        kcc.groundForTest = false;
        control.applyConditionSnapshot(MechaConditionSnapshot.builder().jumpPressed(true).build());
        control.postEvent(MechaEvent.TOGGLE_FLY);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.HOVER, control.getCurrentLocomotionMode());
        assertEquals(1, kcc.getHoverLift());
        assertFalse(kcc.isJumpHeld());

        control.applyConditionSnapshot(MechaConditionSnapshot.builder().tryCrouch(true).build());
        control.frameLogic(DT);
        assertEquals(-1, kcc.getHoverLift());
        assertEquals(LocomotionMode.HOVER, control.getCurrentLocomotionMode());

        kcc.groundForTest = true;
        control.applyConditionSnapshot(MechaConditionSnapshot.builder().jumpPressed(true).build());
        control.postEvent(MechaEvent.TOGGLE_FLY);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
        control.frameLogic(DT);
        assertFalse(kcc.isJumpHeld());
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.frameLogic(DT);
        control.applyConditionSnapshot(MechaConditionSnapshot.builder().jumpPressed(true).build());
        control.frameLogic(DT);
        assertTrue(kcc.isJumpHeld());
    }

    @Test
    void ctrlInFreeFallPreservesWalkChoiceAndRequiresANewPressToCrouch() {
        kcc.groundForTest = kcc.supportedForTest = false;
        var down = MechaConditionSnapshot.builder().tryCrouch(true).build();
        control.applyConditionSnapshot(down);
        control.frameLogic(DT);
        assertEquals(Posture.AIR, control.getCurrentPosture());
        assertEquals(Vertical.FALL, control.snapshotLogicState().vertical());
        assertFalse(control.getVariables().get(MechaStateVariableKeys.TRY_WALK));
        kcc.groundForTest = kcc.supportedForTest = true;
        control.frameLogic(DT);
        control.applyConditionSnapshot(down.toBuilder().tryWalk(true).build());
        control.frameLogic(DT);
        assertEquals(Posture.STAND, control.getCurrentPosture());
        assertTrue(control.getVariables().get(MechaStateVariableKeys.TRY_WALK));
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.frameLogic(DT);
        control.applyConditionSnapshot(down);
        control.frameLogic(DT);
        assertEquals(Posture.CROUCH, control.getCurrentPosture());
    }

    @Test
    void aLandingConsumesCrouchUntilTheKeyIsReleased() {
        kcc.supportedForTest = false;
        control.setCreativeFlight(true);
        control.postEvent(MechaEvent.TOGGLE_FLY);
        control.frameLogic(DT);
        var down = MechaConditionSnapshot.builder().tryCrouch(true).tryWalk(true).build();
        control.applyConditionSnapshot(down);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.HOVER, control.getCurrentLocomotionMode());
        kcc.supportedForTest = true;
        control.frameLogic(DT);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
        assertEquals(Posture.STAND, control.getCurrentPosture());
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.frameLogic(DT);
        control.applyConditionSnapshot(down);
        control.frameLogic(DT);
        assertEquals(Posture.CROUCH, control.getCurrentPosture());
    }

    @Test
    void noLegPushOffLeavesOrdinaryDriveButRejectsBothActions() {
        kcc.pushOff.clear();
        control.applyConditionSnapshot(MechaConditionSnapshot.builder().jumpPressed(true)
                .moveWorld(new WorldDirection(0, 1)).build());
        control.postDodge(new WorldDirection(1, 0));
        control.frameLogic(DT);
        assertTrue(control.canMove());
        assertFalse(control.canJump());
        assertFalse(kcc.isJumpHeld());
        assertEquals(Gait.JOG, control.getCurrentGait());
        assertEquals(DodgeDirection.NONE, control.snapshotLogicState().dodgeDirection());
        assertEquals(0, kcc.dodgeImpulses);
    }

    @Test
    void lossOfAllDeclaredModesBlocksMovementEvenInBypass() {
        available = LocomotionMode.DRIVE.bit();
        applyInput(1, 0);
        control.frameLogic(DT);
        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        available = 0;
        control.postEvent(MechaEvent.DODGE);
        control.frameLogic(DT);
        assertEquals(Gait.IDLE, control.getCurrentGait());
        assertFalse(control.canMove());
        assertFalse(control.canJump());
        assertEquals(0, control.snapshotLogicState().availableModes());
        assertFalse(kcc.getMoveIntent().present());
    }

    @Test
    void stunRejectsModeChangeWithoutResettingGait() {
        available = 3;
        control.postEvent(MechaEvent.STUN);
        control.postEvent(MechaEvent.TOGGLE_DRIVE);
        control.frameLogic(DT);
        assertEquals(Gait.STUN, control.getCurrentGait());
        assertEquals(LocomotionMode.WALK, control.getCurrentLocomotionMode());
    }

    @Test
    void disabledControllerDropsQueuedEventsAndInputUntilCurrentStepResumes() {
        applyInput(1f, 0f);
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertTrue(kcc.getMoveIntent().present());
        kcc.captureSyncState();
        var active = kcc.syncState();
        assertSame(kcc.getMoveIntent(), active.moveIntent());
        Gait before = control.getCurrentGait();

        control.postEvent(MechaEvent.STUN);
        control.onPhysicsStep(DT, ControllerState.DISABLED);
        assertFalse(kcc.getMoveIntent().present(), "disabled controller must clear stale movement input");
        assertSame(active, kcc.syncState());
        kcc.captureSyncState();
        assertEquals(WorldDirection.NONE, kcc.syncState().moveIntent());
        assertFalse(control.hasPendingEvent(MechaEvent.STUN), "disabled controller must drop queued events");
        assertEquals(before, control.getCurrentGait(), "logic tree must stay frozen while disabled");

        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertTrue(kcc.getMoveIntent().present(), "reactivation must use the current continuous input");
        assertFalse(control.hasPendingEvent(MechaEvent.STUN), "dropped events must not replay on reactivation");
        assertEquals(before, control.getCurrentGait());
    }

    private void applyInput(float forward, float strafe) {
        applyInputWithView(forward, strafe, 0f);
    }

    /** 写一份带视野偏航的快照；环境字段全部取默认值。 */
    private void applyInputWithView(float forward, float strafe, float viewYaw) {
        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .moveWorld(WorldDirection.relative(viewYaw, forward, strafe))
                .facingWorld(WorldDirection.relative(viewYaw, 1, 0))
                .build());
    }

    // ═══════════════════════════════════════════════
    // 旁路观测 / 朝向与移动方向接线
    // ═══════════════════════════════════════════════

    /** 默认走反向控制，视野偏航绝对覆写到控制器，并在同一物理步按朝向一次解算移动方向。 */
    @ParameterizedTest
    @CsvSource({
            "0,   1, 0,  0,  1",
            "0,   0, 1,  1,  0",
            "90,  1, 0, -1,  0",
            "90,  0, 1,  0,  1",
            "-45, 0, 0,  0,  0"
    })
    void viewYawAndMoveIntentWireThroughControlInOneStep(
            float viewYaw, float forward, float strafe, float expectedX, float expectedZ) {
        assertFalse(control.isBypassObservation());

        // 先写入另一朝向验证覆写不累积，再切到本组输入在同一步生效
        applyInputWithView(1f, 0f, 0f);
        control.frameLogic(DT);

        applyInputWithView(forward, strafe, viewYaw);
        control.frameLogic(DT);

        assertEquals((float) Math.toRadians(viewYaw), kcc.getCurrentYaw(), 1.0e-5f);
        assertEquals(forward != 0f || strafe != 0f, kcc.getMoveIntent().present());
        assertEquals(expectedX, kcc.getMoveIntent().x(), 1.0e-5f);
        assertEquals(expectedZ, kcc.getMoveIntent().z(), 1.0e-5f);
    }

    /** 死亡（含 ragdoll）时朝向冻结在最后一帧：此后到达的新视角不会被写入。 */
    @Test
    void deadControllerKeepsLastFacing() {
        applyInputWithView(0f, 0f, 90f);
        control.frameLogic(DT);
        assertEquals((float) Math.toRadians(90f), kcc.getCurrentYaw(), 1.0e-5f);

        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .facingWorld(WorldDirection.relative(180f, 1, 0))
                .isDead(true)
                .build());
        control.frameLogic(DT);

        assertEquals((float) Math.toRadians(90f), kcc.getCurrentYaw(), 1.0e-5f,
                "死亡后朝向应停在最后一帧");
    }

    /** 移动许可不门控朝向：硬直（CAN_MOVE=false）中仍能转身。 */
    @Test
    void facingFollowsViewEvenWhenMovementIsDenied() {
        control.setBypassObservation(false);

        applyInputWithView(1f, 0f, 90f);
        control.postEvent(MechaEvent.STUN);
        control.frameLogic(DT);

        assertFalse(control.canMove(), "stun 应禁止水平移动");
        assertFalse(kcc.getMoveIntent().present(), "禁止移动时移动意图被清零");
        kcc.captureSyncState();
        assertEquals(WorldDirection.NONE, kcc.syncState().moveIntent());
        assertEquals((float) Math.toRadians(90f), kcc.getCurrentYaw(), 1.0e-5f,
                "朝向不受 CAN_MOVE 门控");
    }

    @Test
    void bypassObservationPassesJumpRawThrough() {
        control.setBypassObservation(true);
        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .jumpPressed(true)
                .build());
        control.frameLogic(DT);

        assertTrue(kcc.isJumpHeld());
    }

    @Test
    void reverseControlAllowsGroundedAndCoyoteJumpButNotAfterWindowCloses() {
        assertFalse(control.isBypassObservation());
        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .jumpPressed(true)
                .build());
        control.frameLogic(DT);
        assertTrue(control.canJump());
        assertTrue(kcc.isJumpHeld(), "着地时按住的跳跃输入必须透传");

        kcc.groundForTest = false;
        kcc.coyoteForTest = true;
        control.frameLogic(DT);
        assertTrue(control.canJump(), "air 姿态下土狼宽限应继续放行 CAN_JUMP");
        assertTrue(kcc.isJumpHeld(), "宽限内按住输入必须继续透传");

        kcc.coyoteForTest = false;
        control.frameLogic(DT);
        assertFalse(control.canJump(), "宽限结束且未处于助推时 CAN_JUMP 应关闭");
        assertFalse(kcc.isJumpHeld());
    }

    // ═══════════════════════════════════════════════
    // 跳跃松开边沿：只走事件 latch，且恰好消费一次
    // ═══════════════════════════════════════════════

    /** 快照只表达"按住"：没有任何 JUMP_RELEASE 事件时，KCC 收不到松开边沿。 */
    @Test
    void jumpHeldAloneDoesNotProduceAReleaseEdge() {
        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .jumpPressed(true)
                .build());

        control.frameLogic(DT);
        control.frameLogic(DT);

        assertTrue(kcc.isJumpHeld());
        assertEquals(0, kcc.releaseCount);
    }

    /**
     * 一次 {@link MechaEvent#JUMP_RELEASE} 只 latch 一帧。
     * <p>
     * 这条边沿若跨帧重复送达，就会把稍后重新按下的那一次助推窗口提前掐断，因此必须钉住"恰好一次"。
     */
    @Test
    void jumpReleaseEventLatchesExactlyOnce() {
        control.setBypassObservation(true);
        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .jumpPressed(false)
                .build());
        control.postEvent(MechaEvent.JUMP_RELEASE);

        control.frameLogic(DT);
        assertTrue(kcc.lastReleased, "收到事件的物理帧应把松开边沿转发给 KCC");

        control.frameLogic(DT);
        assertFalse(kcc.lastReleased, "边沿不得跨帧重复 latch");
        assertEquals(1, kcc.releaseCount);
    }

    /** 反向控制模式下 CAN_JUMP=false 只拦"开始跳跃"，不能吞掉已经开始助推的释放边沿。 */
    @Test
    void gatedModeStillForwardsReleaseWhileBoosting() {
        control.setBypassObservation(false);
        kcc.boostingForTest = true;

        control.postEvent(MechaEvent.JUMP_RELEASE);
        control.frameLogic(DT);

        assertTrue(kcc.lastReleased);
    }

    /**
     * 反向控制模式下，离地后 CAN_JUMP 为假，但助推窗口内的 held 必须继续透传。
     * <p>
     * {@code CAN_JUMP} 只在 {@code Posture.STAND} 为真，离地即假；若门控写成
     * {@code jumpPressed && CAN_JUMP}，助推窗口会在离地第一步被掐死。这里把 KCC 置为离地以构造该场景。
     */
    @Test
    void gatedModeStillForwardsHeldWhileBoosting() {
        control.setBypassObservation(false);
        kcc.groundForTest = false;
        kcc.boostingForTest = true;

        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .jumpPressed(true)
                .build());
        control.frameLogic(DT);

        assertFalse(control.canJump(), "离地（air）姿态下 CAN_JUMP 为假");
        assertTrue(kcc.isJumpHeld(), "助推窗口内的 held 仍须透传");
    }

    @Test
    void gatedModeAllowsMovementWhenStateAllows() {
        control.setBypassObservation(false);

        applyInput(1f, 0f);
        control.frameLogic(DT);

        assertTrue(kcc.getMoveIntent().present());
    }

    @Test
    void gatedModeBlocksMovementWhenStateDenies() {
        control.setBypassObservation(false);

        // 死亡 → ragdoll（终态）→ CAN_MOVE=false → 移动输入清零
        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .moveWorld(WorldDirection.relative(0f, 1f, 0f))
                .facingWorld(WorldDirection.relative(0f, 1, 0))
                .isDead(true)
                .build());
        control.frameLogic(DT);

        assertFalse(kcc.getMoveIntent().present());
    }

    // ═══════════════════════════════════════════════
    // 事件 latch（跨线程投递 → 帧首消费）
    // ═══════════════════════════════════════════════

    @Test
    void dodgeDirectionIsRelativeToTheBodyAndOnlyChangesOnAnAcceptedDodge() {
        for (float yaw : new float[]{0, 90, -45, 180}) {
            assertEquals(DodgeDirection.LEFT, DodgeDirection.relativeTo(WorldDirection.relative(yaw, 0, 1), yaw));
            assertEquals(DodgeDirection.RIGHT, DodgeDirection.relativeTo(WorldDirection.relative(yaw, 0, -1), yaw));
            assertEquals(DodgeDirection.BACK, DodgeDirection.relativeTo(WorldDirection.relative(yaw, -1, 0), yaw));
            assertEquals(DodgeDirection.FORWARD, DodgeDirection.relativeTo(WorldDirection.relative(yaw, 1, 1), yaw));
        }
        for (var direction : DodgeDirection.values()) assertEquals(direction, DodgeDirection.fromId(direction.id()));
        assertEquals(DodgeDirection.NONE, DodgeDirection.fromId((byte) 127));

        applyInputWithView(0, 0, 90);
        control.frameLogic(DT);
        control.postDodge(WorldDirection.relative(90, 0, -1));
        control.frameLogic(DT);
        var first = control.snapshotLogicState();
        assertEquals(Gait.DODGE, first.gait());
        assertEquals(DodgeDirection.RIGHT, first.dodgeDirection());
        applyInputWithView(1, 0, -60);
        control.postDodge(WorldDirection.relative(-60, 0, 1));
        control.frameLogic(DT);
        assertEquals(DodgeDirection.RIGHT, control.snapshotLogicStateIfChanged(first).dodgeDirection());
        for (int i = 0; i < 10; i++) control.frameLogic(DT);
        assertEquals(DodgeDirection.NONE, control.snapshotLogicState().dodgeDirection());
        assertEquals(Gait.JOG, control.getCurrentGait());
    }

    @Test
    void postEventReachesStateMachineInNextFrame() {
        control.postEvent(MechaEvent.DODGE);
        control.frameLogic(DT);

        assertEquals(Gait.DODGE, control.getLogicStateMachine().getVariables().get(GAIT));
    }

    @Test
    void eventsAreDrainedAfterConsumption() {
        control.postEvent(MechaEvent.DODGE);
        control.frameLogic(DT);
        assertEquals(Gait.DODGE, control.getLogicStateMachine().getVariables().get(GAIT));

        // 下一帧无事件：dodge 因时长未到继续保持，不会因事件重复触发
        control.frameLogic(DT);
        assertEquals(Gait.DODGE, control.getLogicStateMachine().getVariables().get(GAIT));
        assertFalse(control.hasPendingEvent(MechaEvent.DODGE));
    }

    @Test
    void concurrentEventPostsAreNotLost() throws Exception {
        int threadCount = 4;
        int postsPerThread = 200;
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threadCount; t++) {
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < postsPerThread; i++) {
                    control.postEvent(MechaEvent.DODGE);
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();

        control.frameLogic(DT);

        // 事件去重后至少保留一个，且必须被消费到状态机
        assertEquals(Gait.DODGE, control.getLogicStateMachine().getVariables().get(GAIT));

        // 事件不残留到下一帧：再进一帧后本帧批应为空
        control.frameLogic(DT);
        assertFalse(control.hasPendingEvent(MechaEvent.DODGE));
    }

    /**
     * 投递端只写缓冲，不得改动已被物理线程取走的本帧批。
     * <p>
     * 这条不变量是「空批用共享不可变哨兵 {@code MechaControl#NO_EVENTS}」的前提：
     * 一旦 {@code postEvent} 改成原地修改当前集合，它就会去改那个共享实例。
     */
    @Test
    void postEventDoesNotMutateTheBatchBeingConsumed() {
        control.frameLogic(DT);
        Set<MechaEvent> batch = control.getPendingEvents();
        assertTrue(batch.isEmpty());

        control.postEvent(MechaEvent.DODGE);

        assertTrue(batch.isEmpty(), "投递不得改动已取走的本帧批");
        assertFalse(control.hasPendingEvent(MechaEvent.DODGE));

        // 下一帧才消费
        control.frameLogic(DT);
        assertTrue(control.hasPendingEvent(MechaEvent.DODGE));
    }

    // ═══════════════════════════════════════════════
    // 逻辑状态快照的按变化发布
    // ═══════════════════════════════════════════════

    /**
     * 六项全同时必须沿用旧快照（不新建）；任一项变了必须给新快照。
     */
    @Test
    void logicStateSnapshotIsReusedWhileNothingChanges() {
        control.frameLogic(DT);
        MechaControl.LogicStateSnapshot published = control.snapshotLogicState();

        assertSame(published, control.snapshotLogicStateIfChanged(published),
                "六项都未变时不得新建快照");

        StateVariableContainer vars = control.getLogicStateMachine().getVariables();
        vars.set(ENERGY, vars.get(ENERGY) - 1f);

        MechaControl.LogicStateSnapshot next = control.snapshotLogicStateIfChanged(published);
        assertNotSame(published, next, "有一项变了就要给新快照");
        assertEquals(vars.get(ENERGY), next.energy());
        assertSame(next, control.snapshotLogicStateIfChanged(next));
    }

    // ═══════════════════════════════════════════════
    // 操作模式
    // ═══════════════════════════════════════════════

    @Test
    void operatorModeTogglesByEventAndPublishesInLogicSnapshot() {
        MechaControl.LogicStateSnapshot initial = control.snapshotLogicState();
        assertEquals(OperatorMode.EXPLORE, initial.operatorMode());

        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.frameLogic(DT);

        MechaControl.LogicStateSnapshot next = control.snapshotLogicStateIfChanged(initial);
        assertNotSame(initial, next, "仅操作模式变化也必须发布新快照");
        assertEquals(OperatorMode.COMBAT, next.operatorMode());

        control.frameLogic(DT);
        assertEquals(OperatorMode.COMBAT, control.snapshotLogicState().operatorMode(),
                "切换事件只消费一次，不会在后续物理步重复翻转");

        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.frameLogic(DT);
        assertEquals(OperatorMode.EXPLORE, control.snapshotLogicState().operatorMode());
    }

    @Test
    void aimingHasPriorityAndOnlyActualShotsEmitEvents() {
        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.beginPhysicsStep(DT, false, ControllerState.ACTIVE);
        var ready = control.snapshotLogicState();
        assertEquals(CombatPose.READY, ready.combatPose());
        control.updateCombatPose(DT, true, true);
        var hip = control.snapshotLogicStateIfChanged(ready);
        assertEquals(CombatPose.HIP, hip.combatPose());
        assertTrue(control.motionEvents().isEmpty());

        control.applyConditionSnapshot(MechaConditionSnapshot.builder().aiming(true).build());
        control.beginPhysicsStep(DT, false, ControllerState.ACTIVE);
        control.onMainWeaponShot();
        control.onMainWeaponShot();
        control.updateCombatPose(DT, true, true);
        assertEquals(CombatPose.AIM, control.snapshotLogicStateIfChanged(hip).combatPose());
        assertEquals(List.of(MotionEvent.AIM_FIRE), control.motionEvents());

        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        for (int i = 0; i < 19; i++) {
            control.beginPhysicsStep(DT, false, ControllerState.ACTIVE);
            control.updateCombatPose(DT, false, true);
            assertTrue(control.motionEvents().isEmpty());
            assertEquals(CombatPose.HIP, control.snapshotLogicState().combatPose());
        }
        control.beginPhysicsStep(DT, false, ControllerState.ACTIVE);
        control.updateCombatPose(DT, false, true);
        assertEquals(CombatPose.READY, control.snapshotLogicState().combatPose());
    }

    @Test
    void operatorModeExitsOnExitEventAndSurvivesDisabledController() {
        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.frameLogic(DT);
        assertEquals(OperatorMode.COMBAT, control.snapshotLogicState().operatorMode());

        control.postEvent(MechaEvent.EXIT_OPERATOR_MODE);
        control.frameLogic(DT);
        assertEquals(OperatorMode.EXPLORE, control.snapshotLogicState().operatorMode());

        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.frameLogic(DT);
        assertEquals(OperatorMode.COMBAT, control.snapshotLogicState().operatorMode());
        control.beginPhysicsStep(DT, false, ControllerState.DISABLED);
        assertEquals(OperatorMode.COMBAT, control.snapshotLogicState().operatorMode(),
                "控制器暂时失能应保持操作模式");
    }

    @Test
    void operatorModeForcesExploreOnDeath() {
        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.frameLogic(DT);
        assertEquals(OperatorMode.COMBAT, control.snapshotLogicState().operatorMode());

        control.applyConditionSnapshot(MechaConditionSnapshot.builder().isDead(true).build());
        control.frameLogic(DT);
        assertEquals(OperatorMode.EXPLORE, control.snapshotLogicState().operatorMode());
    }

    @Test
    void operatorModeSurvivesRagdollPosture() {
        control.postEvent(MechaEvent.TOGGLE_OPERATOR_MODE);
        control.frameLogic(DT);
        assertEquals(OperatorMode.COMBAT, control.snapshotLogicState().operatorMode());

        control.getLogicStateMachine().getVariables().set(MechaStateVariableKeys.POSTURE, Posture.RAGDOLL);
        control.frameLogic(DT);
        assertEquals(OperatorMode.COMBAT, control.snapshotLogicState().operatorMode());
    }

    // ═══════════════════════════════════════════════
    // 测试 Holder
    // ═══════════════════════════════════════════════

    /**
     * 记录 {@code setJumpInput} 收到了什么的 KCC。
     * <p>
     * 只覆写输入入口、助推镜像与着地检测，不触发物理积分，因此本类不需要在物理空间里真实步进
     * （地面射线检测属 {@code MechaCharacter} 自身的测试范围）。
     */
    private static final class RecordingMechaCharacter extends MechaCharacter {

        private double[] wheelWeights;
        private float throttle;
        private int dodgeImpulses;

        @Override
        void requestDodgeImpulse(WorldDirection direction) {
            dodgeImpulses++;
            super.requestDodgeImpulse(direction);
        }

        @Override
        void setWheelInput(LocomotionAssembly assembly, Vector3f forward, float throttle, boolean enabled, double[] weights) {
            super.setWheelInput(assembly, forward, throttle, enabled, weights);
            wheelWeights = weights.clone();
            this.throttle = throttle;
        }

        /** 最近一次 {@code setJumpInput} 收到的松开标记 */
        private boolean lastReleased;
        /** 收到松开标记的次数 */
        private int releaseCount;
        /** 覆写 {@code isBoosting()} 的返回值，用于构造"已经在助推"的门控场景 */
        private boolean boostingForTest;
        /** 覆写 {@code onGround()} 的返回值，用于构造"离地后"的门控场景；默认与原生初值一致（着地） */
        private boolean groundForTest = true;
        private boolean supportedForTest = true;

        @Override
        public boolean isSupported() {
            return supportedForTest;
        }

        /** 覆写土狼宽限查询，用于隔离状态机门控接线。 */
        private boolean coyoteForTest;

        RecordingMechaCharacter(CollisionShape shape, PhysicsSpace space) {
            super(shape, space);
        }

        @Override
        public void setJumpInput(boolean held, boolean released) {
            this.lastReleased = released;
            if (released) {
                this.releaseCount++;
            }
            super.setJumpInput(held, released);
        }

        @Override
        public boolean isBoosting() {
            return boostingForTest;
        }

        @Override
        public boolean isOnGround() {
            return groundForTest;
        }

        @Override
        public boolean isCoyoteJumpAvailable() {
            return coyoteForTest;
        }
    }

    /** 自由后移和指定朝向共用一条世界路线，停止后不追随视角。 */
    @Test
    void freeAndAimedMovementShareOneWorldRoute() {
        var move = WorldDirection.relative(90, -1, 0);
        var free = MechaConditionSnapshot.builder().moveWorld(move).build();
        control.applyConditionSnapshot(free);
        control.frameLogic(DT);
        assertEquals(-Math.PI / 2, kcc.getCurrentYaw(), 1e-5);
        assertEquals(1, kcc.getMoveIntent().x(), 1e-5);
        control.applyConditionSnapshot(MechaConditionSnapshot.EMPTY);
        control.frameLogic(DT);
        assertEquals(-Math.PI / 2, kcc.getCurrentYaw(), 1e-5);
        control.applyConditionSnapshot(free.toBuilder().facingWorld(WorldDirection.relative(90, 1, 0)).build());
        control.frameLogic(DT);
        assertEquals(Math.PI / 2, kcc.getCurrentYaw(), 1e-5);
        assertEquals(1, kcc.getMoveIntent().x(), 1e-5);
    }
}
