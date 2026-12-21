package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaModelPreset;
import lombok.Getter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** AllBody 的中央动画目标。 */
public final class MechaBodyAnimation implements IAnimatable<ArmsCore> {
    @Getter
    private final ArmsCore animatable;
    @Getter
    private final ModelController modelController;
    @Getter
    private final AnimController animController;
    @Getter
    private final MechaMolangContext molangContext;
    @Getter
    private final Map<String, Object> variables = new ConcurrentHashMap<>();
    private volatile Vec3 position = Vec3.ZERO;
    private final Vector3f presentationPosition = new Vector3f();

    public MechaBodyAnimation(ArmsCore core) {
        animatable = core;
        modelController = new ModelController(this);
        animController = new AnimController(this);
        molangContext = new MechaMolangContext(this);
    }

    @Override public Level getAnimLevel() { return animatable.getLevel(); }
    @Override public ModelIndex getDefaultModelIndex() { return MechaModelPreset.FRAME_MODEL; }
    @Override public Vec3 getRenderPosition(Number partialTicks) { return position; }
    @Override public Matrix4f getWorldPositionMatrix(Number partialTicks) {
        return new Matrix4f().translation((float) position.x, (float) position.y, (float) position.z);
    }

    public void ensureModel() {
        var model = modelController.getModel();
        if ((model == null || model.getPose().getBonePoseList().isEmpty())
                && OModel.getORIGINS().containsKey(getDefaultModelIndex())) {
            modelController.setModel(getDefaultModelIndex());
        }
    }

    /** 中央模型只需要位置来判定 LOD。 */
    public void updateServerPosition(MechaControl control) {
        var location = control.getBody().getPhysicsLocation(null);
        position = new Vec3(location.x, location.y, location.z);
    }

    public void updateClientPosition() {
        if (!animatable.lerpPresentationPosition(1f, presentationPosition)) {
            presentationPosition.set(animatable.getSyncedData().get(ArmsCore.DATA_POS));
        }
        position = new Vec3(presentationPosition.x, presentationPosition.y, presentationPosition.z);
    }
}
