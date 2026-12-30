package io.github.sweetzonzi.arms_core.common.control.state.domain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 运动方式与步态正交。能力位用于同步，地面驱动共用支撑几何和快捷切换。 */
public enum LocomotionMode {
    WALK("walk", 1),
    DRIVE("drive", 2),
    HOVER("hover", 4),
    SKIM("skim", 8),
    SLIDE("slide", 16),
    FLIGHT("flight", 32);

    public static final List<LocomotionMode> GROUND_MODES = List.of(WALK, DRIVE, SLIDE, SKIM);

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
    public boolean isGroundMode() { return this != HOVER && this != FLIGHT; }
    public boolean availableIn(int mask) { return (mask & bit) != 0; }

    public static @Nullable LocomotionMode fromMolangName(String name) {
        for (var mode : ORDER) if (mode.name.equals(name)) return mode;
        return null;
    }

    /** 布放与退出空中模式时优先保留选中的地面支撑方式。无可用地面模式时仍保留被动支撑。 */
    public LocomotionMode groundFallback(int available) {
        var preferred = isGroundMode() ? this : WALK;
        if (preferred.availableIn(available)) return preferred;
        for (var candidate : GROUND_MODES) {
            if (candidate.availableIn(available)) return candidate;
        }
        return preferred;
    }

    /** 按地面模式表顺序返回下一个可用的其他地面模式；无其他可用地面模式时返回 {@code null}。 */
    public @Nullable LocomotionMode nextGroundMode(int available) {
        int start = GROUND_MODES.indexOf(this);
        if (start < 0) return null;
        int count = GROUND_MODES.size();
        for (int step = 1; step < count; step++) {
            var candidate = GROUND_MODES.get((start + step) % count);
            if (candidate.availableIn(available)) return candidate;
        }
        return null;
    }
}
