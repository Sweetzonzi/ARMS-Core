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

/** 真实躯干在无足部地形碰撞时，中央探针仍应识别高度、前进方向与不可跨越的立面。 */
class MechaCharacterStepTest {

    /** 与游戏内一致的物理步长：tps = 100（Spark-Core `PhysicsLevel.baseStep = 5`） */
    private static final float DT = 1f / 100f;

    /** 步数：4 s，足够走完 2 m 的接近段再上台阶 */
    private static final int STEPS = 400;

    /**
     * 一块静态盒子。
     * <p>
     * 碰撞组必须显式设置：{@code PhysicsCollisionObject} 默认组与掩码都是
     * {@code COLLISION_GROUP_01}（即 {@link CollisionGroups#TERRAIN}），而 KCC 属于
     * {@link CollisionGroups#PAWN}，不加掩码的话两者不会发生碰撞。
     */
    private static PhysicsRigidBody staticBox(Vector3f halfExtents, Vector3f location) {
        PhysicsRigidBody body = new PhysicsRigidBody(new BoxCollisionShape(halfExtents), 0f);
        body.setPhysicsLocation(location);
        body.setCollisionGroup(CollisionGroups.TERRAIN);
        body.setCollideWithGroups(CollisionGroups.TERRAIN | CollisionGroups.PAWN);
        return body;
    }

    /**
     * 朝台阶走满 {@link #STEPS} 步，返回过程中的最高脚底高度与结束位姿。
     * <p>
     * 取「最高脚底」而不是「结束脚底」：越过台阶后角色会继续前进并可能走下台阶远端。
     *
     * @param obstacleHeight 台阶高度 (m)，顶面 y = obstacleHeight，前沿 z = 2.0
     */
    private static WalkResult walkIntoAStepOfHeight(float obstacleHeight) {
        PhysicsSpace space = new PhysicsSpace(
                new Vector3f(-50f, -50f, -50f), new Vector3f(50f, 50f, 50f));
        // 地面：顶面 y = 0
        space.addCollisionObject(staticBox(new Vector3f(50f, 0.5f, 50f), new Vector3f(0f, -0.5f, 0f)));
        // 台阶：底面贴地，顶面 y = obstacleHeight
        space.addCollisionObject(staticBox(
                new Vector3f(2f, obstacleHeight / 2f, 2f),
                new Vector3f(0f, obstacleHeight / 2f, 4f)));

        VirtualCharacterRig rig = new VirtualCharacterRig(MechaBodyPreset.newBodyShape(), space);
        rig.setPhysicsLocation(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
        rig.enter();

        float maxFeetY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < STEPS; i++) {
            // 体系前进步；初始朝向 yaw=0（面向南 +Z），因此世界方向就是朝台阶的 +Z
            rig.setMoveIntent(1f, 0f);
            rig.prePhysicsTick(DT);
            space.update(DT, 0, 0x0);
            maxFeetY = Math.max(maxFeetY, rig.getPhysicsLocation(null).y - MechaBodyPreset.HALF_TOTAL);
        }
        var result = new WalkResult(maxFeetY, rig.getPhysicsLocation(null));
        space.destroy();
        return result;
    }

    /** 一次行走的观测结果 */
    private record WalkResult(float maxFeetY, Vector3f finalPosition) {
    }

    /**
     * 步高确实交到了控制器手上，而不是只写在常量里。
     * <p>
     * 刚体路线的越障由 {@code MechaCharacter} 自己实现，
     * 因此判据落在 {@code MechaCharacter#tryStepUp} 读到的那个常量上。
     */
    @Test
    void stepHeightReachesTheController() {
        assertEquals(MechaWalkingAttr.STEP_HEIGHT_BASE, MechaCharacter.STEP_HEIGHT_BASE, 1.0e-6f);
    }

    /** 半砖（0.5 m）落在素体裸足步高的余量内，应能直接走上去。 */
    @Test
    void climbsAHalfSlabStep() {
        WalkResult result = walkIntoAStepOfHeight(0.5f);

        assertTrue(result.maxFeetY() > 0.4f,
                "半砖（0.5 m）应能走上去，实际脚底最高 y=" + result.maxFeetY()
                        + "（步高 = " + MechaWalkingAttr.STEP_HEIGHT_BASE + " m）");
        assertTrue(result.maxFeetY() < 0.6f,
                "半砖顶面只有 0.5 m，脚底不应被抬到更高处，实际脚底最高 y=" + result.maxFeetY());
        assertTrue(result.finalPosition().z > 2.5f,
                "应越过半砖前沿 z=2.0，实际 z=" + result.finalPosition().z);
    }

    /**
     * 1 格完整方块（1.0 m）超出素体裸足步高，应被挡在台阶前沿。
     * <p>
     * 想上 1 格需要跳跃，或等腿部子系统提供 {@code step_height_bonus}。
     */
    @Test
    void isBlockedByAFullBlockStep() {
        WalkResult result = walkIntoAStepOfHeight(1.0f);

        assertTrue(result.maxFeetY() < 0.3f,
                "1 格方块（1.0 m）超出步高，不应被抬上去，实际脚底最高 y=" + result.maxFeetY()
                        + "（步高 = " + MechaWalkingAttr.STEP_HEIGHT_BASE + " m）");
        assertTrue(result.finalPosition().z < 2.0f,
                "应被挡在台阶前沿 z=2.0 之外，实际 z=" + result.finalPosition().z);
    }

    /**
     * 行走方向跟随控制器朝向：朝向 yaw=90（面向西 −X）时，同样的前进意图应产生 −X 位移。
     * <p>
     * 这是「WASD 是当前朝向下的前后左右」在真实物理步里的判据。用平地以避免台阶干扰位移方向；
     * 意图只在起步前下发一次，因为 {@link MechaCharacter#setMoveIntent} 在写入时就把意图解成
     * 世界方向，朝向不变则结果不变（编排层每物理步重发一次，见
     * {@code MechaControl.forwardInputToKCC}）。
     */
    @Test
    void walkDirectionFollowsFacing() {
        PhysicsSpace space = new PhysicsSpace(
                new Vector3f(-50f, -50f, -50f), new Vector3f(50f, 50f, 50f));
        space.addCollisionObject(staticBox(new Vector3f(50f, 0.5f, 50f), new Vector3f(0f, -0.5f, 0f)));

        VirtualCharacterRig rig = new VirtualCharacterRig(MechaBodyPreset.newBodyShape(), space);
        rig.setPhysicsLocation(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
        rig.enter();

        rig.setViewYaw(90f);
        rig.setMoveIntent(1f, 0f);
        for (int i = 0; i < STEPS; i++) {
            rig.prePhysicsTick(DT);
            space.update(DT, 0, 0x0);
        }

        Vector3f pos = rig.getPhysicsLocation(null);
        space.destroy();
        assertTrue(pos.x < -1.5f,
                "面向西（yaw=90）前进应产生 −X 位移，实际 x=" + pos.x);
        assertTrue(Math.abs(pos.z) < 0.5f,
                "前进不应产生 Z 轴位移，实际 z=" + pos.z);
    }
}
