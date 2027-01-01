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

/** 加载期和物理线程各自使用独立实例，将核心起始骨的父链动画换算成根刚体相对绑定姿态的偏移。 */
public final class RootBonePose {
    private final Frame bind = new Frame();
    private final Frame animated = new Frame();
    private final Transform offset = new Transform();

    /**
     * 物理线程采样当前混合姿态。{@code root_roll} 是绕最外层骨骼枢轴的附加 Z 角，单位为度。
     * 它跟随片段权重混合，步态预采样只读取基础骨骼轨道。
     *
     * @param root 机体的运动参考根
     * @return 本子步的根偏移，模型或动画未就绪时为单位变换
     */
    public Transform sample(SubPart root) {
        var model = root.part.getModelController().getModel();
        var controller = root.part.getAnimController();
        if (model == null || !controller.isPlayingAnim()) return Transform.IDENTITY;
        var start = model.getOrigin().getBone(root.attr.startBone);
        float roll = (float) Math.toRadians(controller.getScalars().curve("root_roll"));
        return sample(start, model.getPose()::getPhysicsLocalTransform, root.attr.getScale(),
                root.getLocalMassCenterTransform(), roll);
    }

    /**
     * 步态加载时读取指定片段的基础轨道，独立于播放层和运行时曲线。
     *
     * @param root 机体的运动参考根
     * @param pose 按骨名读取片段的局部变换
     * @return 本次采样的根偏移，模型或父链缺失时为单位变换
     */
    public Transform sample(SubPart root, Function<String, KeyAnimData> pose) {
        var model = root.part.getModelController().getModel();
        if (model == null) return Transform.IDENTITY;
        var start = model.getOrigin().getBone(root.attr.startBone);
        return sample(start, pose, root.attr.getScale(), root.getLocalMassCenterTransform(), 0f);
    }

    /**
     * 加载期或物理线程从内向外合成绑定姿态和动画姿态，附加侧倾同时改变根的朝向和质心位置。
     *
     * @param start 根刚体的起始骨
     * @param pose 按骨名读取本步动画增量，缺失轨道返回 null
     * @param scale 模型到装配体的正缩放比例
     * @param center 根刚体绑定质心变换，位置单位为米
     * @param roll 最外层根骨的附加 Z 角，单位为弧度，预采样取零
     * @return 相对绑定姿态的偏移，父链缺失或结果非有限时返回单位变换
     */
    Transform sample(@Nullable OBone start, Function<String, KeyAnimData> pose, float scale, Transform center, float roll) {
        if (start == null || start.getParent() == null) return Transform.IDENTITY;
        bind.reset(center);
        animated.reset(center);
        // MM 从 start_bone 本身开始采样关节，根约束只取它上方的部分。
        for (var bone = start.getParent(); bone != null; bone = bone.getParent()) {
            bind.apply(bone, null, scale, 0f);
            animated.apply(bone, pose.apply(bone.getName()), scale, bone.getParent() == null ? roll : 0f);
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

        /**
         * 加载期或物理线程绕当前骨骼枢轴合成局部变换。
         *
         * @param bone 当前祖先骨
         * @param animation 动画增量，绑定姿态或缺片时为空
         * @param scale 模型正缩放比例
         * @param roll 绕局部 Z 轴的附加角，单位为弧度
         */
        void apply(OBone bone, @Nullable KeyAnimData animation, float scale, float roll) {
            var pivot = bone.getPivot();
            var rest = bone.getRotation();
            var angles = animation == null ? Vec3.ZERO : animation.getRotation();
            var move = animation == null ? Vec3.ZERO : animation.getPosition();
            local.rotationZYX((float) (rest.z + angles.z) + roll, (float) (rest.y + angles.y), (float) (rest.x + angles.x));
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
