package io.github.sweetzonzi.arms_core.common.control.state.domain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 运动方式与步态正交。能力位用于同步，地面驱动共用支撑几何和快捷切换。 */
public enum LocomotionMode {
    WALK("walk", 1),
    DRIVE("drive", 2),
    HOVER("hover", 4);

    public static final List<LocomotionMode> GROUND_MODES = List.of(WALK, DRIVE);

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

    /** 布放与退出悬浮时优先保留选中的支撑方式。双腿失效时仍保留被动支撑。 */
    public LocomotionMode groundFallback(int available) {
        var preferred = this == DRIVE ? DRIVE : WALK;
        var other = preferred == DRIVE ? WALK : DRIVE;
        return !preferred.availableIn(available) && other.availableIn(available) ? other : preferred;
    }
}
