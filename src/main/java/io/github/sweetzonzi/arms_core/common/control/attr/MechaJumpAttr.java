package io.github.sweetzonzi.arms_core.common.control.attr;

/**
 * 跳跃物理参数（硬编码，后续改为数据驱动）
 * <p>
 * 跳跃以「瞬时冲量 + 持续助推窗口」建模：按下当步按 {@link #I_BASE} 施放冲量并离地，
 * 保持按住期间在窗口内持续施加 {@link #F_BOOST}，窗口硬上限为 {@link #T_BOOST_MAX}。
 * <p>
 * 注：{@link #I_BASE} / {@link #V_EXTEND} 为素体裸身值。安装助力腿后，
 * 由 {@code MechaCharacter} 子类覆写 {@code computeJumpImpulse} / {@code getBoostForce}
 * 等定制点叠加各腿参数。
 *
 * @author Sweetzonzi
 */
public final class MechaJumpAttr {

    private MechaJumpAttr() {
        throw new UnsupportedOperationException("常量类，不可实例化");
    }

    // ==========================================
    // 瞬时冲量（冲量相）
    // ==========================================

    /**
     * 基础跳跃冲量 (N·s)，按下当步施放的动量输入。
     * <p>
     * 以普通腿的完整 regular 机体（67 kg，重力倍率 1.25）为基准，使最短按键在施放当步即松开时
     * 质心上升约 1.2 m。冲量按整机质量分配，基准质量、部件重力倍率或助推参数变化后需同步重调。
     */
    public static final float I_BASE = 365.0f;

    // ==========================================
    // 持续助推窗口
    // ==========================================

    /** 窗口内的持续向上助推力 (N) */
    public static final float F_BOOST = 500.0f;

    /**
     * 助推窗口硬时长上限 (s)，与质量无关。
     * <p>
     * 取物理步长的整数倍（服务端 1/100 s、客户端约 1/60 s），避免最后一帧被截在半个步长上
     * 导致双端微不一致。0.20 s 在两端分别表现为 20 步与约 12 步。
     */
    public static final float T_BOOST_MAX = 0.20f;

    // ==========================================
    // 冲量相起跳速度上限
    // ==========================================

    /** 冲量相的起跳速度上限 (m/s)，只钳制冲量相的起跳速度，不参与助推窗口内的速度钳制 */
    public static final float V_EXTEND = 10.0f;

    // ==========================================
    // 离地起跳宽限（土狼时间）
    // ==========================================

    /**
     * 离开支撑后仍允许起跳的宽限时长 (s)。
     * <p>
     * 当前取值偏长，便于测试；正式手感可直接调整该值。宽限只延长起跳资格，
     * 不改变地面支撑、姿态与助推窗口。
     */
    public static final float COYOTE_TIME = 0.30f;
}
