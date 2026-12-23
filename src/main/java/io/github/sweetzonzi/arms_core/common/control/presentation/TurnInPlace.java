package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableKey;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import kotlin.jvm.JvmClassMappingKt;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;

/**
 * 步行待机与低速起步大角度转向时的转向变体选择。读取平滑偏航角速度（右正左负）和水平速率，
 * 通过进出迟滞、最小保持时间与起步转向时限防抖，并把状态保存在每台机体的表现变量中。
 */
enum TurnInPlace {
    NONE(null),
    LEFT(MechaAnimPreset.TURN_LEFT),
    RIGHT(MechaAnimPreset.TURN_RIGHT);

    /** 待机进入原地转向的偏航角速度下限（度/秒）。 */
    static final float ENTRY_YAW_SPEED = 35f;
    /** 待机退出原地转向的偏航角速度上限（度/秒），与进入阈值构成迟滞区间。 */
    static final float EXIT_YAW_SPEED = 12f;
    /** 起步移动借用转向片段的偏航角速度进出阈值（度/秒），避开直线起步的微小抖动。 */
    static final float MOVING_ENTRY_YAW_SPEED = 45f;
    static final float MOVING_EXIT_YAW_SPEED = 20f;
    /** 慢走与常跑/冲刺进入或维持起步转向的水平速率上限（m/s），含迟滞带宽。 */
    static final float CREEP_ENTRY_MAX_SPEED = 1.25f;
    static final float CREEP_EXIT_MAX_SPEED = 1.45f;
    static final float RUN_ENTRY_MAX_SPEED = 2.2f;
    static final float RUN_EXIT_MAX_SPEED = 2.6f;
    /** 速度回落到此值以下视为停步或折返过零点，刷新起步转向时长预算。 */
    static final float MOVING_RESET_SPEED = 0.35f;
    /** 进入或换向后的最小保持时长（秒），抑制短促抖动导致的闪烁；超速、离地或切模式仍立即退出。 */
    static final float MIN_HOLD_SECONDS = 0.15f;
    /** 移动起步单次借用转向片段的时长上限（秒），约半个步态周期，防止持续绕圈时一直踏步。 */
    static final float MAX_MOVING_TURN_SECONDS = 0.42f;
    /** 1.0x 播放倍率对应的参考偏航角速度（度/秒）。 */
    static final float REFERENCE_YAW_SPEED = 180f;
    static final float MIN_PLAYBACK_RATE = 0.65f;
    static final float MAX_PLAYBACK_RATE = 1.5f;

    private static final StateVariableKey<TurnInPlace> DIRECTION = new StateVariableKey<>(
            ResourceLocation.fromNamespaceAndPath("arms_core", "turn_in_place"),
            JvmClassMappingKt.getKotlinClass(TurnInPlace.class), NONE);
    private static final StateVariableKey<Float> HOLD_REMAINING = new StateVariableKey<>(
            ResourceLocation.fromNamespaceAndPath("arms_core", "turn_in_place_hold"),
            JvmClassMappingKt.getKotlinClass(Float.class), 0f);
    private static final StateVariableKey<Float> MOVING_ELAPSED = new StateVariableKey<>(
            ResourceLocation.fromNamespaceAndPath("arms_core", "turn_in_place_moving_elapsed"),
            JvmClassMappingKt.getKotlinClass(Float.class), 0f);

    final @Nullable String clip;

    TurnInPlace(@Nullable String clip) {
        this.clip = clip;
    }

    static boolean supportsNode(String node) {
        return node.equals("idle") || node.equals("creep") || node.equals("move") || node.equals("sprint");
    }

    static TurnInPlace current(MultiAnimStateMachine machine) {
        return machine.getVariables().get(DIRECTION);
    }

    /** 按给定的进出迟滞与剩余保持时间判定下一转向；换向立即生效，停止需同时低于退出阈值且结束保持期。 */
    static TurnInPlace select(double yawSpeed, TurnInPlace previous, float holdRemaining,
                              float entryYawSpeed, float exitYawSpeed) {
        if (!Double.isFinite(yawSpeed)) return NONE;
        if (yawSpeed <= -entryYawSpeed) return LEFT;
        if (yawSpeed >= entryYawSpeed) return RIGHT;
        if (previous == LEFT) {
            return yawSpeed <= -exitYawSpeed || holdRemaining > 0f ? LEFT : NONE;
        }
        if (previous == RIGHT) {
            return yawSpeed >= exitYawSpeed || holdRemaining > 0f ? RIGHT : NONE;
        }
        return NONE;
    }

    static float playbackRate(double yawSpeed) {
        if (!Double.isFinite(yawSpeed)) return 1f;
        return Mth.clamp((float) (Math.abs(yawSpeed) / REFERENCE_YAW_SPEED), MIN_PLAYBACK_RATE, MAX_PLAYBACK_RATE);
    }

    static boolean isTurnClip(MultiAnimStateMachine machine, AnimInstance instance, TurnInPlace turn) {
        if (turn == NONE || turn.clip == null) return false;
        var target = instance.getHolder();
        var origin = instance.getOrigin();
        return origin == machine.findAnimation(target, turn.clip)
                || origin == machine.findAnimation(target, MechaPlayAnimAction.combatName(turn.clip));
    }

    /**
     * 在 {@code STAND} 图推进前更新转向状态，使刚进入目标节点时可直接起播对应片段；
     * 若步进后仍停留在同一节点，由调用方按状态变化热切换实例，避免离场帧产生多余片段。
     */
    static TurnInPlace update(MultiAnimStateMachine stand, MechaMolangContext context, float dt, boolean reset) {
        var v = stand.getVariables();
        TurnInPlace previous = current(stand);
        boolean walkMode = v.get(LOCOMOTION_MODE) == LocomotionMode.WALK;
        boolean ground = MechaPresentationGraphs.showGround(v);
        if (!reset && walkMode && ground && !v.get(IS_STANDING)) {
            // 失地确认窗口保持当前转向状态，避免短暂踩空时在步态与转向间抽动。
            return previous;
        }
        boolean idle = v.get(IS_IDLE);
        boolean creep = v.get(IS_CREEPING);
        boolean fastMove = v.get(IS_JOGGING) || v.get(IS_SPRINTING_G);
        if (!walkMode || !ground || !v.get(IS_STANDING) || !(idle || creep || fastMove)) {
            v.set(DIRECTION, NONE);
            v.set(HOLD_REMAINING, 0f);
            v.set(MOVING_ELAPSED, 0f);
            return NONE;
        }
        float safeDt = Float.isFinite(dt) && dt > 0f ? dt : 0f;
        float remaining = reset ? 0f : Math.max(0f, v.get(HOLD_REMAINING) - safeDt);
        TurnInPlace base = reset ? NONE : previous;
        double yawSpeed = context.queryYawSpeed();

        if (idle) {
            TurnInPlace next = select(yawSpeed, base, remaining, ENTRY_YAW_SPEED, EXIT_YAW_SPEED);
            float nextHold = next == NONE ? 0f : (next != base ? MIN_HOLD_SECONDS : remaining);
            v.set(DIRECTION, next);
            v.set(HOLD_REMAINING, nextHold);
            v.set(MOVING_ELAPSED, 0f);
            return next;
        }

        double speed = context.queryGroundSpeed();
        if (!Double.isFinite(speed)) speed = 0.0;
        float elapsed = reset || speed <= MOVING_RESET_SPEED ? 0f : v.get(MOVING_ELAPSED);
        float entryMaxSpeed = creep ? CREEP_ENTRY_MAX_SPEED : RUN_ENTRY_MAX_SPEED;
        float exitMaxSpeed = creep ? CREEP_EXIT_MAX_SPEED : RUN_EXIT_MAX_SPEED;
        boolean speedAllows = base == NONE ? speed <= entryMaxSpeed : speed <= exitMaxSpeed;
        TurnInPlace next = !speedAllows || elapsed >= MAX_MOVING_TURN_SECONDS
                ? NONE
                : select(yawSpeed, base, remaining, MOVING_ENTRY_YAW_SPEED, MOVING_EXIT_YAW_SPEED);
        if (next != NONE) {
            elapsed = Math.min(MAX_MOVING_TURN_SECONDS, elapsed + safeDt);
        } else if (Math.abs(yawSpeed) < EXIT_YAW_SPEED) {
            // 回正直线前进后清空本轮预算，后续再次大角度急转时可重新触发。
            elapsed = 0f;
        }
        float nextHold = next == NONE ? 0f : (next != base ? MIN_HOLD_SECONDS : remaining);
        v.set(DIRECTION, next);
        v.set(HOLD_REMAINING, nextHold);
        v.set(MOVING_ELAPSED, elapsed);
        return next;
    }
}
