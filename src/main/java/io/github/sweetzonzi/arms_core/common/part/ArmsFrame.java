package io.github.sweetzonzi.arms_core.common.part;

import cn.solarmoon.spark_core.animation.state.origin.OTransitionTrigger;
import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import cn.solarmoon.spark_core.state_machine.graph.StateTransition;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.mech.subsystem.MechaControllerSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.ConnectorAttr;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.dimension.DimensionType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 素体的静态装配定义；成员名只在当前定义内寻址。 */
public record ArmsFrame(String core, Map<String, Member> parts, List<Connection> connections,
                        boolean autoHeadRotation, Locomotion locomotion, Optional<AimArm> aimArm,
                        Camera camera) {
    private static final class AngularRateCodec {
        /** Content packs express angular rates in degrees per second; runtime values use radians per second. */
        private static final Codec<Float> RADIANS_PER_SECOND = Codec.FLOAT.xmap(
                degrees -> (float) Math.toRadians(degrees),
                radians -> (float) Math.toDegrees(radians));
    }
    private static final Codec<String> NAME = Codec.STRING.validate(name -> name.isBlank()
            ? DataResult.error(() -> "名称不能为空") : DataResult.success(name));
    // 各子配置可以先于素体单独解码。它们引用 NAME 时，自己的 CODEC 可能还在初始化。
    public static final Codec<ArmsFrame> CODEC = Codec.lazyInitialized(() -> RecordCodecBuilder.<ArmsFrame>create(instance -> instance.group(
            NAME.fieldOf("core").forGetter(ArmsFrame::core),
            Codec.unboundedMap(NAME, Member.CODEC).fieldOf("parts").forGetter(ArmsFrame::parts),
            Connection.CODEC.listOf().fieldOf("connections").forGetter(ArmsFrame::connections),
            Codec.BOOL.optionalFieldOf("auto_head_rotation", true).forGetter(ArmsFrame::autoHeadRotation),
            Locomotion.CODEC.optionalFieldOf("locomotion", Locomotion.DEFAULT).forGetter(ArmsFrame::locomotion),
            AimArm.CODEC.optionalFieldOf("aim_arm").forGetter(ArmsFrame::aimArm),
            Camera.CODEC.optionalFieldOf("camera", Camera.DEFAULT).forGetter(ArmsFrame::camera)
    ).apply(instance, ArmsFrame::new)).validate(ArmsFrame::validateTopology));

    public ArmsFrame {
        parts = Collections.unmodifiableMap(new LinkedHashMap<>(parts));
        connections = List.copyOf(connections);
        java.util.Objects.requireNonNull(locomotion, "locomotion");
        java.util.Objects.requireNonNull(camera, "camera");
    }

    public ArmsFrame(String core, Map<String, Member> parts, List<Connection> connections) {
        this(core, parts, connections, true, Locomotion.DEFAULT);
    }

    public ArmsFrame(String core, Map<String, Member> parts, List<Connection> connections, boolean autoHeadRotation) {
        this(core, parts, connections, autoHeadRotation, Locomotion.DEFAULT);
    }

    public ArmsFrame(String core, Map<String, Member> parts, List<Connection> connections,
                     boolean autoHeadRotation, Locomotion locomotion) {
        this(core, parts, connections, autoHeadRotation, locomotion, Optional.empty());
    }

    public ArmsFrame(String core, Map<String, Member> parts, List<Connection> connections,
                     boolean autoHeadRotation, Locomotion locomotion, Optional<AimArm> aimArm) {
        this(core, parts, connections, autoHeadRotation, locomotion, aimArm, Camera.DEFAULT);
    }

    /** 镜头沿世界 Y 轴相对呈现根偏移（格），省略时为 0。声明眼位的素体在第一人称绘制自身。 */
    public record Camera(float firstPersonOffsetY, float thirdPersonOffsetY, Optional<Eye> eye) {
        public Camera(float firstPersonOffsetY) {
            this(firstPersonOffsetY, 0f, Optional.empty());
        }

        public Camera(float firstPersonOffsetY, Optional<Eye> eye) {
            this(firstPersonOffsetY, 0f, eye);
        }

        public static final Camera DEFAULT = new Camera(0f, 0f, Optional.empty());
        public static final Codec<Camera> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                // 避障逐格遍历镜头路径，偏移长度最多取一个维度的最大高度。
                Codec.floatRange(-DimensionType.Y_SIZE, DimensionType.Y_SIZE)
                        .optionalFieldOf("first_person_offset_y", 0f)
                        .forGetter(Camera::firstPersonOffsetY),
                Codec.floatRange(-DimensionType.Y_SIZE, DimensionType.Y_SIZE)
                        .optionalFieldOf("third_person_offset_y", 0f)
                        .forGetter(Camera::thirdPersonOffsetY),
                Eye.CODEC.optionalFieldOf("eye").forGetter(Camera::eye)
        ).apply(instance, Camera::new));
    }

    /**
     * 眼位定位器属于核心部件的指定子部件。
     * @param hideSubPart 第一人称绘制时隐藏该子部件。眼位在开放式驾驶舱上时可关闭。
     */
    public record Eye(String subPart, String locator, boolean hideSubPart) {
        public Eye(String subPart, String locator) {
            this(subPart, locator, true);
        }

        public static final Codec<Eye> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                NAME.fieldOf("sub_part").forGetter(Eye::subPart),
                NAME.fieldOf("locator").forGetter(Eye::locator),
                Codec.BOOL.optionalFieldOf("hide_sub_part", true).forGetter(Eye::hideSubPart)
        ).apply(instance, Eye::new));
    }

    /** 肩肘跟瞄权重。布尔值统一控制两种姿态，按姿态填写时未指定的一侧保持纯动画。 */
    public record ArmIk(float hip, float aim) {
        private static final ArmIk FULL = new ArmIk(1, 1);
        private static final ArmIk OFF = new ArmIk(0, 0);
        private static final Codec<Float> WEIGHT = Codec.floatRange(0, 1);
        private static final Codec<ArmIk> CODEC = Codec.withAlternative(
                RecordCodecBuilder.create(instance -> instance.group(
                        WEIGHT.optionalFieldOf("hip", 0f).forGetter(ArmIk::hip),
                        WEIGHT.optionalFieldOf("aim", 0f).forGetter(ArmIk::aim)
                ).apply(instance, ArmIk::new)), Codec.BOOL, enabled -> enabled ? FULL : OFF);

        /** 物理线程读取当前持枪姿态的目标权重，低持枪固定为零。 */
        public float weight(CombatPose pose) {
            return switch (pose) {
                case READY -> 0;
                case HIP -> hip;
                case AIM -> aim;
            };
        }
    }

    /** 手骨和炮口定位器属于同一刚体。开启肩肘 IK 时伸臂比例控制手部距离或偏好屈肘角度。 */
    public record AimArm(String subPart, String connector, String handBone, float reach, Optional<String> muzzleLocator,
                         ArmIk weights) {
        public AimArm(String subPart, String connector, String handBone, float reach) {
            this(subPart, connector, handBone, reach, Optional.empty());
        }

        public AimArm(String subPart, String connector, String handBone, float reach, Optional<String> muzzleLocator) {
            this(subPart, connector, handBone, reach, muzzleLocator, true);
        }

        public AimArm(String subPart, String connector, String handBone, float reach, Optional<String> muzzleLocator,
                      boolean ik) {
            this(subPart, connector, handBone, reach, muzzleLocator, ik ? ArmIk.FULL : ArmIk.OFF);
        }

        /** 主线程装配时仅为至少一种姿态启用跟瞄的手臂创建求解器。 */
        public boolean ik() {
            return weights.hip() > 0 || weights.aim() > 0;
        }

        public static final Codec<AimArm> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                NAME.fieldOf("sub_part").forGetter(AimArm::subPart),
                NAME.fieldOf("connector").forGetter(AimArm::connector),
                NAME.fieldOf("hand_bone").forGetter(AimArm::handBone),
                Codec.floatRange(Float.MIN_VALUE, 1f).optionalFieldOf("reach", .9f).forGetter(AimArm::reach),
                NAME.optionalFieldOf("muzzle_locator").forGetter(AimArm::muzzleLocator),
                ArmIk.CODEC.optionalFieldOf("ik", ArmIk.FULL).forGetter(AimArm::weights)
        ).apply(instance, AimArm::new));
    }

    /** 同一目标可有多条边。飞行与地效的动力参数由部件提供，素体只配置出边。 */
    private static final class TransitionCodec {
        static MapCodec<List<StateTransition>> forMode(LocomotionMode source) {
            return OTransitionTrigger.Companion.getCompiledCodec().validate(edges -> {
                for (var edge : edges) {
                    var target = LocomotionMode.fromMolangName(edge.getTarget());
                    if (target == null || target == source) {
                        return DataResult.error(() -> "无效运动模式转移 " + source.molangName() + " -> " + edge.getTarget());
                    }
                }
                return DataResult.success(List.copyOf(edges));
            }).optionalFieldOf("transitions", List.of());
        }
    }

    /**
     * 素体的飞行载荷上限（标准重力倍数）、攻角与侧滑包线（度），基础姿态力矩（N·m）与角速度（rad/s）。
     * @param gravityScale 飞行全程保留的整机重力比例，0 表示完全抵消，1 表示完整重力
     */
    public record Flight(float maxLoadG, float maxAoa, float maxSideslip, float steeringTorque, float steeringSpeed,
                         float gravityScale, List<StateTransition> transitions) {
        public Flight {
            transitions = List.copyOf(transitions);
        }

        static final Codec<Flight> CODEC = RecordCodecBuilder.<Flight>create(i -> i.group(
                Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE).optionalFieldOf("max_load_g", 4f).forGetter(Flight::maxLoadG),
                Codec.floatRange(0f, 90f).optionalFieldOf("max_aoa", 30f).forGetter(Flight::maxAoa),
                Codec.floatRange(0f, 90f).optionalFieldOf("max_sideslip", 25f).forGetter(Flight::maxSideslip),
                Codec.floatRange(0f, Float.MAX_VALUE).optionalFieldOf("steering_torque", 500f).forGetter(Flight::steeringTorque),
                AngularRateCodec.RADIANS_PER_SECOND.optionalFieldOf("steering_speed", (float) Math.PI).forGetter(Flight::steeringSpeed),
                Codec.floatRange(0f, 1f).optionalFieldOf("gravity_scale", 1f).forGetter(Flight::gravityScale),
                TransitionCodec.forMode(LocomotionMode.FLIGHT).forGetter(Flight::transitions)
        ).apply(i, Flight::new)).validate(f -> Float.isFinite(f.steeringSpeed) && f.steeringSpeed >= 0
                ? DataResult.success(f) : DataResult.error(() -> "flight.steering_speed 需要有限非负值"));
    }

    /**
     * 按模式组织行动控制参数和可选出边。配置转移不会授予部件能力。
     * @param descentAssistSpeed 喷口缓降的目标落速，单位 m/s，正数
     * @param heavyLandSpeed 触发重落地音效的最小相对法向速度（m/s），只影响音效
     */
    public record Locomotion(Mode walk, DriveMode drive, Mode slide,
                             List<StateTransition> skim, List<StateTransition> hover,
                             float hoverDeploymentTime, Optional<Flight> flight, float descentAssistSpeed,
                             float heavyLandSpeed) {
        private static final float DEFAULT_DESCENT_SPEED = 4f;
        private static final float DEFAULT_HEAVY_LAND_SPEED = 8f;
        public static final Locomotion DEFAULT = new Locomotion(Mode.DEFAULT, DriveMode.DEFAULT);
        public static final Codec<Locomotion> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Mode.CODEC.optionalFieldOf("walk", Mode.DEFAULT).forGetter(Locomotion::walk),
                DriveMode.CODEC.optionalFieldOf("drive", DriveMode.DEFAULT).forGetter(Locomotion::drive),
                Mode.codec(LocomotionMode.SLIDE).optionalFieldOf("slide", Mode.DEFAULT).forGetter(Locomotion::slide),
                TransitionCodec.forMode(LocomotionMode.SKIM).codec().optionalFieldOf("skim", List.of()).forGetter(Locomotion::skim),
                TransitionCodec.forMode(LocomotionMode.HOVER).codec().optionalFieldOf("hover", List.of()).forGetter(Locomotion::hover),
                Codec.floatRange(0f, Float.MAX_VALUE).optionalFieldOf("hover_deployment_time", 0f)
                        .forGetter(Locomotion::hoverDeploymentTime),
                Flight.CODEC.optionalFieldOf("flight").forGetter(Locomotion::flight),
                Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE).optionalFieldOf("descent_assist_speed", DEFAULT_DESCENT_SPEED)
                        .forGetter(Locomotion::descentAssistSpeed),
                Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE).optionalFieldOf("heavy_land_speed", DEFAULT_HEAVY_LAND_SPEED)
                        .forGetter(Locomotion::heavyLandSpeed)
        ).apply(instance, Locomotion::new));

        /**
         * 主线程按默认缓降速度和重落地门槛创建运动配置。
         * @param walk 步行模式配置
         * @param drive 轮驱模式配置
         * @param slide 滑行模式配置
         * @param skim 地效滑行的可用转移
         * @param hover 悬浮的可用转移
         * @param hoverDeploymentTime 悬浮展开时间（秒）
         */
        public Locomotion(Mode walk, DriveMode drive, Mode slide, List<StateTransition> skim,
                          List<StateTransition> hover, float hoverDeploymentTime) {
            this(walk, drive, slide, skim, hover, hoverDeploymentTime, Optional.empty(), DEFAULT_DESCENT_SPEED,
                    DEFAULT_HEAVY_LAND_SPEED);
        }

        public Locomotion(Mode walk, DriveMode drive, List<StateTransition> skim, List<StateTransition> hover) {
            this(walk, drive, Mode.DEFAULT, skim, hover, 0f);
        }

        public Locomotion(Mode walk, DriveMode drive) {
            this(walk, drive, List.of(), List.of());
        }

        public Locomotion(Mode walk, Mode drive) {
            this(walk, new DriveMode(drive.steeringTorque(), drive.steeringSpeed(),
                    DriveMode.DEFAULT.maxLateralG(), DriveMode.DEFAULT.lateralAssist(),
                    DriveMode.DEFAULT.stepHeight(), drive.transitions()));
        }

        public Locomotion {
            java.util.Objects.requireNonNull(walk, "walk");
            java.util.Objects.requireNonNull(drive, "drive");
            java.util.Objects.requireNonNull(slide, "slide");
            skim = List.copyOf(skim);
            hover = List.copyOf(hover);
        }
    }

    /** 单种行动模式的转向伺服参数。力矩单位为 N·m，角速度在运行时以 rad/s 表示。 */
    public record Mode(float steeringTorque, float steeringSpeed, float stepHeight, List<StateTransition> transitions) {
        public static final Mode DEFAULT = new Mode(500f, (float) Math.toRadians(360f), 0.6f);
        public Mode {
            transitions = List.copyOf(transitions);
        }
        public Mode(float steeringTorque, float steeringSpeed, float stepHeight) {
            this(steeringTorque, steeringSpeed, stepHeight, List.of());
        }
        public Mode(float steeringTorque, float steeringSpeed) {
            this(steeringTorque, steeringSpeed, DEFAULT.stepHeight);
        }
        public static final Codec<Mode> CODEC = codec(LocomotionMode.WALK);

        /** 内容加载时用所属模式校验出边，拒绝指向自身的转移。 */
        private static Codec<Mode> codec(LocomotionMode source) {
            return RecordCodecBuilder.<Mode>create(instance -> instance.group(
                    Codec.FLOAT.optionalFieldOf("steering_torque", DEFAULT.steeringTorque).forGetter(Mode::steeringTorque),
                    AngularRateCodec.RADIANS_PER_SECOND.optionalFieldOf("steering_speed", DEFAULT.steeringSpeed).forGetter(Mode::steeringSpeed),
                    Codec.floatRange(0f, Float.MAX_VALUE).optionalFieldOf("step_height", DEFAULT.stepHeight).forGetter(Mode::stepHeight),
                    TransitionCodec.forMode(source).forGetter(Mode::transitions)
            ).apply(instance, Mode::new)).validate(value -> value.validate());
        }

        private DataResult<Mode> validate() {
            if (!Float.isFinite(steeringTorque) || steeringTorque < 0f) {
                return DataResult.error(() -> "steering_torque 必须是有限的非负力矩");
            }
            if (!Float.isFinite(steeringSpeed) || steeringSpeed < 0f) {
                return DataResult.error(() -> "steering_speed 必须是有限的非负角速度");
            }
            if (!Float.isFinite(stepHeight) || stepHeight < 0f) {
                return DataResult.error(() -> "step_height 必须是有限的非负高度");
            }
            return DataResult.success(this);
        }
    }

    /** 轮履转向辅助，最大侧向过载按 g 倍数配置，侧向辅助按所需向心力比例配置。 */
    public record DriveMode(float steeringTorque, float steeringSpeed, float maxLateralG, float lateralAssist,
                            float stepHeight, List<StateTransition> transitions) {
        public static final DriveMode DEFAULT = new DriveMode(500f, (float) Math.toRadians(360f), 2f, 0.5f, 1.2f);
        public DriveMode {
            transitions = List.copyOf(transitions);
        }
        public DriveMode(float steeringTorque, float steeringSpeed, float maxLateralG, float lateralAssist, float stepHeight) {
            this(steeringTorque, steeringSpeed, maxLateralG, lateralAssist, stepHeight, List.of());
        }
        public DriveMode(float steeringTorque, float steeringSpeed, float maxLateralG, float lateralAssist) {
            this(steeringTorque, steeringSpeed, maxLateralG, lateralAssist, DEFAULT.stepHeight);
        }
        public static final Codec<DriveMode> CODEC = RecordCodecBuilder.<DriveMode>create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("steering_torque", DEFAULT.steeringTorque).forGetter(DriveMode::steeringTorque),
                AngularRateCodec.RADIANS_PER_SECOND.optionalFieldOf("steering_speed", DEFAULT.steeringSpeed).forGetter(DriveMode::steeringSpeed),
                Codec.floatRange(0f, Float.MAX_VALUE).optionalFieldOf("max_lateral_g", DEFAULT.maxLateralG)
                        .forGetter(DriveMode::maxLateralG),
                Codec.floatRange(0f, 1f).optionalFieldOf("lateral_assist", DEFAULT.lateralAssist)
                        .forGetter(DriveMode::lateralAssist),
                Codec.floatRange(0f, Float.MAX_VALUE).optionalFieldOf("step_height", DEFAULT.stepHeight)
                        .forGetter(DriveMode::stepHeight),
                TransitionCodec.forMode(LocomotionMode.DRIVE).forGetter(DriveMode::transitions)
        ).apply(instance, DriveMode::new)).validate(value -> value.validate());

        private DataResult<DriveMode> validate() {
            if (!Float.isFinite(steeringTorque) || steeringTorque < 0f) {
                return DataResult.error(() -> "steering_torque 必须是有限的非负力矩");
            }
            if (!Float.isFinite(steeringSpeed) || steeringSpeed < 0f) {
                return DataResult.error(() -> "steering_speed 必须是有限的非负角速度");
            }
            if (!Float.isFinite(maxLateralG) || maxLateralG < 0f) {
                return DataResult.error(() -> "max_lateral_g 必须是有限的非负过载");
            }
            if (!Float.isFinite(lateralAssist) || lateralAssist < 0f || lateralAssist > 1f) {
                return DataResult.error(() -> "lateral_assist 必须在 0 到 1 之间");
            }
            if (!Float.isFinite(stepHeight) || stepHeight < 0f) {
                return DataResult.error(() -> "step_height 必须是有限的非负高度");
            }
            return DataResult.success(this);
        }

        /** 按最大侧向过载收紧轮履转向角速度，输入输出均使用 SI 单位。 */
        public float steeringSpeedAt(float speed) {
            return Math.min(steeringSpeed, lateralRateLimit(speed));
        }

        /**
         * 物理线程按向心加速度上限计算轮履可用的角速度。
         * @param speed 相对地面的水平速率，m/s
         * @return 角速度上限，rad/s，近似静止时不限
         */
        public float lateralRateLimit(float speed) {
            return speed > 1e-4f ? maxLateralG * 9.80665f / speed : Float.POSITIVE_INFINITY;
        }
    }

    /** 一个新建成员引用的部件定义与变体。 */
    public record Member(ResourceLocation part, String variant) {
        public static final Codec<Member> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.fieldOf("part").forGetter(Member::part),
                NAME.optionalFieldOf("variant", "default").forGetter(Member::variant)
        ).apply(instance, Member::new));
    }

    /** 跨部件连接的具体端点，按成员、SubPart、Connector 寻址。 */
    public record Endpoint(String member, String subPart, String connector) {
        public static final Codec<Endpoint> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                NAME.fieldOf("member").forGetter(Endpoint::member),
                NAME.fieldOf("sub_part").forGetter(Endpoint::subPart),
                NAME.fieldOf("connector").forGetter(Endpoint::connector)
        ).apply(instance, Endpoint::new));
    }

    /** 无向结构边；两端书写顺序没有驱动含义。 */
    public record Connection(Endpoint a, Endpoint b) {
        public static final Codec<Connection> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Endpoint.CODEC.fieldOf("a").forGetter(Connection::a),
                Endpoint.CODEC.fieldOf("b").forGetter(Connection::b)
        ).apply(instance, Connection::new));
    }

    /** 检查装配图的成员和占点；可达性允许闭环和使用不同端点的平行边。 */
    private DataResult<ArmsFrame> validateTopology() {
        if (!parts.containsKey(core)) return DataResult.error(() -> "core 未引用素体成员：" + core);
        Map<String, Set<String>> neighbors = new HashMap<>();
        parts.keySet().forEach(member -> neighbors.put(member, new HashSet<>()));
        Set<Endpoint> occupied = new HashSet<>();
        for (Connection edge : connections) {
            if (!parts.containsKey(edge.a.member) || !parts.containsKey(edge.b.member)) {
                return DataResult.error(() -> "连接引用了未知成员：" + edge);
            }
            if (edge.a.member.equals(edge.b.member)) return DataResult.error(() -> "不能连接同一成员：" + edge);
            if (!occupied.add(edge.a) || !occupied.add(edge.b)) {
                return DataResult.error(() -> "连接点重复占用：" + edge);
            }
            neighbors.get(edge.a.member).add(edge.b.member);
            neighbors.get(edge.b.member).add(edge.a.member);
        }
        if (aimArm.isPresent()) {
            var arm = aimArm.get();
            if (!occupied.contains(new Endpoint(core, arm.subPart, arm.connector))) {
                return DataResult.error(() -> "aim_arm 必须指向核心部件已连接的肩部挂点：" + arm.connector);
            }
        }
        // 邻接索引只用于可达性；实际连接列表保留每一条边。
        var visited = new HashSet<String>();
        var pending = new ArrayDeque<String>();
        visited.add(core);
        pending.add(core);
        while (!pending.isEmpty()) {
            for (String neighbor : neighbors.get(pending.removeFirst())) {
                if (visited.add(neighbor)) pending.addLast(neighbor);
            }
        }
        if (visited.size() != parts.size()) {
            return DataResult.error(() -> "存在无法连接到核心的成员：" +
                    parts.keySet().stream().filter(member -> !visited.contains(member)).sorted().toList());
        }
        return DataResult.success(this);
    }

    /** 部件发布后解析型号、变体与两端连接资格；此过程不构造运行时部件。 */
    public void validateDefinitions(Map<ResourceLocation, AbstractPartType> definitions) {
        validateDefinitions(definitions, null);
    }

    /**
     * 同 {@link #validateDefinitions(Map)}，并在诊断中带上已知的素体 ID。
     * 核心变体必须恰好安装一个运动控制中枢；其他成员可以自由携带同类子系统。
     */
    public void validateDefinitions(Map<ResourceLocation, AbstractPartType> definitions,
                                    @Nullable ResourceLocation frameId) {
        validateTopology().getOrThrow();
        var variants = new HashMap<String, VariantAttr>();
        for (var entry : parts.entrySet()) {
            String name = entry.getKey();
            Member member = entry.getValue();
            var type = definitions.get(member.part);
            if (!(type instanceof BodyPartType) && !(type instanceof RegularPartType)) {
                throw error(name + " 引用了不存在或不受支持的部件：" + member.part);
            }
            if (name.equals(core) && !(type instanceof BodyPartType)) {
                throw error("核心必须是 BodyPart：" + name);
            }
            var variant = type.variants.get(member.variant);
            if (variant == null) throw error(name + " 的部件 " + member.part + " 不存在变体 " + member.variant);
            variants.put(name, variant);
        }
        for (Connection edge : connections) {
            var a = resolveConnector(edge.a, variants);
            var b = resolveConnector(edge.b, variants);
            if (!a.isSimpleConnector() && !b.isSimpleConnector()) {
                throw error("至少一端必须是简单连接点：" + edge);
            }
            Member memberA = parts.get(edge.a.member);
            Member memberB = parts.get(edge.b.member);
            // 素体发布可能早于服务器配置加载，按定义检查两端标签。
            if (!a.matchesTags(definitions.get(memberB.part), memberB.variant)
                    || !b.matchesTags(definitions.get(memberA.part), memberA.variant)) {
                throw error("两端部件不满足连接标签条件：" + edge);
            }
        }
        aimArm.ifPresent(arm -> {
            var shoulder = new Endpoint(core, arm.subPart, arm.connector);
            if (resolveConnector(shoulder, variants).isSimpleConnector()) {
                throw error("aim_arm 需要高级连接点：" + shoulder);
            }
        });
        var coreMember = parts.get(core);
        var coreVariant = variants.get(core);
        camera.eye().ifPresent(eye -> {
            var sub = coreVariant.subParts.get(eye.subPart());
            var transform = sub == null ? null : sub.getLocatorTransforms().get(eye.locator());
            if (transform == null) {
                throw error("camera.eye 找不到核心部件的眼位：" + coreMember.part() + "/"
                        + coreMember.variant() + "/" + eye.subPart() + "/" + eye.locator());
            }
            var offset = transform.getTranslation();
            double distance = Math.hypot(offset.x, offset.z);
            if (!Double.isFinite(distance) || distance > DimensionType.Y_SIZE) {
                throw error("camera.eye 水平偏移超出镜头避障范围：" + eye.locator());
            }
        });
        var candidates = new ArrayList<String>();
        for (var subPart : coreVariant.subParts.entrySet()) {
            for (var subsystem : subPart.getValue().subsystems.entrySet()) {
                if (subsystem.getValue() instanceof MechaControllerSubsystemAttr) {
                    candidates.add(subPart.getKey() + "/" + subsystem.getKey());
                }
            }
        }
        if (candidates.size() != 1) {
            String context = (frameId == null ? "素体" : "素体 " + frameId) + " 的核心成员 " + core
                    + "（" + coreMember.part() + " 变体 " + coreMember.variant() + "）";
            String problem = candidates.isEmpty()
                    ? "缺少运动控制中枢，必须恰好安装一个类型为 arms_core:mecha_controller 的子系统"
                    : "存在 " + candidates.size() + " 个运动控制中枢，类型 arms_core:mecha_controller 必须唯一";
            throw error(problem + "：" + context + "；候选 SubPart/安装名 = " + candidates);
        }
    }

    /** 只允许素体连接外部端点，内部关节由部件定义负责。 */
    private static ConnectorAttr resolveConnector(Endpoint endpoint, Map<String, VariantAttr> variants) {
        var subPart = variants.get(endpoint.member).subParts.get(endpoint.subPart);
        var attr = subPart == null ? null : subPart.connectors.get(endpoint.connector);
        if (attr == null || attr.internal) throw error("找不到可用的外部连接点：" + endpoint);
        return attr;
    }

    private static PackContentException error(String message) {
        return new PackContentException(Component.literal(message));
    }
}
