package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.molang.MolangContextRegistry;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.IN_WATER_POSTURE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.IS_CROUCHING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MechaMolangContext} 的查询面单测：发布值能否被 {@code q.*} 读回、未发布时是否读 0、
 * 内容包原式在除零点上是否仍有限、逻辑状态两项是否跟着变量容器走。
 * <p>
 * 求值走生产同一条路（{@code MolangContextRegistry#compile}）：它按上下文类建引擎、
 * 用无参构造造原型来扫 {@code @QueryBinding}，因此本用例同时守住「类与无参构造必须是 public」
 * 这条硬要求。
 * <p>
 * 全量内容包的有限性判据在 {@link MechaPackMolangTest}。
 *
 * @author Sweetzonzi
 */
class MechaMolangContextTest {

    /** 内容包里 jump 动画左臂旋转分量的原文（{@code bmpt_main.animation.json}，vertical_speed → 本上下文） */
    private static final String JUMP_LIMB_EXPRESSION =
            "-30+(q.vertical_speed/math.abs(q.vertical_speed)*(1-math.exp(-0.1*math.abs(q.vertical_speed)))*30)";

    @Test
    void modeAndGaitQueriesReadCommittedStateAndAvailableModesSeparately() {
        var context = new MechaMolangContext();
        assertEquals(0, eval(context, "q.is_locomotion_mode('walk')"));
        var vars = new StateVariableContainer();
        context.attachVariables(vars);
        vars.set(MechaStateVariableKeys.LOCOMOTION_MODES, 3);
        assertEquals(1, eval(context, "q.has_locomotion_mode('drive')"));
        assertEquals(0, eval(context, "q.is_locomotion_mode('drive')"));
        vars.set(MechaStateVariableKeys.LOCOMOTION_MODE, LocomotionMode.DRIVE);
        vars.set(MechaStateVariableKeys.GAIT, Gait.SPRINT);
        assertEquals(1, eval(context, "q.is_locomotion_mode('drive') && q.is_gait('sprint')"));
        assertEquals(1, eval(context, "q.is_posture('stand') && q.is_vertical('ground')"));
        assertEquals(0, eval(context, "q.is_gait('run')"));
        assertEquals(0, eval(context, "q.has_locomotion_mode('unknown')"));
        vars.set(MechaStateVariableKeys.LOCOMOTION_MODES, 0);
        assertEquals(0, eval(context, "q.has_locomotion_mode('drive')"));
    }

    @Test
    void jumpDriveCanOrientNozzlesBeforeLeavingTheGround() {
        var context = new MechaMolangContext();
        var vars = new StateVariableContainer();
        context.attachVariables(vars);
        vars.set(MechaStateVariableKeys.JUMP_DRIVE, true);
        assertEquals(1, eval(context, "q.is_jump_drive() && q.is_vertical('ground')"));
        vars.set(MechaStateVariableKeys.JUMP_DRIVE, false);
        assertEquals(0, eval(context, "q.is_jump_drive()"));
    }

    /** 本上下文提供的全部无参查询 */
    private static final List<String> ALL_QUERIES = List.of(
            "q.ground_speed", "q.vertical_speed", "q.body_y_rotation", "q.yaw_speed",
            "q.local_speed_x", "q.local_speed_y", "q.local_speed_z", "q.local_move_yaw",
            "q.head_x_rotation", "q.head_y_rotation",
            "arms.look_yaw", "arms.look_pitch", "arms.drive_lean", "ysm.head_yaw", "ysm.head_pitch",
            "q.life_time", "q.is_in_water", "q.is_sneaking", "q.is_jump_drive");

    private static double eval(MechaMolangContext context, String expression) {
        return MolangContextRegistry.compile(expression, context).evaluate(context);
    }

    // ==========================================
    // 第一组：速率与局部移动方向
    // ==========================================

    @Test
    void motionQueriesAreSmoothedOncePerSampleBeforeEvaluatingAnimations() {
        var context = new MechaMolangContext();
        var inputs = new MechaMotionInputs(context);
        var rightTurn = new MechaMotionInputs.Sample(0, 0, 10, 0, -0.5f);
        inputs.updateClientInputs(rightTurn);
        double firstYaw = eval(context, "q.yaw_speed");
        double firstSpeed = eval(context, "q.ground_speed");
        assertTrue(firstYaw > 0 && firstYaw < Math.toDegrees(0.5));
        assertTrue(firstSpeed > 0 && firstSpeed < 10);
        assertEquals(firstYaw, eval(context, "query.yaw_speed"));
        assertEquals(firstSpeed, eval(context, "query.ground_speed"));

        for (int tick = 1; tick < 6; tick++) inputs.updateClientInputs(rightTurn);
        var part = new MechaMolangContext();
        part.copyCoreValuesFrom(context);
        double yaw = eval(part, "q.yaw_speed");
        double speed = eval(part, "q.ground_speed");
        assertEquals(Math.toDegrees(0.5) * (1 - 5 * Math.exp(-4)), yaw, 1e-5);
        assertEquals(10 * (1 - Math.exp(-6)), speed, 1e-5);
        // 缓弯未触及角速度上限，压弯量跟随平滑后的速率与转速。
        assertEquals(eval(part, "math.clamp(math.atan(q.ground_speed * q.yaw_speed * math.pi / 180 / (2 * 9.80665)), -45, 45)"),
                eval(part, "arms.drive_lean"), 1e-5);

        var stopped = new MechaMotionInputs.Sample(0, 0, 0, 0, 0);
        inputs.updateClientInputs(stopped);
        assertTrue(context.queryYawSpeed() > 0 && context.queryYawSpeed() < yaw);
        assertTrue(context.queryGroundSpeed() > 0 && context.queryGroundSpeed() < speed);
        for (int tick = 0; tick < 24; tick++) inputs.updateClientInputs(stopped);
        assertEquals(0, eval(context, "q.yaw_speed"));
        assertEquals(0, eval(context, "q.ground_speed"));
    }

    @Test
    void driveLeanTakesAtLeastTwelveTicksToReverseAtSprintSpeed() {
        var context = new MechaMolangContext();
        var part = new MechaMolangContext();
        var inputs = new MechaMotionInputs(context);
        float rate = 2 * 9.80665f / 20;
        var right = new MechaMotionInputs.Sample(0, 0, 20, 0, -rate);
        var left = new MechaMotionInputs.Sample(0, 0, 20, 0, rate);
        for (int tick = 0; tick < 24; tick++) inputs.updateClientInputs(right);
        double previous = eval(context, "arms.drive_lean");
        assertEquals(45, previous, 0.001);
        for (int tick = 1; tick <= 12; tick++) {
            inputs.updateClientInputs(left);
            double lean = eval(context, "arms.drive_lean");
            assertTrue(lean < previous && previous - lean <= 7.50001);
            part.copyCoreValuesFrom(context);
            assertEquals(lean, eval(part, "arms.drive_lean"));
            assertEquals(lean, eval(context, "arms.drive_lean"));
            if (tick == 4) {
                assertTrue(context.queryYawSpeed() < 0 && lean > 0, "转速已反向，压弯动作仍在回正");
            }
            if (tick == 6) assertEquals(0, lean, 0.001);
            previous = lean;
        }
        // 0.6 秒时转速滤波经过 8 个时间常数，反向 2g 的目标角还在收敛。
        assertEquals(Math.toDegrees(Math.atan(-1 + 2 * (1 + 8) * Math.exp(-8))), previous, 0.001);
        for (int tick = 0; tick < 12; tick++) inputs.updateClientInputs(left);
        assertEquals(-45, eval(context, "arms.drive_lean"), 0.001);
    }

    @Test
    void resetDiscardsBothMotionFiltersBeforeTheNextSample() {
        var context = new MechaMolangContext();
        var inputs = new MechaMotionInputs(context);
        var turn = new MechaMotionInputs.Sample(0, 0, 10, 0, -2);
        for (int tick = 0; tick < 10; tick++) inputs.updateClientInputs(turn);
        assertTrue(context.queryDriveLean() > 40);
        inputs.resetMotionFilters();
        inputs.updateClientInputs(new MechaMotionInputs.Sample(0, 0, 0, 90, 0));
        assertEquals(0, eval(context, "q.yaw_speed"));
        assertEquals(0, eval(context, "q.ground_speed"));
        assertEquals(0, eval(context, "arms.drive_lean"));
    }

    @Test
    void motionQueriesReadBackPublishedValues() {
        MechaMolangContext context = new MechaMolangContext();
        context.setMotion(4.5f, -2.5f);

        assertEquals(4.5, eval(context, "q.ground_speed"), 1e-9);
        assertEquals(-2.5, eval(context, "q.vertical_speed"), 1e-9);
        assertEquals(4.5, eval(context, "query.ground_speed"), 1e-9, "全名与简写必须同源");
    }

    @Test
    void localVelocityUsesBodyYawAndMetresPerSecond() {
        var context = new MechaMolangContext();
        // 机体朝世界 -X，左为 +Z。向右前方移动且下落。
        context.setWorldVelocity(-3f, -2f, -3f, 90f);
        context.setLookRotation(30f, 90f);
        assertEquals(-3, eval(context, "q.local_speed_x"), 1e-6);
        assertEquals(-2, eval(context, "q.local_speed_y"), 1e-6);
        assertEquals(3, eval(context, "q.local_speed_z"), 1e-6);
        assertEquals(-45, eval(context, "query.local_move_yaw"), 1e-6);

        context.setWorldVelocity(2f, 0f, 2f, -45f);
        assertEquals(0, eval(context, "q.local_speed_x"), 1e-6);
        assertEquals(Math.sqrt(8), eval(context, "q.local_speed_z"), 1e-6);
        assertEquals(0, eval(context, "q.local_move_yaw"), 1e-6);
    }

    @Test
    void localMoveYawDistinguishesStrafingAndBackingUp() {
        var context = new MechaMolangContext();
        context.setWorldVelocity(4f, 0f, 0f, 0f);
        assertEquals(90, eval(context, "q.local_move_yaw"), 1e-6);
        context.setWorldVelocity(-4f, 0f, 0f, 0f);
        assertEquals(-90, eval(context, "q.local_move_yaw"), 1e-6);
        context.setWorldVelocity(0f, 0f, -4f, 0f);
        assertEquals(-4, eval(context, "query.local_speed_z"), 1e-6);
        assertEquals(180, eval(context, "q.local_move_yaw"), 1e-6);
    }

    @Test
    void localMoveYawIgnoresVerticalMotionAndJitterWithoutClippingVelocity() {
        var context = new MechaMolangContext();
        context.setWorldVelocity(0f, 8f, 0f, 180f);
        assertEquals(0, eval(context, "q.local_move_yaw"));
        context.setWorldVelocity(0.01f, 8f, 0f, 0f);
        assertEquals(0, eval(context, "q.local_move_yaw"));
        assertEquals(0.01, eval(context, "q.local_speed_x"), 1e-6);
    }

    @Test
    void partKeepsItsPublishedVelocityUntilTheNextCopy() {
        var source = new MechaMolangContext();
        var part = new MechaMolangContext();
        source.setWorldVelocity(2f, 1f, -2f, 0f);
        part.copyCoreValuesFrom(source);
        source.setWorldVelocity(0f, 0f, 0f, 0f);
        assertEquals(2, eval(part, "q.local_speed_x"), 1e-6);
        assertEquals(1, eval(part, "q.local_speed_y"), 1e-6);
        assertEquals(-2, eval(part, "q.local_speed_z"), 1e-6);
        assertEquals(135, eval(part, "q.local_move_yaw"), 1e-6);
        part.copyCoreValuesFrom(source);
        assertEquals(0, eval(part, "q.local_move_yaw"));
    }

    @Test
    void unpublishedQueriesReadZero() {
        MechaMolangContext context = new MechaMolangContext();

        for (String query : ALL_QUERIES) {
            assertEquals(0.0, eval(context, query), 1e-9, query + " 未发布时必须是常量 0");
        }
        assertEquals(0.0, eval(context, "q.position_delta(0)"), 1e-9);
        assertEquals(0.0, eval(context, "q.position_delta(2)"), 1e-9);
    }

    /**
     * 缺陷现象的原式：{@code vertical_speed} 为 0 时分子分母同时为 0。
     * <p>
     * 除零口径由 Spark-Core 的编译路径修正给出（返回 0），本仓库只负责把这一路喂成真实速度；
     * 这里两个取值都必须落在有限数上，{@code NaN} 会让整条骨骼子树不绘制。
     */
    @Test
    void contentPackLimbExpressionStaysFinite() {
        MechaMolangContext context = new MechaMolangContext();

        context.setMotion(0f, 0f);
        double atRest = eval(context, JUMP_LIMB_EXPRESSION);
        assertTrue(Double.isFinite(atRest), "垂直速度为 0 时不得产出 NaN/Infinity: " + atRest);
        assertEquals(-30.0, atRest, 1e-9);

        context.setMotion(0f, 3f);
        double rising = eval(context, JUMP_LIMB_EXPRESSION);
        assertTrue(Double.isFinite(rising), "垂直速度为 3 时必须有限: " + rising);
        assertEquals(-22.224546620451537, rising, 1e-6);
    }

    /**
     * 内容包里以一元负号开头的调用：{@code -math.clamp(query.ground_speed*4,0,40)} 是 jump / fly
     * 手臂旋转的分量之一（{@code bmpt_main.animation.json:2861} 等 6 处），驱动随水平速度的摆臂。
     * <p>
     * 解析器对「负号直接贴住成员函数调用」这一形状错位时，这两条断言都得到 0。
     */
    @Test
    void negatedClampCurveKeepsItsValue() {
        MechaMolangContext context = new MechaMolangContext();

        context.setMotion(10f, 0f);
        assertEquals(-40.0, eval(context, "-math.clamp(q.ground_speed*4,0,40)"), 1e-9,
                "静止以外的速度必须真的摆臂，不能恒为 0");

        context.setMotion(0f, 0f);
        assertEquals(0.0, eval(context, "-math.clamp(q.ground_speed*4,0,40)"), 1e-9,
                "速度为零时曲线上端点为 0");
    }

    // ==========================================
    // 第二组：朝向、位移、寿命
    // ==========================================

    @Test
    void facingAndLifeTimeQueriesReadBackPublishedValues() {
        MechaMolangContext context = new MechaMolangContext();
        context.setFacing(123.5f, 240f);
        context.setHeadRotation(-17.5f, 31.25f);
        context.setLookRotation(12.5f, -30f);
        context.setPositionDelta(0.25f, -0.1f, -0.05f);
        context.setLifeTime(12.5f);

        assertEquals(123.5, eval(context, "q.body_y_rotation"), 1e-6);
        assertEquals(240.0, eval(context, "q.yaw_speed"), 1e-6);
        assertEquals(-17.5, eval(context, "q.head_x_rotation"), 1e-6);
        assertEquals(31.25, eval(context, "q.head_y_rotation"), 1e-6);
        assertEquals(-30.0, eval(context, "arms.look_yaw"), 1e-6);
        assertEquals(12.5, eval(context, "arms.look_pitch"), 1e-6);
        assertEquals(12.5, eval(context, "ysm.head_pitch"), 1e-6);
        assertEquals(-30.0, eval(context, "ysm.head_yaw"), 1e-6);
        // 发布的是 float 字段，比较容差取 float 精度而不是 double
        assertEquals(0.25, eval(context, "q.position_delta(0)"), 1e-7);
        assertEquals(-0.1, eval(context, "q.position_delta(1)"), 1e-7);
        assertEquals(-0.05, eval(context, "q.position_delta(2)"), 1e-7);
        assertEquals(0.0, eval(context, "q.position_delta(9)"), 1e-9, "越界轴读 0");
        assertEquals(12.5, eval(context, "q.life_time"), 1e-6);
    }

    @Test
    void rawLookQueriesStayUnclampedWhileYsmCompatibilityClamps() {
        MechaMolangContext context = new MechaMolangContext();
        context.setLookRotation(72.5f, 140f);

        assertEquals(140.0, eval(context, "arms.look_yaw"), 1e-6, "原始偏航不被截断到 ±85°");
        assertEquals(72.5, eval(context, "arms.look_pitch"), 1e-6);
        assertEquals(85.0, eval(context, "ysm.head_yaw"), 1e-6, "YSM 兼容偏航限制在 ±85°");
        assertEquals(72.5, eval(context, "ysm.head_pitch"), 1e-6);

        context.setLookRotation(-105f, -179f);
        assertEquals(-179.0, eval(context, "arms.look_yaw"), 1e-6);
        assertEquals(-105.0, eval(context, "arms.look_pitch"), 1e-6);
        assertEquals(-85.0, eval(context, "ysm.head_yaw"), 1e-6);
        assertEquals(-90.0, eval(context, "ysm.head_pitch"), 1e-6, "YSM 兼容俯仰限制在 ±90°");
    }

    @Test
    void rawLookAnglesAreCopiedToPartContexts() {
        MechaMolangContext source = new MechaMolangContext();
        MechaMolangContext part = new MechaMolangContext();
        source.setLookRotation(41f, 160f);

        part.copyCoreValuesFrom(source);

        assertEquals(160.0, eval(part, "arms.look_yaw"), 1e-6);
        assertEquals(41.0, eval(part, "arms.look_pitch"), 1e-6);
        assertEquals(85.0, eval(part, "ysm.head_yaw"), 1e-6);
    }

    /**
     * regular 的 head_look 把右手系原始观察角写入 Bedrock 动画通道；Spark 读取 X、Y 通道时都会取反，
     * 所以文件表达式必须先取负：俯仰向上为正、偏航向左为正。验证符号方向、零点、左右对称、X/Y 隔离与限幅。
     */
    @Test
    void regularHeadLookWritesNegatedGazeToSparkRotationChannels() throws IOException {
        String path = "spark_modules/arms_core.builtin/arms_core/animations/part/regular/parallel.animation.json";
        JsonObject bones;
        ClassLoader loader = MechaMolangContextTest.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(path)) {
            assertNotNull(in, "测试类路径上找不到资源 " + path);
            bones = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("animations").getAsJsonObject("head_look")
                    .getAsJsonObject("bones");
        }
        var upperBodyRotation = bones.getAsJsonObject("UpperBody").getAsJsonArray("rotation");
        var headRotation = bones.getAsJsonObject("Head").getAsJsonArray("rotation");
        String upperBodyYaw = upperBodyRotation.get(1).getAsString();
        String headYaw = headRotation.get(1).getAsString();
        String upperBodyPitch = upperBodyRotation.get(0).getAsString();
        String headPitch = headRotation.get(0).getAsString();
        MechaMolangContext context = new MechaMolangContext();
        var modes = new StateVariableContainer();
        modes.set(MechaStateVariableKeys.OPERATOR_MODE, OperatorMode.EXPLORE);
        context.attachVariables(modes);

        // 零点：平视正前时全部四通道为 0
        context.setLookRotation(0f, 0f);
        assertEquals(0.0, eval(context, upperBodyYaw), 1e-6);
        assertEquals(0.0, eval(context, headYaw), 1e-6);
        assertEquals(0.0, eval(context, upperBodyPitch), 1e-6);
        assertEquals(0.0, eval(context, headPitch), 1e-6);

        // 偏航：向左(+30°)输出负值，向右(-30°)输出对称正值，且不串入俯仰轴
        context.setLookRotation(0f, 30f);
        double leftBody = eval(context, upperBodyYaw);
        double leftHead = eval(context, headYaw);
        assertTrue(leftBody < 0.0 && leftHead < 0.0, "向左观察时 Bedrock 偏航通道应取负");
        assertEquals(0.0, eval(context, upperBodyPitch), 1e-6, "偏航不驱动俯仰通道");
        assertEquals(0.0, eval(context, headPitch), 1e-6, "偏航不驱动俯仰通道");

        context.setLookRotation(0f, -30f);
        assertEquals(-leftBody, eval(context, upperBodyYaw), 1e-6, "左右偏航应对称反号");
        assertEquals(-leftHead, eval(context, headYaw), 1e-6, "左右偏航应对称反号");

        // 俯仰：抬头(+30°)输出负值，低头(-30°)输出正值，且不串入偏航轴
        context.setLookRotation(30f, 0f);
        double upBody = eval(context, upperBodyPitch);
        double upHead = eval(context, headPitch);
        assertTrue(upBody < 0.0 && upHead < 0.0, "抬头时 Bedrock 俯仰通道应取负");
        assertEquals(0.0, eval(context, upperBodyYaw), 1e-6, "俯仰不驱动偏航通道");
        assertEquals(0.0, eval(context, headYaw), 1e-6, "俯仰不驱动偏航通道");

        context.setLookRotation(-30f, 0f);
        assertTrue(eval(context, upperBodyPitch) > 0.0 && eval(context, headPitch) > 0.0, "低头时 Bedrock 俯仰通道应取正");

        // 极大观察角：躯干与头部均有有限限幅，总转角不超过输入
        context.setLookRotation(120f, 180f);
        double clampedYaw = Math.abs(eval(context, upperBodyYaw)) + Math.abs(eval(context, headYaw));
        double clampedPitch = Math.abs(eval(context, upperBodyPitch)) + Math.abs(eval(context, headPitch));
        assertTrue(clampedYaw > 0.0 && clampedYaw < 180.0, "大偏航应被限幅");
        assertTrue(clampedPitch > 0.0 && clampedPitch < 120.0, "大俯仰应被限幅");
        modes.set(MechaStateVariableKeys.OPERATOR_MODE, OperatorMode.COMBAT);
        for (var channel : List.of(upperBodyYaw, upperBodyPitch, headYaw, headPitch)) {
            assertEquals(0.0, eval(context, channel), 1e-6, "战斗时观察层应让出腰和头");
        }
        modes.set(MechaStateVariableKeys.OPERATOR_MODE, OperatorMode.EXPLORE);
        assertEquals(clampedYaw, Math.abs(eval(context, upperBodyYaw)) + Math.abs(eval(context, headYaw)), 1e-6);
    }

    // ==========================================
    // 第二组：逻辑状态两项
    // ==========================================

    @Test
    void postureFlagsFollowTheInjectedVariableContainer() {
        MechaMolangContext context = new MechaMolangContext();
        assertEquals(0.0, eval(context, "q.is_in_water"), 1e-9, "未注入容器时读 0");
        assertEquals(0.0, eval(context, "q.is_sneaking"), 1e-9);

        StateVariableContainer variables = new StateVariableContainer();
        context.attachVariables(variables);
        assertEquals(0.0, eval(context, "q.is_in_water"), 1e-9, "同一容器里两项默认都是 false");

        variables.set(IN_WATER_POSTURE, true);
        variables.set(IS_CROUCHING, true);
        assertEquals(1.0, eval(context, "q.is_in_water"), 1e-9);
        assertEquals(1.0, eval(context, "q.is_sneaking"), 1e-9);

        variables.set(IN_WATER_POSTURE, false);
        assertEquals(0.0, eval(context, "q.is_in_water"), 1e-9);
        assertEquals(1.0, eval(context, "q.is_sneaking"), 1e-9, "两项互不影响");
    }

    /**
     * 内容包里 {@code q.is_sneaking} 出现在布尔上下文里（{@code !q.is_sneaking} 与
     * {@code q.is_sneaking && …}）。绑定之后这两处必须编译得出可加载的类——未绑定时
     * 兜底分支发的是裸 {@code double}，与期待的 {@code int} 不匹配，类会以
     * {@code VerifyError: Bad type on operand stack} 拒绝加载。
     */
    @Test
    void booleanContextsCompileWithTheBoundQuery() {
        MechaMolangContext context = new MechaMolangContext();
        StateVariableContainer variables = new StateVariableContainer();
        context.attachVariables(variables);

        variables.set(IS_CROUCHING, true);
        assertEquals(1.0, eval(context, "(!q.is_sneaking)?0:1"), 1e-9);
        assertEquals(1.0, eval(context, "q.is_sneaking&&q.ground_speed==0?1:0"), 1e-9);

        variables.set(IS_CROUCHING, false);
        assertEquals(0.0, eval(context, "(!q.is_sneaking)?0:1"), 1e-9);
    }

    @Test
    void operatorModeQueryFollowsSharedVariables() {
        var context = new MechaMolangContext();
        assertEquals(0, eval(context, "q.is_combat_mode"), "尚未注入变量容器时查询返回 0");
        assertEquals(0, eval(context, "q.is_explore_mode"), "尚未注入变量容器时查询返回 0");

        var vars = new StateVariableContainer();
        context.attachVariables(vars);
        assertEquals(1, eval(context, "q.is_explore_mode"));
        assertEquals(0, eval(context, "q.is_combat_mode"));

        vars.set(MechaStateVariableKeys.OPERATOR_MODE, OperatorMode.COMBAT);
        assertEquals(1, eval(context, "q.is_combat_mode"));
        assertEquals(0, eval(context, "q.is_explore_mode"));

        vars.set(MechaStateVariableKeys.OPERATOR_MODE, OperatorMode.EXPLORE);
        assertEquals(1, eval(context, "q.is_explore_mode"));
        assertEquals(0, eval(context, "q.is_combat_mode"));
    }

    @Test
    void hoverMolangQueriesKeepPartLocalValuesSeparateFromCoreValues() {
        var core = new MechaMolangContext();
        var part = new MechaMolangContext();

        assertEquals(0, eval(core, "arms.hover_thrust"));
        assertEquals(0, eval(core, "arms.hover_tilt_pitch"));
        assertEquals(0, eval(core, "arms.hover_tilt_roll"));
        assertEquals(0, eval(core, "arms.ground_effect"));
        assertEquals(-1, eval(core, "arms.ground_clearance"));
        assertEquals(0, eval(part, "local.hover_thrust"));
        assertEquals(0, eval(part, "local.hover_tilt_pitch"));
        assertEquals(0, eval(part, "local.hover_tilt_roll"));
        assertEquals(0, eval(part, "local.ground_effect"));

        core.setHoverTelemetry(0.75f, -12.5f, 4.0f, 0.6f, 0.45f);
        part.setLocalHover(0.95f, -25.0f, 8.0f, 0.2f);
        part.copyCoreValuesFrom(core);

        assertEquals(0.75, eval(part, "arms.hover_thrust"), 1e-5);
        assertEquals(-12.5, eval(part, "arms.hover_tilt_pitch"), 1e-5);
        assertEquals(4.0, eval(part, "arms.hover_tilt_roll"), 1e-5);
        assertEquals(0.6, eval(part, "arms.ground_effect"), 1e-5);
        assertEquals(0.45, eval(part, "arms.ground_clearance"), 1e-5);

        assertEquals(0.95, eval(part, "local.hover_thrust"), 1e-5, "copyCoreValuesFrom 不得覆盖部件级 local.hover_*");
        assertEquals(-25.0, eval(part, "local.hover_tilt_pitch"), 1e-5);
        assertEquals(8.0, eval(part, "local.hover_tilt_roll"), 1e-5);
        assertEquals(0.2, eval(part, "local.ground_effect"), 1e-5);
    }
}
