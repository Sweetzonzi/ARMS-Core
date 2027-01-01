package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.WheelDrive;

/**
 * 行驶时解耦镜头、目标朝向与实际车头。偏航用 Minecraft 的度数，向右为正。
 * @param yaw 伺服与差速共用的目标偏航
 * @param throttle 沿实际前轴的有符号输入
 * @param steering 是否正在用方向键持续改变车头
 */
record DriveIntent(float yaw, float throttle, boolean steering) {
    /** 车头与横移意图接近垂直时，沿用上次目标朝向一侧，避免来回换向。 */
    private static final double SIDE_BAND = Math.sin(Math.toRadians(8));

    /** 沿输入参考轴解码前后键。对角按键归一化后为 ±√½，取半档阈值可过滤轴向舍入误差。 */
    static float manualThrottle(WorldDirection move, WorldDirection facing) {
        float forward = move.x() * facing.x() + move.z() * facing.z();
        return Math.abs(forward) > 0.5f ? Math.signum(forward) : 0;
    }

    /**
     * 物理线程为方向驾驶选取前进或倒车。纯侧向输入优先选择转角较小的一端，接近等距时参考上次目标。
     * 油门取移动方向在实际车头上的投影，尚未转到所选半平面时只转向。
     *
     * @param move 非零世界移动方向
     * @param actualYaw 实际车头偏航，度
     * @param heldYaw 上次目标偏航，度
     * @param longitudinal 前进为 1，倒车为 -1，按车头朝向选择为 0
     * @return 转向目标及沿实际车头的有符号油门，范围为 [-1, 1]
     */
    static DriveIntent directional(WorldDirection move, float actualYaw, float heldYaw, int longitudinal) {
        float yaw = move.yawDegrees();
        double alignment = Math.cos(Math.toRadians(yaw - actualYaw));
        boolean reverse = longitudinal < 0;
        if (longitudinal == 0) {
            double nearest = Math.abs(alignment) < SIDE_BAND
                    ? Math.cos(Math.toRadians(yaw - heldYaw)) : alignment;
            reverse = nearest < -1e-5;
        }
        if (reverse) yaw += yaw > 0f ? -180f : 180f;
        boolean aligned = reverse ? alignment < -1e-5 : alignment > 1e-5;
        return new DriveIntent(yaw, aligned ? (float) alignment : 0f, false);
    }

    /**
     * 物理线程处理常态、腰射的方向驾驶以及各姿态的手动驾驶。方向驾驶用车头对齐移动方向。
     * 手动驾驶沿输入源给出的参考轴解码，斜按的两个分量均视为完整按键。
     * 转向目标只领先实际车头一段有限角度，撞墙时也不会积累未完成的整圈转向。
     *
     * @param move 世界移动方向，零向量表示松键
     * @param facing 手动驾驶的输入参考轴，方向驾驶时为空方向
     * @param actualYaw 实际车头偏航，度
     * @param heldYaw 上次目标偏航，度
     * @param releaseSteering 松开转向或接管手动驾驶时是否停在当前车头角
     * @param steeringRate 当前转向速度上限，弧度每秒
     * @return 本步目标偏航、有符号油门与持续转向状态
     */
    static DriveIntent resolve(WorldDirection move, WorldDirection facing, float actualYaw,
                               float heldYaw, boolean releaseSteering, float steeringRate) {
        float hold = releaseSteering ? actualYaw : heldYaw;
        if (!facing.present()) {
            if (!move.present()) return new DriveIntent(hold, 0, false);
            return directional(move, actualYaw, hold, 1);
        }

        float right = move.z() * facing.x() - move.x() * facing.z();
        float throttle = manualThrottle(move, facing);
        if (Math.abs(right) <= 0.5f) return new DriveIntent(hold, throttle, false);
        float lead = (float) Math.toDegrees(Math.min(Math.PI / 2, steeringRate * WheelDrive.TURN_TIME));
        return new DriveIntent(actualYaw + Math.copySign(lead, right), throttle, true);
    }
}
