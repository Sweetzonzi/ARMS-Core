package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaJumpAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 最短跳跃的整机回归：完整 regular 的质量与重力倍率取自内置内容包，
 * 单刚体台架在相同的 100 Hz 步长下读取质心上升量。
 */
class MechaJumpHeightTest {
    private static final float DT = 1f / 100f;
    private static final String BUILTIN = "spark_modules/arms_core.builtin/arms_core/";

    private record AssemblyProfile(float mass, float gravityFactor) {}

    private static JsonObject builtinJson(String relative) throws IOException {
        var stream = MechaJumpHeightTest.class.getClassLoader().getResourceAsStream(BUILTIN + relative);
        assertNotNull(stream, "缺少内置资源 " + relative);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    /** 按内置素体引用逐件汇总质量，并确认所有成员共用同一个重力倍率。 */
    private static AssemblyProfile profile(String frame) throws IOException {
        var assembly = builtinJson("arms_frames/" + frame + ".json");
        float mass = 0f;
        float gravityFactor = Float.NaN;
        for (var entry : assembly.getAsJsonObject("parts").entrySet()) {
            var reference = entry.getValue().getAsJsonObject();
            String id = reference.get("part").getAsString();
            String variant = reference.has("variant") ? reference.get("variant").getAsString() : "default";
            var definition = builtinJson("parts/" + id.substring(id.indexOf(':') + 1) + ".json");
            float factor = definition.has("gravity_factor")
                    ? definition.get("gravity_factor").getAsFloat() : 1f;
            if (Float.isNaN(gravityFactor)) gravityFactor = factor;
            assertEquals(gravityFactor, factor, "同一整机各部件应使用相同重力倍率");
            var variants = definition.getAsJsonObject("variants");
            var attributes = variants.has("sub_parts") ? variants : variants.getAsJsonObject(variant);
            for (var subPart : attributes.getAsJsonObject("sub_parts").entrySet()) {
                mass += subPart.getValue().getAsJsonObject().get("mass").getAsFloat();
            }
        }
        return new AssemblyProfile(mass, gravityFactor);
    }

    /**
     * 只按住一个物理步后立即松开，是当前控制器可产生的最小助推窗口。
     * 每件刚体获得相同的竖直速度增量，均匀重力下质心轨迹与同等质量、同等重力的单刚体一致。
     */
    private static float shortestTapRise(AssemblyProfile profile) {
        PhysicsSpace space = new PhysicsSpace(new Vector3f(-50f, -50f, -50f), new Vector3f(50f, 50f, 50f));
        try {
            var ground = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(50f, 0.5f, 150f)), 0f);
            ground.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
            ground.setFriction(0.5f);
            ground.setCollisionGroup(CollisionGroups.TERRAIN);
            ground.setCollideWithGroups(CollisionGroups.TERRAIN | CollisionGroups.PAWN);
            space.addCollisionObject(ground);

            var rig = new VirtualCharacterRig(MechaBodyPreset.newBodyShape(), space);
            rig.setPhysicsLocation(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
            rig.root.setMass(profile.mass());
            rig.enter();
            rig.root.setGravity(new Vector3f(0f, -MechaWalkingAttr.GRAVITY * profile.gravityFactor(), 0f));
            for (int i = 0; i < 120; i++) {
                rig.prePhysicsTick(DT);
                space.update(DT, 0, 0x0);
            }
            assertTrue(rig.isOnGround(), "起跳前必须由真实接地支撑");

            float startY = rig.root.getPhysicsLocation(null).y;
            rig.setJumpInput(true, false);
            rig.prePhysicsTick(DT);
            space.update(DT, 0, 0x0);
            rig.setJumpInput(false, true);

            float apex = 0f;
            for (int i = 0; i < 300; i++) {
                rig.prePhysicsTick(DT);
                space.update(DT, 0, 0x0);
                apex = Math.max(apex, rig.root.getPhysicsLocation(null).y - startY);
            }
            return apex;
        } finally {
            space.destroy();
        }
    }

    @Test
    void builtinRegularFramesKeepTunedMassAndGravityFactor() throws IOException {
        var ordinary = profile("regular");
        assertEquals(67f, ordinary.mass(), 1e-4f);
        assertEquals(1.25f, ordinary.gravityFactor());
        var wheel = profile("regular_wheel");
        assertEquals(73f, wheel.mass(), 1e-4f);
        assertEquals(1.25f, wheel.gravityFactor());
    }

    @Test
    void shortestTapOfCompleteRegularRisesAboutOnePointTwoMeters() throws IOException {
        var ordinary = profile("regular");
        float rise = shortestTapRise(ordinary);
        System.out.printf(java.util.Locale.ROOT,
                "[跳跃标定] I_BASE=%.0f N·s，完整 regular %.0f kg，g_eff=%.4f m/s²，单物理步最短跳跃上升 %.4f m%n",
                MechaJumpAttr.I_BASE, ordinary.mass(),
                MechaWalkingAttr.GRAVITY * ordinary.gravityFactor(), rise);
        assertEquals(1.2f, rise, 0.03f, "完整 regular 的最短跳跃应接近 1.2 m");
    }
}
