package io.github.sweetzonzi.arms_core.common.control.attr;

/**
 * 整机共用的跳跃时限和起跳速度上限。冲量和助推力由承重腿的 {@link LocomotionAttr.PushOff} 提供。
 *
 * @author Sweetzonzi
 */
public final class MechaJumpAttr {

    private MechaJumpAttr() {
        throw new UnsupportedOperationException("常量类，不可实例化");
    }

    // ==========================================
    // 持续助推窗口
    // ==========================================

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
