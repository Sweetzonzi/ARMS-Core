package io.github.sweetzonzi.arms_core.common.control.state.domain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import org.jetbrains.annotations.Nullable;

/** 运动方式与步态正交。能力位用于同步，枚举声明顺序决定手动切换的顺序。 */
public enum LocomotionMode {
    WALK("walk", 1),
    DRIVE("drive", 2);

    private static final LocomotionMode[] ORDER = values();
    public static final Codec<LocomotionMode> CODEC = Codec.STRING.comapFlatMap(name -> {
        var mode = fromMolangName(name);
        return mode == null ? DataResult.error(() -> "未知运动模式 " + name) : DataResult.success(mode);
    }, LocomotionMode::molangName);

    private final String name;
    private final int bit;

    LocomotionMode(String name, int bit) {
        this.name = name;
        this.bit = bit;
    }

    public String molangName() { return name; }
    public int bit() { return bit; }
    public boolean availableIn(int mask) { return (mask & bit) != 0; }

    public static @Nullable LocomotionMode fromMolangName(String name) {
        for (var mode : ORDER) if (mode.name.equals(name)) return mode;
        return null;
    }

    /** 失效时优先恢复可用的首选模式。全部失效时保留姿态，主动移动许可由能力位控制。 */
    public LocomotionMode select(int available, boolean cycle) {
        boolean valid = availableIn(available);
        if (valid && !cycle) return this;
        int start = valid ? ordinal() + 1 : 0;
        for (int i = 0; i < ORDER.length; i++) {
            var mode = ORDER[(start + i) % ORDER.length];
            if (mode.availableIn(available)) return mode;
        }
        return this;
    }
}
