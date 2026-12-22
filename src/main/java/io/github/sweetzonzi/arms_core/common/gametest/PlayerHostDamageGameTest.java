package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** 玩家宿主：未承载机体时保留原版伤害，承载后可解析到 SubPart 并汇总投递回玩家。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PlayerHostDamageGameTest {
    private static final String BATCH = "playerHostDamage";
    private static final ResourceLocation FRAME =
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");

    private PlayerHostDamageGameTest() {
    }

    private record TargetHitBox(SubPart subPart, HitBox hitBox) {
    }

    private static @Nullable TargetHitBox findHitBox(ArmsCore core, String key) {
        for (AbstractPart<?> part : core.getPartMap().values()) {
            for (SubPart subPart : part.subParts.values()) {
                if (subPart.isRemoved() || subPart.isDestroyed()) continue;
                for (HitBox hitBox : subPart.hitBoxes.values()) {
                    if (hitBox.isActive() && key.equals(hitBox.getHitBoxKey())) {
                        return new TargetHitBox(subPart, hitBox);
                    }
                }
            }
        }
        return null;
    }

    private static Player mockPlayerAt(GameTestHelper helper, BlockPos relativeFeet) {
        ServerLevel level = helper.getLevel();
        BlockPos feet = helper.absolutePos(relativeFeet);
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.moveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0f, 0f);
        player.setHealth(player.getMaxHealth());
        return player;
    }

    private static Arrow arrowAimingAt(ServerLevel level, Vec3 aim) {
        Arrow arrow = new Arrow(EntityType.ARROW, level);
        arrow.setPos(aim.add(0.0, 0.0, 2.0));
        arrow.setDeltaMovement(new Vec3(0.0, 0.0, -1.0));
        return arrow;
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 200)
    public static void unboundPlayerKeepsVanillaDamage(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        Player player = mockPlayerAt(helper, new BlockPos(2, 1, 2));
        Arrow arrow = arrowAimingAt(level, player.position().add(0.0, 1.0, 0.0));
        DamageSource source = level.damageSources().arrow(arrow, null);
        float before = player.getHealth();
        player.invulnerableTime = 0;
        boolean accepted = player.hurt(source, 4f);
        helper.assertTrue(accepted, "未承载机体的人类玩家仍应接受原版投射物伤害");
        helper.assertTrue(Math.abs((before - player.getHealth()) - 4f) < 1.0e-3f,
                "未承载机体时不应经由零件装甲或延迟投递，生命值损失应为 4，实际 " + (before - player.getHealth()));
        player.invulnerableTime = 0;
        BFDamageContext protocol = BFDamageContext.builder()
                .source(level.damageSources().generic())
                .baseDamage(3f)
                .hitVelocity(new Vec3(0.0, 0.0, -1.0))
                .hitPoint(player.position().add(0.0, 1.0, 2.0))
                .build();
        float dealt = BFDamageApi.hurt(player, protocol);
        helper.assertTrue(Math.abs(dealt - 3f) < 1.0e-4f,
                "协议发起伤害命中未承载机体的人类玩家时应按原伤害量落地，实际 " + dealt);
        helper.assertTrue(Math.abs((before - player.getHealth()) - 7f) < 1.0e-3f,
                "协议伤害不应被人类形态的解析直通吞掉，累计生命值损失应为 7，实际 " + (before - player.getHealth()));
        player.discard();
        helper.succeed();
    }

    private static Player mockPlayerAtWorld(GameTestHelper helper, BlockPos feet) {
        Player player = helper.makeMockPlayer(GameType.SURVIVAL);
        player.moveTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0f, 0f);
        player.setHealth(player.getMaxHealth());
        return player;
    }

    private static Map<BlockPos, BlockState> buildStonePad(ServerLevel level, BlockPos support) {
        Map<BlockPos, BlockState> previous = new HashMap<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos block = support.offset(dx, 0, dz);
                previous.put(block, level.getBlockState(block));
                level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
            }
        }
        return previous;
    }

    private static String entryWaitDetail(ServerLevel level, UUID coreId, ArmsCore core) {
        var physics = SparkLevel.getPhysicsLevel(level);
        return "（已登记=" + (MechaCoreRegistry.get(level, coreId) == core)
                + "，游戏时间=" + level.getGameTime()
                + "，物理 tick=" + physics.getTickCount()
                + "，累计掉步=" + physics.getSkippedRequests()
                + "，每 tick " + physics.getDynamicRepeat() + " 步）";
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 4000)
    public static void incomingHitRoutesThroughSubPartThenDeliversToPlayer(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(164, 159, -84);
        Map<BlockPos, BlockState> previous = buildStonePad(level, support);
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();
        BlockPos feet = support.above();
        Player player = mockPlayerAtWorld(helper, feet);
        Vector3f center = new Vector3f(feet.getX() + 0.5f,
                MechaBodyPreset.controllerCenterYFromFeet(feet.getY()), feet.getZ() + 0.5f);
        UUID coreId = UUID.randomUUID();
        ArmsCore core = ArmsCore.fromFrame(level, coreId, FRAME, new Transform());
        var target = new AtomicReference<TargetHitBox>();
        var durabilityBefore = new AtomicReference<Float>();
        var healthBefore = new AtomicReference<Float>();

        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待玩家受击地板刷新");
                })
                .thenExecute(() -> {
                    ArmsCore.bindHostOf(player, core);
                    MechaCoreRegistry.addServer(core, core.getBoundHostEntityId());
                    MechaCoreRegistry.enterPhysicsSpace(core, center);
                })
                .thenWaitUntil(() -> helper.assertTrue(core.isInLevel(),
                        "等待玩家承载的核心入世并进入物理快照" + entryWaitDetail(level, coreId, core)))
                .thenExecuteAfter(20, () -> {
                    TargetHitBox chest = findHitBox(core, "ChestHitBox");
                    helper.assertTrue(chest != null, "regular 素体应有可命中的 ChestHitBox");
                    target.set(chest);
                    Arrow arrow = arrowAimingAt(level, chest.hitBox().point(1f));
                    DamageSource source = level.damageSources().arrow(arrow, null);
                    durabilityBefore.set(chest.subPart().getDurability());
                    healthBefore.set(player.getHealth());
                    player.invulnerableTime = 0;
                    boolean accepted = player.hurt(source, 6f);
                    helper.assertTrue(accepted, "带几何的 incoming 伤害应被解析并转发给零件");
                    helper.assertTrue(Math.abs(player.getHealth() - healthBefore.get()) < 1.0e-4f,
                            "第一趟只应把伤害交给 SubPart，玩家生命值必须等零件结算后才变化");
                    helper.assertTrue(Math.abs(chest.subPart().getDurability() - durabilityBefore.get()) < 1.0e-4f,
                            "SubPart 耐久在主线程结算前不应被同步改写");
                })
                .thenExecuteAfter(2, () -> {
                    TargetHitBox chest = target.get();
                    helper.assertTrue(chest != null, "应已解析 ChestHitBox");
                    float durabilityLoss = durabilityBefore.get() - chest.subPart().getDurability();
                    float healthLoss = healthBefore.get() - player.getHealth();
                    helper.assertTrue(durabilityLoss > 0.1f,
                            "伤害应实际消耗被命中 SubPart 的耐久，实际 " + durabilityLoss);
                    helper.assertTrue(healthLoss > 0.1f,
                            "零件结算后应把伤害投递回玩家的原版生命值，实际 " + healthLoss);
                    helper.assertTrue(Math.abs(healthLoss - durabilityLoss) < 0.02f,
                            "玩家生命值损失应与零件上账的装配体伤害一致：" + healthLoss + " / " + durabilityLoss);
                    player.discard();
                    ArmsCore.bindHostOf(player, null);
                    MechaCoreRegistry.removeServer(core);
                })
                .thenWaitUntil(() -> {
                    helper.assertTrue(MechaCoreRegistry.get(level, coreId) == null
                                    && core.disposeBody().isDone(),
                            "受击验证结束应注销核心");
                    helper.assertTrue(((IArmsHost) player).getControlledArmsCore() == null,
                            "受击验证结束应解除玩家绑定");
                })
                .thenExecute(() -> previous.forEach(level::setBlockAndUpdate))
                .thenSucceed();
    }
}
