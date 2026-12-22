package io.github.sweetzonzi.arms_core.common.control.attr;

import com.jme3.bullet.collision.shapes.CylinderCollisionShape;

/**
 * 控制器碰撞体几何参数（临时权威取值）。
 * <p>
 * <b>形体是圆柱</b>：本地轴 +Y，半径 {@link #RADIUS}、全高 {@link #BODY_HEIGHT}，底面是平面——
 * 碰撞边距不显式写，取 Bullet / jme3 对凸体的默认 0.04 m，它把底缘倒成半径 0.04 m 的圆角，
 * 底面的平面部分半径因此是 {@code RADIUS − 0.04}。
 * 选它而不是胶囊，是因为底面为平面这一条同时决定了两件事——落到方块棱线上时脚底停在顶面高度
 * 而不下沉（胶囊的下半球会在棱线上滚进楔形，一路沉下去），以及顶住立面时接触法线保持水平
 * （胶囊压棱线时法线会翘起来，被着地判据当成可站立地面）。选它而不是长方体，是因为圆柱绕本地
 * +Y 旋转不变：朝向写入每物理步都在改刚体姿态，扫掠与探针若依赖朝向就得跟着转，而长方体在
 * 斜向接近台阶角时会卡住。
 * <p>
 * 人物的服务端出生点、客户端锚点与 {@link MechaControlAttr#forCharacter()} 共用这组尺寸。
 * <p>
 * 全部采用国际单位制，单位 m。
 *
 * @author Sweetzonzi
 */
public final class MechaBodyPreset {

    private MechaBodyPreset() {
        throw new UnsupportedOperationException("常量类，不可实例化");
    }

    /** 圆柱半径 (m) */
    public static final float RADIUS = 0.4f;

    /** 圆柱全高 (m)，即两个底面之间的距离 */
    public static final float BODY_HEIGHT = 2.4f;

    /** 碰撞体几何中心到底面的距离 (m)。圆柱底面是平面，因此它恰好是全高的一半 */
    public static final float HALF_TOTAL = BODY_HEIGHT / 2f;

    /**
     * 圆柱全高的下限 (m)。
     * <p>
     * 取一个正数而不是 0：零高度圆柱是退化形状，Bullet 会在原生断言里中止进程。
     */
    public static final float MIN_BODY_HEIGHT = 0.1f;

    /**
     * 创建控制器碰撞形状。
     * <p>
     * 轴向取 {@code PhysicsSpace.AXIS_Y}（值 1），即圆柱的轴与本地 +Y 对齐——这与刚体姿态
     * 写入所依赖的「上轴 = 本地 +Y」是同一个方向，两者的对应关系写在
     * {@code common/control/MechaCharacter.java#writeFacing}。碰撞边距不写，取引擎默认值。
     *
     * @return 新的圆柱形状实例（Bullet 形状不可跨物理空间共享，每次构造新实例）
     */
    public static CylinderCollisionShape newBodyShape() {
        return MechaControlAttr.DEFAULT.newBodyShape();
    }

    /**
     * 由脚底坐标推算碰撞体中心坐标。
     * <p>
     * 碰撞体中心是 Bullet 刚体的世界位置，也是 `DATA_POS` 的语义；脚底坐标则与玩家
     * 实体 {@code position()} 的语义一致。两者相差 {@link #HALF_TOTAL}。
     *
     * @param feetX 脚底 X (m)
     * @param feetY 脚底 Y (m)
     * @param feetZ 脚底 Z (m)
     * @return 碰撞体中心坐标，形如 {@code [feetX, feetY + HALF_TOTAL, feetZ]}
     */
    public static float[] controllerCenterFromFeet(float feetX, float feetY, float feetZ) {
        return new float[]{feetX, feetY + HALF_TOTAL, feetZ};
    }

    /** 由控制器碰撞体中心的 Y 求宿主实体位置字段的 Y（包围盒底面）。 */
    public static double feetYFromControllerCenter(double controllerCenterY) {
        return controllerCenterY - HALF_TOTAL;
    }

    /** 由宿主实体位置字段的 Y（包围盒底面）求控制器碰撞体中心的 Y。 */
    public static float controllerCenterYFromFeet(double feetY) {
        return (float) (feetY + HALF_TOTAL);
    }
}
