package io.github.sweetzonzi.arms_core.common.control.attr;

import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;

/**
 * 每个地面驱动部件分别声明最大驱动力、超速反拖上限、松键制动力和可用档位的空载速度。
 *
 * <p>各档共用同一个 {@code F_i} 与 {@code B_i}，只有零出力速度随档位变化。
 * 部件至少提供一档。已声明的速度必须为正且有限，未声明的槽位用零占位，不能代入力速曲线。
 *
 * <p>低速制动辅助 {@code brakeAssist} 在 0–1 之间：0 使用有限力制动，1 在低速区采用标准指数制动，
 * 中间值按比例混合。辅助范围由本件的 {@link #brakeReferenceSpeed()} 决定，不随当前档位变化。
 * 两种模式都辅助松键停车，步行还在有输入时收侧速。
 *
 * @param maxForce    正向力上限 {@code F_i}（N），零速可用的最大推进力
 * @param dragLimit   反拖力上限 {@code B_i}（N），超速时负向贡献的绝对值上限
 * @param walkSpeed   慢走档零出力速度 {@code V_i,CREEP}（m/s）
 * @param jogSpeed    常速档零出力速度 {@code V_i,JOG}（m/s）
 * @param sprintSpeed 冲刺档零出力速度 {@code V_i,SPRINT}（m/s）
 * @param brakeAssist 低速制动辅助混合比例 [0,1]，0 表示关闭
 * @param brakeForce 松开纵向输入时的基础制动力上限（N），省略时取最大驱动力
 * @param liftPower WALK 上阶时额外可用的抬升机械功率（W），各档共用，轮履驱动取零
 * @param gaitMask 本件在当前运动模式下声明的档位，按 {@link Gait#bit()} 组合
 * @author Sweetzonzi
 */
public record LegDriveAttr(float maxForce, float dragLimit,
                           float walkSpeed, float jogSpeed, float sprintSpeed, float brakeAssist,
                           float brakeForce, float liftPower, int gaitMask) {

    /** 三档齐备的驱动部件。 */
    public LegDriveAttr(float maxForce, float dragLimit, float walkSpeed, float jogSpeed, float sprintSpeed,
                        float brakeAssist, float brakeForce, float liftPower) {
        this(maxForce, dragLimit, walkSpeed, jogSpeed, sprintSpeed, brakeAssist, brakeForce, liftPower, Gait.ALL_GEARS);
    }

    public LegDriveAttr {
        requireNonNegative("maxForce", maxForce);
        requireNonNegative("dragLimit", dragLimit);
        requireNonNegative("brakeForce", brakeForce);
        requireNonNegative("liftPower", liftPower);
        if (gaitMask == 0 || (gaitMask & ~Gait.ALL_GEARS) != 0) {
            throw new IllegalArgumentException("地面驱动需要至少一个有效档位，实际为 " + gaitMask);
        }
        requireSpeed(Gait.CREEP, walkSpeed, gaitMask);
        requireSpeed(Gait.JOG, jogSpeed, gaitMask);
        requireSpeed(Gait.SPRINT, sprintSpeed, gaitMask);
        if (!Float.isFinite(brakeAssist) || brakeAssist < 0f || brakeAssist > 1f) {
            throw new IllegalArgumentException("brakeAssist 必须在 [0,1] 内且有限，实际为 " + brakeAssist);
        }
    }

    /**
     * 该档位的零出力速度 {@code V_i,g}。
     *
     * @param gait 驱动档位，只接受 {@link Gait#CREEP}、{@link Gait#JOG}、{@link Gait#SPRINT}
     * @return 零出力速度（m/s），恒为正
     * @throws IllegalArgumentException 本件未声明该档位或传入非驱动步态
     */
    public double noLoadSpeed(Gait gait) {
        if ((gaitMask & gait.bit()) == 0) throw new IllegalArgumentException("本件没有驱动档位 " + gait);
        return switch (gait) {
            case CREEP -> walkSpeed;
            case JOG -> jogSpeed;
            case SPRINT -> sprintSpeed;
            default -> throw new IllegalArgumentException("不是驱动档位: " + gait);
        };
    }

    /** 制动辅助以常速、慢走、冲刺的优先顺序选取本件的参考速度（m/s）。 */
    public double brakeReferenceSpeed() {
        Gait gear = Gait.defaultGear(gaitMask);
        return noLoadSpeed(gear == Gait.IDLE ? Gait.SPRINT : gear);
    }

    private static void requireNonNegative(String name, float value) {
        if (!Float.isFinite(value) || value < 0f) {
            throw new IllegalArgumentException(name + " 必须是有限的非负数，实际为 " + value);
        }
    }

    private static void requireSpeed(Gait gait, float speed, int mask) {
        if ((mask & gait.bit()) == 0) {
            if (Float.compare(speed, 0f) != 0) throw new IllegalArgumentException("未声明的档位不能有速度 " + gait);
        } else if (!Float.isFinite(speed) || speed <= 0f) {
            throw new IllegalArgumentException(gait + " 必须是有限的正数，实际为 " + speed);
        }
    }
}
