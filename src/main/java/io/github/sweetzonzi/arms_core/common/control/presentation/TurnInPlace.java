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
 * 步行待机原地转向变体选择。读取平滑偏航角速度（右正左负），
 * 通过进出迟滞与最小保持时间防抖，并把状态保存在每台机体的表现变量中。
 * <p>
 * 仅在 {@code idle} 节点激活，不劫持 {@code creep / move / sprint} 起步，
 * 让按 A/D 侧向起步时由 {@link WalkDirection} 与下层腿部 IK 立刻先向侧面迈步。
 */
enum TurnInPlace {
    NONE(null),
    LEFT(MechaAnimPreset.TURN_LEFT),
    RIGHT(MechaAnimPreset.TURN_RIGHT);

    /** 待机进入原地转向的偏航角速度下限（度/秒）。 */
    static final float ENTRY_YAW_SPEED = 35f;
    /** 待机退出原地转向的偏航角速度上限（度/秒），与进入阈值构成迟滞区间。 */
    static final float EXIT_YAW_SPEED = 12f;
    /** 进入或换向后的最小保持时长（秒），抑制短促抖动导致的闪烁；离地、起步或切模式仍立即退出。 */
    static final float MIN_HOLD_SECONDS = 0.15f;
    /** 1.0x 播放倍率对应的参考偏航角速度（度/秒）。 */
    static final float REFERENCE_YAW_SPEED = 180f;
    static final float MIN_PLAYBACK_RATE = 0.65f;
    static final float MAX_PLAYBACK_RATE = 1.5f;

    private static final StateVariableKey<TurnInPlace> DIRECTION = new StateVariableKey<>(
            ResourceLocation.fromNamespaceAndPath("arms_core", "turn_in_place"),
            JvmClassMappingKt.getKotlinClass(TurnInPlace.class), NONE);
    private static final StateVariableKey<Float> REST_YAW = new StateVariableKey<>(
            ResourceLocation.fromNamespaceAndPath("arms_core", "turn_in_place_rest_yaw"),
            JvmClassMappingKt.getKotlinClass(Float.class), Float.NaN);
    private static final StateVariableKey<Float> HOLD_REMAINING = new StateVariableKey<>(
            ResourceLocation.fromNamespaceAndPath("arms_core", "turn_in_place_hold"),
            JvmClassMappingKt.getKotlinClass(Float.class), 0f);

    final @Nullable String clip;

    TurnInPlace(@Nullable String clip) {
        this.clip = clip;
    }

    static boolean supportsNode(String node) {
        return node.equals("idle");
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
     * 在 {@code STAND} 图推进前更新原地转向状态，使刚进入 {@code idle} 节点时可直接起播对应片段；
     * 若步进后仍停留在 {@code idle}，由调用方按状态变化热切换实例，避免离场帧产生多余片段。
     */
    static TurnInPlace update(MultiAnimStateMachine stand, MechaMolangContext context, float dt, boolean reset) {
        var v = stand.getVariables();
        TurnInPlace previous = current(stand);
        boolean walkMode = v.get(LOCOMOTION_MODE) == LocomotionMode.WALK;
        boolean ground = MechaPresentationGraphs.showGround(v);
        if (!reset && walkMode && ground && !v.get(IS_STANDING)) {
            // 失地确认窗口保持当前转向状态，避免短暂踩空时在待机与转向间抽动。
            return previous;
        }
        if (!walkMode || !ground || !v.get(IS_STANDING) || !v.get(IS_IDLE)) {
            v.set(DIRECTION, NONE);
            v.set(HOLD_REMAINING, 0f);
            v.set(REST_YAW, Float.NaN);
            return NONE;
        }
        float safeDt = Float.isFinite(dt) && dt > 0f ? dt : 0f;
        float remaining = reset ? 0f : Math.max(0f, v.get(HOLD_REMAINING) - safeDt);
        TurnInPlace base = reset ? NONE : previous;
        float yaw = (float) context.queryBodyYRotation();
        float rest = reset ? Float.NaN : v.get(REST_YAW);
        double speed = context.queryYawSpeed();
        // 小幅快速回望可能瞬间超过转速阈值。按上次站定时的朝向累计，避免触发整段转身动作。
        boolean smallLook = Float.isFinite(rest) && Math.abs(Mth.wrapDegrees(yaw - rest)) < 18f;
        TurnInPlace next = base == NONE && smallLook ? NONE
                : select(speed, base, remaining, ENTRY_YAW_SPEED, EXIT_YAW_SPEED);
        if (next == NONE && (base != NONE || !Float.isFinite(rest) && Math.abs(speed) < EXIT_YAW_SPEED)) {
            v.set(REST_YAW, yaw);
        }
        float nextHold = next == NONE ? 0f : (next != base ? MIN_HOLD_SECONDS : remaining);
        v.set(DIRECTION, next);
        v.set(HOLD_REMAINING, nextHold);
        return next;
    }
}
