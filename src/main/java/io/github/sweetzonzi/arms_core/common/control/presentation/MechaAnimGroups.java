package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.anim.AnimGroups;

/**
 * 本项目私有的动画层号语义别名。
 * <p>
 * 四台姿态状态机共用一层，取 Spark-Core 的 {@link AnimGroups#LOCOMOTION}。常驻并行动画不在这里：
 * 它们的层号由 {@link AnimGroups#persistent(int)} 直接给出（槽位 N 对应层号 −8+N），本类不另包一层。
 * <p>
 * 武器机构和单次开火使用 Spark 语义层之间的空位，分别位于步态和持枪层之上。
 *
 * @author Sweetzonzi
 */
public final class MechaAnimGroups {

    /** 四台姿态状态机的写入层 —— Spark-Core 的 LOCOMOTION(2)。 */
    public static final int LOCOMOTION = AnimGroups.LOCOMOTION;

    /** 持枪覆盖步态中的摆臂，闪避仍可接管全身。 */
    public static final int HOLD_GUN = AnimGroups.POSTURE;
    /** 机构优先于步态，单发后坐在持枪和机构上叠加，整机闪避优先级最高。 */
    public static final int WEAPON = AnimGroups.LOCOMOTION + 1;
    public static final int FIRE = AnimGroups.POSTURE + 1;

    /** 整机闪避覆盖姿态和移动，程序性观察在它上方叠加。 */
    public static final int DODGE = AnimGroups.ACTION;

    private MechaAnimGroups() {
    }
}
