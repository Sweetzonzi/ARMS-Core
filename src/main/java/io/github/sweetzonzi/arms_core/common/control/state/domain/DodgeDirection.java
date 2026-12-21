package io.github.sweetzonzi.arms_core.common.control.state.domain;

import io.github.sweetzonzi.arms_core.common.control.WorldDirection;

/** 以闪避生效时的机体为参考。同步编号独立于枚举声明顺序。 */
public enum DodgeDirection {
    NONE(0), FORWARD(1), BACK(2), LEFT(3), RIGHT(4);

    private final byte id;

    DodgeDirection(int id) { this.id = (byte) id; }

    public byte id() { return id; }

    public static DodgeDirection fromId(byte id) {
        return switch (id) {
            case 1 -> FORWARD;
            case 2 -> BACK;
            case 3 -> LEFT;
            case 4 -> RIGHT;
            default -> NONE;
        };
    }

    /** 斜向冲量保留真实方向，动画按主轴选择，等分线优先前后。 */
    public static DodgeDirection relativeTo(WorldDirection direction, float yawDegrees) {
        if (!direction.present()) return NONE;
        double yaw = Math.toRadians(yawDegrees);
        double sin = Math.sin(yaw), cos = Math.cos(yaw);
        double left = direction.x() * cos + direction.z() * sin;
        double forward = direction.z() * cos - direction.x() * sin;
        if (Math.abs(left) > Math.abs(forward) + 1e-6) return left > 0 ? LEFT : RIGHT;
        return forward > 0 ? FORWARD : BACK;
    }
}
