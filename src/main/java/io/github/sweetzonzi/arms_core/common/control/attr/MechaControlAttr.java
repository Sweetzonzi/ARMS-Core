package io.github.sweetzonzi.arms_core.common.control.attr;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.CylinderCollisionShape;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;

/**
 * 控制器圆柱的半径与全高、刚体质量、最大步高和根关节的偏航伺服参数。单位为 m、kg、N·m 与 °/s。
 * 站高由装配支撑几何与姿态推导，不在这里保存静态偏移。
 */
public record MechaControlAttr(float radius, float height, float mass, float walkStepHeight,
                               float driveStepHeight, ArmsFrame.Locomotion locomotion) {
    public static final MechaControlAttr DEFAULT = forCharacter();

    /** 无素体配置时的角色默认参数。 */
    public static MechaControlAttr forCharacter() {
        return forCharacter(ArmsFrame.Locomotion.DEFAULT);
    }

    /** 以素体配置的行动参数构造角色控制器属性。 */
    public static MechaControlAttr forCharacter(ArmsFrame.Locomotion locomotion) {
        return new MechaControlAttr(MechaBodyPreset.RADIUS, MechaBodyPreset.BODY_HEIGHT,
                MechaWalkingAttr.MASS, locomotion.walk().stepHeight(), locomotion.drive().stepHeight(), locomotion);
    }

    public MechaControlAttr(float radius, float height, float mass, float stepHeight,
                            ArmsFrame.Locomotion locomotion) {
        this(radius, height, mass, stepHeight, stepHeight, locomotion);
    }

    public MechaControlAttr(float radius, float height, float mass, float stepHeight) {
        this(radius, height, mass, stepHeight, stepHeight, ArmsFrame.Locomotion.DEFAULT);
    }

    public MechaControlAttr {
        if (!Float.isFinite(radius) || radius <= 0f) throw new IllegalArgumentException("radius");
        if (!Float.isFinite(height) || height < MechaBodyPreset.MIN_BODY_HEIGHT) throw new IllegalArgumentException("height");
        if (!Float.isFinite(mass) || mass <= 0f) throw new IllegalArgumentException("mass");
        if (!Float.isFinite(walkStepHeight) || walkStepHeight < 0f) throw new IllegalArgumentException("walkStepHeight");
        if (!Float.isFinite(driveStepHeight) || driveStepHeight < 0f) throw new IllegalArgumentException("driveStepHeight");
        java.util.Objects.requireNonNull(locomotion, "locomotion");
    }

    /** 保留旧调用方的步高读取语义，对应 WALK 模式。 */
    public float stepHeight() { return walkStepHeight; }

    public float stepHeight(boolean driving) { return driving ? driveStepHeight : walkStepHeight; }

    public CylinderCollisionShape newBodyShape() {
        return new CylinderCollisionShape(radius, height, PhysicsSpace.AXIS_Y);
    }
}
