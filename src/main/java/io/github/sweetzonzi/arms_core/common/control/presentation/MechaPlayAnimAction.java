package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimEvent;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import cn.solarmoon.spark_core.state_machine.graph.StateAction;
import cn.solarmoon.spark_core.state_machine.graph.StateGraphController;
import com.mojang.serialization.MapCodec;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import kotlin.Unit;
import kotlin.jvm.JvmClassMappingKt;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.OPERATOR_MODE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.WALK_ANIMATION_GEARS;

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

        boolean standGraph = machine.getStateMachineGraph() == MechaPresentationGraphs.STAND;
        boolean directional = standGraph
                && (animationName.equals(MechaAnimPreset.WALK) || animationName.equals(MechaAnimPreset.RUN));
        boolean turnable = standGraph && animationName.equals(MechaAnimPreset.IDLE);
        var turn = turnable ? TurnInPlace.current(machine) : TurnInPlace.NONE;
        var direction = directional ? WalkDirection.current(machine) : WalkDirection.FORWARD;
        for (IAnimatable<?> target : machine.getAnimTargets()) {
            OAnimation animation = turn != TurnInPlace.NONE ? movement(machine, target, turn.clip) : null;
            if (animation == null && direction != WalkDirection.FORWARD) animation = movement(machine, target, direction.clip);
            if (animation == null) animation = resolveClip(machine, target, animationName);
            if (animation == null) continue;
            machine.getActiveAnimInstances().add(play(machine, target, animation, blendIn, blendOut, 0f));
        }
    }

    /**
     * 物理线程按运动模式为每个目标独立选片。
     *
     * @param machine 当前表现层状态机
     * @param target 当前动画目标
     * @param name 节点请求的动画名
     * @return 命中的片段，无可用片段时返回 null
     */
    private static OAnimation resolveClip(MultiAnimStateMachine machine, IAnimatable<?> target, String name) {
        if (machine.getStateMachineGraph() == MechaPresentationGraphs.HOLD_GUN) {
            var clip = machine.findAnimation(target, name);
            if (clip == null && name.equals(MechaAnimPreset.READY)) clip = machine.findAnimation(target, MechaAnimPreset.HIP);
            if (clip == null && !name.equals(MechaAnimPreset.READY)) clip = machine.findAnimation(target, MechaAnimPreset.READY);
            return clip != null ? clip : machine.findAnimation(target, "hold_gun");
        }
        if (machine.getStateMachineGraph() == MechaPresentationGraphs.STAND
                && machine.getVariables().get(OPERATOR_MODE) == OperatorMode.COMBAT) {
            var combat = machine.findAnimation(target, combatName(name));
            if (combat != null) return combat;
        }
        return switch (name) {
            case MechaAnimPreset.RUN, MechaAnimPreset.SPRINT -> resolveGait(machine, target, name, "");
            case "drive_run", "drive_sprint" -> resolveGait(machine, target, name, "drive_");
            case "slide_walk", "slide_sprint", "slide_idle" -> {
                var clip = machine.findAnimation(target, name);
                yield clip != null ? clip : machine.findAnimation(target, name.equals("slide_idle") ? "idle" : "slide_run");
            }
            default -> machine.findAnimation(target, name);
        };
    }

    static String combatName(String name) {
        return name.startsWith("drive_") ? "drive_combat_" + name.substring(6) : "combat_" + name;
    }

    private static OAnimation movement(MultiAnimStateMachine machine, IAnimatable<?> target, String name) {
        if (machine.getVariables().get(OPERATOR_MODE) == OperatorMode.COMBAT) {
            var clip = machine.findAnimation(target, combatName(name));
            if (clip != null) return clip;
        }
        return machine.findAnimation(target, name);
    }

    /**
     * 物理线程按目标选择常速或冲刺片段。轮足行驶的双片段动画集将 {@code drive_run} 留给冲刺。
     *
     * @param machine 整机姿态机
     * @param target 当前动画目标
     * @param name 带模式前缀的请求片段名
     * @param prefix 步行为空串，轮足行驶为 {@code drive_}
     * @return 命中的片段，缺片时返回 null
     */
    private static OAnimation resolveGait(MultiAnimStateMachine machine, IAnimatable<?> target,
                                          String name, String prefix) {
        boolean topGear = name.equals(prefix + MechaAnimPreset.SPRINT);
        int gears = prefix.isEmpty() ? machine.getVariables().get(WALK_ANIMATION_GEARS) : Gait.ALL_GEARS;
        if (prefix.isEmpty() && (machine.getFallbackAnimations() != null || machine.getBuiltinAnimations() != null)) {
            return walkGait(target.getAnimController().getOriginAnimations(), machine.getFallbackAnimations(),
                    machine.getBuiltinAnimations(), topGear, gears);
        }
        return gait(machine.findAnimation(target, prefix + MechaAnimPreset.WALK),
                machine.findAnimation(target, prefix + MechaAnimPreset.RUN),
                machine.findAnimation(target, prefix + MechaAnimPreset.SPRINT), topGear, gears);
    }

    /**
     * 物理线程依次检查部件、素体和内置骨架，每个动画集独立选档。
     *
     * @param part 部件动画集，可空
     * @param frame 素体动画集，可空
     * @param builtin 内置动画集，可空
     * @param topGear 是否请求冲刺
     * @param gears 步行驱动共同声明的档位掩码
     * @return 首个可用片段，所有来源都缺片时返回 null
     */
    static OAnimation walkGait(OAnimationSet part, OAnimationSet frame, OAnimationSet builtin, boolean topGear, int gears) {
        var clip = gaitIn(part, topGear, gears);
        if (clip == null) clip = gaitIn(frame, topGear, gears);
        return clip != null ? clip : gaitIn(builtin, topGear, gears);
    }

    /**
     * 物理线程在单个步行动画集中选片。
     *
     * @param set 当前骨架的动画集，可空
     * @param topGear 是否请求冲刺
     * @param gears 步行驱动共同声明的档位掩码
     * @return 当前骨架的片段，缺片时返回 null
     */
    private static OAnimation gaitIn(OAnimationSet set, boolean topGear, int gears) {
        return set == null ? null : gait(set.getAnimation(MechaAnimPreset.WALK), set.getAnimation(MechaAnimPreset.RUN),
                set.getAnimation(MechaAnimPreset.SPRINT), topGear, gears);
    }

    /**
     * 物理线程为常速和冲刺分配片段。仅当模式支持冲刺且缺少专用冲刺片段时，常速和慢走共用 walk。
     *
     * @param walk 慢走片段，可空
     * @param run 跑步片段，可空
     * @param sprint 冲刺片段，可空
     * @param topGear 是否请求冲刺
     * @param gears 当前模式用于选片的档位掩码
     * @return 当前档位的片段，无可用片段时返回 null
     */
    private static OAnimation gait(OAnimation walk, OAnimation run, OAnimation sprint, boolean topGear, int gears) {
        if (topGear && sprint != null) return sprint;
        if (run != null && (topGear || sprint != null || (gears & Gait.SPRINT.bit()) == 0)) return run;
        return walk != null ? walk : run;
    }

    private static AnimInstance play(MultiAnimStateMachine machine, IAnimatable<?> target,
                                     OAnimation animation, float blendIn, float blendOut, float time) {
        return play(target, animation, machine.getAnimGroup(), blendIn, blendOut, time);
    }

    static AnimInstance play(IAnimatable<?> target, OAnimation animation, int group,
                             float blendIn, float blendOut, float time) {
        AnimInstance instance = new AnimInstance(target, animation);
        instance.setInTransitionTime(blendIn);
        instance.setOutTransitionTime(blendOut);
        instance.setGroup(group);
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

    /** 同一地面节点内切换战斗模式，缺少战斗变体的部件继续原片。 */
    static void refreshGround(MultiAnimStateMachine stand) {
        String node = stand.getCurrentNode().getName();
        var name = MechaAnimPreset.animationOf(Posture.STAND, node);
        if (name == null || node.equals("drive_jump_end")) return;
        if (TurnInPlace.supportsNode(node)) {
            var turn = TurnInPlace.current(stand);
            changeTurn(stand, turn, turn);
            return;
        }
        var direction = node.equals("move") || node.equals("creep")
                ? WalkDirection.current(stand) : WalkDirection.FORWARD;
        changeWalk(stand, direction, direction, name);
    }

    /** 待机节点内按原地转向状态热切换片段。缺转向片段的部件保留原待机实例，左右互切时对齐支撑脚相位。 */
    static void changeTurn(MultiAnimStateMachine machine, TurnInPlace from, TurnInPlace to) {
        String node = machine.getCurrentNode().getName();
        String baseName = MechaAnimPreset.animationOf(Posture.STAND, node);
        if (baseName == null) return;
        var active = machine.getActiveAnimInstances();
        for (int i = 0; i < active.size(); i++) {
            AnimInstance old = active.get(i);
            var target = old.getHolder();
            OAnimation fallback = resolveClip(machine, target, baseName);
            OAnimation clip = to == TurnInPlace.NONE ? fallback : movement(machine, target, to.clip);
            if (clip == null) clip = fallback;
            if (clip == null || clip == old.getOrigin()) continue;

            float time = 0f;
            if (from == to || (from != TurnInPlace.NONE && to != TurnInPlace.NONE)) {
                float length = old.getOrigin().getAnimationLength();
                float phase = length > 0 ? old.getTime() / length : 0f;
                if (from != to) phase += 0.5f;
                time = (phase - (float) Math.floor(phase)) * clip.getAnimationLength();
            }
            float blend = 0.12f;
            old.setWeight(old.getCurrentWeight());
            old.setOutTransitionTime(blend);
            old.exit();
            active.set(i, play(machine, target, clip, blend, MechaAnimPreset.POSTURE_BLEND_SECONDS, time));
        }
    }

    /** 每个部件独立回退到正走。相同片段保留原实例，换片时对齐摆动脚和归一化步相。 */
    static void changeWalk(MultiAnimStateMachine machine, WalkDirection from, WalkDirection to, String forwardName) {
        var active = machine.getActiveAnimInstances();
        for (int i = 0; i < active.size(); i++) {
            AnimInstance old = active.get(i);
            var target = old.getHolder();
            var forward = resolveClip(machine, target, forwardName);
            OAnimation clip = to == WalkDirection.FORWARD ? forward : movement(machine, target, to.clip);
            if (clip == null) clip = forward;
            if (clip == null || clip == old.getOrigin()) continue;

            float oldOffset = from != WalkDirection.FORWARD && (old.getOrigin() == machine.findAnimation(target, from.clip)
                    || old.getOrigin() == machine.findAnimation(target, combatName(from.clip))) ? from.phaseOffset : 0;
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
