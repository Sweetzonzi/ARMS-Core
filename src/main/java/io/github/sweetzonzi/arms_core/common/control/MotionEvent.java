package io.github.sweetzonzi.arms_core.common.control;

/**
 * 物理线程冻结的动作结果，主线程按发生顺序随位姿交付。
 *
 * @param kind 动作类型，重落地与普通落地共用着地动画
 * @param foot WALK 足端安装序号，从零起算。无足音的动作取 -1
 */
public record MotionEvent(Kind kind, int foot) {
    /** 序号占动作编码低三位。 */
    public enum Kind { JUMP, LAND, HIP_FIRE, AIM_FIRE, STEP, HEAVY_LAND }

    public static final MotionEvent JUMP = new MotionEvent(Kind.JUMP, -1);
    public static final MotionEvent LAND = new MotionEvent(Kind.LAND, -1);
    public static final MotionEvent HIP_FIRE = new MotionEvent(Kind.HIP_FIRE, -1);
    public static final MotionEvent AIM_FIRE = new MotionEvent(Kind.AIM_FIRE, -1);

    /**
     * 物理线程和收包线程校验动作与足端的配对。
     * @param kind 事件类型
     * @param foot 足端下标，无足音取 -1，加一后须能写入非负变长整数的高 28 位
     */
    public MotionEvent {
        if (foot < -1 || foot >= (Integer.MAX_VALUE >>> 3) || switch (kind) {
            case STEP, HEAVY_LAND -> foot < 0;
            case LAND -> false;
            default -> foot >= 0;
        }) throw new IllegalArgumentException("无效的动作足端 " + kind + " / " + foot);
    }

    /** @return 双端判定本次动作是否表示整机着地，包含无足音的着地 */
    public boolean isLanding() {
        return kind == Kind.LAND || kind == Kind.HEAVY_LAND;
    }
}
