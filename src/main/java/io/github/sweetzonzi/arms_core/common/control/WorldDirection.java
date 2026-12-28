package io.github.sweetzonzi.arms_core.common.control;

/**
 * 世界水平面方向，输入长度不影响驱动力或闪避强度。零向量表示没有指定方向。
 *
 * @param x 世界 X 分量，向东为正
 * @param z 世界 Z 分量，向南为正
 */
public record WorldDirection(float x, float z) {
    public static final WorldDirection NONE = new WorldDirection(0, 0);

    /** 在输入边界归一化，非有限分量和死区内的输入均按无方向处理。 */
    public WorldDirection {
        double length = Math.hypot(x, z);
        if (!Double.isFinite(length) || length < 0.001) {
            x = z = 0;
        } else {
            x = (float) (x / length);
            z = (float) (z / length);
        }
    }

    /**
     * 供玩家输入层和相对方向命令调用。俯仰不参与水平投影，竖直俯视时也使用偏航。
     *
     * @param yawDegrees 输入参考系的世界偏航（度），0 朝南，90 朝西
     * @param forward 相对参考系的前进量，后退为负
     * @param left 相对参考系的左移量，右移为负
     * @return 可直接交给控制器的世界方向
     */
    public static WorldDirection relative(float yawDegrees, float forward, float left) {
        double yaw = Math.toRadians(yawDegrees);
        double sin = Math.sin(yaw), cos = Math.cos(yaw);
        return new WorldDirection((float) (left * cos - forward * sin), (float) (forward * cos + left * sin));
    }

    /** 仅用于表现同步。X、Z 各用一个有符号 16 位分量，零值保留给松键。 */
    public int packed() {
        int sx = Math.round(x * Short.MAX_VALUE);
        int sz = Math.round(z * Short.MAX_VALUE);
        return (sx << Short.SIZE) | (sz & 0xffff);
    }

    /** 两个分量使用相同的尺度，构造时直接恢复单位长度。 */
    public static WorldDirection unpack(int packed) {
        return packed == 0 ? NONE : new WorldDirection((short) (packed >> Short.SIZE), (short) packed);
    }

    /** @return 是否指定了有效方向 */
    public boolean present() {
        return x != 0 || z != 0;
    }

    /** @return 非零方向的世界偏航（度），调用方应先检查方向有效性 */
    public float yawDegrees() {
        return (float) Math.toDegrees(Math.atan2(-x, z));
    }
}
