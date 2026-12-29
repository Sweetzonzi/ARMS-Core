package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.anim.origin.Loop;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import cn.solarmoon.spark_core.animation.anim.origin.OKeyFrame;
import cn.solarmoon.spark_core.js.molang.Vector3js;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.part.RootBonePose;
import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AssemblyIK;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPreset.*;

/** 只在装配加载时采样。原片实例不进入播放层，各部件独立取同名动画，严禁改写正在播放的姿态。 */
final class WalkCycleLoader {
    private static final int COUNT = 128;
    private static final List<String> CLIPS = List.of(WALK, RUN, SPRINT, WALK_BACK, WALK_LEFT, WALK_RIGHT,
            "combat_walk", "combat_run", "combat_sprint", "combat_walk_back", "combat_walk_left", "combat_walk_right");

    /**
     * 仅在采样时使用的装配绑定。
     *
     * @param ik 提供髋部挂点名及末端参考点
     * @param chain 从髋关节到末端刚体的正向运动学路径
     * @param end 支撑形状所属的末端刚体，其部件提供整条腿的局部动画
     * @param shapes 该脚参与 WALK 的支撑形状，坐标相对末端刚体质心
     */
    record Leg(LegIk ik, AssemblyIK.Chain chain, SubPart end, List<LocomotionAssembly.SupportShape> shapes) {}

    /**
     * 标出通往各髋的独占分支，再让同一分支的子树继承归属。共享祖先和分支外的骨骼不入表。
     * 单腿或多个不相交的根没有可证明的分叉点，此时只认挂点自身及其下游。
     */
    static Map<String, Integer> exclusiveBranches(Map<String, String> parent, Map<Integer, String> hips) {
        var paths = new HashMap<String, Integer>();
        hips.forEach((leg, bone) -> {
            for (int depth = 0; bone != null && depth < parent.size(); depth++, bone = parent.get(bone)) {
                paths.merge(bone, leg, (a, b) -> a.equals(b) ? a : -1);
            }
        });
        var roots = new HashMap<String, Integer>();
        hips.forEach((leg, hip) -> {
            if (!leg.equals(paths.get(hip))) return;
            String top = hip;
            for (int depth = 0; depth < parent.size(); depth++) {
                String next = parent.get(top);
                if (next == null) {
                    top = hip;
                    break;
                }
                if (!leg.equals(paths.get(next))) break;
                top = next;
            }
            roots.put(top, leg);
        });
        var groups = new HashMap<String, Integer>();
        for (String bone : parent.keySet()) {
            String node = bone;
            for (int depth = 0; node != null && depth < parent.size(); depth++, node = parent.get(node)) {
                Integer group = roots.get(node);
                if (group != null) {
                    groups.put(bone, group);
                    break;
                }
            }
        }
        return Map.copyOf(groups);
    }

    static Map<String, WalkCycle> load(SubPart root, List<Leg> legs) {
        var result = new HashMap<String, WalkCycle>();
        for (var name : CLIPS) {
            try {
                var cycle = new WalkCycleLoader().sample(root, legs, name);
                if (cycle != null) result.put(name, cycle);
            } catch (RuntimeException error) {
                ARMS.LOGGER.warn("无法提取步态 {}，跳过该片段", name, error);
            }
        }
        return Map.copyOf(result);
    }

    /** 加载期从 {@code idle}（缺失时回退绑定零姿态）导出的静立站位与最低鞋底高度。 */
    record IdleStand(Map<String, Vector3f> restOffsets, float lowestSoleY) {
        static final IdleStand EMPTY = new IdleStand(Map.of(), Float.NaN);
    }

    /**
     * 提取各腿在静立姿态（优先 {@code idle} 第 0 帧，缺失或含动态表达式时回退绑定零姿态）下
     * 相对根质心的水平偏移（模型局部系：+X 向右、+Z 向后，与 {@link WalkCycle.Sample} 一致）与最低支撑面高度。
     */
    static IdleStand sampleIdleStand(SubPart root, List<Leg> legs) {
        var idle = new WalkCycleLoader().sampleStaticPose(root, legs, IDLE);
        if (idle != null) return idle;
        return new WalkCycleLoader().sampleBindPose(legs);
    }

    private final Map<AbstractPart<?>, AnimInstance> clips = new IdentityHashMap<>();
    private final Map<OAnimation, Map<String, KeyAnimData[]>> tracks = new IdentityHashMap<>();
    private int index;
    private boolean dynamic;

    private boolean bind(SubPart node, String name, float period) {
        return bind(node, name, period, true);
    }

    private boolean bind(SubPart node, String name, float period, boolean requireLoop) {
        var part = node.part;
        if (clips.containsKey(part)) return true;
        var set = OAnimationSet.getOrNull(part.getAnimationSetKey());
        var clip = set == null ? null : set.getAnimation(name);
        if (clip == null) return false;
        if (requireLoop && (clip.getLoop() != Loop.TRUE || !Float.isFinite(clip.getAnimationLength())
                || clip.getAnimationLength() <= 0 || (period > 0 && clip.getAnimationLength() != period))) {
            return false;
        }
        clips.put(part, new AnimInstance(part, clip));
        tracks.computeIfAbsent(clip, ignored -> new HashMap<>());
        return true;
    }

    @Nullable
    private IdleStand sampleStaticPose(SubPart root, List<Leg> legs, String name) {
        if (!bind(root, name, 0f, false)) return null;
        for (var leg : legs) if (!bind(leg.end, name, 0f, false)) return null;
        index = 0;
        var rootPose = new RootBonePose();
        var r = rootPose.sample(root, bone -> localAtZero(root, bone)).getRotation();
        var transform = new Matrix4f();
        var rotation = new org.joml.Quaternionf(r.getX(), r.getY(), r.getZ(), r.getW());
        var tip = new Vector3f();
        BiFunction<SubPart, String, KeyAnimData> pose = this::localAtZero;
        var result = new HashMap<String, Vector3f>();
        float lowest = Float.POSITIVE_INFINITY;
        for (var leg : legs) {
            transform.rotation(rotation);
            leg.chain.composeAnimation(transform, pose);
            if (dynamic || !transform.isFinite()) return null;
            leg.ik.transformTip(transform, tip);
            if (!tip.isFinite()) return null;
            result.put(leg.ik.hipName(), new Vector3f(tip.x, leg.ik.supportShape().lowestY(transform), tip.z));
            for (var shape : leg.shapes) lowest = Math.min(lowest, shape.lowestY(transform));
        }
        return new IdleStand(Map.copyOf(result), Float.isFinite(lowest) ? lowest : Float.NaN);
    }

    private IdleStand sampleBindPose(List<Leg> legs) {
        var transform = new Matrix4f();
        var tip = new Vector3f();
        BiFunction<SubPart, String, KeyAnimData> neutral = (n, b) -> null;
        var result = new HashMap<String, Vector3f>();
        float lowest = Float.POSITIVE_INFINITY;
        for (var leg : legs) {
            transform.identity();
            leg.chain.composeAnimation(transform, neutral);
            if (!transform.isFinite()) continue;
            leg.ik.transformTip(transform, tip);
            if (tip.isFinite()) result.put(leg.ik.hipName(), new Vector3f(tip.x, leg.ik.supportShape().lowestY(transform), tip.z));
            for (var shape : leg.shapes) lowest = Math.min(lowest, shape.lowestY(transform));
        }
        return new IdleStand(Map.copyOf(result), Float.isFinite(lowest) ? lowest : Float.NaN);
    }

    @Nullable
    private KeyAnimData localAtZero(SubPart node, String bone) {
        var instance = clips.get(node.part);
        if (instance == null) return null;
        var clip = instance.getOrigin();
        var track = clip.getBoneAnimation(bone);
        if (track == null || !track.getHasTransform()) return null;
        if (!constant(track.getRotation()) || !constant(track.getPosition()) || !constant(track.getScale())) {
            dynamic = true;
            return null;
        }
        return new KeyAnimData(vec(track.getAnimPosAt(0f, instance)), vec(track.getAnimRotAt(0f, instance)),
                vec(track.getAnimScaleAt(0f, instance)));
    }

    /** 按需展开根和整条关节路径上的挂点轨道。静态动画集可由不同部件共享。 */
    @Nullable
    private KeyAnimData local(SubPart node, String bone) {
        var instance = clips.get(node.part);
        if (instance == null) return null;
        var clip = instance.getOrigin();
        var track = clip.getBoneAnimation(bone);
        if (track == null || !track.getHasTransform()) return null;
        var cache = tracks.get(clip);
        var keys = cache.get(bone);
        if (keys == null) {
            // 依赖运行上下文的表达式不能固化成一次加载时的值，也不能在预采样中触发副作用。
            if (!constant(track.getRotation()) || !constant(track.getPosition()) || !constant(track.getScale())) {
                dynamic = true;
                return null;
            }
            keys = new KeyAnimData[COUNT];
            for (int i = 0; i < COUNT; i++) {
                float t = clip.getAnimationLength() * i / COUNT;
                keys[i] = new KeyAnimData(vec(track.getAnimPosAt(t, instance)), vec(track.getAnimRotAt(t, instance)),
                        vec(track.getAnimScaleAt(t, instance)));
            }
            cache.put(bone, keys);
        }
        return keys[index];
    }

    private static boolean constant(Map<Float, OKeyFrame> keys) {
        for (var key : keys.values()) {
            if (!numeric(key.getPre()) || (key.getPre() != key.getPost() && !numeric(key.getPost()))) return false;
        }
        return true;
    }

    private static boolean numeric(Vector3js value) {
        for (var axis : Vector3js.Companion.getCODEC().encodeStart(JsonOps.INSTANCE, value).getOrThrow().getAsJsonArray()) {
            if (!axis.getAsJsonPrimitive().isNumber() || !Float.isFinite(axis.getAsFloat())) return false;
        }
        return true;
    }

    private static Vec3 vec(Vector3f value) {
        return new Vec3(value.x, value.y, value.z);
    }

    private static float extension(float reach2, float distance2, float axial) {
        return (float) Math.sqrt(reach2 - distance2 + axial * axial) - axial;
    }

    /** 无偏航的装配质心系里，前进沿 -Z，左移沿 -X。 */
    private static float along(String name, float x, float z) {
        return switch (name) {
            case WALK_BACK, "combat_walk_back" -> z;
            case WALK_LEFT, "combat_walk_left" -> -x;
            case WALK_RIGHT, "combat_walk_right" -> x;
            default -> -z;
        };
    }

    @Nullable
    private WalkCycle sample(SubPart root, List<Leg> legs, String name) {
        if (!bind(root, name, 0f)) return null;
        float period = clips.get(root.part).getOrigin().getAnimationLength();
        boolean[] usable = new boolean[legs.size()];
        for (int j = 0; j < legs.size(); j++) usable[j] = bind(legs.get(j).end, name, period);

        var rootPose = new RootBonePose();
        var transform = new Matrix4f();
        var tip = new Vector3f();
        var rotation = new org.joml.Quaternionf();
        BiFunction<SubPart, String, KeyAnimData> pose = this::local;
        var samples = new WalkCycle.Sample[legs.size()][COUNT];
        float[][] soleClearance = new float[legs.size()][COUNT];
        var hip = new Vector3f();
        float[][] axial = new float[legs.size()][COUNT], length2 = new float[legs.size()][COUNT];
        for (index = 0; index < COUNT; index++) {
            var r = rootPose.sample(root, bone -> local(root, bone)).getRotation();
            if (dynamic) return null; // 所有腿都需要共享根的姿态。
            for (int j = 0; j < legs.size(); j++) {
                if (!usable[j]) continue;
                var leg = legs.get(j);
                transform.rotation(rotation.set(r.getX(), r.getY(), r.getZ(), r.getW()));
                leg.chain.composeAnimation(transform, pose);
                if (dynamic || !transform.isFinite()) {
                    dynamic = false;
                    usable[j] = false;
                    continue;
                }
                leg.ik.transformTip(transform, tip);
                float soleY = Float.POSITIVE_INFINITY;
                for (var shape : leg.shapes) soleY = Math.min(soleY, shape.lowestY(transform));
                if (!tip.isFinite() || !Float.isFinite(soleY)) {
                    usable[j] = false;
                    continue;
                }
                samples[j][index] = new WalkCycle.Sample(tip.x, tip.y, tip.z, 0f, soleY);
                rotation.transform(leg.chain.origin(), hip);
                axial[j][index] = along(name, tip.x - hip.x, tip.z - hip.z);
                length2[j][index] = tip.distanceSquared(hip);
            }
        }
        // 整条腿采完才知道它是否可靠。不要让中途失效的腿影响前半段的参考平面。
        for (int i = 0; i < COUNT; i++) {
            float low = Float.POSITIVE_INFINITY;
            for (int j = 0; j < legs.size(); j++) if (usable[j]) low = Math.min(low, samples[j][i].soleY());
            if (!Float.isFinite(low)) return null;
            for (int j = 0; j < legs.size(); j++) if (usable[j]) soleClearance[j][i] = samples[j][i].soleY() - low;
        }

        var feet = new ArrayList<WalkCycle.Foot>();
        float speed = 0f;
        float[] along = new float[COUNT], soleY = new float[COUNT];
        for (int j = 0; j < legs.size(); j++) {
            if (!usable[j]) continue;
            float maxLength2 = 0f;
            for (int i = 0; i < COUNT; i++) {
                maxLength2 = Math.max(maxLength2, length2[j][i]);
                var p = samples[j][i];
                samples[j][i] = new WalkCycle.Sample(p.x(), p.y(), p.z(), soleClearance[j][i], p.soleY());
                along[i] = along(name, p.x(), p.z());
                soleY[i] = p.soleY();
            }
            var contacts = GaitAnalysis.findStances(along, soleClearance[j], period);
            var stance = GaitAnalysis.longest(contacts);
            if (stance == null) continue;
            // 步幅绕支撑中心等量扩展，前后两端必须同时可达。原片本身始终能按原比例播放。
            float scale = WalkCycle.MAX_STRIDE_SCALE;
            var supportTravel = new ArrayList<Float>(contacts.size());
            for (var contact : contacts) {
                int start = Math.round(contact.landingPhase() * COUNT) % COUNT;
                int end = Math.round(contact.liftOffPhase() * COUNT) % COUNT;
                // 按支撑期间实际髋高、横向站距占用的平均平方长度，
                // 估算能围绕原站位保持的前后行程，避免用离地瞬间屈腿的余量代表整段。
                double remaining = 0;
                int span = (end - start + COUNT) % COUNT;
                for (int k = 0; k <= span; k++) {
                    int index = (start + k) % COUNT;
                    double u = axial[j][index];
                    remaining += maxLength2 - length2[j][index] + u * u;
                }
                double center = 0.5 * (axial[j][start] + axial[j][end]);
                double chord = 2 * Math.max(0, Math.sqrt(remaining / (span + 1)) - Math.abs(center));
                // 匀速地面与原片在每个采样间隔共同走过的长度。回撤越不均匀，须让给滚入、滚出的时间越多。
                double retraction = GaitAnalysis.matchedTravel(along, soleY, start, span);
                supportTravel.add((float) Math.min(chord, retraction));
                float extra = Math.min(extension(maxLength2, length2[j][start], axial[j][start]),
                        extension(maxLength2, length2[j][end], -axial[j][end]));
                scale = Math.min(scale, 1f + 2f * extra / (along[start] - along[end]));
            }
            feet.add(new WalkCycle.Foot(legs.get(j).ik.hipName(), stance, List.of(samples[j]), contacts,
                    scale, (float) Math.sqrt(maxLength2), supportTravel));
            speed += stance.naturalSpeed();
        }
        if (feet.isEmpty()) return null;
        speed /= feet.size();
        float stride = period * speed;
        return new WalkCycle(period, speed, feet, along(name, stride, 0), along(name, 0, stride));
    }
}
