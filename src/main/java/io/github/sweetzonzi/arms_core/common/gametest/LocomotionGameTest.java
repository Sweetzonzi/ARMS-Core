package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys;
import com.jme3.math.Transform;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMolangContext;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.EVENT_TOGGLE_DRIVE;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.LOCOMOTION_MODES;

/** 用未入世的完整装配验证逐侧失效和整机查询，独占状态容器，无物理步并发。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class LocomotionGameTest {
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void oneConnectedWheelLegSuffices(GameTestHelper helper) {
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_wheel");
        var core = ArmsCore.fromFrame(helper.getLevel(), UUID.randomUUID(), id, new Transform());
        try {
            var legs = core.getPartMap().values().stream().filter(part -> part.subParts.containsKey("wheel")).toList();
            helper.assertTrue(legs.size() == 2, "轮足素体应有两条独立的轮足腿");
            var control = core.getMechaControl();
            var logic = control.getLogicStateMachine();
            var vars = logic.getVariables();
            vars.set(StateVariableKeys.ON_GROUND, true);
            vars.set(EVENT_TOGGLE_DRIVE, true);
            int both = LocomotionMode.WALK.bit() | LocomotionMode.DRIVE.bit();
            for (int lost = 0; lost <= legs.size(); lost++) {
                if (lost > 0) legs.get(lost - 1).rootSubPart.setDestroyed();
                int available = core.getAvailableLocomotionModes();
                boolean mobile = lost < legs.size();
                helper.assertTrue(available == (mobile ? both : 0), "失效腿数与整机能力不符 " + lost);
                vars.set(LOCOMOTION_MODES, available);
                logic.progress(0.01f);
                vars.set(EVENT_TOGGLE_DRIVE, false);
                helper.assertTrue(control.canMove() == mobile && control.canJump() == mobile, "移动或跳跃许可错误");
                for (var part : core.getPartMap().values()) {
                    var context = (MechaMolangContext) part.getMolangContext();
                    helper.assertTrue(context.queryIsLocomotionMode("drive") == 1, "应保持轮驱姿态");
                    helper.assertTrue(context.queryHasLocomotionMode("drive") == (mobile ? 1 : 0), "部件未读到整机能力");
                }
            }
        } finally {
            core.disposeBody();
        }
        helper.succeed();
    }
}
