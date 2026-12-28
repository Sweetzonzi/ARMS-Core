package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.mech.subsystem.MechaControllerSubsystem;
import io.github.sweetzonzi.arms_core.common.mech.subsystem.MechaControllerSubsystemAttr;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.arms_core.common.part.BodyPartType;
import io.github.sweetzonzi.arms_core.common.part.BodyParts;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

/** 运动控制中枢的安装类型、核心内唯一解析与运行时归属。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class MechaControllerGameTest {

    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void selectedCoreOwnsRuntimeAndNonCoreStaysPassive(GameTestHelper helper) {
        var level = helper.getLevel();
        var frameId = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");
        var target = new Transform(new Vector3f(2f, 3f, 4f), new Quaternion().fromAngles(0f, 0.6f, 0f));
        ArmsCore core = null;
        BodyPart extra = null;
        try {
            core = ArmsCore.fromFrame(level, UUID.randomUUID(), frameId, target);
            var selected = core.getControllerSubsystem();
            helper.assertTrue(selected.getAttr() instanceof MechaControllerSubsystemAttr,
                    "核心内中枢应以 arms_core:mecha_controller 的安装属性构造");
            helper.assertTrue(selected.getAttr().getType().equals(ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "mecha_controller"))
                            && selected.getControllerAttr().getModelName().equals(
                                    ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_control")),
                    "常规型应使用独立的机体中枢型号");
            var sensor = selected.getControllerAttr().getControllerStaticAttr().getTargeting();
            helper.assertTrue(sensor != null && sensor.canLock() && selected.currentTargeting() != null
                            && !selected.currentTargeting().canLock() && !selected.canHoldTargetLock(),
                    "常规型具备锁定能力，未进入战斗时只开放搜索与识别");
            helper.assertTrue(selected.getControllerAttr().getControlOutputs().isEmpty(),
                    "未配置 control_outputs 时默认空表，本轮不建立任何信号输出");
            helper.assertTrue(selected.getSubPart() == core.getRootSubPart()
                            && core.getRootSubPart().name.equals("abdomen")
                            && core.getMechaControl().getLocomotion().reference() == core.getRootSubPart()
                            && selected.getRuntime() == core.getMechaControl(),
                    "运动参考根是选中中枢的安装宿主，编排器只绑定到该中枢");
            helper.assertTrue(selected.getControllerAttr().getControllerStaticAttr().getBasicAttr().basicDurability() > 0f,
                    "静态属性应提供正的基础耐久值");

            var torsoType = (BodyPartType) PartDefinitions.all(false).get(
                    ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_torso"));
            extra = (BodyPart) PartFactory.create(torsoType, "default", level, BodyPart.CONTEXT);
            var extraController = MechaControllerSubsystem.requireUnique(extra);
            helper.assertTrue(extraController != selected && extraController.getRuntime() == null,
                    "尚未归属的非核心成员即使带同类中枢也不创建运行时");
            core.addPart(extra);
            long runtimeOwners = core.getSubsystemController().getAllSubsystems().stream()
                    .filter(MechaControllerSubsystem.class::isInstance)
                    .filter(subsystem -> ((MechaControllerSubsystem) subsystem).getRuntime() != null)
                    .count();
            helper.assertTrue(core.findPart(extra.uuid) == extra && extraController.getSubPart().part == extra
                            && extraController.getRuntime() == null && !extraController.canHoldTargetLock()
                            && runtimeOwners == 1
                            && core.getControllerSubsystem() == selected
                            && core.getRootSubPart() == selected.getSubPart()
                            && selected.getRuntime() == core.getMechaControl(),
                    "附加同类中枢不改变 C 或运行时归属，全装配体只有一个中枢持有编排器");
            helper.assertTrue(extraController.isActive() == extra.permitsSubsystemWork(),
                    "非核心中枢保留普通子系统的安装状态，无需停用开关来让出控制权");
            // C 的世界位姿是构造入口的目标；核心件的布放根 B 与 C 在常规型上都是腹部，但规则只查询中枢类型。
            var root = core.getRootSubPart().body;
            helper.assertTrue(root.getPhysicsLocation(null).subtract(target.getTranslation()).lengthSquared() < 1e-8f
                            && Math.abs(root.getPhysicsRotation(null).getY() - target.getRotation().getY()) < 1e-5f,
                    "构造后 C 的平移与偏航应等于调用者目标");
            extra = null; // 已交给装配体，随 disposeBody 释放
        } finally {
            if (core != null) core.disposeBody();
            if (extra != null) extra.destroy();
        }
        helper.succeed();
    }

    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void missingOrDuplicateControllerReportsContentErrorWithoutDestroyingCore(GameTestHelper helper) {
        var level = helper.getLevel();
        var definitions = PartDefinitions.all(false);
        BodyPart bare = null;
        BodyPart duplicated = null;
        try {
            // 手臂没有中枢。直接构造必须与 Frame 路径一样拒绝，且不销毁调用方的未入世核心。
            bare = (BodyPart) PartFactory.create(definitions.get(
                    ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_arm")), "left", level, BodyPart.CONTEXT);
            try {
                new ArmsCore(level, UUID.randomUUID(), bare);
                helper.fail("缺少运动控制中枢的直接构造应失败");
            } catch (PackContentException expected) {
                String message = String.valueOf(expected.getUserMessage().getString());
                helper.assertTrue(message.contains("arms_core:regular_arm")
                                && message.contains("left") && !bare.isDisposed(),
                        "缺失诊断应包含核心型号与变体并保留调用方核心：" + message);
            }
            duplicated = (BodyPart) PartFactory.create(definitions.get(
                    ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular_torso")), "default", level, BodyPart.CONTEXT);
            var first = MechaControllerSubsystem.requireUnique(duplicated);
            var attr = first.getControllerAttr();
            var chest = duplicated.subParts.get("chest");
            var secondName = "test.duplicate_motion_control";
            chest.installSubsystem(secondName, attr.createSubsystem(chest, secondName));
            try {
                new ArmsCore(level, UUID.randomUUID(), duplicated);
                helper.fail("核心内存在两个中枢时应拒绝");
            } catch (PackContentException expected) {
                String message = String.valueOf(expected.getUserMessage().getString());
                helper.assertTrue(message.contains("regular_torso")
                                && message.contains("/" + secondName) && !duplicated.isDisposed(),
                        "重复诊断应指出冲突部件与子系统名且不销毁调用方核心：" + message);
            }
        } finally {
            if (bare != null) bare.destroy();
            if (duplicated != null) duplicated.destroy();
        }
        helper.succeed();
    }

    /** 无 Frame 的直接构造走同一解析规则；minimal_body 没有支撑几何声明，初始偏移为零。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void minimalBodyWithoutFrameSelectsControllerWithZeroInitialOffset(GameTestHelper helper) {
        ArmsCore core = null;
        try {
            core = new ArmsCore(helper.getLevel(), UUID.randomUUID(), BodyParts.createDefault(helper.getLevel()));
            var selected = core.getControllerSubsystem();
            helper.assertTrue(selected.getSubPart() == core.getRootSubPart()
                            && selected.getSubPart().name.equals("body")
                            && selected.getRuntime() == core.getMechaControl(),
                    "无 Frame 身体应按类型选中核心体内的中枢并绑定运行时");
            helper.assertTrue(selected.currentTargeting() == null,
                    "未安装传感器的共享中枢不能借用常规型的获取能力");
            helper.assertTrue(core.getMechaControl().initialSupportOffsetY() == 0f
                            && core.getMechaControl().getLocomotion().supportedMass() > 0f,
                    "未声明支撑几何的机体初始站高偏移为零，兼容步行仍由连通质量提供");
        } finally {
            if (core != null) core.disposeBody();
        }
        helper.succeed();
    }
}
