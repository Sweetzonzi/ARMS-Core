package io.github.sweetzonzi.arms_core.common.control.attr;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.VariantAttr;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 单个身体变体授予的运动能力。支撑点名称只在该变体内有效。 */
public record LocomotionAttr(Map<String, Support> supports, Optional<Walk> walk, Optional<Drive> drive) {
    public static final LocomotionAttr NONE = new LocomotionAttr(Map.of(), Optional.empty(), Optional.empty());
    public static final LegDriveAttr DEFAULT_LEG = new LegDriveAttr(350f, 350f, 1.6f, 4.317f, 5.612f, 1f);
    private static final Codec<String> NAME = Codec.STRING.validate(name -> name.isBlank()
            ? DataResult.error(() -> "支撑点引用不能为空") : DataResult.success(name));

    /** 指定同一子部件内的命中框，包含该名称下的全部支撑形状。 */
    public record Support(String subPart, String hitBox) {
        static final Codec<Support> CODEC = Codec.unboundedMap(NAME, NAME).comapFlatMap(fields -> {
            if (fields.size() != 2 || !fields.containsKey("sub_part") || !fields.containsKey("hit_box")) {
                return DataResult.error(() -> "支撑项只接受 sub_part 和 hit_box，两者必填");
            }
            return DataResult.success(new Support(fields.get("sub_part"), fields.get("hit_box")));
        }, support -> Map.of("sub_part", support.subPart, "hit_box", support.hitBox));
    }

    public record Walk(List<String> supports, LegDriveAttr leg) {
        private static final Codec<Float> FORCE = Codec.floatRange(0f, Float.MAX_VALUE);
        private static final Codec<Float> SPEED = Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE);
        private static final MapCodec<LegDriveAttr> LEG = RecordCodecBuilder.mapCodec(i -> i.group(
                FORCE.optionalFieldOf("max_force", DEFAULT_LEG.maxForce()).forGetter(LegDriveAttr::maxForce),
                FORCE.optionalFieldOf("drag_limit", DEFAULT_LEG.dragLimit()).forGetter(LegDriveAttr::dragLimit),
                SPEED.optionalFieldOf("walk_speed", DEFAULT_LEG.walkSpeed()).forGetter(LegDriveAttr::walkSpeed),
                SPEED.optionalFieldOf("jog_speed", DEFAULT_LEG.jogSpeed()).forGetter(LegDriveAttr::jogSpeed),
                SPEED.optionalFieldOf("sprint_speed", DEFAULT_LEG.sprintSpeed()).forGetter(LegDriveAttr::sprintSpeed),
                Codec.floatRange(0f, 1f).optionalFieldOf("brake_assist", DEFAULT_LEG.brakeAssist())
                        .forGetter(LegDriveAttr::brakeAssist)
        ).apply(i, LegDriveAttr::new));
        static final Codec<Walk> CODEC = RecordCodecBuilder.create(i -> i.group(
                NAME.listOf().optionalFieldOf("supports", List.of()).forGetter(Walk::supports),
                LEG.forGetter(Walk::leg)
        ).apply(i, Walk::new));
    }

    public record Drive(List<String> supports) {
        static final Codec<Drive> CODEC = NAME.listOf().optionalFieldOf("supports", List.of())
                .xmap(Drive::new, Drive::supports).codec();
    }

    private static final Codec<LocomotionAttr> CODEC = RecordCodecBuilder.<LocomotionAttr>create(i -> i.group(
            Codec.unboundedMap(NAME, Support.CODEC).optionalFieldOf("supports", Map.of())
                    .forGetter(LocomotionAttr::supports),
            Walk.CODEC.optionalFieldOf("walk").forGetter(LocomotionAttr::walk),
            Drive.CODEC.optionalFieldOf("drive").forGetter(LocomotionAttr::drive)
    ).apply(i, LocomotionAttr::new)).validate(attr -> {
        if (attr.mask() == 0) return DataResult.error(() -> "locomotion 缺少 walk 或 drive");
        for (var refs : List.of(attr.walk.map(Walk::supports).orElse(List.of()),
                attr.drive.map(Drive::supports).orElse(List.of()))) {
            for (var name : refs) {
                if (!attr.supports.containsKey(name)) return DataResult.error(() -> "未定义支撑点 " + name);
            }
        }
        return DataResult.success(attr);
    });

    /** 旧列表只参与读取。每个声明 walk 的部件提供一份默认腿参数。 */
    public static final MapCodec<LocomotionAttr> FIELDS = Codec.mapPair(CODEC.optionalFieldOf("locomotion"),
            LocomotionMode.CODEC.listOf().optionalFieldOf("locomotion_modes")).flatXmap(pair -> {
        var legacy = pair.getSecond();
        if (legacy.isEmpty()) return DataResult.success(pair.getFirst().orElse(NONE));
        if (pair.getFirst().isPresent()) return DataResult.error(() -> "不能同时声明 locomotion 和 locomotion_modes");
        return DataResult.success(new LocomotionAttr(Map.of(),
                legacy.filter(m -> m.contains(LocomotionMode.WALK)).map(m -> new Walk(List.of(), DEFAULT_LEG)),
                legacy.filter(m -> m.contains(LocomotionMode.DRIVE)).map(m -> new Drive(List.of()))));
    }, attr -> DataResult.success(Pair.of(attr.mask() == 0 ? Optional.empty() : Optional.of(attr), Optional.empty())));

    public int mask() {
        return (walk.isPresent() ? LocomotionMode.WALK.bit() : 0)
                | (drive.isPresent() ? LocomotionMode.DRIVE.bit() : 0);
    }

    public void validate(String variantName, VariantAttr variant) {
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
