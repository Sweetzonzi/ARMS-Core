package io.github.sweetzonzi.arms_core.common.control.attr;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.CylinderCollisionShape;

/** 控制器圆柱的半径与全高、刚体质量、最大步高、根刚体相对控制器中心的竖直偏移。单位为 m 和 kg。 */
public record MechaControlAttr(float radius, float height, float mass, float stepHeight, float coreHeightOffset) {
    public static final MechaControlAttr DEFAULT = forCharacter(0f);

    public static MechaControlAttr forCharacter(float coreHeightOffset) {
        return new MechaControlAttr(MechaBodyPreset.RADIUS, MechaBodyPreset.BODY_HEIGHT,
                MechaWalkingAttr.MASS, MechaWalkingAttr.STEP_HEIGHT_BASE, coreHeightOffset);
    }

    public MechaControlAttr {
        if (!Float.isFinite(radius) || radius <= 0f) throw new IllegalArgumentException("radius");
        if (!Float.isFinite(height) || height < MechaBodyPreset.MIN_BODY_HEIGHT) throw new IllegalArgumentException("height");
        if (!Float.isFinite(mass) || mass <= 0f) throw new IllegalArgumentException("mass");
        if (!Float.isFinite(stepHeight) || stepHeight < 0f) throw new IllegalArgumentException("stepHeight");
        if (!Float.isFinite(coreHeightOffset)) throw new IllegalArgumentException("coreHeightOffset");
    }

    public CylinderCollisionShape newBodyShape() {
        return new CylinderCollisionShape(radius, height, PhysicsSpace.AXIS_Y);
    }
}
