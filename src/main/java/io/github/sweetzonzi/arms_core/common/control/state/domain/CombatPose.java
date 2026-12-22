package io.github.sweetzonzi.arms_core.common.control.state.domain;

/** 操作模式为战斗时的持续姿态。开火动作由单独的出膛事件驱动。 */
public enum CombatPose {
    READY(0), HIP(1), AIM(2);

    private final byte id;

    CombatPose(int id) { this.id = (byte) id; }

    public byte id() { return id; }

    public static CombatPose fromId(byte id) {
        return switch (id) {
            case 1 -> HIP;
            case 2 -> AIM;
            default -> READY;
        };
    }
}
