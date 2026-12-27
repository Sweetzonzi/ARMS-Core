package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.ManifoldPoint;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent;
import cn.solarmoon.spark_core.util.InlineEventConsumer;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import kotlin.jvm.JvmClassMappingKt;
import kotlin.reflect.KClass;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.StepFlag;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import io.github.sweetzonzi.arms_core.util.control.GearResponse;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 正式控制器的地面驱动标定测量：驱动／停车／保持、侧向制动、内置三档平地顶速与低速制动辅助。
 *
 * <p>本类跑真实 {@link PhysicsSpace}，由 {@code measurementTest} 运行，不进常规 {@code test}。
 *
 * @author Sweetzonzi
 */
@Tag("measurement")
class GroundDriveRefactorMeasurementTest {

    /** 与生产一致的物理步长：100 Hz。 */
    private static final float DT = 1f / 100f;

    /** 地形侧取 Bullet 默认 0.5，与 {@code MechaWalkingAttr#TERRAIN_FRICTION} 一致。 */
    private static final float GROUND_FRICTION = 0.5f;

    /** 角色侧 2.0：组合 {@code 0.5 × 2.0 = 1.0}，即 μ_pair_base = 1.0。 */
    private static final float BODY_FRICTION = 2.0f;

    /** 静置若干步，让接触点集合稳定下来再施力。 */
    private static final int SETTLE_STEPS = 20;

    /** 施力 1 s。 */
    private static final int DRIVE_STEPS = 100;

    /** 扫掠确定支撑，附着预算来自整机重量；控制器自身不能产生接触流形。 */
    @Test
    void measureDriveModelThroughController() {
        var space = new DispatchingSpace();
        try {
            var ground = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(50f, 0.5f, 50f)), 0f);
            ground.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
            ground.setCollisionGroup(CollisionGroups.TERRAIN);
            space.addCollisionObject(ground);
            var rig = new VirtualCharacterRig(MechaBodyPreset.newBodyShape(), space);
            rig.setPhysicsLocation(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
            rig.enter();
            for (int i = 0; i < 200; i++) {
                rig.setMoveIntent(i < 100 ? 1f : 0f, 0f);
                rig.prePhysicsTick(DT);
                space.update(DT, 0, 0);
                assertEquals(-space.getGravity(null).y * rig.root.getMass(), rig.getLastEffectiveLoad(), 0.01);
                if (i == 99) assertTrue(rig.getHSpeed() > 4f);
            }
            assertTrue(rig.getHSpeed() < 0.01f);
            assertTrue(!space.contains(rig));
            assertTrue(Float.isNaN(space.lastSupportFriction));
        } finally {
            space.destroy();
        }
    }

    @Test
    void measureSideBrakingThroughController() {
        float fullGripSide = sideBrakeTrial(0f, 3f, 0.5f);
        float lowGripSide = sideBrakeTrial(0f, 3f, 0.05f);
        float rotatedSide = sideBrakeTrial(90f, 3f, 0.5f);
        float oppositeSide = sideBrakeTrial(0f, -3f, 0.5f);
        assertTrue(Math.abs(fullGripSide) < 0.05f, "正常附着下转向 1 s 应消除旧方向侧速");
        assertTrue(lowGripSide > 1f, "低附着应保留明显侧滑，不能无视预算瞬间转向");
        assertEquals(fullGripSide, rotatedSide, 0.02f, "转动输入坐标系不应改变侧向制动");
        assertEquals(fullGripSide, -oppositeSide, 0.02f, "侧向制动应关于零速对称");
    }

    private static float sideBrakeTrial(float yawDegrees, float initialSideSpeed, float terrainFriction) {
        DispatchingSpace space = new DispatchingSpace();
        try {
            PhysicsRigidBody ground = new PhysicsRigidBody(
                    new BoxCollisionShape(new Vector3f(50f, 0.5f, 50f)), 0f);
            ground.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
            ground.setFriction(terrainFriction);
            ground.setCollisionGroup(CollisionGroups.TERRAIN);
            ground.setCollideWithGroups(CollisionGroups.TERRAIN | CollisionGroups.PAWN);
            space.addCollisionObject(ground);
            VirtualCharacterRig body = new VirtualCharacterRig(MechaBodyPreset.newBodyShape(), space) {
                @Override
                protected float getEffectiveFriction() {
                    // 软件附着预算通过现有配置钩子给入，与本夹具地面的组合值一致。
                    return BODY_FRICTION * terrainFriction;
                }
            };
            body.setPhysicsLocation(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
            body.setDriveInput(List.of(new LegDriveAttr(600f, 600f, 6f, 6f, 6f, 0f, 600f, 0f)),
                    new double[]{1.0, 0.0, 0.0});
            body.setBodyYaw(yawDegrees);
            body.enter();
            int flags = StepFlag.contactConceived | StepFlag.contactProcessed;
            for (int i = 0; i < SETTLE_STEPS; i++) {
                body.prePhysicsTick(DT);
                space.update(DT, 0, flags);
            }

            double yaw = Math.toRadians(yawDegrees);
            Vector3f alongAxis = new Vector3f((float) -Math.sin(yaw), 0f, (float) Math.cos(yaw));
            Vector3f sideAxis = new Vector3f(-alongAxis.z, 0f, alongAxis.x);
            body.root.setLinearVelocity(sideAxis.mult(initialSideSpeed));
            body.setMoveIntent(1f, 0f);
            float side = initialSideSpeed;
            for (int i = 0; i < DRIVE_STEPS; i++) {
                body.prePhysicsTick(DT);
                space.update(DT, 0, flags);
                side = body.getLinearVelocity(null).dot(sideAxis);
                assertTrue(side * Math.signum(initialSideSpeed) >= -0.002f,
                        "侧向制动不应穿过零后反向加速，实际 " + side);
            }
            float along = body.getLinearVelocity(null).dot(alongAxis);
            assertTrue(along > 0.1f, "收侧速的同时应沿新输入方向起步");
            assertTrue(Float.isNaN(space.lastSupportFriction));
            System.out.println("[侧向制动] yaw=" + yawDegrees + "°，组合 μ=" + 2f * terrainFriction
                    + "，初始侧速=" + initialSideSpeed + " m/s，1 s 后侧速=" + fmt(side)
                    + " m/s，沿向=" + fmt(along) + " m/s");
            return side;
        } finally {
            space.destroy();
        }
    }

    /** 内置三档参数的长平地标定：末秒位移速率、求解器速度与持续支撑一起核对。 */
    @Test
    void measureBuiltinGroundSpeeds() {
        // 与内置常规型的单腿默认值一致，固定标定条件以便复测。
        List<LegDriveAttr> legs = List.of(
                new LegDriveAttr(350f, 350f, 1.6f, 4.317f, 5.612f, 1f, 350f, 0f),
                new LegDriveAttr(350f, 350f, 1.6f, 4.317f, 5.612f, 1f, 350f, 0f));
        for (int gear = 0; gear < GearResponse.GEARS.size(); gear++) {
            DispatchingSpace space = new DispatchingSpace();
            try {
                PhysicsRigidBody ground = new PhysicsRigidBody(
                        new BoxCollisionShape(new Vector3f(250f, 0.5f, 250f)), 0f);
                ground.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
                ground.setFriction(GROUND_FRICTION);
                ground.setCollisionGroup(CollisionGroups.TERRAIN);
                ground.setCollideWithGroups(CollisionGroups.TERRAIN | CollisionGroups.PAWN);
                space.addCollisionObject(ground);
                VirtualCharacterRig body = new VirtualCharacterRig(MechaBodyPreset.newBodyShape(), space);
                body.setPhysicsLocation(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
                body.enter();
                int flags = StepFlag.contactConceived | StepFlag.contactProcessed;
                body.setDriveInput(legs, GearResponse.zeroWeights());
                for (int i = 0; i < SETTLE_STEPS; i++) {
                    body.prePhysicsTick(DT);
                    space.update(DT, 0, flags);
                }
                body.setMoveIntent(1f, 0f);
                double[] weights = GearResponse.zeroWeights();
                double alpha = GearResponse.alpha(DT, MechaWalkingAttr.RESPONSE_TAU);
                float lastSecondStart = Float.NaN;
                float previousSpeed = 0f;
                float acceleration = Float.NaN;
                for (int i = 0; i < 1200; i++) {
                    if (i == 1100) {
                        lastSecondStart = body.getPhysicsLocation(null).z;
                    }
                    weights = GearResponse.step(weights, alpha, gear);
                    body.setDriveInput(legs, weights);
                    body.prePhysicsTick(DT);
                    space.update(DT, 0, flags);
                        assertTrue(body.isOnGround(), "长平地标定的全部采样步必须着地");
                    float speed = horizontalSpeed(body);
                    acceleration = (speed - previousSpeed) / DT;
                    previousSpeed = speed;
                }
                float displacementSpeed = (body.getPhysicsLocation(null).z - lastSecondStart) / (100f * DT);
                double target = legs.getFirst().noLoadSpeed(GearResponse.GEARS.get(gear));
                assertEquals(target, previousSpeed, 0.02, "末步速率应接近力速曲线零点");
                assertEquals(target, displacementSpeed, 0.02, "末秒实际位移应匹配目标速率");
                assertEquals(0f, acceleration, 0.02f, "末段应已收敛，不能以加速中的读数作为顶速");
                System.out.println("[内置地面速度] 档位=" + GearResponse.GEARS.get(gear)
                        + "，目标=" + fmt((float) target) + " m/s，12 s 末步=" + fmt(previousSpeed)
                        + " m/s，末秒位移速率=" + fmt(displacementSpeed) + " m/s，末步加速度="
                        + fmt(acceleration) + " m/s²，始终着地");
            } finally {
                space.destroy();
            }
        }
    }

    /** 低速辅助在正式控制器上的停车距离、转向残留及材质差异。 */
    @Test
    void measureBrakeAssistThroughController() {
        BrakeTrial baseStop = brakeAssistTrial(0f, 0.5f, false);
        BrakeTrial assistedStop = brakeAssistTrial(1f, 0.5f, false);
        BrakeTrial baseTurn = brakeAssistTrial(0f, 0.5f, true);
        BrakeTrial assistedTurn = brakeAssistTrial(1f, 0.5f, true);
        BrakeTrial lowGripTurn = brakeAssistTrial(1f, 0.05f, true);
        assertTrue(assistedStop.distance() < baseStop.distance() * 0.8f,
                "从慢跑速度松键，辅助应明显缩短滑行距离");
        assertTrue(assistedTurn.speedAtPointTwo() < baseTurn.speedAtPointTwo() * 0.8f,
                "直角转向 0.2 s 的旧方向残速应明显降低");
        assertTrue(lowGripTurn.speedAtPointTwo() > assistedTurn.speedAtPointTwo(),
                "辅助仍应保留低附着地面的侧滑差异");
        assertEquals(0f, assistedStop.finalSpeed(), 0.01f, "辅助停车后应由保持门稳定站住");
        assertTrue(assistedTurn.alongAtPointTwo() > 0.1f, "收侧速时应沿新输入方向起步");
    }

    private record BrakeTrial(float speedAtPointTwo, float alongAtPointTwo,
                              float finalSpeed, float distance) {
    }

    private static BrakeTrial brakeAssistTrial(float assist, float terrainFriction, boolean turn) {
        DispatchingSpace space = new DispatchingSpace();
        try {
            PhysicsRigidBody ground = new PhysicsRigidBody(
                    new BoxCollisionShape(new Vector3f(50f, 0.5f, 50f)), 0f);
            ground.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
            ground.setFriction(terrainFriction);
            ground.setCollisionGroup(CollisionGroups.TERRAIN);
            ground.setCollideWithGroups(CollisionGroups.TERRAIN | CollisionGroups.PAWN);
            space.addCollisionObject(ground);
            VirtualCharacterRig body = new VirtualCharacterRig(MechaBodyPreset.newBodyShape(), space) {
                @Override
                protected float getEffectiveFriction() {
                    return BODY_FRICTION * terrainFriction;
                }
            };
            body.setPhysicsLocation(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
            body.setDriveInput(List.of(new LegDriveAttr(700f, 700f, 1.6f, 4f, 6f, assist, 700f, 0f)),
                    new double[]{0.0, 1.0, 0.0});
            body.enter();
            int flags = StepFlag.contactConceived | StepFlag.contactProcessed;
            for (int i = 0; i < SETTLE_STEPS; i++) {
                body.prePhysicsTick(DT);
                space.update(DT, 0, flags);
            }
            // 无输入沿世界 Z 停车；有输入沿世界 Z 推进并消除世界 X 的初始侧速。
            Vector3f brakeAxis = turn ? new Vector3f(1f, 0f, 0f) : new Vector3f(0f, 0f, 1f);
            Vector3f start = body.getPhysicsLocation(null);
            body.root.setLinearVelocity(brakeAxis.mult(4f));
            body.setMoveIntent(turn ? 1f : 0f, 0f);
            float speed = 4f;
            float checkpointSpeed = Float.NaN;
            float checkpointAlong = Float.NaN;
            for (int i = 0; i < DRIVE_STEPS; i++) {
                body.prePhysicsTick(DT);
                space.update(DT, 0, flags);
                Vector3f velocity = body.getLinearVelocity(null);
                speed = velocity.dot(brakeAxis);
                assertTrue(speed >= -0.002f, "辅助制动不应自行反向加速，实际 " + speed);
                if (i == 19) {
                    checkpointSpeed = speed;
                    checkpointAlong = turn ? velocity.z : 0f;
                }
            }
            float distance = body.getPhysicsLocation(null).subtract(start).dot(brakeAxis);
            assertTrue(Float.isNaN(space.lastSupportFriction));
            System.out.println("[制动辅助] assist=" + assist + "，组合 μ=" + BODY_FRICTION * terrainFriction
                    + "，转向=" + turn + "，初速=4 m/s，0.2 s 残速=" + fmt(checkpointSpeed)
                    + " m/s，沿向=" + fmt(checkpointAlong) + " m/s，1 s 残速=" + fmt(speed)
                    + " m/s，旧方向行程=" + fmt(distance) + " m");
            return new BrakeTrial(checkpointSpeed, checkpointAlong, speed, distance);
        } finally {
            space.destroy();
        }
    }

    private static float horizontalSpeed(PhysicsRigidBody body) {
        Vector3f velocity = body.getLinearVelocity(null);
        return (float) Math.sqrt(velocity.x * velocity.x + velocity.z * velocity.z);
    }

    private static String fmt(float value) {
        if (Float.isNaN(value)) {
            return "NaN";
        }
        return String.format(java.util.Locale.ROOT, "%.4f", value);
    }

    /**
     * 按 {@code PhysicsWorld} 的形态派发刚体接触事件的裸空间：裸 {@link PhysicsSpace} 只回调
     * {@code onContactProcessed}／{@code onContactConceived}，不会把事件送到刚体的事件表。
     */
    private static final class DispatchingSpace extends PhysicsSpace {

        /** 最近一次写进支撑点的组合摩擦，供读数用。 */
        float lastSupportFriction = Float.NaN;

        private DispatchingSpace() {
            super(new Vector3f(-50f, -50f, -50f), new Vector3f(50f, 50f, 50f));
        }

        @Override
        public void onContactProcessed(PhysicsCollisionObject pcoA, PhysicsCollisionObject pcoB,
                                       long manifoldPointId) {
            record(pcoA, pcoB, manifoldPointId);
            fire(pcoA, new PhysicsBodyEvent.Collide.Processed(pcoA, pcoB,
                    new ManifoldPoint(manifoldPointId, 0), new ManifoldPoint(manifoldPointId, 1)));
            fire(pcoB, new PhysicsBodyEvent.Collide.Processed(pcoB, pcoA,
                    new ManifoldPoint(manifoldPointId, 1), new ManifoldPoint(manifoldPointId, 0)));
        }

        @Override
        public boolean onContactConceived(long manifoldPointId, long manifoldId,
                                          PhysicsCollisionObject pcoA, PhysicsCollisionObject pcoB) {
            record(pcoA, pcoB, manifoldPointId);
            PhysicsBodyEvent.Collide.Pre first = new PhysicsBodyEvent.Collide.Pre(pcoA, pcoB,
                    new ManifoldPoint(manifoldPointId, 0), new ManifoldPoint(manifoldPointId, 1), false);
            PhysicsBodyEvent.Collide.Pre second = new PhysicsBodyEvent.Collide.Pre(pcoB, pcoA,
                    new ManifoldPoint(manifoldPointId, 1), new ManifoldPoint(manifoldPointId, 0), false);
            fire(pcoA, first);
            fire(pcoB, second);
            return !first.getCanceled() && !second.getCanceled();
        }

        /** 只记本体参与的支撑点（法线朝上）。 */
        private void record(PhysicsCollisionObject pcoA, PhysicsCollisionObject pcoB, long pointId) {
            if (!(pcoA instanceof MechaCharacter) && !(pcoB instanceof MechaCharacter)) {
                return;
            }
            Vector3f normal = new Vector3f();
            ManifoldPoints.getNormalWorldOnB(pointId, normal);
            if (Math.abs(normal.y) < 0.5f) {
                return;
            }
            lastSupportFriction = ManifoldPoints.getCombinedFriction(pointId);
        }

        @SuppressWarnings("unchecked")
        private static void fire(PhysicsCollisionObject target, PhysicsBodyEvent.Collide event) {
            Class<? extends PhysicsBodyEvent> eventClass = event instanceof PhysicsBodyEvent.Collide.Pre
                    ? PhysicsBodyEvent.Collide.Pre.class
                    : PhysicsBodyEvent.Collide.Processed.class;
            KClass<? extends PhysicsBodyEvent> key = JvmClassMappingKt.getKotlinClass(eventClass);
            List<InlineEventConsumer<? extends PhysicsBodyEvent>> consumers =
                    target.getEventHandlers().get(key);
            if (consumers == null) {
                return;
            }
            for (InlineEventConsumer<? extends PhysicsBodyEvent> consumer : consumers) {
                ((InlineEventConsumer<PhysicsBodyEvent.Collide>) consumer).invoke(event);
            }
        }
    }
}
