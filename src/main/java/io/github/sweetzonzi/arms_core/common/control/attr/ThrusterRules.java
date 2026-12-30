package io.github.sweetzonzi.arms_core.common.control.attr;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.ThrusterSubsystemAttr;

import java.util.Map;

/** 本件按动作声明的喷口授权。动作表可为空，明确屏蔽通用表中的同名动作。 */
public record ThrusterRules(Map<String, Map<String, Either<Double, String>>> actions) {
    public static final ThrusterRules NONE = new ThrusterRules(Map.of());
    private static final Codec<String> NAME = Codec.STRING.validate(s -> s.isBlank()
            ? DataResult.error(() -> "推进器名称或表达式不能为空") : DataResult.success(s));
    private static final Codec<String> ACTION = Codec.STRING.validate(s -> {
        if (s.equals("default") || s.equals("jump")) return DataResult.success(s);
        for (var gait : Gait.values()) if (gait.molangName().equals(s)) return DataResult.success(s);
        for (var vertical : Vertical.values()) if (vertical.molangName().equals(s)) return DataResult.success(s);
        return DataResult.error(() -> "未知推进动作 " + s);
    });
    private static final Codec<Double> NUMBER = Codec.DOUBLE.validate(v -> Double.isFinite(v)
            ? DataResult.success(v) : DataResult.error(() -> "推进器授权值必须有限"));
    static final Codec<ThrusterRules> CODEC = Codec.unboundedMap(ACTION,
            Codec.unboundedMap(NAME, Codec.either(NUMBER, NAME))).xmap(ThrusterRules::new, ThrusterRules::actions);

    /** 在本件的全部子零件内校验安装名和型号通道，避免跨部件串用同名安装。 */
    void validate(String path, VariantAttr variant) {
        actions.forEach((action, table) -> table.forEach((name, value) -> {
            var at = path + "/thrusters/" + action + "/" + name;
            ThrusterSubsystemAttr mount = null;
            for (var part : variant.subParts.values()) {
                var candidate = part.subsystems.get(name);
                if (candidate == null) continue;
                if (!(candidate instanceof ThrusterSubsystemAttr jet)) throw new IllegalArgumentException(at + " 需要推进器");
                if (mount != null) throw new IllegalArgumentException(at + " 安装名重复");
                mount = jet;
            }
            if (mount == null) throw new IllegalArgumentException(at + " 本件没有此安装");
            var model = mount.getStaticAttribute();
            if (model == null) throw new IllegalArgumentException(at + " 缺少推进器型号");
            if (action.equals("jump") || action.equals("dodge")) {
                if (model.getIgnition().isEmpty()) throw new IllegalArgumentException(at + " 型号缺少点火通道");
            } else if (model.getMaxThrust() <= 0) throw new IllegalArgumentException(at + " 型号缺少持续推力");
        }));
    }
}
