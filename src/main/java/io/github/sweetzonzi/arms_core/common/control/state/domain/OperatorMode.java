package io.github.sweetzonzi.arms_core.common.control.state.domain;

import org.jetbrains.annotations.Nullable;

/** 操作员当前接管的输入域：一般模式使用原版操作，战斗模式由机体接管战斗输入与 HUD。 */
public enum OperatorMode {
    EXPLORE("explore"),
    COMBAT("combat");

    private final String molangName;

    OperatorMode(String molangName) {
        this.molangName = molangName;
    }

    public String molangName() {
        return molangName;
    }

    /** 在一般模式与战斗模式之间切换。 */
    public OperatorMode toggle() {
        return this == EXPLORE ? COMBAT : EXPLORE;
    }

    /** @return 对应模式；未知名称或 {@code null} 返回 {@code null} */
    public static @Nullable OperatorMode fromMolangName(String name) {
        for (OperatorMode mode : values()) {
            if (mode.molangName.equals(name)) return mode;
        }
        return null;
    }
}
