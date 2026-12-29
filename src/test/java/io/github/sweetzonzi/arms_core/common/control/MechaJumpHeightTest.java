package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 跳跃冲量与助推窗口的物理不变量测试：使用固定合成质量，不绑定内置内容包平衡参数。
 */
class MechaJumpHeightTest {
    private static final float DT = 1f / 100f;

    /**
     * 以固定质量和重力在真实物理空间中起跳，返回质心上升高度。
     *
     * @param holdSteps 按住跳跃键的物理步数（1 为最短单步轻点）
     */
    private static float measureJumpRise(float mass, float gravity, int holdSteps) {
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
            rig.root.setMass(mass);
            rig.enter();
            rig.root.setGravity(new Vector3f(0f, -gravity, 0f));
            for (int i = 0; i < 120; i++) {
                rig.prePhysicsTick(DT);
                space.update(DT, 0, 0x0);
            }
            assertTrue(rig.isOnGround(), "起跳前必须由真实接地支撑");

            float startY = rig.root.getPhysicsLocation(null).y;
            float apex = 0f;
            for (int i = 0; i < 300; i++) {
                if (i < holdSteps) {
                    rig.setJumpInput(true, false);
                } else if (i == holdSteps) {
                    rig.setJumpInput(false, true);
                } else {
                    rig.setJumpInput(false, false);
                }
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
    void shortestTapRiseMatchesImpulseEnergyLawAndScalesInverselyWithMassSquared() {
        float g = MechaWalkingAttr.GRAVITY;
        float lightMass = 60f;
        float heavyMass = 120f;

        float lightRise = measureJumpRise(lightMass, g, 1);
        float heavyRise = measureJumpRise(heavyMass, g, 1);

        // 理论高度 v0^2 / (2g)，v0 = 两腿冲量之和 / m；单步离散加重力允许小幅偏差
        float lightV0 = 2 * VirtualCharacterRig.LEG.verticalImpulse() / lightMass;
        float expectedLight = lightV0 * lightV0 / (2f * g);
        assertEquals(expectedLight, lightRise, expectedLight * 0.15f,
                "单步最短起跳应符合冲量动能公式");
        // 同冲量下质量翻倍，初速减半，最高点应缩至约 1/4
        assertEquals(lightRise / 4f, heavyRise, lightRise * 0.08f,
                "同一跳跃冲量作用在两倍质量上应产生约 1/4 的上升高度");
    }

    @Test
    void holdingJumpBoostsHigherThanASingleStepTap() {
        float g = MechaWalkingAttr.GRAVITY;
        float tap = measureJumpRise(70f, g, 1);
        float partial = measureJumpRise(70f, g, 10);
        float full = measureJumpRise(70f, g, 20);
        float held = measureJumpRise(70f, g, 30);

        assertTrue(tap < partial && partial < full, "窗口内按住越久，跳跃越高");
        assertEquals(full, held, .001f, "助推窗口耗尽后继续按住不能增加本次跳高");
        assertTrue(held > tap + 0.1f,
                "持续按住跳跃应由助推窗口提供明显更高的上升量，tap=" + tap + " held=" + held);
    }
}
