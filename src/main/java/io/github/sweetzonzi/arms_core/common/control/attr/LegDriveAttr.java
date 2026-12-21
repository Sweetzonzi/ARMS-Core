package io.github.sweetzonzi.arms_core.common.control.attr;

import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;

/**
 * 每个驱动部件分别声明最大驱动力、超速反拖上限、松键制动力和三档空载速度。
 *
 * <p>三档共用同一个 {@code F_i} 与 {@code B_i}，只有零出力速度随档位变化。
 * 三档的零出力速度直接取自部件配置，逻辑步态只负责选档。
 *
 * <p>低速制动辅助 {@code brakeAssist} 在 0–1 之间：0 使用有限力制动，1 在低速区采用标准指数制动，
 * 中间值按比例混合。辅助范围由本 Part 的固定 {@code jogSpeed} 决定，不随当前档位变化。
 * 两种模式都辅助松键停车，步行还在有输入时收侧速。
 *
 * <p>校验在构造时一次完成：各力上限不得为负，三个速度必须为正且有限，辅助值必须有限。速度为 0 会让
 * {@code 1 − (v/V)²} 失去定义，因此“这个 Part 当前不驱动”不表示为 {@code V = 0}，
 * 而是由调用方把它从有效 Part 列表里去掉（失去支撑、Part 失效等硬条件）。
 *
 * @param maxForce    正向力上限 {@code F_i}（N），零速可用的最大推进力
 * @param dragLimit   反拖力上限 {@code B_i}（N），超速时负向贡献的绝对值上限
 * @param walkSpeed   慢走档零出力速度 {@code V_i,CREEP}（m/s）
 * @param jogSpeed    常速档零出力速度 {@code V_i,JOG}（m/s）
 * @param sprintSpeed 冲刺档零出力速度 {@code V_i,SPRINT}（m/s）
 * @param brakeAssist 低速制动辅助混合比例 [0,1]，0 表示关闭；五参数构造器默认关闭
 * @param brakeForce 松开纵向输入时的基础制动力上限（N），省略时取最大驱动力
 * @param liftPower WALK 上阶时额外可用的抬升机械功率（W），各档共用，轮履驱动取零
 * @author Sweetzonzi
 */
public record LegDriveAttr(float maxForce, float dragLimit,
                           float walkSpeed, float jogSpeed, float sprintSpeed, float brakeAssist,
                           float brakeForce, float liftPower) {

    public LegDriveAttr(float maxForce, float dragLimit, float walkSpeed, float jogSpeed,
                        float sprintSpeed, float brakeAssist, float brakeForce) {
        this(maxForce, dragLimit, walkSpeed, jogSpeed, sprintSpeed, brakeAssist, brakeForce, 0f);
    }

    public LegDriveAttr(float maxForce, float dragLimit, float walkSpeed, float jogSpeed,
                        float sprintSpeed, float brakeAssist) {
        this(maxForce, dragLimit, walkSpeed, jogSpeed, sprintSpeed, brakeAssist, maxForce);
    }

    public LegDriveAttr(float maxForce, float dragLimit,
                        float walkSpeed, float jogSpeed, float sprintSpeed) {
        this(maxForce, dragLimit, walkSpeed, jogSpeed, sprintSpeed, 0f);
    }

    public LegDriveAttr {
        requireNonNegative("maxForce", maxForce);
        requireNonNegative("dragLimit", dragLimit);
        requireNonNegative("brakeForce", brakeForce);
        requireNonNegative("liftPower", liftPower);
        requirePositiveSpeed("walkSpeed", walkSpeed);
        requirePositiveSpeed("jogSpeed", jogSpeed);
        requirePositiveSpeed("sprintSpeed", sprintSpeed);
        if (!Float.isFinite(brakeAssist) || brakeAssist < 0f || brakeAssist > 1f) {
            throw new IllegalArgumentException("brakeAssist 必须在 [0,1] 内且有限，实际为 " + brakeAssist);
        }
    }

    /**
     * 该档位的零出力速度 {@code V_i,g}。
     *
     * @param gait 驱动档位，只接受 {@link Gait#CREEP}、{@link Gait#JOG}、{@link Gait#SPRINT}
     * @return 零出力速度（m/s），恒为正
     * @throws IllegalArgumentException 传入的是非驱动档位
     */
    public double noLoadSpeed(Gait gait) {
        return switch (gait) {
            case CREEP -> walkSpeed;
            case JOG -> jogSpeed;
            case SPRINT -> sprintSpeed;
            default -> throw new IllegalArgumentException("不是驱动档位: " + gait);
        };
    }

    private static void requireNonNegative(String name, float value) {
        if (!Float.isFinite(value) || value < 0f) {
            throw new IllegalArgumentException(name + " 必须是有限的非负数，实际为 " + value);
        }
    }

    private static void requirePositiveSpeed(String name, float value) {
        if (!Float.isFinite(value) || value <= 0f) {
            throw new IllegalArgumentException(name + " 必须是有限的正数，实际为 " + value);
        }
    }
}
