package io.github.sweetzonzi.arms_core.common.part;

import com.mojang.datafixers.util.Either;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.VariantAttr;
import net.minecraft.resources.ResourceLocation;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 身体部件的静态定义；变体、子结构和连接点沿用 MM 的格式。 */
public final class BodyPartType extends AbstractPartType {
    public static final String KIND = "arms_core:body";
    /** 模式与 MM 的 model、sub_parts 等字段同级，仅在身体变体上解析。 */
    private record BodyVariant(VariantAttr attributes, List<LocomotionMode> modes) {
        static final Codec<BodyVariant> CODEC = Codec.mapPair(
                MapCodec.assumeMapUnsafe(VariantAttr.CODEC),
                LocomotionMode.CODEC.listOf().optionalFieldOf("locomotion_modes", List.of())
        ).xmap(pair -> new BodyVariant(pair.getFirst(), pair.getSecond()),
                variant -> Pair.of(variant.attributes, variant.modes)).codec();
    }

    public static final Codec<BodyPartType> CODEC = Codec.either(BodyVariant.CODEC,
                    Codec.unboundedMap(Codec.STRING, BodyVariant.CODEC))
            .xmap(either -> either.map(single -> Map.of("default", single), map -> map),
                    map -> map.size() == 1 && map.containsKey("default")
                            ? Either.left(map.get("default")) : Either.right(map))
            .validate(map -> map.isEmpty() ? DataResult.error(() -> "身体部件至少需要一个变体") : DataResult.success(map))
            .fieldOf("variants").codec().xmap(BodyPartType::fromVariants, BodyPartType::encodeVariants);

    private final Map<String, Integer> modeMasks;

    public BodyPartType(Map<String, VariantAttr> variants) {
        this(variants, Map.of());
    }

    private BodyPartType(Map<String, VariantAttr> variants, Map<String, Integer> masks) {
        super(ResourceLocation.withDefaultNamespace("missingno"), true, 1, variants);
        modeMasks = Map.copyOf(masks);
    }

    private static BodyPartType fromVariants(Map<String, BodyVariant> definitions) {
        var attributes = new LinkedHashMap<String, VariantAttr>();
        var masks = new LinkedHashMap<String, Integer>();
        definitions.forEach((name, variant) -> {
            attributes.put(name, variant.attributes);
            int mask = 0;
            for (var mode : variant.modes) mask |= mode.bit();
            masks.put(name, mask);
        });
        return new BodyPartType(attributes, masks);
    }

    private Map<String, BodyVariant> encodeVariants() {
        var definitions = new LinkedHashMap<String, BodyVariant>();
        variants.forEach((name, attr) -> definitions.put(name, new BodyVariant(attr,
                Arrays.stream(LocomotionMode.values()).filter(mode -> mode.availableIn(locomotionModes(name))).toList())));
        return definitions;
    }

    public int locomotionModes(String variant) {
        return modeMasks.getOrDefault(variant, 0);
    }

    /** 在定义发布时检查身体专属的刚体和骨骼约束。 */
    @Override
    public void validate(Map<ResourceLocation, AbstractPartType> candidates) {
        super.validate(candidates);
        for (var entry : variants.entrySet()) {
            var variant = entry.getValue();
            float largestMass = 0f;
            int roots = 0;
            for (var child : variant.subParts.entrySet()) {
                var subPart = child.getValue();
                String path = entry.getKey() + "/" + child.getKey();
                if (!Float.isFinite(subPart.mass) || subPart.mass <= 0f) {
                    throw new IllegalArgumentException(path + " 的 mass 必须是有限正数");
                }
                // 复用 MM 按最大质量选根的规则；并列时没有稳定的身体锚点。
                if (subPart.mass > largestMass) {
                    largestMass = subPart.mass;
                    roots = 1;
                } else if (subPart.mass == largestMass) {
                    roots++;
                }
                var bones = subPart.getBones(variant);
                if (!subPart.startBone.isEmpty() && !bones.containsKey(subPart.startBone)) {
                    throw new IllegalArgumentException(path + " 的 start_bone 不存在或不在骨骼范围内");
                }
                for (String hitBox : subPart.hitBoxes.keySet()) {
                    var bone = bones.get(hitBox);
                    if (bone == null || bone.getCubes().isEmpty()) {
                        throw new IllegalArgumentException(path + " 的命中框骨骼无有效 cube：" + hitBox);
                    }
                }
            }
            if (roots != 1) {
                throw new IllegalArgumentException(entry.getKey() + " 必须有唯一的最大质量子部件");
            }
        }
    }

    @Override public String kindId() { return KIND; }
}
