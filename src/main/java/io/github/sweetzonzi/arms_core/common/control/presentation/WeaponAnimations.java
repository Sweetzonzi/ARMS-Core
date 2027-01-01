package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimState;
import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 持枪图提供选片范围。机构保持展开末帧，开火覆盖到本发结束，两者都不改变移动步相。 */
final class WeaponAnimations {
    private final Map<IAnimatable<?>, AnimInstance> mechanisms = new IdentityHashMap<>();
    private final Map<IAnimatable<?>, AnimInstance> shots = new IdentityHashMap<>();
    private boolean deployed;

    /**
     * 双端物理线程选取本步最后一次实际开火的姿态。
     * @param hold 持枪状态机
     * @param events 本步交付的有序动作
     * @param reset 是否清空播放历史
     */
    void advance(MultiAnimStateMachine hold, List<MotionEvent> events, boolean reset) {
        boolean active = !hold.getCurrentNode().getName().equals(MechaPresentationGraphs.INACTIVE);
        if (reset || !active) {
            if (!shots.isEmpty()) stop(shots);
        } else if (!shots.isEmpty()) {
            // 开火约定为单次动作。即使内容包误设了循环或末帧保持，也要让持续持枪层重新接管。
            shots.values().removeIf(anim -> {
                if (anim.getState() == AnimState.IDLE) return true;
                if (anim.getTime() < anim.getMaxLength()) return false;
                anim.exit();
                return true;
            });
        }
        if (active != deployed || reset) {
            deploy(hold, active, reset);
            deployed = active;
        }
        if (!active) return;
        // 若同一呈现帧已越过多发，只表现最近一次，避免多个后坐实例互相平均。
        for (int i = events.size() - 1; i >= 0; i--) {
            var kind = events.get(i).kind();
            if (kind != MotionEvent.Kind.HIP_FIRE && kind != MotionEvent.Kind.AIM_FIRE) continue;
            String name = kind == MotionEvent.Kind.AIM_FIRE ? MechaAnimPreset.AIM_FIRE : MechaAnimPreset.HIP_FIRE;
            stop(shots);
            for (var target : hold.getAnimTargets()) {
                var clip = hold.findAnimation(target, name);
                if (clip == null) clip = hold.findAnimation(target, MechaAnimPreset.FIRE);
                if (clip == null) continue;
                var mechanism = mechanisms.get(target);
                if (mechanism != null) mechanism.setTime(mechanism.getMaxLength());
                shots.put(target, MechaPlayAnimAction.play(target, clip, MechaAnimGroups.FIRE, 0, .05f, 0));
            }
            break;
        }
    }

    private void deploy(MultiAnimStateMachine hold, boolean active, boolean reset) {
        for (var target : hold.getAnimTargets()) {
            var previous = mechanisms.remove(target);
            float progress = 0;
            if (previous != null && previous.getState() != AnimState.IDLE) {
                // 展开和收回中途反向，从对应进度继续。
                if (previous.getMaxLength() > 0) progress = 1f - Math.clamp(
                        previous.getTime() / previous.getMaxLength(), 0f, 1f);
                previous.exit();
            }
            if (reset && !active) continue;
            var clip = hold.findAnimation(target, active ? MechaAnimPreset.DEPLOY : MechaAnimPreset.RETRACT);
            if (clip == null) continue;
            float time = (reset ? 1f : progress) * clip.getAnimationLength();
            mechanisms.put(target, MechaPlayAnimAction.play(target, clip, MechaAnimGroups.WEAPON, 0, 0, time));
        }
    }

    private static void stop(Map<IAnimatable<?>, AnimInstance> instances) {
        for (var anim : instances.values()) {
            anim.setOutTransitionTime(0);
            anim.exit();
        }
        instances.clear();
    }

    void clear() {
        stop(mechanisms);
        stop(shots);
        deployed = false;
    }
}
