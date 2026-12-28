package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimState;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 一次 WALK 播放的取时绑定。状态图会原地替换目标实例，进入时固定实例和取时表，
 * 让混合中的两个片段各自保有局部时间。稳定播放只更新原位数组。
 */
final class WalkPlayback {
    private final AnimInstance[] instances;
    private final boolean[] notify;
    private final float period;
    private final float[] source, seconds, velocity;
    private float rate;
    private double shared;

    WalkPlayback(List<AnimInstance> active, AnimInstance root, float period, float[] source,
                 double clock, float rate, Function<AnimInstance, Map<String, Integer>> groups,
                 Predicate<AnimInstance> local) {
        this.instances = active.toArray(AnimInstance[]::new);
        this.period = period;
        this.source = source;
        this.rate = rate;
        this.shared = clock;
        seconds = source.clone();
        velocity = new float[source.length];
        java.util.Arrays.fill(velocity, rate);
        notify = new boolean[instances.length];
        // 根片段由整机共享，即使多个部件都显式引用同一资源也只派发一次。
        // 部件独立提供的片段各收本地事件，其余借用副本只采姿态。
        var owners = new IdentityHashMap<OAnimation, AnimInstance>();
        owners.put(root.getOrigin(), root);
        for (int i = 0; i < instances.length; i++) {
            var anim = instances[i];
            if (anim == root || (anim.getOrigin() != root.getOrigin() && local.test(anim))) {
                owners.putIfAbsent(anim.getOrigin(), anim);
                notify[i] = true;
            }
        }
        for (int i = 0; i < instances.length; i++) {
            var anim = instances[i];
            float length = anim.getOrigin().getAnimationLength();
            if (!(length > 0f)) continue;
            notify[i] |= owners.putIfAbsent(anim.getOrigin(), anim) == null;
            var tracks = length == period ? groups.apply(anim) : Map.<String, Integer>of();
            float time = (float) (clock * length);
            MechaAnimPresenter.bindWalk(anim, tracks, seconds, time);
            if (!notify[i] && time == 0f) anim.seek(time);
        }
    }

    /** 发布本步实际取样的值。调用方持有缓冲，跨线程交付时再冻结。 */
    byte[] pack(byte[] reuse) {
        return WalkPhases.pack(reuse, shared, seconds, period);
    }

    float legPhase(int leg) {
        return Float.isFinite(seconds[leg]) ? seconds[leg] / period : (float) (shared - Math.floor(shared));
    }

    boolean matches(List<AnimInstance> active, float[] samples) {
        if (source != samples || instances.length != active.size()) return false;
        for (int i = 0; i < instances.length; i++) if (instances[i] != active.get(i)) return false;
        return true;
    }

    void sample(double clock, float rate, float dt) {
        this.rate = rate;
        this.shared = clock;
        for (int i = 0; i < seconds.length; i++) {
            if (dt > 0f) {
                float delta = (float) Math.IEEEremainder(source[i] - seconds[i], period);
                velocity[i] = Float.isFinite(delta) ? Math.max(0f, delta / dt) : rate;
            }
            seconds[i] = source[i];
        }
        for (int i = 0; i < instances.length; i++) {
            var anim = instances[i];
            float length = anim.getOrigin().getAnimationLength();
            if (!(length > 0f)) continue;
            float time = (float) (clock * length);
            if (notify[i]) anim.setTime(time);
            else anim.seek(time);
        }
    }

    /** 继续播放的复用实例交回状态图。只有真正退场的实例继续沿各自的局部速度走完混合。 */
    boolean release(boolean blend) {
        boolean fading = false;
        for (int i = 0; i < instances.length; i++) {
            var anim = instances[i];
            if (anim == null) continue;
            if (blend && anim.getState() == AnimState.EXIT) {
                fading = true;
                continue;
            }
            anim.clearTrackTimes();
            anim.setSelfDriving(false);
            instances[i] = null;
        }
        return fading;
    }

    boolean fade(float dt) {
        if (!release(true)) return false;
        for (int i = 0; i < seconds.length; i++) seconds[i] += velocity[i] * dt;
        for (var anim : instances) {
            if (anim != null) anim.seek(anim.getTime() + dt * rate * anim.getOrigin().getAnimationLength() / period);
        }
        return true;
    }
}
