package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPreset;

/**
 * 行驶动作的权威时间线。支撑与起跳来自同一次求解，表现宽限只影响选片。
 * 稳态复用固定样本，只有一次性片段携带播放位置（秒）。
 */
public final class DriveMotion {
    public enum Phase { GROUND, TAKEOFF, AIR, RECOVERY }

    public record Sample(Phase phase, float elapsed) {
        public static final Sample GROUND = new Sample(Phase.GROUND, 0f);
        public static final Sample AIR = new Sample(Phase.AIR, 0f);

        public boolean airborne() {
            return phase == Phase.TAKEOFF || phase == Phase.AIR;
        }
    }

    private static final float AIR_CONFIRM_SECONDS = 0.12f;
    private static final float IMPACT_SPEED = 1.5f;

    private Sample current = Sample.GROUND;
    private float unsupportedSeconds;

    Sample sample() { return current; }

    void reset() {
        current = Sample.GROUND;
        unsupportedSeconds = 0f;
    }

    void advance(float dt, boolean driving, boolean grounded, float landingSpeed, boolean launched) {
        if (!driving) {
            reset();
            return;
        }
        if (launched) {
            unsupportedSeconds = dt;
            current = new Sample(Phase.TAKEOFF, 0f);
            return;
        }
        if (grounded) {
            // 回弹期间的轻触不能重启动画。主动跳跃和已确认的坠落允许低速着地。
            if (current.airborne() || (current.phase() == Phase.GROUND
                    && unsupportedSeconds > 0f && landingSpeed >= IMPACT_SPEED)) {
                current = new Sample(Phase.RECOVERY, 0f);
                unsupportedSeconds = 0f;
                return;
            }
            unsupportedSeconds = 0f;
        } else {
            unsupportedSeconds += dt;
            if (!current.airborne() && unsupportedSeconds + 1e-6f >= AIR_CONFIRM_SECONDS) {
                current = Sample.AIR;
            }
        }
        float elapsed = current.elapsed() + dt;
        current = switch (current.phase()) {
            case TAKEOFF -> elapsed >= MechaAnimPreset.DRIVE_JUMP_START_SECONDS
                    ? Sample.AIR : new Sample(Phase.TAKEOFF, elapsed);
            case RECOVERY -> elapsed >= MechaAnimPreset.DRIVE_JUMP_END_SECONDS
                    ? Sample.GROUND : new Sample(Phase.RECOVERY, elapsed);
            default -> current;
        };
    }
}
