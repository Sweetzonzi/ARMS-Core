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
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** AllBody 的中央动画目标，提供姿态动画及各 Part 共用的运动查询值。 */
public final class MechaBodyAnimation implements IAnimatable<ArmsCore> {
    private static final float TICKS_PER_SECOND = 20f;
    private static final float YAW_SPEED_SMOOTHING = 0.4f;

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
    private float lifeTime;
    private float previousYaw = Float.NaN;
    private float clientYawSpeed;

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

    /** 服务端物理线程采样控制器的运动与输入。 */
    public void updateServerInputs(MechaControl control, float dt) {
        var body = control.getBody();
        var velocity = new com.jme3.math.Vector3f();
        body.getHorizontalVelocity(velocity);
        var location = body.getPhysicsLocation(null);
        position = new Vec3(location.x, location.y, location.z);
        var input = control.getConditionSnapshot();
        float yaw = input.viewYaw();
        float yawRate = Float.isNaN(previousYaw) ? 0 : Mth.wrapDegrees(yaw - previousYaw) / dt;
        previousYaw = yaw;
        molangContext.setFacing(yaw, yawRate);
        molangContext.setHeadRotation(input.viewPitch(), 0);
        publishMotion(velocity.x, velocity.y, velocity.z, dt);
    }

    /** 客户端主线程发布同步运动量和用于 LOD 的呈现位置。 */
    public void updateClientInputs() {
        var data = animatable.getSyncedData();
        if (!animatable.lerpPresentationPosition(1f, presentationPosition)) {
            presentationPosition.set(data.get(ArmsCore.DATA_POS));
        }
        position = new Vec3(presentationPosition.x, presentationPosition.y, presentationPosition.z);

        float yaw = data.get(ArmsCore.DATA_YAW).getY();
        if (!Float.isNaN(previousYaw)) {
            float yawRate = Mth.wrapDegrees(yaw - previousYaw) * TICKS_PER_SECOND;
            clientYawSpeed += (yawRate - clientYawSpeed) * YAW_SPEED_SMOOTHING;
        }
        previousYaw = yaw;
        molangContext.setFacing(yaw, clientYawSpeed);
        var velocity = data.get(ArmsCore.DATA_VEL);
        publishMotion(velocity.x, velocity.y, velocity.z, 1f / TICKS_PER_SECOND);
    }

    private void publishMotion(float x, float y, float z, float dt) {
        lifeTime += dt;
        molangContext.setMotion((float) Math.hypot(x, z), y);
        molangContext.setPositionDelta(x / TICKS_PER_SECOND, y / TICKS_PER_SECOND, z / TICKS_PER_SECOND);
        molangContext.setLifeTime(lifeTime);
    }
}
