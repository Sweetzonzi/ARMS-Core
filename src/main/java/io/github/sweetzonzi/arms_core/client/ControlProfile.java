package io.github.sweetzonzi.arms_core.client;

import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 一个驱动模式和持枪状态下的本地操控偏好。轮足没有独立的身体朝向选项。
 * @param movement 方向键使用的水平参考轴
 * @param facing 第三人称身体朝向，轮足为 {@code null}
 */
record ControlProfile(Movement movement, @Nullable Facing facing) {
    enum Movement { CAMERA, BODY }
    enum Facing { MOVEMENT, VIEW }

    ControlProfile {
        // 侧移时若身体追逐自己的局部移动轴，每次转身都会再旋转下一次输入。
        if (movement == Movement.BODY && facing == Facing.MOVEMENT) facing = Facing.VIEW;
    }

    /**
     * 客户端主线程生成操控默认值。飞行时收油也可用视线转动机头。
     * @param mode 驱动模式
     * @param pose 持枪姿态
     * @return 对应模式与持枪姿态的初始偏好
     */
    static ControlProfile defaults(LocomotionMode mode, CombatPose pose) {
        if (mode == LocomotionMode.DRIVE) return new ControlProfile(Movement.CAMERA, null);
        boolean followView = mode == LocomotionMode.FLIGHT || pose == CombatPose.AIM;
        return new ControlProfile(Movement.CAMERA, followView ? Facing.VIEW : Facing.MOVEMENT);
    }

    float movementYaw(float cameraYaw, float bodyYaw) {
        return movement == Movement.CAMERA ? cameraYaw : bodyYaw;
    }

    /**
     * 客户端主线程只给镜头相对移动的第三人称精瞄分配转胯角。机体相对移动必须保持参考轴独立于按键。
     *
     * @param mode 同步的运动模式，尚未同步时为空
     * @param firstPerson 是否第一人称
     * @param aiming 本刻是否精瞄
     * @return 步行或自由悬浮且采用镜头移动、视线朝向时允许按步向偏转
     */
    boolean usesAimFacing(@Nullable LocomotionMode mode, boolean firstPerson, boolean aiming) {
        return aiming && !firstPerson && movement == Movement.CAMERA && facing == Facing.VIEW
                && (mode == LocomotionMode.WALK || mode == LocomotionMode.HOVER);
    }

    /**
     * 轮足方向驾驶留空，由控制器根据移动意图选择前进或倒车。手动驾驶发送与移动同一根参考轴，
     * 供服务端还原油门与转向。其余模式第一人称固定跟随水平视线。
     */
    WorldDirection requestedFacing(boolean firstPerson, float cameraYaw, float bodyYaw, Vec3 look) {
        if (facing == null) {
            return movement == Movement.BODY ? WorldDirection.relative(bodyYaw, 1, 0) : WorldDirection.NONE;
        }
        if (firstPerson) return WorldDirection.relative(cameraYaw, 1, 0);
        if (facing == Facing.MOVEMENT) return WorldDirection.NONE;
        var target = new WorldDirection((float) look.x, (float) look.z);
        return target.present() ? target : WorldDirection.relative(cameraYaw, 1, 0);
    }
}
