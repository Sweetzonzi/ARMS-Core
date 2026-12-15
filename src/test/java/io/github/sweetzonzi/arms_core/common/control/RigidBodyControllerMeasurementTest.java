package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 在真实物理空间测量单躯干的甲板相对运动、附着、步高与坡面通行。 */
@Tag("measurement")
class RigidBodyControllerMeasurementTest {

    /** 与游戏内一致的物理步长：tps = 100 */
    private static final float DT = 1f / 100f;

    /** 素体裸足的角色侧摩擦系数 */
    private static final float CHARACTER_FRICTION = MechaWalkingAttr.MU_NAKED;

    /** 组合摩擦 {@code μ_eff} = 角色侧 × 地形侧 */
    private static final float MU_EFF = CHARACTER_FRICTION * MechaWalkingAttr.TERRAIN_FRICTION;

    /** 平地解析起步加速度 (m/s²)：{@code μ_eff·g}，质量在锥截里约掉 */
    private static final float ANALYTIC_START_ACCEL = MU_EFF * MechaWalkingAttr.GRAVITY;

    /** 起步平均加速度的统计步数 */
    private static final int START_ACCEL_STEPS = 10;

    /** 稳态速率的统计时长（步）：末段 100 步内的最大值 */
    private static final int STEADY_WINDOW = 100;

    @Test
    void deckSupportsWalkingAndJumping() {
        PhysicsSpace space = newSpace();
        try {
            PhysicsRigidBody deck = addDeck(space, 0f);
            VirtualCharacterRig body = newController(space);
            for (int i = 0; i < 50; i++) {
                body.prePhysicsTick(DT);
                space.update(DT, 0, 0x0);
            }
            assertTrue(body.isOnGround());

            body.setMoveIntent(1f, 0f);
            for (int i = 0; i < 20; i++) {
                body.prePhysicsTick(DT);
                space.update(DT, 0, 0x0);
            }
            assertTrue(body.getHSpeed() > 0.5f, "deck friction must release under walking input");

            body.setJumpInput(true, false);
            body.prePhysicsTick(DT);
            assertTrue(body.getLinearVelocity(null).y > 1f);
            assertFalse(body.isOnGround());

            body.warp(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
            body.setJumpInput(false, true);
            deck.addToIgnoreList(body);
            body.prePhysicsTick(DT);
            assertFalse(body.isOnGround(), "ignored bodies must be excluded from sweep support");
        } finally {
            space.destroy();
        }
    }

    @Test
    void matchingDeckVelocityDoesNotBrakeOrClearVerticalMotion() {
        PhysicsSpace space = newSpace();
        try {
            PhysicsRigidBody deck = addDeck(space, 1000f);
            VirtualCharacterRig body = newController(space);
            Vector3f deckVelocity = new Vector3f(10f, 1f, 0f);
            deck.setLinearVelocity(deckVelocity);
            body.root.setLinearVelocity(deckVelocity);

            body.prePhysicsTick(DT);
            assertTrue(body.isOnGround());
            assertEquals(0f, body.getLastAppliedForce().length(), 1e-5f);
            assertEquals(1f, body.getLinearVelocity(null).y, 1e-5f);

            space.removeCollisionObject(deck);
            body.prePhysicsTick(DT);
            assertFalse(body.isOnGround());
        } finally {
            space.destroy();
        }
    }

    private static PhysicsRigidBody addDeck(PhysicsSpace space, float mass) {
        PhysicsRigidBody deck = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(8f, 0.5f, 8f)), mass);
        deck.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
        deck.setFriction(1f);
        deck.setCollisionGroup(CollisionGroups.PHYSICS_BODY);
        deck.setCollideWithGroups(CollisionGroups.PAWN);
        space.addCollisionObject(deck);
        return deck;
    }

    // ═══════════════════════════════════════════════
    // 场景搭建
    // ═══════════════════════════════════════════════

    private static PhysicsSpace newSpace() {
        return new PhysicsSpace(new Vector3f(-50f, -50f, -50f), new Vector3f(50f, 50f, 50f));
    }

    /**
     * 一块静态盒。地形侧摩擦必须显式设置：Bullet 的 {@code btCollisionObject} 默认摩擦是 0.5，
     * 而引擎的组合摩擦是双方之积，不写清楚就不知道角色侧该取多少。
     */
    private static PhysicsRigidBody staticBox(Vector3f halfExtents, Vector3f location, float friction) {
        PhysicsRigidBody body = new PhysicsRigidBody(new BoxCollisionShape(halfExtents), 0f);
        body.setPhysicsLocation(location);
        body.setFriction(friction);
        body.setRestitution(0f);
        body.setCollisionGroup(CollisionGroups.TERRAIN);
        body.setCollideWithGroups(CollisionGroups.TERRAIN | CollisionGroups.PAWN);
        return body;
    }

    /** 令探针底面与地面相切，空间内只有躯干和姿态锚点。 */
    private static VirtualCharacterRig newController(PhysicsSpace space) {
        VirtualCharacterRig body = new VirtualCharacterRig(MechaBodyPreset.newBodyShape(), space);
        body.setPhysicsLocation(new Vector3f(0f, MechaBodyPreset.HALF_TOTAL, 0f));
        body.enter();
        return body;
    }

    /** 平地场景 + 控制器。 */
    private static VirtualCharacterRig flatRig(PhysicsSpace space) {
        space.addCollisionObject(staticBox(new Vector3f(50f, 0.5f, 150f), new Vector3f(0f, -0.5f, 0f), 0.5f));
        return newController(space);
    }

    /** 脚底高度 (m)。 */
    private static float feetY(VirtualCharacterRig body) {
        return body.getPhysicsLocation(null).y - MechaBodyPreset.HALF_TOTAL;
    }

    /** 刚体局部 +Z 的水平投影方向（Minecraft 偏航，度）。 */
    private static float yawDegrees(VirtualCharacterRig body) {
        com.jme3.math.Matrix3f rotation = body.getPhysicsRotationMatrix(new com.jme3.math.Matrix3f());
        return (float) Math.toDegrees(Math.atan2(-rotation.get(0, 2), rotation.get(2, 2)));
    }

    /** 两个角度之间的最短差值（度），落在 (−180, 180]。 */
    private static float angleDelta(float from, float to) {
        float delta = (to - from) % 360f;
        if (delta > 180f) {
            delta -= 360f;
        } else if (delta <= -180f) {
            delta += 360f;
        }
        return delta;
    }

    // ═══════════════════════════════════════════════
    // ① 越障那一步的水平速率残留
    // ═══════════════════════════════════════════════

    /**
     * 0.5 m 半砖台阶：量「贴墙前一拍」与「越过后一拍」的水平速率比。
     * <p>
     * 判据的含义：落位只把胶囊前缘写到台阶立面上、不改速度通道，因此越障前后速率应当
     * 基本连续（差异只来自这一步的接触与摩擦）。若贴墙那一拍速率已经被吃掉，比值会明显小于 1，
     * 那就需要在落位时加一条「沿推进方向的车体速度不小于写入前值」的兜底。
     * <p>
     * 台阶几何与 {@code MechaCharacterStepTest} 同形：地面顶面 y = 0，台阶前沿 z = 2.0、顶面
     * y = 0.5。胶囊半径 0.4，因此贴墙时胶囊中心 z ≈ 1.6。
     */
    @Test
    void measureHorizontalSpeedAcrossAStepUp() {
        final float stepHeight = 0.5f;
        final float stepFrontZ = 2f;
        final int maxSteps = 600;

        PhysicsSpace space = newSpace();
        space.addCollisionObject(staticBox(new Vector3f(50f, 0.5f, 50f), new Vector3f(0f, -0.5f, 0f), 0.5f));
        space.addCollisionObject(staticBox(
                new Vector3f(2f, stepHeight / 2f, 2f),
                new Vector3f(0f, stepHeight / 2f, stepFrontZ + 2f), 0.5f));
        VirtualCharacterRig body = newController(space);

        float speedAtWall = Float.NaN;
        int wallStep = -1;
        float speedBeforeStep = Float.NaN;
        float speedAfterStep = Float.NaN;
        float maxFeetY = Float.NEGATIVE_INFINITY;
        int stepUpStep = -1;
        float minSpeedAtWall = Float.POSITIVE_INFINITY;

        for (int i = 0; i < maxSteps; i++) {
            body.setMoveIntent(1f, 0f);
            float speed = body.getHSpeed();
            float z = body.getPhysicsLocation(null).z;

            // 贴墙前一拍：胶囊前缘离台阶立面不足 2 cm（此时还没有越障，脚底仍在地面）
            if (Float.isNaN(speedAtWall) && z + MechaBodyPreset.RADIUS > stepFrontZ - 0.02f) {
                speedAtWall = speed;
                speedBeforeStep = speed;
                wallStep = i;
            }
            // 顶墙期间的最低速率：它回答「贴墙那一拍速度有没有被吃掉」
            if (z + MechaBodyPreset.RADIUS > stepFrontZ - 0.5f && stepUpStep < 0) {
                minSpeedAtWall = Math.min(minSpeedAtWall, speed);
            }

            body.prePhysicsTick(DT);
            space.update(DT, 0, 0x0);

            float feet = feetY(body);
            maxFeetY = Math.max(maxFeetY, feet);
            if (stepUpStep < 0 && feet > stepHeight * 0.6f) {
                // 越障发生在这一步：本步结束时的速率就是「越过后一拍」
                stepUpStep = i + 1;
                speedAfterStep = body.getHSpeed();
            }
        }

        float ratio = (Float.isNaN(speedBeforeStep) || speedBeforeStep < 1.0e-3f)
                ? Float.NaN : speedAfterStep / speedBeforeStep;
        System.out.printf("[测量①] 越障速率：贴墙前一拍 %.4f m/s（第 %d 步），越过后一拍 %.4f m/s（第 %d 步），"
                        + "比值 %.4f；顶墙期间最低 %.4f m/s；脚底最高 %.4f m，终止 z = %.4f%n",
                speedBeforeStep, wallStep, speedAfterStep, stepUpStep, ratio, minSpeedAtWall,
                maxFeetY, body.getPhysicsLocation(null).z);

        assertTrue(stepUpStep > 0,
                "前提：0.5 m 半砖应当触发越障（脚底升到台阶顶面），实际脚底最高 " + maxFeetY + " m");
        assertTrue(ratio > 0.5f,
                "前提：越障前后应当仍在移动（比值 > 0.5）；若接近 0 说明落位把速度吃掉了，"
                        + "实际比值 " + ratio);
    }

    // ═══════════════════════════════════════════════
    // ② 每步 yaw 写入下的步内朝向偏差与 ω_y
    // ═══════════════════════════════════════════════

    /**
     * 平地直线行走：每物理步写一次 yaw，量步内朝向偏差的峰峰值与 {@code ω_y}。
     * <p>
     * 采样点有三个，对应一步之内的三个时刻：
     * <ol>
     *   <li><b>写入之前</b> —— 上一步求解器转走之后、本步写入之前，相对目标的最大偏离</li>
     *   <li><b>写入之后</b> —— 朝向写入把偏差对到零（理论上恒为 0）</li>
     *   <li><b>步进之后</b> —— 求解器又转走的那一段，即「步内转动」</li>
     * </ol>
     * 峰峰值取 ① 相对目标的最大绝对值：它就是「朝向在目标附近以固定小幅摆动」的幅度，
     * 上界应当是 {@code ω_y·Δt}。同时记录最大倾角，确认摆动没有变成姿态上的歪。
     */
    @Test
    void measureYawJitterPerPhysicsStep() {
        final int steps = 400;
        final float targetYaw = 30f;

        PhysicsSpace space = newSpace();
        VirtualCharacterRig body = flatRig(space);

        float maxDeviationBeforeWrite = 0f;
        float maxDeviationAfterWrite = 0f;
        float maxDeviationAfterSolver = 0f;
        float maxAngularVelocityY = 0f;
        float maxAngularVelocity = 0f;
        float maxTilt = 0f;

        // 先跑一步把初始朝向对到目标上：否则第 0 步的「写入前」读到的是出生朝向 0°，会把
        // 一次性的初始对齐误记成摆动
        body.setBodyYaw(targetYaw);
        body.prePhysicsTick(DT);
        space.update(DT, 0, 0x0);

        for (int i = 0; i < steps; i++) {
            body.setBodyYaw(targetYaw);
            body.setMoveIntent(1f, 0f);

            // ① 本步写入之前：上一步求解器转走之后相对目标的偏离
            maxDeviationBeforeWrite = Math.max(maxDeviationBeforeWrite,
                    Math.abs(angleDelta(targetYaw, yawDegrees(body))));

            body.prePhysicsTick(DT);

            // ② 写入之后：朝向写入把偏差对到零
            maxDeviationAfterWrite = Math.max(maxDeviationAfterWrite,
                    Math.abs(angleDelta(targetYaw, yawDegrees(body))));

            Vector3f angularVelocity = body.getAngularVelocity(null);
            maxAngularVelocityY = Math.max(maxAngularVelocityY, Math.abs(angularVelocity.y));
            maxAngularVelocity = Math.max(maxAngularVelocity, angularVelocity.length());

            space.update(DT, 0, 0x0);

            // ③ 步进之后：求解器在这一步里转走的那一段
            maxDeviationAfterSolver = Math.max(maxDeviationAfterSolver,
                    Math.abs(angleDelta(targetYaw, yawDegrees(body))));

            com.jme3.math.Matrix3f rotation = body.getPhysicsRotationMatrix(new com.jme3.math.Matrix3f());
            float upY = Math.max(-1f, Math.min(1f, rotation.get(1, 1)));
            maxTilt = Math.max(maxTilt, (float) Math.toDegrees(Math.acos(upY)));
        }

        System.out.printf("[测量②] 每步 yaw 写入：%d 步内相对目标的步内偏差峰峰值 %.6f°"
                        + "（写入前 %.6f°，写入后 %.6f°，步进后 %.6f°）；峰值 |ω_y| %.6f rad/s，"
                        + "峰值 |ω| %.6f rad/s；最大倾角 %.5f°；末速率 %.4f m/s（ω_y·Δt 上界 %.6f°）%n",
                steps, maxDeviationBeforeWrite, maxDeviationBeforeWrite, maxDeviationAfterWrite,
                maxDeviationAfterSolver, maxAngularVelocityY, maxAngularVelocity, maxTilt,
                body.getHSpeed(), Math.toDegrees(maxAngularVelocityY * DT));

        assertTrue(maxTilt < 1f, "平地直线行走不应出现倾角，实际最大倾角 " + maxTilt + "°");
        assertTrue(maxDeviationAfterWrite < 0.5f,
                "朝向写入之后应当已经对到目标上（残差来自四元数舍入），实际最大 " + maxDeviationAfterWrite + "°");
    }

    // ═══════════════════════════════════════════════
    // ③ 起步头十步的平均加速度
    // ═══════════════════════════════════════════════

    /** 由前十步速度增量校验起步附着预算。 */
    @Test
    void measureStartAccelerationOverTheFirstTenSteps() {
        System.out.printf("[测量③] 起步加速度（μ_eff = %.2f，解析值 %.4f m/s²）：%n",
                MU_EFF, ANALYTIC_START_ACCEL);
        PhysicsSpace space = newSpace();
        try {
            VirtualCharacterRig body = flatRig(space);

            // 落稳：出生时脚底正好贴地，先让求解器建立接触
            for (int i = 0; i < 20; i++) {
                body.prePhysicsTick(DT);
                space.update(DT, 0, 0x0);
            }

            float speedAtTen = 0f;
            float minFeet = Float.POSITIVE_INFINITY;
            float maxLateralSpeed = 0f;
            for (int i = 1; i <= START_ACCEL_STEPS; i++) {
                body.setMoveIntent(1f, 0f);
                body.prePhysicsTick(DT);
                space.update(DT, 0, 0x0);

                Vector3f velocity = body.getLinearVelocity(null);
                speedAtTen = (float) Math.sqrt(velocity.x * velocity.x + velocity.z * velocity.z);
                maxLateralSpeed = Math.max(maxLateralSpeed, Math.abs(velocity.x));
                minFeet = Math.min(minFeet, feetY(body));
            }
            float averageAccel = speedAtTen / (START_ACCEL_STEPS * DT);
            assertEquals(ANALYTIC_START_ACCEL, averageAccel, 0.15f);
            assertEquals(0f, maxLateralSpeed, 0.001f);
            assertEquals(0f, minFeet, 0.001f);
        } finally {
            space.destroy();
        }
    }

    // ═══════════════════════════════════════════════
    // ④ 稳态速率对账
    // ═══════════════════════════════════════════════

    /** 步态目标由腿定义，控制力倍率只影响达到该速度所需的时间。 */
    @Test
    void measureSteadyStateSpeed() {
        for (float modifier : new float[]{1.0f, 0.3f}) {
            PhysicsSpace space = newSpace();
            try {
                var body = flatRig(space);
                body.setMoveSpeedModifier(modifier);
                body.setMoveIntent(1f, 0f);
                float speed = 0f;
                for (int i = 0; i < 1200; i++) {
                    body.prePhysicsTick(DT);
                    space.update(DT, 0, 0);
                    if (i >= 1200 - STEADY_WINDOW) speed = Math.max(speed, body.getHSpeed());
                }
                assertEquals(io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr.DEFAULT_LEG.jogSpeed(),
                        speed, 0.03f);
            } finally {
                space.destroy();
            }
        }
    }

    // ═══════════════════════════════════════════════
    // ⑤ 越障高度的契约：一次越障不超过步高
    // ═══════════════════════════════════════════════

    /**
     * 一次「正面撞墙」的读数：越障次数、单次最大抬升、脚底最高、终态脚底与终态中心 z。
     */
    private record WallRun(int teleports, float maxRise, float maxFeet, float finalFeet, float finalZ) {
    }

    /**
     * 从平地直线逼近一堵高 {@code height}、前沿在 {@code z = 2.0} 的完整方块墙。
     * <p>
     * 单步抬升超过 5 cm 即记为一次越障——100 Hz 下重力与求解器在一拍里给出的脚底变化比它小两个
     * 量级，因此这个阈值只认越障那一次位置写入。
     */
    private static WallRun driveIntoWall(float height, int maxSteps) {
        PhysicsSpace space = newSpace();
        space.addCollisionObject(staticBox(new Vector3f(50f, 0.5f, 50f), new Vector3f(0f, -0.5f, 0f), 0.5f));
        space.addCollisionObject(staticBox(
                new Vector3f(2f, height / 2f, 2f),
                new Vector3f(0f, height / 2f, 4f), 0.5f));
        VirtualCharacterRig body = newController(space);

        int teleports = 0;
        float maxRise = 0f;
        float maxFeet = Float.NEGATIVE_INFINITY;
        float previousFeet = feetY(body);
        for (int i = 0; i < maxSteps; i++) {
            body.setMoveIntent(1f, 0f);
            body.prePhysicsTick(DT);
            space.update(DT, 0, 0x0);

            float feet = feetY(body);
            if (feet - previousFeet > 0.05f) {
                teleports++;
                maxRise = Math.max(maxRise, feet - previousFeet);
            }
            previousFeet = feet;
            maxFeet = Math.max(maxFeet, feet);
        }
        return new WallRun(teleports, maxRise, maxFeet, feetY(body), body.getPhysicsLocation(null).z);
    }

    /**
     * 越障高度的契约：**一次越障的抬升量不超过步高**，因此「高于步高的完整方块」一次都不许触发。
     * <p>
     * 这条不变量由落脚面探针的读数保证：探针窗口内，抬高量的读数就是落脚面相对当前脚底的真实
     * 高度，高于步高的面在**第一次**判决就被拒，脚底没有机会先抬到半路、再由下一拍补齐。
     * 它同时也是这条契约的可执行形式——
     * 读数一旦退回「把余量当免费行程」的算法，这里立刻红。
     */
    @Test
    void stepUpRaisesFeetByAtMostOneStepHeight() {
        float stepHeight = MechaWalkingAttr.STEP_HEIGHT_BASE;
        WallRun reachable = driveIntoWall(stepHeight, 600);
        WallRun tooHigh = driveIntoWall(stepHeight + 0.05f, 600);

        System.out.printf("[测量⑤] 越障高度契约（步高 %.2f m）：%n"
                        + "         正好一步高：越障 %d 次，单次最大抬升 %.4f m，脚底最高 %.4f m%n"
                        + "         高出 0.05 m：越障 %d 次，脚底最高 %.4f m，终态脚底 %.4f m，"
                        + "止于中心 z = %.4f%n",
                stepHeight, reachable.teleports(), reachable.maxRise(), reachable.maxFeet(),
                tooHigh.teleports(), tooHigh.maxFeet(), tooHigh.finalFeet(), tooHigh.finalZ());

        assertEquals(1, reachable.teleports(),
                "正好一步高的台阶应当恰好一次越障，实际 " + reachable.teleports() + " 次");
        assertTrue(Math.abs(reachable.maxRise() - stepHeight) < 0.01f,
                "一次越障应当正好抬到台阶顶面（" + stepHeight + " m），实际抬升 " + reachable.maxRise() + " m");

        assertEquals(0, tooHigh.teleports(),
                "高于步高的完整方块不许触发越障——触发即意味着它被分两级吃，实际 "
                        + tooHigh.teleports() + " 次");
        assertTrue(tooHigh.maxFeet() < 0.01f,
                "被拒时脚底应当一直在地面上，实际最高 " + tooHigh.maxFeet() + " m");
        assertTrue(Math.abs(tooHigh.finalZ() - 1.6f) < 0.05f,
                "被拒时应当停在贴住立面的位置（中心 z = 1.6），实际 " + tooHigh.finalZ() + " m");
    }

    // ═══════════════════════════════════════════════
    // ⑥ 楼梯与坡：两条真实几何的判决
    // ═══════════════════════════════════════════════

    /** 一次直线行进的读数：越障次数（位置写入次数）、脚底最高、终态中心 z。 */
    private record LaneRun(int stepUps, float maxFeet, float finalZ) {
    }

    /** 从 z = 0 沿本体前向直线前进 {@code maxSteps} 步。 */
    private static LaneRun driveLane(VirtualCharacterRig body, PhysicsSpace space, int maxSteps) {
        int stepUps = 0;
        float maxFeet = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < maxSteps; i++) {
            body.setMoveIntent(1f, 0f);
            body.prePhysicsTick(DT);
            space.update(DT, 0, 0x0);
            if (body.isSteppedUpThisStep()) {
                stepUps++;
            }
            maxFeet = Math.max(maxFeet, feetY(body));
        }
        return new LaneRun(stepUps, maxFeet, body.getPhysicsLocation(null).z);
    }

    /**
     * 楼梯（方块地形里<b>最窄</b>的踏板：半格的顶面 0.5 m）必须能上，而<b>坡</b>必须一次都不触发越障。
     * <p>
     * 两条断言判的都是「判据有没有认出这是什么面」，而不是某个数值：
     * <ul>
     *   <li><b>楼梯。</b>踏板 0.5 m、级高 0.5 m。落位的推进量 {@code STEP_STAND_ON} 的上限正是由它
     *       定出来的（底面半径 0.4 m，写进踏板 0.1 m 之后底面恰好停在下一级之前），因此这条同时是
     *       那个上限的回归。</li>
     *   <li><b>坡。</b>前进扫掠的命中必须是立面（{@code STEP_FACE_MAX_UP}）。坡的法线竖直分量是
     *       {@code cosθ}，而落位下扫读到的是底面之下最高的那一点——站在坡上时它本来就比脚底高
     *       {@code 0.1 × tanθ}，判据会每一步都成立（实测 10° 的坡读 0.0112 m，正好越过
     *       {@code STEP_RISE_MIN}），于是位置写入把角色每秒推 10 m。这里量的是「坡上写了 0 次」。</li>
     * </ul>
     * 坡同时要能走：10° 的坡在 {@code μ_eff = 0.30} 的摩擦锥内（{@code tan 10° = 0.176}），因此
     * 断言里还要求它确实前进了——否则「不触发越障」可能只是因为角色卡在原地。
     */
    @Test
    void measureStepUpOnStairsAndRamps() {
        // 楼梯：每块 = 下半满砖 + 上半半砖靠外 → 踏面 0.5 m、级高 0.5 m
        PhysicsSpace stairsSpace = newSpace();
        stairsSpace.addCollisionObject(staticBox(new Vector3f(50f, 0.5f, 50f), new Vector3f(0f, -0.5f, 0f), 0.5f));
        for (int k = 0; k < 4; k++) {
            float bottom = 0.5f * k;
            float zFrom = 2f + k;
            stairsSpace.addCollisionObject(staticBox(new Vector3f(8f, 0.25f, 0.5f),
                    new Vector3f(0f, bottom + 0.25f, zFrom + 0.5f), 0.5f));
            stairsSpace.addCollisionObject(staticBox(new Vector3f(8f, 0.25f, 0.25f),
                    new Vector3f(0f, bottom + 0.75f, zFrom + 0.75f), 0.5f));
        }
        LaneRun stairs = driveLane(newController(stairsSpace), stairsSpace, 900);

        // 坡：绕 X 轴转过 10°，顶面过原点、朝 +Z 抬升，机体出生在原点正好站在坡面上
        PhysicsSpace rampSpace = newSpace();
        float radians = (float) Math.toRadians(10f);
        PhysicsRigidBody ramp = staticBox(new Vector3f(20f, 0.5f, 20f), new Vector3f(
                0f, -0.5f * (float) Math.cos(radians), 0.5f * (float) Math.sin(radians)), 0.5f);
        ramp.setPhysicsRotation(new Quaternion().fromAngleNormalAxis(-radians, Vector3f.UNIT_X));
        rampSpace.addCollisionObject(ramp);
        LaneRun slope = driveLane(newController(rampSpace), rampSpace, 400);

        System.out.printf("[测量⑥] 楼梯（踏面 0.5 m、级高 0.5 m）与坡 10°（μ_eff = %.2f）：%n"
                        + "         楼梯：越障 %d 次，脚底最高 %.4f m，终态中心 z = %.4f%n"
                        + "         坡 10°：越障 %d 次，脚底最高 %.4f m，终态中心 z = %.4f%n",
                MU_EFF, stairs.stepUps(), stairs.maxFeet(), stairs.finalZ(),
                slope.stepUps(), slope.maxFeet(), slope.finalZ());

        assertTrue(stairs.stepUps() >= 4,
                "楼梯应当一级一级上去（≥ 4 次越障），实际 " + stairs.stepUps() + " 次");
        assertEquals(0, slope.stepUps(),
                "坡不该由越障接手（坡由地面力律的摩擦锥爬），实际写了 " + slope.stepUps() + " 次");
        assertTrue(slope.finalZ() > 0.3f,
                "前提：10° 的坡在摩擦锥内（tan 10° = 0.18 < μ_eff），应当确实爬上去了，实际终态 z = "
                        + slope.finalZ() + " m");
    }
}
