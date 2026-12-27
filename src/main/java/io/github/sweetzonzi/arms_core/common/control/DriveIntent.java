package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.WheelDrive;

/**
 * 行驶时解耦镜头、目标朝向与实际车头。偏航用 Minecraft 的度数，向右为正。
 * @param yaw 伺服与差速共用的目标偏航
 * @param throttle 沿实际前轴的有符号输入
 * @param steering 是否正在用方向键持续改变车头
 */
record DriveIntent(float yaw, float throttle, boolean steering) {
    /** 沿输入参考轴解码前后键。对角按键归一化后为 ±√½，取半档阈值可过滤轴向舍入误差。 */
    static float manualThrottle(WorldDirection move, WorldDirection facing) {
        float forward = move.x() * facing.x() + move.z() * facing.z();
        return Math.abs(forward) > 0.5f ? Math.signum(forward) : 0;
    }

    /**
     * 自由移动的方向键给定世界朝向，掉头期间禁止把负投影解释成倒车。
     * 手动驾驶沿输入源给出的参考轴解码，斜按的两个分量均视为完整按键。
     * 转向目标只领先实际车头一段有限角度，撞墙时也不会积累未完成的整圈转向。
     */
    static DriveIntent resolve(WorldDirection move, WorldDirection facing, float actualYaw,
                               float heldYaw, boolean releaseSteering, float steeringRate) {
        float hold = releaseSteering ? actualYaw : heldYaw;
        if (!facing.present()) {
            if (!move.present()) return new DriveIntent(hold, 0, false);
            double alignment = Math.cos(Math.toRadians(move.yawDegrees() - actualYaw));
            return new DriveIntent(move.yawDegrees(), alignment > 1e-5 ? (float) alignment : 0, false);
        }

        float right = move.z() * facing.x() - move.x() * facing.z();
        float throttle = manualThrottle(move, facing);
        if (Math.abs(right) <= 0.5f) return new DriveIntent(hold, throttle, false);
        float lead = (float) Math.toDegrees(Math.min(Math.PI / 2, steeringRate * WheelDrive.TURN_TIME));
        return new DriveIntent(actualYaw + Math.copySign(lead, right), throttle, true);
    }
}
