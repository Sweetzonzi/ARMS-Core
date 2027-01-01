package io.github.sweetzonzi.arms_core.common.gametest;

import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMolangContext;
import io.github.sweetzonzi.arms_core.common.part.*;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.JointDriverSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import jme3utilities.math.MyMath;
import kotlin.ranges.IntRange;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 身体组成的服务端集成验收，覆盖身份稳定性、共享结构与恢复边界。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BodyPartGameTest {
    /** 构造完整约束，再从 NBT 恢复弯曲姿态与原安装参考系。 */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void allBodyFrameConstructsAndRestoresJoints(GameTestHelper helper) {
        var level = helper.getLevel();
        var id = ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "allbody_joint_test");
        var frame = ArmsFrameModule.INSTANCE.get(false, id);
        var pose = new Transform(new Vector3f(2f, 3f, 4f), new Quaternion().fromAngles(0f, 0.4f, 0f));
        ArmsCore source = ArmsCore.fromFrame(level, UUID.randomUUID(), id, pose);
        ArmsCore restored = null;
        ArmsCore second = null;
        try {
            second = ArmsCore.fromFrame(level, UUID.randomUUID(), id, pose);
            helper.assertTrue(source.getPartMap().size() == 5 && source.getBodyLinks().size() == 4
                            && second.getPartMap().keySet().stream().noneMatch(source.getPartMap()::containsKey),
                    "同一素体的两次构造应产生各自的五个成员和四条边");
            long jointDrivers = source.getSubsystemController().getAllSubsystems().stream()
                    .filter(JointDriverSubsystem.class::isInstance).count();
            var animationTargets = source.getMechaControl().getPresentation().getTargets();
            helper.assertTrue(jointDrivers == 4
                            && animationTargets.size() == source.getPartMap().size() + 1
                            && animationTargets.containsAll(source.getPartMap().values())
                            && source.getPartMap().values().stream()
                            .allMatch(part -> part.getMolangContext() instanceof MechaMolangContext),
                    "四个关节应注册 Machine-Max 驱动，中央动画应调度每个 Part 的本地上下文");
            var torso = source.getCorePart();
            var leftThigh = findPartByModel(source, "arms_core:allbody_left_thigh");
            var rightThigh = findPartByModel(source, "arms_core:allbody_right_thigh");
            var leftShin = findPartByModel(source, "arms_core:allbody_left_shin");
            var rightShin = findPartByModel(source, "arms_core:allbody_right_shin");
            var leftHip = source.getBodyLinks().stream()
                    .filter(link -> link.advanced().name.equals("left_hip_socket")).findFirst().orElseThrow();
            var rightHip = source.getBodyLinks().stream()
                    .filter(link -> link.advanced().name.equals("right_hip_socket")).findFirst().orElseThrow();
            var leftKnee = source.getBodyLinks().stream()
                    .filter(link -> link.advanced().name.equals("left_knee_socket")).findFirst().orElseThrow();
            var rightKnee = source.getBodyLinks().stream()
                    .filter(link -> link.advanced().name.equals("right_knee_socket")).findFirst().orElseThrow();
            var leftHipDriver = torso.rootSubPart.findOwnSubsystem("subsystem.arms_core.left_hip_driver");
            var rightHipDriver = torso.rootSubPart.findOwnSubsystem("subsystem.arms_core.right_hip_driver");
            var leftKneeDriver = leftThigh.rootSubPart.findOwnSubsystem("subsystem.arms_core.left_knee_driver");
            var rightKneeDriver = rightThigh.rootSubPart.findOwnSubsystem("subsystem.arms_core.right_knee_driver");
            var torsoModel = torso.modelController.getModel();
            var leftThighModel = leftThigh.modelController.getModel();
            var rightThighModel = rightThigh.modelController.getModel();
            var leftHipLocator = torsoModel == null ? null
                    : torsoModel.getOrigin().getLocators().get("left_hip_socket");
            var rightHipLocator = torsoModel == null ? null
                    : torsoModel.getOrigin().getLocators().get("right_hip_socket");
            var leftKneeLocator = leftThighModel == null ? null
                    : leftThighModel.getOrigin().getLocators().get("left_knee_socket");
            var rightKneeLocator = rightThighModel == null ? null
                    : rightThighModel.getOrigin().getLocators().get("right_knee_socket");
            helper.assertTrue(leftHip.advanced().subPart.part == torso
                            && leftHip.simple().subPart.part == leftThigh
                            && leftHipDriver instanceof JointDriverSubsystem leftHipJointDriver
                            && leftHipJointDriver.connector == leftHip.advanced()
                            && hasBodyBone(leftThigh.rootSubPart, "LeftThighBody", "LeftLeg", "left_hip_plug")
                            && leftHipLocator != null && leftHipLocator.getBone().getName().equals("LeftLeg")
                            && rightHip.advanced().subPart.part == torso
                            && rightHip.simple().subPart.part == rightThigh
                            && rightHipDriver instanceof JointDriverSubsystem rightHipJointDriver
                            && rightHipJointDriver.connector == rightHip.advanced()
                            && hasBodyBone(rightThigh.rootSubPart, "RightThighBody", "RightLeg", "right_hip_plug")
                            && rightHipLocator != null && rightHipLocator.getBone().getName().equals("RightLeg"),
                    "髋驱动应读取躯干上的腿根动画骨骼，大腿使用各自的刚体子骨骼并在其上提供简单端");
            helper.assertTrue(leftKnee.advanced().subPart.part == leftThigh
                            && leftKnee.simple().subPart.part == leftShin
                            && leftKneeDriver instanceof JointDriverSubsystem leftKneeJointDriver
                            && leftKneeJointDriver.connector == leftKnee.advanced()
                            && hasBodyBone(leftShin.rootSubPart, "LeftShinBody", "LeftLowerLeg", "left_knee_plug")
                            && leftKneeLocator != null && leftKneeLocator.getBone().getName().equals("LeftLowerLeg")
                            && leftKneeLocator.getBone().getParent() == leftThigh.rootSubPart.getBones().get("LeftThighBody")
                            && rightKnee.advanced().subPart.part == rightThigh
                            && rightKnee.simple().subPart.part == rightShin
                            && rightKneeDriver instanceof JointDriverSubsystem rightKneeJointDriver
                            && rightKneeJointDriver.connector == rightKnee.advanced()
                            && hasBodyBone(rightShin.rootSubPart, "RightShinBody", "RightLowerLeg", "right_knee_plug")
                            && rightKneeLocator != null && rightKneeLocator.getBone().getName().equals("RightLowerLeg")
                            && rightKneeLocator.getBone().getParent() == rightThigh.rootSubPart.getBones().get("RightThighBody"),
                    "膝驱动应位于大腿父 SubPart，小腿使用各自的刚体子骨骼并在其上提供简单端");
            var torsoSubParts = source.getRootSubPart();
            helper.assertTrue(torsoSubParts == source.getCorePart().subParts.get("body")
                            && torsoSubParts.body.getPhysicsLocation(null)
                            .subtract(pose.getTranslation()).lengthSquared() < 1e-8f,
                    "运动参考根 C 是核心内选中中枢的宿主，初始位置取调用者给出的 C 目标");
            for (var link : source.getBodyLinks()) {
                helper.assertTrue(link.advanced().joint != null && link.advanced().joint == link.simple().joint
                                && link.advanced().joint.getPhysicsSpace() == null
                                && !link.advanced().subPart.body.isInWorld() && !link.simple().subPart.body.isInWorld(),
                        "两端应持有同一真实约束，整套身体保持未入世");
            }
            var knee = leftKnee;
            var shin = knee.simple().subPart.part;
            var before = shin.rootSubPart.body.getTransform(null);
            // 绕当前枢轴弯曲小腿，检验恢复不拿当前弯曲姿态重设关节零位。
            var pivot = MyMath.combine(knee.frameS(), before, new Transform()).getTranslation();
            var axis = before.getRotation().mult(knee.frameS().getRotation()).toRotationMatrix()
                    .mult(Vector3f.UNIT_X, new Vector3f());
            var bend = SparkMathKt.toBQuaternion(new org.joml.Quaternionf().rotationAxis(0.5f, axis.x, axis.y, axis.z));
            var bent = new Transform(bend.toRotationMatrix().mult(before.getTranslation().subtract(pivot), new Vector3f())
                    .addLocal(pivot),
                    bend.mult(before.getRotation()));
            shin.setTransform(bent);

            // 混装存档由本端定义选择 Codec，同时保留普通部件的专用状态。
            var armorType = PartFactory.resolve(false, ResourceLocation.parse("2s38:2s38_addon_armor"));
            var armor = (RegularPart) PartFactory.create(armorType, "left_1", level, BodyPart.CONTEXT);
            armor.setMaterialProgress(2);
            source.addPart(armor);
            var tag = source.saveBodyTag();
            var saved = ArmsBodyData.codec(false).parse(NbtOps.INSTANCE, tag).getOrThrow();
            restored = new ArmsCore(level, saved);
            var installed = source.getTopology().nodes().stream().map(part -> part.uuid.toString()).toList();
            helper.assertTrue(installed.equals(saved.parts().stream().map(part -> part.uuid).toList())
                            && installed.equals(restored.getTopology().nodes().stream().map(part -> part.uuid.toString()).toList()),
                    "组成快照及恢复后的安装序应与源装配一致");
            helper.assertTrue(restored.saveBody().frameId().orElseThrow().equals(id)
                            && tag.getString("arms_frame").equals(id.toString()) && !tag.contains("core_height_offset"),
                    "存档应保留素体 ID，站高由装配与姿态推导而不写入存档");

            // 服务端依赖素体定义计算控制器目标。未知引用必须在恢复部件前拒绝。
            var missingFrame = tag.copy();
            missingFrame.putString("arms_frame", "arms_core:missing_frame");
            try {
                new ArmsCore(level, ArmsBodyData.codec(false).parse(NbtOps.INSTANCE, missingFrame).getOrThrow())
                        .disposeBody();
                helper.fail("找不到素体定义时不能恢复");
            } catch (IllegalArgumentException expected) {
                helper.assertTrue(expected.getMessage().contains("arms_core:missing_frame"), "错误应指出缺失的素体");
            }
            helper.assertTrue(restored.findPart(armor.uuid) instanceof RegularPart restoredArmor
                            && restoredArmor.variantName.equals("left_1") && restoredArmor.materialProgress == 2,
                    "混装恢复应保留普通部件的种类、变体与材料进度");
            var edge = saved.connections().getFirst();
            helper.assertTrue(new ArmsBodyData(saved.assemblyId(), saved.name(), saved.corePartId(), saved.parts(),
                            List.of(edge, edge), saved.frameId())
                            .validate().error().isPresent(),
                    "存档不能重复占用同一端点");
            var restoredKnee = restored.getBodyLinks().stream()
                    .filter(link -> link.advanced().name.equals(knee.advanced().name)).findFirst().orElseThrow();
            var after = restored.findPart(shin.uuid).rootSubPart.body.getTransform(null);
            helper.assertTrue(after.getTranslation().subtract(bent.getTranslation()).lengthSquared() < 1e-8f
                            && Math.abs(SparkMathKt.toQuaternionf(after.getRotation())
                            .dot(SparkMathKt.toQuaternionf(bent.getRotation()))) > 0.999999f,
                    "恢复应保留弯曲小腿的世界位姿");
            helper.assertTrue(restoredKnee.frameA().equals(knee.frameA()) && restoredKnee.frameS().equals(knee.frameS())
                            && restoredKnee.simple().subPart.part == restored.findPart(shin.uuid)
                            && restoredKnee.advanced().joint != null,
                    "恢复应沿用原参考系，并连接正式恢复实例");
        } finally {
            source.disposeBody();
            if (restored != null) restored.disposeBody();
            if (second != null) second.disposeBody();
        }
        helper.succeed();
    }

    /** 在靠近原点的空置区块搭出横跨四个区块的地板，脚底恰在 section 分界面。 */
    @GameTest(template = "empty_platform", batch = "armsSpawn", timeoutTicks = 2000)
    public static void spawnWaitsForTerrainAcrossChunkBoundaries(GameTestHelper helper) {
        checkGroundedSpawn(helper, new BlockPos(-192, 159, 160), false);
    }

    @GameTest(template = "empty_platform", batch = "armsSpawn", timeoutTicks = 2000)
    public static void teleportDuringSpawnUsesDestinationTerrain(GameTestHelper helper) {
        checkGroundedSpawn(helper, new BlockPos(192, 159, -160), true);
    }

    private static void checkGroundedSpawn(GameTestHelper helper, BlockPos support, boolean redirect) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        var previous = new HashMap<BlockPos, BlockState>();
        for (int dx = -1; dx <= 0; dx++) {
            for (int dz = -1; dz <= 0; dz++) {
                var block = support.offset(dx, 0, dz);
                previous.put(block, level.getBlockState(block));
                level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
            }
        }
        var host = helper.makeMockPlayer(GameType.CREATIVE);
        float feet = support.getY() + 1f;
        var center = new Vector3f(support.getX() - 0.1f, feet + MechaBodyPreset.HALF_TOTAL, support.getZ() + 0.1f);
        var sections = new IntRange(support.getY() >> 4, (support.getY() + 1) >> 4);
        var start = redirect ? new Vector3f(12f, 180f, 12f) : center;
        host.setPos(start.x, start.y - MechaBodyPreset.HALF_TOTAL, start.z);
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), ArmsCore.DEFAULT_FRAME_ID, new Transform());
        ArmsCore.bindHostOf(host, core);
        MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
        MechaCoreRegistry.enterPhysicsSpace(core, start);
        if (redirect) host.setPos(center.x, feet, center.z);
        var firstStep = new CompletableFuture<Boolean>();
        physics.submitImmediateTask(PPhase.PRE, () -> {
            firstStep.complete(core.isInLevel());
            return null;
        });
        var stable = new CompletableFuture<Boolean>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(firstStep.isDone(), "等待首次物理步"))
                .thenExecute(() -> helper.assertTrue(!firstStep.join(), "物理地板未就绪，不能提前入场"))
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待地形和身体入场"))
                .thenExecute(() -> {
                    for (var block : previous.keySet()) {
                        helper.assertTrue(terrain.isTerrainReady(new ChunkPos(block), sections),
                                "出生范围内的物理地形应当全部就绪 " + block);
                    }
                    physics.submitDelayedTask(PPhase.POST, 30, () -> {
                        var body = core.getBody();
                        stable.complete(body.isSupported() && Math.abs(body.getBottomY() - feet) < 0.001f
                                && Math.abs(body.getLinearVelocity(null).y) < 0.1f);
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(stable.isDone(), "等待身体稳定承重"))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(stable.join(), "出生后应在顶面稳定承重");
                        helper.assertTrue(Math.abs(host.getY() - feet) < 0.001, "宿主脚底应与台面齐平 " + host.getY());
                        helper.assertTrue(Math.abs(core.getSyncedData().get(ArmsCore.DATA_POS).y - center.y) < 0.001f,
                                "同步中心应保持出生高度");
                    } finally {
                        ArmsCore.bindHostOf(host, null);
                        MechaCoreRegistry.removeServer(core);
                    }
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(core.disposeBody().isDone(), "等待机体注销");
                    for (var block : previous.keySet()) {
                        helper.assertTrue(!terrain.isTerrainReady(new ChunkPos(block), sections),
                                "注销后应释放独占的地形保活 " + block);
                    }
                })
                .thenExecute(() -> previous.forEach(level::setBlockAndUpdate))
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = "armsSpawn", timeoutTicks = 500)
    public static void cancelledSpawnCannotAddBodies(GameTestHelper helper) {
        var level = helper.getLevel();
        var core = ArmsCore.fromFrame(level, UUID.randomUUID(), ArmsCore.DEFAULT_FRAME_ID, new Transform());
        var root = core.getRootSubPart().body;
        MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
        MechaCoreRegistry.enterPhysicsSpace(core, new Vector3f(12f, 180f, 12f));
        MechaCoreRegistry.removeServer(core);
        var removed = new CompletableFuture<Boolean>();
        SparkLevel.getPhysicsLevel(level).submitDelayedTask(PPhase.POST, 10, () -> {
            removed.complete(!core.isInLevel() && !root.isInWorld());
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(removed.isDone(), "等待物理队列处理完毕"))
                .thenExecute(() -> helper.assertTrue(removed.join() && core.disposeBody().isDone(), "入场前注销应释放身体"))
                .thenSucceed();
    }

    /**
     * 走正常宿主入世路径，验证核心跟随、被动膝关节和完整注销。
     * <p>
     * 超时按游戏 tick 计，而这条用例等的是物理步：无头测试服的 tick 循环比物理线程快一个数量级，
     * 为转向伺服按素体配置完成两次转向预留物理步数。
     */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 2000)
    public static void allBodyRunsAlongsidePlayerController(GameTestHelper helper) {
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        ARMS.LOGGER.info("AllBody 物理等待基线：游戏时间 {}，物理 tick {}，累计掉步 {}",
                level.getGameTime(), physics.getTickCount(), physics.getSkippedRequests());
        var frameId = ResourceLocation.parse("arms_core:allbody_joint_test");
        var frame = ArmsFrameModule.INSTANCE.get(false, frameId);
        var source = ArmsCore.fromFrame(level, UUID.randomUUID(), frameId, new Transform());
        ArmsCore core;
        try {
            var saved = ArmsBodyData.codec(false).parse(NbtOps.INSTANCE, source.saveBodyTag()).getOrThrow();
            core = new ArmsCore(level, saved);
        } finally {
            source.disposeBody();
        }
        var host = helper.makeMockPlayer(GameType.CREATIVE);
        ArmsCore.bindHostOf(host, core);
        core.writeConditionSnapshot(MechaConditionSnapshot.builder().moveWorld(new WorldDirection(0, 1)).build());
        MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
        // GameTest 场地随机落在远原点，测试身体用近原点的空中位置读取浮点关节量。
        var spawn = new Vector3f(12f, 180f, 12f);
        MechaCoreRegistry.enterPhysicsSpace(core, spawn);
        var knee = core.getBodyLinks().stream()
                .filter(link -> link.advanced().name.equals("left_knee_socket")).findFirst().orElseThrow();
        var kneeJoint = knee.advanced().joint;
        var root = core.getRootSubPart().body;
        var members = core.getPartMap().values().stream()
                .flatMap(part -> part.subParts.values().stream()).toList();
        var joints = new CompletableFuture<List<com.jme3.bullet.joints.PhysicsJoint>>();
        var sample = new CompletableFuture<BodyStep>();
        var turn = new CompletableFuture<TurnStep>();
        var rapidTurn = new CompletableFuture<TurnStep>();
        var stepError = new CompletableFuture<Float>();
        var warpError = new CompletableFuture<Float>();
        Runnable sampleAfterEntry = () -> physics.submitImmediateTask(PPhase.PRE, () -> {
            joints.complete(List.of(root.listJoints()));
            // 独立用整机碰撞体最低点与控制器底面比较，不调用求站高的函数生成期望值。
            float lowestBodyY = (float) members.stream()
                    .mapToDouble(child -> child.body.boundingBox(null).getMin(null).y).min().orElseThrow();
            float initialHeightError = lowestBodyY - (core.getBody().getPhysicsLocation(null).y
                    - core.getControlAttr().height() * 0.5f);
            var axis = kneeJoint.getBodyA().getPhysicsRotation(null).mult(knee.frameA().getRotation())
                    .toRotationMatrix().mult(Vector3f.UNIT_X, new Vector3f());
            kneeJoint.getBodyB().setAngularVelocity(axis.mult(8f));
            physics.submitDelayedTask(PPhase.POST, 35, () -> {
                var controller = core.getBody();
                var a = MyMath.combine(knee.frameA(), kneeJoint.getBodyA().getTransform(null), new Transform());
                var b = MyMath.combine(knee.frameS(), kneeJoint.getBodyB().getTransform(null), new Transform());
                sample.complete(new BodyStep(
                        controller.getPhysicsLocation(null).z - spawn.z, controller.getLinearVelocity(null).z,
                        root.getPhysicsLocation(null).subtract(controller.getPhysicsLocation(null)
                                .addLocal(0f, core.getBody().syncState().offsetY(), 0f)).length(),
                        kneeJoint.getAngles(null).x, kneeJoint.get(MotorParam.UpperLimit, 3),
                        a.getTranslation().subtract(b.getTranslation()).length(), controller.countJoints(), initialHeightError));
                return null;
            });
            return null;
        });
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(), "等待机体实际入场"))
                .thenExecute(sampleAfterEntry)
                .thenWaitUntil(() -> helper.assertTrue(sample.isDone(), "等待控制器和身体完成物理步" + physicsWaitDetail(level, physics)))
                .thenExecute(() -> {
                    helper.assertTrue(core.getPositionIntake().getIntakeCount() == 0, "普通前进不应触发外部位移摄入");
                    helper.assertTrue(core.getRootSubPart().getPosition().z > spawn.z,
                            "MM 的主线程采样应发布身体的前进位姿");
                    var published = core.getRootSubPart().getPosition();
                    var synced = core.getSyncedData().get(ArmsCore.DATA_POS);
                    helper.assertTrue(synced.x == published.x && synced.z == published.z
                                    && host.getX() == published.x && host.getZ() == published.z,
                            "同步中心与宿主应取同一个根部件水平位置，根=" + published
                                    + "，同步=" + synced + "，宿主=" + host.position());
                    sampleTurn(core, 0f, 60f, turn);
                })
                .thenWaitUntil(() -> helper.assertTrue(turn.isDone(), "等待核心跟随偏航" + physicsWaitDetail(level, physics)))
                .thenExecute(() -> sampleTurn(core, 60f, -90f, rapidTurn))
                .thenWaitUntil(() -> helper.assertTrue(rapidTurn.isDone(), "等待核心跟随 150° 急转" + physicsWaitDetail(level, physics)))
                .thenExecute(() -> physics.submitImmediateTask(PPhase.PRE, () -> {
                    // 只推真实身体，验证探针在求解后能读到外力造成的位移。
                    var controller = core.getBody();
                    float before = root.getPhysicsLocation(null).x;
                    for (var member : members) {
                        member.body.applyCentralImpulse(new Vector3f(6f * member.body.getMass(), 0, 0));
                    }
                    physics.submitDelayedTask(PPhase.POST, 5, () -> {
                        float x = root.getPhysicsLocation(null).x;
                        stepError.complete(x > before + 0.1f ? Math.abs(x - controller.getPhysicsLocation(null).x)
                                : Float.POSITIVE_INFINITY);
                        return null;
                    });
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(stepError.isDone(), "等待探针采样身体平移" + physicsWaitDetail(level, physics)))
                .thenExecute(() -> {
                    host.setPos(64, 180, 12);
                    // 主线程可能在角色已读完传送请求、但本步 PRE 队列尚未运行时写入。
                    // 等下一物理步的 PRE，保证角色至少有一次消费机会。
                    physics.submitDelayedTask(PPhase.PRE, 1, () -> {
                        var controller = core.getBody().getPhysicsLocation(null);
                        var position = root.getPhysicsLocation(null);
                        float error = Math.max(Math.abs(core.getBody().getBottomY() - 180f),
                                Math.max(Math.abs(controller.x - 64f), Math.abs(controller.z - 12f)));
                        var expected = controller.add(0f, core.getBody().getOffsetY(), 0f);
                        warpError.complete(Math.max(error, position.distance(expected)));
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(warpError.isDone() && core.getPositionIntake().getPin() == null,
                        "等待传送后的根部件位姿交接" + physicsWaitDetail(level, physics)))
                .thenExecute(() -> {
                    try {
                        var step = sample.join();
                        helper.assertTrue(step.displacement > 0.1f && step.speed > 0.5f
                                        && step.controllerJoints == 0 && step.rootError < 0.15f,
                                "核心应跟随由玩家输入驱动前进的控制器：" + step);
                        // 原始碰撞盒边界含 Bullet 接触边距，独立读数允许约一个边距加斜置小腿的投影误差。
                        helper.assertTrue(Math.abs(step.initialHeightError) < 0.08f,
                                "初次布放应让最低足底对齐控制器底面，误差 " + step.initialHeightError);
                        // 下限只验证扰动确实传到关节：残余角随素体倍率与采样时刻变化，不按单一倍率卡时间点。
                        helper.assertTrue(Math.abs(step.kneeAngle) > 0.10f && Math.abs(step.kneeAngle) < step.kneeLimit + 0.10f
                                        && step.pivotError < 0.08f,
                                "膝应受扰动转动，并保持限位和挂点约束：" + step);
                        helper.assertTrue(warpError.join() < 0.15f,
                                "宿主传送时身体与控制器应整体移动，误差 " + warpError.join());
                        var warpedRoot = core.getRootSubPart().getPosition();
                        helper.assertTrue(Math.abs(warpedRoot.x - 64f) < 1f && host.getX() == warpedRoot.x
                                        && Math.abs(host.getY() - 180.0) < 1.0
                                        && core.getSyncedData().get(ArmsCore.DATA_POS).x == warpedRoot.x,
                                "传送保护解除后宿主和同步中心应跟随新位置，根=" + warpedRoot + "，宿主=" + host.position());
                        var facing = turn.join();
                        var fastFacing = rapidTurn.join();
                        ARMS.LOGGER.info("AllBody 跟随：60° 转向 {}，150° 急转 {}，受推平移误差 {} m，膝角 {} rad，挂点误差 {} m",
                                facing, fastFacing, stepError.join(), step.kneeAngle(), step.pivotError());
                        helper.assertTrue(Math.abs(facing.controllerYaw - 60f) < 1f
                                        && Math.abs(Mth.wrapDegrees(facing.bodyForwardYaw - facing.controllerYaw)) < 8f,
                                "正偏航应转向西，核心应按素体转速跟上：" + facing);
                        helper.assertTrue(Math.abs(fastFacing.controllerYaw + 90f) < 1f
                                        && Math.abs(Mth.wrapDegrees(fastFacing.bodyForwardYaw - fastFacing.controllerYaw)) < 8f,
                                "急转后核心仍应跟随偏航：" + fastFacing);
                        helper.assertTrue(stepError.join() < 0.065f,
                                "探针应在五个子步内跟上身体平移，误差 " + stepError.join());
                        helper.assertTrue(members.stream().allMatch(child ->
                                        ObjectManager.getDestroyableObject(level, child.getId()) == child),
                                "ARMS 子部件应走 MM 的同步注册表");
                    } finally {
                        ArmsCore.bindHostOf(host, null);
                        MechaCoreRegistry.removeServer(core);
                    }
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(core.disposeBody().isDone(), "等待物理线程完成注销");
                    helper.assertTrue(!core.getBody().isInWorld() && members.stream().noneMatch(child -> child.body.isInWorld())
                                    && members.stream().noneMatch(child -> ObjectManager.getDestroyableObject(level, child.getId()) == child)
                                    && joints.join().stream().allMatch(joint -> joint.getPhysicsSpace() == null)
                                    && kneeJoint.getPhysicsSpace() == null,
                            "控制器、身体和约束都应离开物理空间");
                })
                .thenSucceed();
    }

    private record BodyStep(float displacement, float speed, float rootError, float kneeAngle, float kneeLimit,
                            float pivotError, int controllerJoints, float initialHeightError) {}

    private record TurnStep(float controllerYaw, float bodyForwardYaw) {}

    /** 写入玩家视野朝向，在物理线程检查伺服跟随结果。 */
    private static void sampleTurn(ArmsCore core, float from, float yaw, CompletableFuture<TurnStep> result) {
        var physics = SparkLevel.getPhysicsLevel(core.getLevel());
        core.writeConditionSnapshot(MechaConditionSnapshot.builder().facingWorld(WorldDirection.relative(yaw, 1, 0)).build());
        // 伺服受素体转速限制，按转过目标角所需步数另留加减速时间。
        float speed = core.getControlAttr().locomotion().walk().steeringSpeed();
        if (!(speed > 0f)) throw new AssertionError("转向测试素体必须具备主动转向能力");
        int steps = (int) Math.ceil(Math.toRadians(Math.abs(Mth.wrapDegrees(yaw - from)))
                * physics.getTps() / speed) + 12;
        physics.submitImmediateTask(PPhase.POST, () -> {
            physics.submitDelayedTask(PPhase.POST, steps, () -> {
                // 身体以前轴 -Z 读数，控制器以前轴 +Z 读数。
                result.complete(new TurnStep(bodyYaw(core.getBody()),
                        Mth.wrapDegrees(bodyYaw(core.getRootSubPart().body) + 180f)));
                return null;
            });
            return null;
        });
    }

    /** 以 Minecraft 偏航读取局部前轴的水平投影。 */
    private static float bodyYaw(com.jme3.bullet.objects.PhysicsRigidBody body) {
        var rotation = body.getPhysicsRotationMatrix(new com.jme3.math.Matrix3f());
        return (float) Math.toDegrees(Math.atan2(-rotation.get(0, 2), rotation.get(2, 2)));
    }

    /**
     * 服务端主线程用未入场的装配模拟镜像连续接收完整快照，检查核心和肢体间的配对与关节引用数。
     * @param helper 机体装配测试场景
     */
    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void snapshotRebindsJointsToRetainedCore(GameTestHelper helper) {
        var level = helper.getLevel();
        var source = ArmsCore.fromFrame(level, UUID.randomUUID(),
                ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "allbody_joint_test"), new Transform());
        ArmsBodyAssembly first = null;
        ArmsBodyAssembly next = null;
        try {
            var data = source.saveBody();
            first = ArmsBodyAssembly.restore(level, data, true);
            var retained = first.core();
            var count = retained.rootSubPart.body.countJoints();
            next = ArmsBodyAssembly.restore(level, data, false);
            var links = next.rebindSnapshot(retained, first.links());
            helper.assertTrue(count > 0 && retained.rootSubPart.body.countJoints() == count
                            && next.core().rootSubPart.body.countJoints() == 0,
                    "核心刚体只持有当前快照的关节，临时核心不能占用挂点");
            helper.assertTrue(links.size() == first.links().size() && links.stream().allMatch(link ->
                            link.advanced().joint != null && link.advanced().joint == link.simple().joint
                                    && link.advanced().joint.getPhysicsSpace() == null
                                    && link.advanced().attachedConnector == link.simple()
                                    && link.simple().attachedConnector == link.advanced()),
                    "完整快照须恢复全部髋、膝关节且保持离场");
            helper.assertTrue(first.links().stream().allMatch(link -> link.simple().joint == null),
                    "被替换的肢体必须释放对核心与相邻肢体的关节引用");
        } finally {
            if (next != null) next.parts().forEach(AbstractPart::discardUnattached);
            if (first != null) first.parts().forEach(AbstractPart::discardUnattached);
            source.disposeBody();
        }
        helper.succeed();
    }

    @GameTest(template = "empty_platform", batch = "armsBody", timeoutTicks = 100)
    public static void bodyCompositionRoundTripsWithoutEnteringPhysics(GameTestHelper helper) {
        BodyPart first = BodyParts.createDefault(helper.getLevel());
        ArmsCore source = new ArmsCore(helper.getLevel(), UUID.randomUUID(), first);
        ArmsCore restored = null;
        BodyPart skeleton = null;
        try {
            // 新建构造器接收调用者准备好的核心，装配体内部不另造一份核心。
            helper.assertTrue(source.getCorePart() == first, "构造器必须保留传入的核心实例");
            helper.assertTrue(first != null && first.rootSubPart != null, "Default body has a physical root");
            var sourceView = source.getPartMap();
            BodyPart second = (BodyPart) PartFactory.create(first.type, "default", helper.getLevel(), BodyPart.CONTEXT);
            source.addPart(second);
            helper.assertTrue(source.getPartMap() == sourceView && sourceView.size() == 2,
                    "成员表视图身份固定，添加成员只改变内容");
            source.setAssemblyName("body probe");
            helper.assertTrue(first.rootSubPart != second.rootSubPart && first.rootSubPart.body != second.rootSubPart.body,
                    "Instances own distinct SubParts and rigid bodies");
            helper.assertTrue(first.rootSubPart.attr == second.rootSubPart.attr
                    && first.rootSubPart.collisionShape == second.rootSubPart.collisionShape,
                    "Same-side instances share the preset and collision shape");
            helper.assertTrue(first.rootSubPart.getBones().size() == 1 && first.rootSubPart.collisionShape.countChildren() == 1,
                    "Minimal model has one bone and one collision cube");
            first.setSharedDurability(7f);
            for (int tick = 0; tick < 10; tick++) source.tickBody();
            helper.assertTrue(!first.isDestroyed() && !second.isDestroyed(), "Bodies survive membership ticks");
            helper.assertTrue(!first.rootSubPart.body.isInWorld() && !second.rootSubPart.body.isInWorld(),
                    "No world bodies");
            helper.assertTrue(!first.crowbarRemovable && !second.crowbarRemovable, "Bodies deny crowbar removal");

            ArmsBodyData saved = ArmsBodyData.codec(false).parse(NbtOps.INSTANCE, source.saveBodyTag()).getOrThrow();
            helper.assertTrue(saved.frameId().isEmpty(), "直接构造的身体不需要素体引用");
            // 反序列化入口只接收保存数据，从其中恢复核心与成员。
            restored = new ArmsCore(helper.getLevel(), saved);
            helper.assertTrue(restored.getPartMap().size() == 2 && restored.getCorePart().uuid.equals(first.uuid),
                    "Membership and selected core survive NBT");
            helper.assertTrue(restored.getCorePart() == restored.findPart(first.uuid)
                    && restored.getCorePart().assembly == restored, "Core references the canonical owned instance");
            BodyPart restoredFirst = (BodyPart) restored.findPart(first.uuid);
            helper.assertTrue(Math.abs(restoredFirst.getSharedDurability() - 7f) < 0.001f
                    && restored.getAssemblyName().equals("body probe"), "Full state restores damage and name");
            helper.assertTrue(!restoredFirst.rootSubPart.body.isInWorld(), "Restore does not enter physics");
            skeleton = (BodyPart) PartFactory.restore(first.save(), helper.getLevel(), PartRestoreMode.STRUCTURE_ONLY, BodyPart.CONTEXT);
            helper.assertTrue(Math.abs(skeleton.getSharedDurability() - skeleton.getSharedMaxDurability()) < 0.001f,
                    "Structure-only restore skips damage");
            BodyPartData incomplete = new BodyPartData(first.type.getRegistryKey(), first.name, first.uuid.toString(),
                    "default", 1f, "default", Map.of(), 0f);
            var previous = restored.getPartMap();
            boolean rejected = false;
            try {
                restored.applyBodySnapshot(new ArmsBodyData(saved.assemblyId(), "invalid", first.uuid,
                        List.of(incomplete), List.of(), saved.frameId()));
            } catch (IllegalArgumentException expected) { rejected = true; }
            helper.assertTrue(rejected && restored.getPartMap() == previous && !restoredFirst.isDisposed(),
                    "Invalid replacement preserves the previous body");
            helper.assertTrue(source.acceptsPartType(PartDefinitions.regular(false).values().iterator().next()),
                    "ArmsCore can host regular parts alongside body parts");
            boolean coreRemovalRejected = false;
            try { source.removePart(first); }
            catch (IllegalArgumentException expected) { coreRemovalRejected = true; }
            helper.assertTrue(coreRemovalRejected && source.getCorePart() == first, "核心随装配体存在，不能单独移除");
            boolean coreReplacementRejected = false;
            try {
                restored.applyBodySnapshot(new ArmsBodyData(saved.assemblyId(), saved.name(), second.uuid,
                        saved.parts(), saved.connections(), saved.frameId()));
            }
            catch (IllegalArgumentException expected) { coreReplacementRejected = true; }
            helper.assertTrue(coreReplacementRejected && restored.getCorePart() == restoredFirst,
                    "快照不能更换核心身份");
            source.removePart(second);
            helper.assertTrue(second.assembly == null && second.isDisposed() && source.findPart(second.uuid) == null,
                    "Removal clears ownership and disposes the member");
            helper.assertTrue(cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt.getOwner(second.rootSubPart.body) == null,
                    "Disposal clears the owner of an unattached rigid body");
            var previousCoreBody = restoredFirst.rootSubPart.body;
            var previousSecond = (BodyPart) restored.findPart(second.uuid);
            // 更新已有机体时保留核心及容器；只替换普通成员并更新核心状态。
            first.setSharedDurability(9f);
            first.name = "核心同步名称";
            restored.applyBodySnapshot(source.saveBody());
            helper.assertTrue(restored.getPartMap() == previous && restored.getPartMap().size() == 1
                    && restored.getCorePart() == restoredFirst && restoredFirst.rootSubPart.body == previousCoreBody
                    && !restoredFirst.isDisposed() && previousSecond.isDisposed()
                    && Math.abs(restoredFirst.getSharedDurability() - 9f) < 0.001f
                    && restoredFirst.name.equals("核心同步名称"),
                    "组成更新必须保持核心、核心刚体和成员容器身份稳定");
            helper.succeed();
        } finally {
            if (skeleton != null) skeleton.destroy();
            source.disposeBody();
            if (restored != null) restored.disposeBody();
        }
    }

    /**
     * 等待型断言的失败后缀：游戏时间、物理 tick、累计掉步与每 tick 步数。
     * <p>
     * 物理延迟任务按物理步计数，GameTest 的超时按游戏 tick 计数，而无头测试服的 tick 循环
     * 比物理线程快约一个数量级；两者的比例随负载变化，所以等待失败时把两个钟面与掉步一并带出，
     * 用来区分「物理被拖慢」和「延迟任务没有执行」。
     *
     * @param level   被测关卡，用于读游戏时间
     * @param physics 该关卡的物理线程，用于读物理 tick 与掉步计数
     * @return 直接拼在断言信息末尾的片段
     */
    private static String physicsWaitDetail(ServerLevel level, PhysicsLevel physics) {
        return "：游戏时间 " + level.getGameTime() + "，物理 tick " + physics.getTickCount()
                + "，累计掉步 " + physics.getSkippedRequests() + "，每 tick " + physics.getDynamicRepeat() + " 步";
    }

    private static boolean hasBodyBone(SubPart subPart, String bodyBone, String parentBone, String plug) {
        var bones = subPart.getBones();
        var bone = bones.get(bodyBone);
        return subPart.attr.startBone.equals(bodyBone)
                && bone != null && bone.getParent() != null && bone.getParent().getName().equals(parentBone)
                && !bone.getCubes().isEmpty() && bone.getLocators().containsKey(plug)
                && bones.keySet().containsAll(subPart.attr.hitBoxes.keySet());
    }

    private static AbstractPart<?> findPartByModel(ArmsCore core, String model) {
        var modelId = ResourceLocation.parse(model);
        return core.getPartMap().values().stream()
                .filter(part -> part.variant.getModel().equals(modelId))
                .findFirst().orElseThrow();
    }
}
