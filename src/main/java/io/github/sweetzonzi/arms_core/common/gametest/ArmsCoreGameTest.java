package io.github.sweetzonzi.arms_core.common.gametest;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.HostPositionIntake;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

/**
 * {@link ArmsCore} 在 GameTest 车道上的位移摄入探针：验证 {@link HostPositionIntake} 的写入分类。
 *
 * @author Sweetzonzi
 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public class ArmsCoreGameTest {

    /** 本类用例所属的批次名（独立于其他模组的 defaultBatch）。 */
    private static final String BATCH = "armsCore";

    /**
     * 写入分类：三类已知镜像不摄入（其中两类推进锚点），栈空且目标不等于锚点才采纳一次。
     * <p>
     * 六条断言对应 {@code docs/宿主位置权威与位移摄入设计.md} §5.1 的四类写入与 §6.3 的三条守卫：
     * <ol>
     *   <li>第 4 类（本模组运行时回写，两端同源）在作用域内不摄入，但把锚点推到目标；</li>
     *   <li>栈空、目标 == 锚点（连接相位把实体重断言回基准值那一类）不摄入；</li>
     *   <li>第 1 类（自身运动）在作用域内不摄入，且<b>不</b>推进锚点——它写的是 tick 内实体自走的位置，
     *       随后会被基准复位抹掉；推进它会让紧随其后的基准复位被判成位移；</li>
     *   <li>第 2 类（客户端上报与回声）在作用域内不摄入，推进锚点；</li>
     *   <li>栈空且目标 ≠ 锚点：采纳一次，锚点随采纳推进，pin 被武装；</li>
     *   <li>同一目标的重复写入由「无变化」守卫拦下，不产生第二次采纳。</li>
     * </ol>
     */
    @GameTest(timeoutTicks = 100, template = "empty_platform", batch = BATCH)
    public static void intakeClassifiesMirrorsAndAdoptsOnlyRealDisplacement(GameTestHelper helper) {
        ArmsCore core = new ArmsCore(helper.getLevel(), UUID.randomUUID(),
                io.github.sweetzonzi.arms_core.common.part.BodyParts.createDefault(helper.getLevel()));
        HostPositionIntake intake = core.getPositionIntake();
        Player host = helper.makeMockPlayer(GameType.CREATIVE);
        ((IArmsHost) host).setControlledArmsCore(core);

        // ① 第 4 类：本模组运行时回写。作用域内不摄入，锚点推到目标
        int depth = intake.enterScope(HostPositionIntake.SCOPE_RUNTIME_WRITEBACK);
        try {
            host.setPos(0.5, 64.0, 0.5);
        } finally {
            intake.exitScope(depth);
        }
        helper.assertTrue(intake.getIntakeCount() == 0,
                "第 4 类运行时回写不应被摄入，实际采纳 " + intake.getIntakeCount() + " 次");
        helper.assertTrue(intake.isAtAnchor(0.5, 64.0, 0.5),
                "第 4 类运行时回写应把锚点推到目标");

        // ② 栈空、目标 == 锚点：连接相位的基准复位那一类，不摄入
        host.setPos(0.5, 64.0, 0.5);
        helper.assertTrue(intake.getIntakeCount() == 0,
                "目标等于锚点（重断言当前位置）不应被摄入，实际采纳 " + intake.getIntakeCount() + " 次");

        // ③ 第 1 类：自身运动。不摄入，且不推进锚点
        depth = intake.enterScope(HostPositionIntake.SCOPE_SELF_MOTION);
        try {
            host.setPos(3.0, 64.0, 3.0);
        } finally {
            intake.exitScope(depth);
        }
        helper.assertTrue(intake.getIntakeCount() == 0,
                "第 1 类自身运动不应被摄入，实际采纳 " + intake.getIntakeCount() + " 次");
        helper.assertFalse(intake.isAtAnchor(3.0, 64.0, 3.0),
                "第 1 类自身运动不得推进锚点：那个位置下一步会被基准复位抹掉");

        // 自走结束后实体位置已经偏离锚点，蹲起触发的尺寸刷新仍属于原地重写。
        host.setPose(Pose.CROUCHING);
        host.setPose(Pose.STANDING);
        helper.assertTrue(intake.getIntakeCount() == 0 && !intake.isPinActive()
                        && intake.isAtAnchor(0.5, 64.0, 0.5) && !intake.isInScope(),
                "移动中蹲起不能摄入传送、推进锚点或遗留作用域");

        // ④ 第 2 类：客户端上报与回声。不摄入，推进锚点
        depth = intake.enterScope(HostPositionIntake.SCOPE_CLIENT_REPORT);
        try {
            host.setPos(1.5, 64.0, 1.5);
        } finally {
            intake.exitScope(depth);
        }
        helper.assertTrue(intake.getIntakeCount() == 0,
                "第 2 类客户端上报不应被摄入，实际采纳 " + intake.getIntakeCount() + " 次");
        helper.assertTrue(intake.isAtAnchor(1.5, 64.0, 1.5),
                "第 2 类客户端上报应把锚点推到目标");

        // ⑤ 栈空、目标 ≠ 锚点：采纳一次
        host.setPos(40.0, 70.0, 40.0);
        helper.assertTrue(intake.getIntakeCount() == 1,
                "栈空且目标不等于锚点应恰好采纳一次，实际采纳 " + intake.getIntakeCount() + " 次");
        helper.assertTrue(intake.isAtAnchor(40.0, 70.0, 40.0),
                "采纳之后锚点应停在新位置，供随后的重复写入与回声使用");
        helper.assertTrue(intake.isPinActive(), "采纳应武装 pin，直到 KCC 侧 warp 落地");

        // ⑥ 同一目标的重复写入由「无变化」守卫拦下
        host.setPos(40.0, 70.0, 40.0);
        helper.assertTrue(intake.getIntakeCount() == 1,
                "同一目标的重复写入不应再次采纳，实际采纳 " + intake.getIntakeCount() + " 次");

        ((IArmsHost) host).setControlledArmsCore(null);
        core.disposeBody();
        helper.succeed();
    }
}
