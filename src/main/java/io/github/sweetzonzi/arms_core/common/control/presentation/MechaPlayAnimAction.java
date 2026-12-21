package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimEvent;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import cn.solarmoon.spark_core.state_machine.graph.StateAction;
import cn.solarmoon.spark_core.state_machine.graph.StateGraphController;
import com.mojang.serialization.MapCodec;
import kotlin.Unit;
import kotlin.jvm.JvmClassMappingKt;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;

/**
 * 在广播式动画状态机上按名字播一个动画 —— {@link cn.solarmoon.spark_core.state_machine.graph.actions.PlayAnimAction}
 * 的 Java 可达版本。
 *
 * <h3>为什么需要这个孪生类</h3>
 * {@code PlayAnimAction} 的第四个构造参数是 Kotlin 的 inline value class
 * {@code JSMolangValue}。Kotlin 为它生成的那个公开构造器带一个
 * {@code DefaultConstructorMarker} 形参，Java 侧构造不出来（javap 可核对：该类只留下
 * {@code private (String, float, boolean, String)} 与两个带 marker 的公开合成构造器），
 * 而 bmpt 的四台姿态机全部是 Java 硬编码图。本类因此承担同一个动作。
 *
 * <h3>与上游的耦合</h3>
 * 本类逐步对齐 {@code PlayAnimAction.execute} 的 Multi 分支：三级回退查找动画 → 找不到就跳过 →
 * 建 {@link AnimInstance} → 设置过渡时长与写入层 → 进入播放 → 登记进状态机的追踪表。
 * <b>上游改动那一处时本类要跟着改</b>，尤其是「进入后登记进
 * {@code MultiAnimStateMachine#activeAnimInstances}」这一步：不在那里的实例不会被节点退出时的回收
 * 逻辑看到，会永久留在层里。
 *
 * @author Sweetzonzi
 */
public final class MechaPlayAnimAction implements StateAction {

    /** 默认片段。步行状态按局部速度选择方向片段，缺片的目标使用默认片段。 */
    private final String animationName;

    private final float blendIn;
    private final float blendOut;

    public MechaPlayAnimAction(String animationName, float blendTime) {
        this(animationName, blendTime, blendTime);
    }

    MechaPlayAnimAction(String animationName, float blendIn, float blendOut) {
        this.animationName = animationName;
        this.blendIn = blendIn;
        this.blendOut = blendOut;
    }

    @Override
    public void execute(StateGraphController controller) {
        if (!(controller instanceof MultiAnimStateMachine machine)) {
            // 与上游一致：这个动作只在广播式载体上有效，其它控制器上告警并跳过
            io.github.sweetzonzi.arms_core.ARMS.LOGGER.warn(
                    "[ARMS-Core] MechaPlayAnimAction 只能在 MultiAnimStateMachine 上执行，当前控制器为 {}",
                    controller.getClass().getSimpleName());
            return;
        }

        boolean directional = machine.getStateMachineGraph() == MechaPresentationGraphs.STAND
                && (animationName.equals(MechaAnimPreset.WALK) || animationName.equals(MechaAnimPreset.RUN));
        var direction = directional ? WalkDirection.current(machine) : WalkDirection.FORWARD;
        for (IAnimatable<?> target : machine.getAnimTargets()) {
            OAnimation animation = direction == WalkDirection.FORWARD ? null : machine.findAnimation(target, direction.clip);
            if (animation == null) animation = resolveClip(machine, target, animationName);
            if (animation == null) continue;
            machine.getActiveAnimInstances().add(play(machine, target, animation, blendIn, blendOut, 0));
        }
    }

    /** 每个目标按模式独立选档。只有 walk/run 两段的动画集以 walk 覆盖慢速和常速，run 负责冲刺。 */
    private static OAnimation resolveClip(MultiAnimStateMachine machine, IAnimatable<?> target, String name) {
        return switch (name) {
            case MechaAnimPreset.RUN, MechaAnimPreset.SPRINT -> resolveGait(machine, target, name, "");
            case "drive_run", "drive_sprint" -> resolveGait(machine, target, name, "drive_");
            default -> machine.findAnimation(target, name);
        };
    }

    private static OAnimation resolveGait(MultiAnimStateMachine machine, IAnimatable<?> target,
                                          String name, String prefix) {
        var sprint = machine.findAnimation(target, prefix + MechaAnimPreset.SPRINT);
        boolean topGear = name.equals(prefix + MechaAnimPreset.SPRINT);
        if (topGear && sprint != null) return sprint;
        if (topGear || sprint != null) {
            var run = machine.findAnimation(target, prefix + MechaAnimPreset.RUN);
            if (run != null) return run;
        }
        var walk = machine.findAnimation(target, prefix + MechaAnimPreset.WALK);
        return walk != null ? walk : machine.findAnimation(target, prefix + MechaAnimPreset.RUN);
    }

    private static AnimInstance play(MultiAnimStateMachine machine, IAnimatable<?> target,
                                     OAnimation animation, float blendIn, float blendOut, float time) {
        AnimInstance instance = new AnimInstance(target, animation);
        instance.setInTransitionTime(blendIn);
        instance.setOutTransitionTime(blendOut);
        instance.setGroup(machine.getAnimGroup());
        // enter 可排入物理线程队列，初始 IDLE 会把时间清零。等到 Start 再写入步相。
        if (time > 0) {
            instance.getEventHandlers().computeIfAbsent(JvmClassMappingKt.getKotlinClass(AnimEvent.Start.class),
                    ignored -> new ArrayList<>()).add((anim, event) -> {
                anim.setTime(time);
                return Unit.INSTANCE;
            });
        }
        instance.enter();
        return instance;
    }

    /** 每个部件独立回退到正走。相同片段保留原实例，换片时对齐摆动脚和归一化步相。 */
    static void changeWalk(MultiAnimStateMachine machine, WalkDirection from, WalkDirection to, String forwardName) {
        var active = machine.getActiveAnimInstances();
        for (int i = 0; i < active.size(); i++) {
            AnimInstance old = active.get(i);
            var target = old.getHolder();
            var forward = resolveClip(machine, target, forwardName);
            OAnimation clip = to == WalkDirection.FORWARD ? forward : machine.findAnimation(target, to.clip);
            if (clip == null) clip = forward;
            if (clip == null || clip == old.getOrigin()) continue;

            float oldOffset = old.getOrigin() == forward ? 0 : from.phaseOffset;
            float newOffset = clip == forward ? 0 : to.phaseOffset;
            float length = old.getOrigin().getAnimationLength();
            float phase = length > 0 ? old.getTime() / length : 0;
            phase += newOffset - oldOffset;
            float time = (phase - (float) Math.floor(phase)) * clip.getAnimationLength();
            float blend = 0.10f;
            old.setWeight(old.getCurrentWeight());
            old.setOutTransitionTime(blend);
            old.exit();
            active.set(i, play(machine, target, clip, blend, MechaAnimPreset.POSTURE_BLEND_SECONDS, time));
        }
    }

    @Override
    public @NotNull MapCodec<? extends StateAction> getCodec() {
        return MapCodec.unit(this);
    }

    @Override
    public String toString() {
        return "MechaPlayAnim(" + animationName + ", in=" + blendIn + ", out=" + blendOut + ")";
    }
}
