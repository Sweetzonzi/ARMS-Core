package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimLayer;
import cn.solarmoon.spark_core.animation.anim.AnimState;
import cn.solarmoon.spark_core.animation.anim.BlendMode;
import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 持枪图维护姿态片段的生命周期，机构保持展开末帧，单发后坐叠加在两者之上。 */
final class WeaponAnimations {
    private final Map<IAnimatable<?>, AnimInstance> mechanisms = new IdentityHashMap<>();
    private final Map<IAnimatable<?>, AnimInstance> shots = new IdentityHashMap<>();
    private boolean deployed;
    private final List<DirectionalHold> holds = new ArrayList<>();
    private boolean leftPath;
    private boolean wasRear;
    private float leftWeight;

    /** 每个动画目标独立回退。相同片段共用实例，避免多次推进同一姿态的时间轴。 */
    private record DirectionalHold(AnimInstance front, AnimInstance left, AnimInstance right,
                                   AnimInstance backLeft, AnimInstance backRight) {
        /** 物理线程按水平角分配相邻方向的权重，缺片的方向把贡献累加到同一个实例。 */
        void sample(float yaw, float leftWeight) {
            float sector = Math.min(2f, Math.abs(yaw) / 90f);
            float side = 1f - Math.abs(sector - 1f);
            float rear = Math.max(0f, sector - 1f);
            left.setWeight(0);
            right.setWeight(0);
            backLeft.setWeight(0);
            backRight.setWeight(0);
            front.setWeight(Math.max(0f, 1f - sector));
            var lateral = yaw > 0 ? left : right;
            var back = yaw > 0 ? backLeft : backRight;
            var opposite = yaw > 0 ? backRight : backLeft;
            // 保持来向时停在该侧的后射端点，换侧期间将其淡出。共用后射时始终按水平角连续混合。
            float path = back == opposite || sector <= 1f ? 1f : yaw > 0 ? leftWeight : 1f - leftWeight;
            lateral.setWeight(lateral.getWeight() + path * side);
            back.setWeight(back.getWeight() + path * rear);
            opposite.setWeight(opposite.getWeight() + (1f - path));
        }
    }

    /** 物理线程仅在腰射时按方向混合。精瞄由独立片段驱动，切换底盘模式无需重新选片。 */
    private void aimHip(MultiAnimStateMachine hold, float dt, boolean reset) {
        var active = hold.getActiveAnimInstances();
        if (active.isEmpty() || !hold.getCurrentNode().getName().equals(MechaAnimPreset.HIP)) {
            holds.clear();
            return;
        }
        boolean entering = holds.isEmpty() || holds.getFirst().front != active.getFirst();
        if (entering) {
            holds.clear();
            int count = active.size();
            for (int i = 0; i < count; i++) {
                var base = active.get(i);
                holds.add(new DirectionalHold(base, direction(hold, base, MechaAnimPreset.HIP_LEFT),
                        direction(hold, base, MechaAnimPreset.HIP_RIGHT),
                        direction(hold, base, MechaAnimPreset.HIP_BACK_LEFT),
                        direction(hold, base, MechaAnimPreset.HIP_BACK_RIGHT)));
            }
        }
        float yaw = hold.getMolangContext() instanceof MechaMolangContext context ? (float) context.queryAimYaw() : 0f;
        // 正前半圈共用前射。后半圈沿来向取样，越过正后方 15° 才换侧。
        float angle = Math.abs(yaw);
        if (entering || reset || angle < 165f) leftPath = yaw > 0 && yaw < 180f;
        if (entering || reset || !wasRear || angle <= 90f) {
            leftWeight = leftPath ? 1f : 0f;
        } else {
            float step = dt / MechaAnimPreset.HOLD_BLEND_SECONDS;
            leftWeight = Math.clamp(leftWeight + (leftPath ? step : -step), 0f, 1f);
        }
        wasRear = angle > 90f;
        for (var pose : holds) pose.sample(yaw, leftWeight);
    }

    /** 物理线程为同一部件选取方向片段。左右后射可分别提供端点，也可以共用通用后射。 */
    private static AnimInstance direction(MultiAnimStateMachine hold, AnimInstance base, String name) {
        var target = base.getHolder();
        var clip = hold.findAnimation(target, name);
        if (clip == null && (name.equals(MechaAnimPreset.HIP_BACK_LEFT) || name.equals(MechaAnimPreset.HIP_BACK_RIGHT))) {
            clip = hold.findAnimation(target, MechaAnimPreset.HIP_BACK);
        }
        if (clip == null) return base;
        for (var instance : hold.getActiveAnimInstances()) {
            if (instance.getHolder() == target && instance.getOrigin() == clip) return instance;
        }
        var instance = MechaPlayAnimAction.play(target, clip, hold.getAnimGroup(),
                base.getInTransitionTime(), base.getOutTransitionTime(), 0);
        hold.getActiveAnimInstances().add(instance);
        return instance;
    }

    /**
     * 双端物理线程选取本步最后一次实际开火的姿态。
     * @param hold 持枪状态机
     * @param events 本步交付的有序动作
     * @param reset 是否清空播放历史
     * @param dt 本步秒数，非负
     */
    void advance(MultiAnimStateMachine hold, List<MotionEvent> events, boolean reset, float dt) {
        aimHip(hold, dt, reset);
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
                target.getAnimController().getLayers().computeIfAbsent(MechaAnimGroups.FIRE, ignored -> new AnimLayer())
                        .setBlendMode(BlendMode.ADDITIVE);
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
        holds.clear();
        stop(mechanisms);
        stop(shots);
        deployed = false;
    }
}
