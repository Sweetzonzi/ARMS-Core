package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 客户端（无身体）形态的 MechaControl 接线测试。
 * <p>
 * 覆盖双端化之后客户端侧的三条不变量与下行通道：
 * <ul>
 *   <li>没有控制器刚体、没有逻辑状态机，许可查询不再解引用空逻辑树；</li>
 *   <li>物理步在无身体时可以安全跑完（只跑下行写入与表现层推进）；</li>
 *   <li>六项与 one-hot 由下行通道写入，且写入发生在物理步帧首而不是发布当刻。</li>
 * </ul>
 * 这些用例不构造 PhysicsSpace，也不触碰 jme3 native：客户端形态本来就不建刚体。
 *
 * @author Sweetzonzi
 */
class MechaControlClientTest {

    private static final float DT = 1f / 60f;

    @Test
    void clientInstanceHasNoBodyAndNoLogicTree() {
        MechaControl control = new MechaControl(MechaControlAttr.DEFAULT, null);

        assertFalse(control.hasBody());
        assertNull(control.getBody());
        assertNull(control.getLogicStateMachine());
        assertFalse(control.canMove(), "没有逻辑树时不得解引用空引用");
        assertFalse(control.canJump());
    }

    @Test
    void clientKeepsAimAndConsumesEachFireEventOnce() {
        var control = new MechaControl(MechaControlAttr.DEFAULT, null);
        var state = new MechaControl.LogicStateSnapshot(Posture.STAND, Gait.IDLE, Vertical.GROUND, 10f,
                LocomotionMode.WALK, 1, false, DodgeDirection.NONE, OperatorMode.COMBAT, CombatPose.AIM);
        control.presentLogicState(state, List.of(MotionEvent.AIM_FIRE), false);
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(CombatPose.AIM, control.snapshotLogicState().combatPose());
        assertEquals(List.of(MotionEvent.AIM_FIRE), control.motionEvents());
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(CombatPose.AIM, control.snapshotLogicState().combatPose());
        assertEquals(List.of(), control.motionEvents());
    }

    @Test
    void downlinkStateReachesTheContainerOnlyOnTheNextPhysicsStep() {
        MechaControl control = new MechaControl(MechaControlAttr.DEFAULT, null);

        control.applySyncedLogicState(new MechaControl.LogicStateSnapshot(
                Posture.CROUCH, Gait.SPRINT, Vertical.FALL, 42f, LocomotionMode.DRIVE, 3));

        assertEquals(Posture.STAND, control.getCurrentPosture(),
                "发布当刻不得生效：写入点是物理步帧首");
        assertEquals(Gait.IDLE, control.getCurrentGait());

        control.onPhysicsStep(DT, ControllerState.ACTIVE);

        assertEquals(LocomotionMode.DRIVE, control.getCurrentLocomotionMode());
        assertEquals(3, control.snapshotLogicState().availableModes());
        assertEquals(Posture.CROUCH, control.getCurrentPosture());
        assertEquals(Gait.SPRINT, control.getCurrentGait());
        assertEquals(Vertical.FALL, control.snapshotLogicState().vertical());
        assertEquals(42f, control.snapshotLogicState().energy(), 1.0e-6f);
    }

    /**
     * 主线程侧的投影出口：发布的那一份可读，等值重复发布不换引用。
     * <p>
     * 消费者是宿主实体的冲刺旗标，它每 tick 在主线程读一次；那份判定不能绕道状态变量容器
     * （物理线程独占）。
     */
    @Test
    void syncedLogicStateIsPublishedForMainThreadReaders() {
        MechaControl control = new MechaControl(MechaControlAttr.DEFAULT, null);
        assertNull(control.getSyncedLogicState(), "尚未投影过时为空");

        MechaControl.LogicStateSnapshot sprint =
                new MechaControl.LogicStateSnapshot(Posture.STAND, Gait.SPRINT, Vertical.GROUND, 10f, LocomotionMode.WALK, 1);
        control.applySyncedLogicState(sprint);

        assertEquals(sprint, control.getSyncedLogicState());
        assertEquals(Gait.SPRINT, control.getSyncedLogicState().gait());

        control.applySyncedLogicState(new MechaControl.LogicStateSnapshot(
                Posture.STAND, Gait.SPRINT, Vertical.GROUND, 10f, LocomotionMode.WALK, 1));
        assertSame(sprint, control.getSyncedLogicState(), "等值重复发布沿用旧引用，不产生新对象");
    }

    /** 客户端物理步不碰角色控制器，因此在没有身体时也必须安全。 */
    @Test
    void clientPhysicsStepSurvivesInputAndEventsWithoutABody() {
        MechaControl control = new MechaControl(MechaControlAttr.DEFAULT, null);
        control.applyConditionSnapshot(MechaConditionSnapshot.builder()
                .moveWorld(WorldDirection.relative(37f, 1f, -1f))
                .facingWorld(WorldDirection.relative(37f, 1, 0))
                .jumpPressed(true)
                .isDead(false)
                .build());
        control.postEvent(MechaEvent.DODGE);
        control.postEvent(MechaEvent.JUMP_RELEASE);

        assertDoesNotThrow(() -> control.onPhysicsStep(DT, ControllerState.ACTIVE));
        assertDoesNotThrow(() -> control.onPhysicsStep(DT, ControllerState.ACTIVE));
    }

    @Test
    void downlinkCarriesOperatorModeToSharedVariables() {
        MechaControl control = new MechaControl(MechaControlAttr.DEFAULT, null);
        control.applySyncedLogicState(new MechaControl.LogicStateSnapshot(
                Posture.STAND, Gait.IDLE, Vertical.GROUND, 0f, LocomotionMode.WALK, 1,
                false, io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection.NONE,
                OperatorMode.COMBAT));

        assertEquals(OperatorMode.EXPLORE, control.snapshotLogicState().operatorMode(),
                "发布当刻不得生效：写入点是物理步帧首");
        control.onPhysicsStep(DT, ControllerState.ACTIVE);
        assertEquals(OperatorMode.COMBAT, control.snapshotLogicState().operatorMode());
    }

    /** 同一个装配体的表现层编排器在客户端形态下也必须存在（动画推进住在它里面）。 */
    @Test
    void clientInstanceStillHasAPresentationOrchestrator() {
        MechaControl control = new MechaControl(MechaControlAttr.DEFAULT, null);

        assertFalse(control.getPresentation().isStarted(),
                "尚未注入动画目标，表现层不应建立");
        assertEquals(0, control.getPresentation().getTargets().size());
        assertDoesNotThrow(() -> control.getPresentation().progress(DT));
    }
}
