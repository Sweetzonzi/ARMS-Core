package io.github.sweetzonzi.arms_core.common.control.attr;

import com.mojang.datafixers.util.Pair;
import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 单个身体变体授予的运动能力。支撑点名称只在该变体内有效。 */
public record LocomotionAttr(Map<String, Support> supports, Mode<Walk> walking, Mode<Drive> driving,
                             Mode<Slide> sliding, Mode<Skim> skimming, Mode<Hover> hovering,
                             Optional<ThrusterRules> flight,
                             PushOff pushOff, ThrusterRules thrusters) {
    public static final LocomotionAttr NONE = new LocomotionAttr(
            Map.of(), Mode.empty(), Mode.empty(), Mode.empty(), Mode.empty(), Mode.empty(), Optional.empty(), PushOff.NONE, ThrusterRules.NONE);

    /** 各模式的驱动能力与喷口授权独立。纯授权块只含 thrusters，不构造带默认牵引和支撑的驱动件。 */
    public record Mode<T>(Optional<T> drive, ThrusterRules jets) {
        static <T> Mode<T> empty() { return new Mode<>(Optional.empty(), ThrusterRules.NONE); }

        static <T> MapCodec<Mode<T>> field(String key, Codec<T> codec) {
            var jetsOnly = Codec.unboundedMap(Codec.STRING, ThrusterRules.CODEC)
                    .validate(m -> m.size() == 1 && m.containsKey("thrusters") && !m.get("thrusters").actions().isEmpty()
                            ? DataResult.success(m) : DataResult.error(() -> key + " 纯辅助项需要 thrusters"));
            var drive = Codec.mapPair(MapCodec.assumeMapUnsafe(codec),
                    ThrusterRules.CODEC.optionalFieldOf("thrusters", ThrusterRules.NONE)).codec();
            return Codec.either(jetsOnly, drive).<Mode<T>>xmap(
                    v -> v.map(m -> new Mode<>(Optional.empty(), m.get("thrusters")),
                            p -> new Mode<>(Optional.of(p.getFirst()), p.getSecond())),
                    m -> m.drive.isPresent() ? Either.right(Pair.of(m.drive.get(), m.jets))
                            : Either.left(Map.of("thrusters", m.jets))).optionalFieldOf(key, empty());
        }
    }

    public Optional<Walk> walk() { return walking.drive; }
    public Optional<Drive> drive() { return driving.drive; }
    public Optional<Slide> slide() { return sliding.drive; }
    public Optional<Skim> skim() { return skimming.drive; }
    public Optional<Hover> hover() { return hovering.drive; }

    /** 取本模式的覆盖层，缺少的动作由本件通用表提供。 */
    public ThrusterRules rules(LocomotionMode mode) {
        return switch (mode) {
            case WALK -> walking.jets;
            case DRIVE -> driving.jets;
            case SLIDE -> sliding.jets;
            case SKIM -> skimming.jets;
            case HOVER -> hovering.jets;
            case FLIGHT -> flight.orElse(ThrusterRules.NONE);
        };
    }

    public static final LegDriveAttr DEFAULT_LEG = new LegDriveAttr(350f, 350f, 1.6f, 4.317f, 5.612f, 1f, 350f, 300f);
    private static final Codec<String> NAME = Codec.STRING.validate(name -> name.isBlank()
            ? DataResult.error(() -> "支撑点引用不能为空") : DataResult.success(name));

    /**
     * 内容加载时按命中框声明支撑点，倍率只作用于引用该支撑点的接触摩擦。
     * @param subPart 本变体内的子部件名
     * @param hitBox 支撑命中框名，覆盖其全部支撑形状
     * @param frictionScale 非负有限的摩擦倍率，缺省为 1，零表示无抓地力
     */
    public record Support(String subPart, String hitBox, float frictionScale) {
        static final Codec<Support> CODEC = Codec.<String, Object>dispatchedMap(NAME,
                key -> "friction_scale".equals(key) ? Codec.floatRange(0f, Float.MAX_VALUE) : NAME
        ).comapFlatMap(fields -> {
            if (!(fields.get("sub_part") instanceof String part) || !(fields.get("hit_box") instanceof String box)
                    || fields.size() != (fields.containsKey("friction_scale") ? 3 : 2)) {
                return DataResult.error(() -> "支撑项必填 sub_part 和 hit_box，可选 friction_scale");
            }
            return DataResult.success(new Support(part, box, (float) fields.getOrDefault("friction_scale", 1f)));
        }, support -> support.frictionScale == 1f
                ? Map.of("sub_part", support.subPart, "hit_box", support.hitBox)
                : Map.of("sub_part", support.subPart, "hit_box", support.hitBox, "friction_scale", support.frictionScale));
    }

    private static final Codec<Float> FORCE = Codec.floatRange(0f, Float.MAX_VALUE);
    private static final Codec<Float> SPEED = Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE);

    /** 单腿蹬地。水平闪避与竖直起跳冲量单位为 N·s，闪避仰角为度，按住跳跃的助推力为 N。 */
    public record PushOff(float horizontalImpulse, float verticalImpulse, float dodgeAngle, float boostForce) {
        public static final PushOff NONE = new PushOff(0f, 0f, 0f, 0f);
    }

    private static final Codec<PushOff> PUSH_OFF_CODEC = RecordCodecBuilder.<PushOff>create(i -> i.group(
            FORCE.optionalFieldOf("horizontal_impulse", 0f).forGetter(PushOff::horizontalImpulse),
            FORCE.optionalFieldOf("vertical_impulse", 0f).forGetter(PushOff::verticalImpulse),
            Codec.floatRange(0f, Math.nextDown(90f)).optionalFieldOf("dodge_angle", 0f).forGetter(PushOff::dodgeAngle),
            FORCE.optionalFieldOf("boost_force", 0f).forGetter(PushOff::boostForce)
    ).apply(i, PushOff::new)).validate(p -> {
        if (p.boostForce > 0f && p.verticalImpulse == 0f) {
            return DataResult.error(() -> "boost_force 需要正的 vertical_impulse");
        }
        if (p.dodgeAngle > 0f && p.horizontalImpulse == 0f) {
            return DataResult.error(() -> "dodge_angle 需要正的 horizontal_impulse");
        }
        return DataResult.success(p);
    });

    /** 零只表示字段缺省。显式速度经 {@link LocomotionAttr#SPEED} 校验，编码时所有正值都写回。 */
    private record GroundSpeeds(float walk, float jog, float sprint) {
        static final MapCodec<GroundSpeeds> CODEC = RecordCodecBuilder.<GroundSpeeds>mapCodec(i -> i.group(
                SPEED.optionalFieldOf("walk_speed", 0f).forGetter(GroundSpeeds::walk),
                SPEED.optionalFieldOf("jog_speed", 0f).forGetter(GroundSpeeds::jog),
                SPEED.optionalFieldOf("sprint_speed", 0f).forGetter(GroundSpeeds::sprint)
        ).apply(i, GroundSpeeds::new)).validate(s -> s.mask() == 0
                ? DataResult.error(() -> "walk 或 drive 至少需要声明一项 walk_speed、jog_speed 或 sprint_speed")
                : DataResult.success(s));

        int mask() {
            return (walk > 0f ? Gait.CREEP.bit() : 0) | (jog > 0f ? Gait.JOG.bit() : 0)
                    | (sprint > 0f ? Gait.SPRINT.bit() : 0);
        }
    }

    /** 两种模式共用平铺字段。制动力跟随本件解析出的最大力，显式零允许松键滑行。 */
    private static MapCodec<LegDriveAttr> legFields(LegDriveAttr defaults, MapCodec<Float> liftPower) {
        return RecordCodecBuilder.mapCodec(i -> i.group(
                FORCE.optionalFieldOf("max_force", defaults.maxForce()).forGetter(LegDriveAttr::maxForce),
                FORCE.optionalFieldOf("drag_limit", defaults.dragLimit()).forGetter(LegDriveAttr::dragLimit),
                GroundSpeeds.CODEC.forGetter(leg -> new GroundSpeeds(leg.walkSpeed(), leg.jogSpeed(), leg.sprintSpeed())),
                Codec.floatRange(0f, 1f).optionalFieldOf("brake_assist", defaults.brakeAssist())
                        .forGetter(LegDriveAttr::brakeAssist),
                FORCE.optionalFieldOf("brake_force").forGetter(leg -> leg.brakeForce() == leg.maxForce()
                        ? Optional.empty() : Optional.of(leg.brakeForce())),
                liftPower.forGetter(LegDriveAttr::liftPower)
        ).apply(i, (force, drag, speeds, assist, brake, lift) ->
                new LegDriveAttr(force, drag, speeds.walk, speeds.jog, speeds.sprint, assist,
                        brake.orElse(force), lift, speeds.mask())));
    }

    /** 步行腿的足音。各项独立选填，声音变体和字幕由客户端声音资源表决定。 */
    public record WalkSounds(Optional<SoundEvent> step, Optional<SoundEvent> land, Optional<SoundEvent> heavyLand) {
        static final WalkSounds NONE = new WalkSounds(Optional.empty(), Optional.empty(), Optional.empty());
        private static final Codec<SoundEvent> SOUND = ResourceLocation.CODEC.xmap(
                SoundEvent::createVariableRangeEvent, SoundEvent::getLocation);
        static final Codec<WalkSounds> CODEC = RecordCodecBuilder.create(i -> i.group(
                SOUND.optionalFieldOf("step").forGetter(WalkSounds::step),
                SOUND.optionalFieldOf("land").forGetter(WalkSounds::land),
                SOUND.optionalFieldOf("heavy_land").forGetter(WalkSounds::heavyLand)
        ).apply(i, WalkSounds::new));

        /**
         * 服务端物理线程筛选发声腿，客户端主线程按同一规则取声。
         * @param kind 本次动作类型
         * @return 对应的声音事件，缺省或无关动作返回空
         */
        public Optional<SoundEvent> sound(MotionEvent.Kind kind) {
            return switch (kind) {
                case STEP -> step;
                case LAND -> land;
                case HEAVY_LAND -> heavyLand;
                default -> Optional.empty();
            };
        }
    }

    public record Walk(List<String> supports, LegDriveAttr leg, WalkSounds sounds) {
        static final Codec<Walk> CODEC = RecordCodecBuilder.create(i -> i.group(
                NAME.listOf().optionalFieldOf("supports", List.of()).forGetter(Walk::supports),
                legFields(DEFAULT_LEG, Codec.floatRange(0f, Float.MAX_VALUE)
                        .optionalFieldOf("lift_power", DEFAULT_LEG.liftPower())).forGetter(Walk::leg),
                WalkSounds.CODEC.optionalFieldOf("sounds", WalkSounds.NONE).forGetter(Walk::sounds)
        ).apply(i, Walk::new));
    }

    /** 滑行只提供接地支撑。水平主动出力取喷口授权，阻力取承重碰撞箱的材质。 */
    public record Slide(List<String> supports) {
        static final Codec<Slide> CODEC = NAME.listOf().validate(names -> names.isEmpty()
                ? DataResult.error(() -> "slide 需要至少一个支撑点") : DataResult.success(names))
                .fieldOf("supports").xmap(Slide::new, Slide::supports).codec();
    }

    /** 一个部件的全部接地轮履共享一份动力。 */
    public record Drive(List<String> supports, LegDriveAttr leg) {
        private static final LegDriveAttr DEFAULT = new LegDriveAttr(350f, 100f, 3f, 10f, 20f, 0.3f, 350f, 0f);

        static final Codec<Drive> CODEC = RecordCodecBuilder.create(i -> i.group(
                NAME.listOf().optionalFieldOf("supports", List.of()).forGetter(Drive::supports),
                legFields(DEFAULT, MapCodec.unit(0f)).forGetter(Drive::leg)
        ).apply(i, Drive::new));
    }

    /** 悬浮模式（skim 与 hover）共用的平铺水平字段。 */
    private static MapCodec<HoverHorizontalAttr> horizontalFields(HoverHorizontalAttr defaults) {
        return RecordCodecBuilder.mapCodec(i -> i.group(
                FORCE.optionalFieldOf("max_force", defaults.maxForce()).forGetter(HoverHorizontalAttr::maxForce),
                FORCE.optionalFieldOf("drag_limit", defaults.dragLimit()).forGetter(HoverHorizontalAttr::dragLimit),
                SPEED.optionalFieldOf("walk_speed", defaults.walkSpeed()).forGetter(HoverHorizontalAttr::walkSpeed),
                SPEED.optionalFieldOf("jog_speed", defaults.jogSpeed()).forGetter(HoverHorizontalAttr::jogSpeed),
                SPEED.optionalFieldOf("sprint_speed", defaults.sprintSpeed()).forGetter(HoverHorizontalAttr::sprintSpeed),
                FORCE.optionalFieldOf("brake_force").forGetter(h -> Float.isNaN(h.brakeForce())
                        ? Optional.empty() : Optional.of(h.brakeForce())),
                Codec.floatRange(0f, 1f).optionalFieldOf("brake_assist", defaults.brakeAssist())
                        .forGetter(HoverHorizontalAttr::brakeAssist),
                Codec.floatRange(0f, HoverHorizontalAttr.MAX_ALLOWED_TILT_DEGREES)
                        .optionalFieldOf("max_tilt_angle", defaults.maxTiltAngle())
                        .forGetter(HoverHorizontalAttr::maxTiltAngle)
        ).apply(i, (force, drag, walk, jog, sprint, brake, assist, tilt) ->
                new HoverHorizontalAttr(force, drag, walk, jog, sprint, brake.orElse(Float.NaN), assist, tilt)));
    }

    /** 单个部件的地效悬浮配置，平铺水平驱动字段。 */
    public record Skim(List<String> supports, SkimDriveAttr skim) {}

    /** 单个部件的自由悬浮（VTOL）配置，平铺水平驱动字段。 */
    public record Hover(HoverDriveAttr hover) {}

    private static Codec<Skim> skimCodec() {
        return RecordCodecBuilder.<RawSkim>create(i -> i.group(
                NAME.listOf().optionalFieldOf("supports", List.of()).forGetter(RawSkim::supports),
                FORCE.optionalFieldOf("lift_force", 0f).forGetter(RawSkim::lift),
                SPEED.optionalFieldOf("hover_height", SkimDriveAttr.DEFAULT_HOVER_HEIGHT).forGetter(RawSkim::hoverH),
                SPEED.optionalFieldOf("max_height").forGetter(RawSkim::maxH),
                Codec.BOOL.optionalFieldOf("over_water", SkimDriveAttr.DEFAULT_OVER_WATER).forGetter(RawSkim::water),
                Codec.floatRange(0f, 1f).optionalFieldOf("underwater_efficiency", SkimDriveAttr.DEFAULT_UNDERWATER_EFFICIENCY)
                        .forGetter(RawSkim::underwaterEff),
                horizontalFields(HoverHorizontalAttr.DEFAULT_SKIM).forGetter(RawSkim::horiz)
        ).apply(i, RawSkim::new)).flatXmap(raw -> {
            float maxH = raw.maxH().orElse(2f * raw.hoverH());
            if (maxH < raw.hoverH()) return DataResult.error(() -> "skim 的 max_height 不能小于 hover_height");
            if (raw.lift() <= 0f && raw.horiz().maxForce() <= 0f) {
                return DataResult.error(() -> "skim 的 lift_force 与 max_force 不能同时为 0");
            }
            return DataResult.success(new Skim(raw.supports(),
                    new SkimDriveAttr(raw.lift(), raw.hoverH(), maxH, raw.water(), raw.underwaterEff(), raw.horiz())));
        }, skim -> {
            var s = skim.skim();
            return DataResult.success(new RawSkim(skim.supports(), s.liftForce(), s.hoverHeight(),
                    s.maxHeight() == 2f * s.hoverHeight() ? Optional.empty() : Optional.of(s.maxHeight()),
                    s.overWater(), s.underwaterEfficiency(), s.horizontal()));
        });
    }

    private record RawSkim(List<String> supports, float lift, float hoverH, Optional<Float> maxH,
                           boolean water, float underwaterEff, HoverHorizontalAttr horiz) {}

    private static Codec<Hover> hoverCodec() {
        return RecordCodecBuilder.<RawHover>create(i -> i.group(
                FORCE.optionalFieldOf("lift_force", 0f).forGetter(RawHover::lift),
                FORCE.optionalFieldOf("down_force", 0f).forGetter(RawHover::down),
                SPEED.optionalFieldOf("climb_speed", HoverDriveAttr.DEFAULT_CLIMB_SPEED).forGetter(RawHover::climb),
                SPEED.optionalFieldOf("descent_speed").forGetter(RawHover::descent),
                Codec.FLOAT.optionalFieldOf("ceiling").forGetter(RawHover::ceiling),
                HoverDriveAttr.CeilingMode.CODEC.optionalFieldOf("ceiling_mode", HoverDriveAttr.CeilingMode.ALTITUDE)
                        .forGetter(RawHover::ceilingMode),
                FORCE.optionalFieldOf("ground_effect_force", 0f).forGetter(RawHover::geForce),
                FORCE.optionalFieldOf("ground_effect_height", 0f).forGetter(RawHover::geHeight),
                Codec.floatRange(0f, 1f).optionalFieldOf("underwater_efficiency", HoverDriveAttr.DEFAULT_UNDERWATER_EFFICIENCY)
                        .forGetter(RawHover::underwaterEff),
                horizontalFields(HoverHorizontalAttr.DEFAULT_HOVER).forGetter(RawHover::horiz)
        ).apply(i, RawHover::new)).flatXmap(raw -> {
            if (raw.lift() <= 0f && raw.horiz().maxForce() <= 0f) {
                return DataResult.error(() -> "hover 的 lift_force 与 max_force 不能同时为 0");
            }
            if (raw.geForce() > 0f && raw.geHeight() <= 0f) {
                return DataResult.error(() -> "hover 配置 ground_effect_force 时 ground_effect_height 必须为正");
            }
            float ceil = raw.ceiling().orElse(Float.POSITIVE_INFINITY);
            if (Float.isNaN(ceil) || ceil == Float.NEGATIVE_INFINITY) {
                return DataResult.error(() -> "hover 的 ceiling 必须是有限数值");
            }
            if (raw.ceilingMode() == HoverDriveAttr.CeilingMode.AGL && Float.isFinite(ceil) && ceil <= 0f) {
                return DataResult.error(() -> "hover 在 agl 模式下的 ceiling 必须为正数");
            }
            return DataResult.success(new Hover(new HoverDriveAttr(raw.lift(), raw.down(), raw.climb(),
                    raw.descent().orElse(raw.climb()), ceil, raw.ceilingMode(), raw.geForce(), raw.geHeight(),
                    raw.underwaterEff(), raw.horiz())));
        }, hover -> {
            var h = hover.hover();
            return DataResult.success(new RawHover(h.liftForce(), h.downForce(), h.climbSpeed(),
                    h.descentSpeed() == h.climbSpeed() ? Optional.empty() : Optional.of(h.descentSpeed()),
                    h.hasCeiling() ? Optional.of(h.ceiling()) : Optional.empty(),
                    h.ceilingMode(), h.groundEffectForce(), h.groundEffectHeight(),
                    h.underwaterEfficiency(), h.horizontal()));
        });
    }

    private record RawHover(float lift, float down, float climb, Optional<Float> descent,
                            Optional<Float> ceiling, HoverDriveAttr.CeilingMode ceilingMode,
                            float geForce, float geHeight, float underwaterEff, HoverHorizontalAttr horiz) {}

    private static final Codec<Skim> SKIM_CODEC = skimCodec();
    private static final Codec<Hover> HOVER_CODEC = hoverCodec();

    private static final Codec<LocomotionAttr> CODEC = RecordCodecBuilder.<LocomotionAttr>create(i -> i.group(
            Codec.unboundedMap(NAME, Support.CODEC).optionalFieldOf("supports", Map.of())
                    .forGetter(LocomotionAttr::supports),
            Mode.field("walk", Walk.CODEC).forGetter(LocomotionAttr::walking),
            Mode.field("drive", Drive.CODEC).forGetter(LocomotionAttr::driving),
            Mode.field("slide", Slide.CODEC).forGetter(LocomotionAttr::sliding),
            Mode.field("skim", SKIM_CODEC).forGetter(LocomotionAttr::skimming),
            Mode.field("hover", HOVER_CODEC).forGetter(LocomotionAttr::hovering),
            ThrusterRules.CODEC.optionalFieldOf("thrusters", ThrusterRules.NONE).codec()
                    .optionalFieldOf("flight").forGetter(LocomotionAttr::flight),
            PUSH_OFF_CODEC.optionalFieldOf("push_off", PushOff.NONE).forGetter(LocomotionAttr::pushOff),
            ThrusterRules.CODEC.optionalFieldOf("thrusters", ThrusterRules.NONE).forGetter(LocomotionAttr::thrusters)
    ).apply(i, LocomotionAttr::new)).validate(attr -> {
        if (attr.isEmpty()) return DataResult.error(() -> "locomotion 缺少驱动能力或喷口授权");
        if (!attr.pushOff.equals(PushOff.NONE) && attr.walk().isEmpty() && attr.drive().isEmpty() && attr.slide().isEmpty()) {
            return DataResult.error(() -> "push_off 需要 walk、drive 或 slide");
        }
        for (var refs : List.of(attr.walk().map(Walk::supports).orElse(List.of()),
                attr.drive().map(Drive::supports).orElse(List.of()),
                attr.slide().map(Slide::supports).orElse(List.of()),
                attr.skim().map(Skim::supports).orElse(List.of()))) {
            for (var name : refs) {
                if (!attr.supports.containsKey(name)) return DataResult.error(() -> "未定义支撑点 " + name);
            }
        }
        return DataResult.success(attr);
    });

    /** 列表格式只参与读取，步行和行驶各自采用三档齐备的默认参数。 */
    public static final MapCodec<LocomotionAttr> FIELDS = Codec.mapPair(CODEC.optionalFieldOf("locomotion"),
            LocomotionMode.CODEC.listOf().optionalFieldOf("locomotion_modes")).flatXmap(pair -> {
        var legacy = pair.getSecond();
        if (legacy.isEmpty()) return DataResult.success(pair.getFirst().orElse(NONE));
        if (pair.getFirst().isPresent()) return DataResult.error(() -> "不能同时声明 locomotion 和 locomotion_modes");
        if (legacy.get().stream().anyMatch(m -> m != LocomotionMode.WALK && m != LocomotionMode.DRIVE)) {
            return DataResult.error(() -> "locomotion_modes 只支持 walk 和 drive");
        }
        return DataResult.success(new LocomotionAttr(Map.of(),
                new Mode<>(legacy.filter(m -> m.contains(LocomotionMode.WALK)).map(m -> new Walk(List.of(), DEFAULT_LEG, WalkSounds.NONE)), ThrusterRules.NONE),
                new Mode<>(legacy.filter(m -> m.contains(LocomotionMode.DRIVE)).map(m -> new Drive(List.of(), Drive.DEFAULT)), ThrusterRules.NONE),
                Mode.empty(), Mode.empty(), Mode.empty(), Optional.empty(), PushOff.NONE, ThrusterRules.NONE));
    }, attr -> DataResult.success(Pair.of(attr.isEmpty() ? Optional.empty() : Optional.of(attr), Optional.empty())));

    public boolean isEmpty() {
        return !hasDrive() && thrusters.actions().isEmpty() && walking.jets.actions().isEmpty()
                && driving.jets.actions().isEmpty() && sliding.jets.actions().isEmpty()
                && skimming.jets.actions().isEmpty() && hovering.jets.actions().isEmpty();
    }

    /** 声明过运动能力的机体在末件损毁后保持失能，纯喷口部件不影响兼容腿。 */
    public boolean hasDrive() {
        return walk().isPresent() || drive().isPresent() || slide().isPresent() || skim().isPresent() || hover().isPresent() || flight.isPresent();
    }

    public int mask() {
        return (walk().isPresent() ? LocomotionMode.WALK.bit() : 0)
                | (drive().isPresent() ? LocomotionMode.DRIVE.bit() : 0)
                | (slide().isPresent() ? LocomotionMode.SLIDE.bit() : 0)
                | (skim().filter(s -> s.skim().providesLift()).isPresent() ? LocomotionMode.SKIM.bit() : 0)
                | (hover().filter(h -> h.hover().providesLift()).isPresent() ? LocomotionMode.HOVER.bit() : 0)
                | (flight.isPresent() ? LocomotionMode.FLIGHT.bit() : 0);
    }

    public void validate(String variantName, VariantAttr variant) {
        thrusters.validate(variantName + "/locomotion", variant);
        for (var mode : LocomotionMode.values())
            rules(mode).validate(variantName + "/locomotion/" + mode.molangName(), variant);
        supports.forEach((name, support) -> {
            var part = variant.subParts.get(support.subPart);
            String path = variantName + "/locomotion/supports/" + name;
            if (part == null) throw new IllegalArgumentException(path + " 找不到子部件 " + support.subPart);
            var box = part.hitBoxes.get(support.hitBox);
            if (box == null) throw new IllegalArgumentException(path + " 找不到碰撞箱 " + support.hitBox);
            switch (box.shapeType) {
                case "sphere", "box", "wheel" -> {}
                default -> throw new IllegalArgumentException(path + " 需要 sphere、box 或 wheel 类型碰撞箱");
            }
        });
    }
}
