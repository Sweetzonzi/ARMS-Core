package io.github.sweetzonzi.arms_core.common.part;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

class RootBonePoseTest {
    private static final Vec3 UNIT = new Vec3(1, 1, 1);
    private final RootBonePose sampler = new RootBonePose();

    @Test
    void rotatedParentAndMassCenterCancelAtRestAndStartBoneBelongsToJoint() {
        var start = chain();
        var center = new Transform(new Vector3f(0.5f, 1, 0), new Quaternion().fromAngles(0.3f, 0.4f, -0.5f));
        var rest = sampler.sample(start, name -> {
            if (name.equals("segment")) fail("start_bone belongs to the joint");
            return null;
        }, 0.5f, center, 0f);
        assertEquals(0f, rest.getTranslation().length(), 1e-6f);
        assertEquals(1f, rest.getRotation().getW(), 1e-6f);
        var top = sampler.sample(start.getParent().getParent(), name -> fail("no parents"), 1f, center, 0f);
        assertEquals(0f, top.getTranslation().length(), 1e-6f);
        assertEquals(1f, top.getRotation().getW(), 1e-6f);
    }

    @Test
    void pivotRotationAndOuterTranslationUseBindAxesAndVariantScale() {
        var start = chain();
        var pose = Map.of("outer", new KeyAnimData(new Vec3(0, 1, 0), Vec3.ZERO, UNIT),
                "pivot", new KeyAnimData(Vec3.ZERO, new Vec3(Math.PI / 2, 0, 0), UNIT));
        var center = new Transform(new Vector3f(0, 1.5f, 0), Quaternion.IDENTITY);
        var result = sampler.sample(start, pose::get, 0.5f, center, 0f);
        // 外层绑定的 Z 轴 90° 将世界 +Y 平移换到局部 +X。质心比枢轴高 0.5 m。
        assertEquals(0f, result.getTranslation().distance(new Vector3f(0.5f, -0.5f, 0.5f)), 1e-6f);
        assertEquals(Math.sqrt(0.5), result.getRotation().getX(), 1e-6f);
        assertEquals(Math.sqrt(0.5), result.getRotation().getW(), 1e-6f);
    }

    /** 测试线程模拟物理步，确认侧倾绕外层枢轴旋转整机，基础步态采样不带运行时倾角。 */
    @Test
    void rollMovesTheWholeBodyAroundTheOutermostPivotOnlyOnce() {
        var start = chain();
        var center = new Transform(new Vector3f(0, 1, 0), Quaternion.IDENTITY);
        for (float roll : new float[]{-0.1f, 0.1f}) {
            var pose = sampler.sample(start, name -> null, 1f, center, roll);
            assertEquals(-Math.sin(roll), pose.getTranslation().x, 1e-6);
            assertEquals(Math.cos(roll) - 1, pose.getTranslation().y, 1e-6);
            assertEquals(Math.sin(roll / 2), pose.getRotation().getZ(), 1e-6);
        }
        var neutral = sampler.sample(start, name -> null, 1f, center, 0f);
        assertEquals(0f, neutral.getTranslation().length(), 1e-6f);
        assertEquals(1f, neutral.getRotation().getW(), 1e-6f);
    }

    private static OBone chain() {
        var bones = new LinkedHashMap<String, OBone>();
        bones.put("outer", new OBone("outer", null, Vec3.ZERO, new Vec3(0, 0, Math.PI / 2),
                new LinkedHashMap<>(), List.of(), null));
        bones.put("pivot", new OBone("pivot", "outer", new Vec3(0, 2, 0), Vec3.ZERO,
                new LinkedHashMap<>(), List.of(), null));
        bones.put("segment", new OBone("segment", "pivot", Vec3.ZERO, Vec3.ZERO,
                new LinkedHashMap<>(), List.of(), null));
        new OModel(16, 16, bones);
        return bones.get("segment");
    }
}
