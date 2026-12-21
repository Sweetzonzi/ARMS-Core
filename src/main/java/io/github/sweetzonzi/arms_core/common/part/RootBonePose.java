package io.github.sweetzonzi.arms_core.common.part;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.function.Function;

/** 物理线程专用。将核心起始骨的父链动画换算成根刚体相对绑定姿态的偏移。 */
public final class RootBonePose {
    private final Frame bind = new Frame();
    private final Frame animated = new Frame();
    private final Transform offset = new Transform();

    /** 返回值只供本子步读取。无活动动画时 Spark 可跳过混合，不能沿用上次的 pose。 */
    public Transform sample(SubPart root) {
        var model = root.part.getModelController().getModel();
        if (model == null || !root.part.getAnimController().isPlayingAnim()) return Transform.IDENTITY;
        return sample(root, model.getPose()::getPhysicsLocalTransform);
    }

    /** 直接读取指定片段的局部变换，独立于播放层状态。 */
    public Transform sample(SubPart root, Function<String, KeyAnimData> pose) {
        var model = root.part.getModelController().getModel();
        if (model == null) return Transform.IDENTITY;
        var start = model.getOrigin().getBone(root.attr.startBone);
        if (start == null || start.getParent() == null) return Transform.IDENTITY;
        return sample(start, pose, root.attr.getScale(),
                root.getLocalMassCenterTransform());
    }

    Transform sample(OBone start, Function<String, KeyAnimData> pose, float scale, Transform center) {
        bind.reset(center);
        animated.reset(center);
        // MM 从 start_bone 本身开始采样关节，根约束只取它上方的部分。
        for (var bone = start.getParent(); bone != null; bone = bone.getParent()) {
            bind.apply(bone, null, scale);
            animated.apply(bone, pose.apply(bone.getName()), scale);
        }
        // 用绑定时的质心坐标系表达本步质心。旋转绕骨骼枢轴，偏移量按变体倍率换算一次。
        var inverse = bind.rotation.normalize().conjugate();
        var position = animated.position.sub(bind.position).rotate(inverse);
        var rotation = animated.rotation.premul(inverse).normalize();
        if (!position.isFinite() || !rotation.isFinite()) return Transform.IDENTITY;
        offset.getTranslation().set(position.x, position.y, position.z);
        offset.getRotation().set(rotation.x, rotation.y, rotation.z, rotation.w);
        return offset;
    }

    private static final class Frame {
        final Vector3f position = new Vector3f();
        final Quaternionf rotation = new Quaternionf();
        final Quaternionf local = new Quaternionf();

        void reset(Transform center) {
            var p = center.getTranslation();
            var q = center.getRotation();
            position.set(p.x, p.y, p.z);
            rotation.set(q.getX(), q.getY(), q.getZ(), q.getW());
        }

        void apply(OBone bone, @Nullable KeyAnimData animation, float scale) {
            var pivot = bone.getPivot();
            var rest = bone.getRotation();
            var angles = animation == null ? Vec3.ZERO : animation.getRotation();
            var move = animation == null ? Vec3.ZERO : animation.getPosition();
            local.rotationZYX((float) (rest.z + angles.z), (float) (rest.y + angles.y), (float) (rest.x + angles.x));
            position.sub((float) pivot.x * scale, (float) pivot.y * scale, (float) pivot.z * scale);
            if (animation != null) {
                var stretch = animation.getScale();
                position.mul((float) stretch.x, (float) stretch.y, (float) stretch.z);
            }
            position.rotate(local).add((float) (pivot.x + move.x) * scale, (float) (pivot.y + move.y) * scale,
                    (float) (pivot.z + move.z) * scale);
            rotation.premul(local);
        }
    }
}
