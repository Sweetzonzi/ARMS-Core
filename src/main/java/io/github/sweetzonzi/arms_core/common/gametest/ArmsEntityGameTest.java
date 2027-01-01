package io.github.sweetzonzi.arms_core.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.authlib.GameProfile;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.ArmsCoreServerEvents;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntities;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyData;
import io.github.sweetzonzi.arms_core.network.payload.ArmsAssemblySyncPayload;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.netty.buffer.Unpooled;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/** ArmsEntity 专用实体：真实生命值、绑定、NBT 恢复、核心重建与死亡清理。 */
@GameTestHolder(ARMS.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ArmsEntityGameTest {
    private static final String BATCH = "armsEntity";
    private static final ResourceLocation FRAME =
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "regular");

    private ArmsEntityGameTest() {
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

    private static ArmsEntity spawnOnSupport(ServerLevel level, BlockPos support, float yaw) {
        Vector3f center = new Vector3f(support.getX() + 0.5f,
                MechaBodyPreset.controllerCenterYFromFeet(support.getY() + 1), support.getZ() + 0.5f);
        return ArmsEntity.spawn(level, FRAME, center, yaw);
    }

    private static String entryWaitDetail(ServerLevel level, UUID coreId, ArmsCore core) {
        var physics = SparkLevel.getPhysicsLevel(level);
        return "（已登记=" + (MechaCoreRegistry.get(level, coreId) == core)
                + "，游戏时间=" + level.getGameTime()
                + "，物理 tick=" + physics.getTickCount()
                + "，累计掉步=" + physics.getSkippedRequests()
                + "，每 tick " + physics.getDynamicRepeat() + " 步）";
    }

    private static void assertDisposed(GameTestHelper helper, ServerLevel level, UUID coreId,
                                       ArmsEntity shell, ArmsCore core, String message) {
        helper.assertTrue(MechaCoreRegistry.get(level, coreId) == null
                        && core.disposeBody().isDone(),
                message + "：核心");
        helper.assertTrue(shell.isRemoved() && shell.getControlledArmsCore() == null,
                message + "：壳");
    }

    /**
     * 服务端主线程验证实体存档、同刻修改、重载时的安装序以及致命伤清理。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 1600)
    public static void shellOwnsCorePersistsAndDies(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(68, 159, -84);
        ChunkPos supportChunk = new ChunkPos(support);
        boolean wasForced = level.getForcedChunks().contains(supportChunk.toLong());
        level.setChunkForced(supportChunk.x, supportChunk.z, true);
        Map<BlockPos, BlockState> previous = buildStonePad(level, support);
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();

        var shellRef = new AtomicReference<ArmsEntity>();
        var coreRef = new AtomicReference<ArmsCore>();
        var coreIdRef = new AtomicReference<UUID>();
        var rootPartIdRef = new AtomicReference<UUID>();
        var partIdsRef = new AtomicReference<Set<UUID>>();
        var installed = new AtomicReference<List<UUID>>();
        var savedTag = new AtomicReference<CompoundTag>();
        var savedHealth = new AtomicReference<Float>();
        var restoredShell = new AtomicReference<ArmsEntity>();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待无人壳落脚地板刷新");
                })
                .thenExecute(() -> {
                    ArmsEntity shell = spawnOnSupport(level, support, 90f);
                    ArmsCore core = shell.getControlledArmsCore();
                    UUID coreId = shell.getCoreId();
                    shellRef.set(shell);
                    coreRef.set(core);
                    coreIdRef.set(coreId);
                    rootPartIdRef.set(core.getCorePart().uuid);
                    partIdsRef.set(Set.copyOf(core.getPartMap().keySet()));
                    installed.set(core.getTopology().nodes().stream().map(part -> part.uuid).toList());

                    helper.assertTrue(core.getAssemblyId().equals(coreId), "壳拥有的核心 UUID 应与实体身份一致");
                    helper.assertTrue(MechaCoreRegistry.get(level, coreId) == core, "新实体核心应登记在该维度");
                    helper.assertTrue(Math.abs(shell.getMaxHealth() - 500.0f) < 1.0e-4f
                                    && Math.abs(shell.getHealth() - 500.0f) < 1.0e-4f,
                            "无人壳的测试生命值应为 500，实际 " + shell.getHealth() + " / " + shell.getMaxHealth());
                    helper.assertTrue(shell.noPhysics && shell.isNoGravity() && !shell.shouldCreateDefaultPhysicsBody(),
                            "无人壳不建默认物理体，也不由原版重力/位移推动");
                    float beforeHurt = shell.getHealth();
                    shell.invulnerableTime = 0;
                    helper.assertTrue(shell.hurt(level.damageSources().generic(), 3f)
                                    && Math.abs(shell.getHealth() - (beforeHurt - 3f)) < 0.001f,
                            "真实原版伤害应改变壳的生命值");
                })
                .thenWaitUntil(() -> helper.assertTrue(coreRef.get().isInLevel(),
                        "等待无人壳核心入世" + entryWaitDetail(level, coreIdRef.get(), coreRef.get())))
                .thenExecuteAfter(5, () -> {
                    ArmsEntity shell = shellRef.get();
                    UUID coreId = coreIdRef.get();
                    ArmsCore live = coreRef.get();
                    live.setAssemblyName("shell-save");
                    live.getCorePart().setStaleness(0.5f);
                    assertSpawnBody(helper, shell, coreId, installed.get());
                    CompoundTag tag = new CompoundTag();
                    helper.assertTrue(shell.save(tag), "实体应能保存自身 NBT");
                    helper.assertTrue(!tag.contains("ArmsCoreSnapshot") && !tag.contains("ArmsCoreId"),
                            "机体只能有一处存档来源");
                    var disk = tag.getCompound("neoforge:attachments").getCompound(ArmsEntities.ARMS_BODY.getId().toString());
                    var data = ArmsBodyData.DISK_CODEC.parse(NbtOps.INSTANCE, disk).getOrThrow();
                    helper.assertTrue(data.assemblyId().equals(coreId) && data.corePartId().equals(rootPartIdRef.get()),
                            "机体和核心部件身份必须同时落盘");
                    helper.assertTrue(data.name().equals("shell-save") && data.parts().stream().anyMatch(
                            part -> part.uuid.equals(data.corePartId().toString()) && part.staleness == 0.5f),
                            "实体写盘应立即取得改名与做旧值");
                    helper.assertTrue(data.parts().stream().map(part -> UUID.fromString(part.uuid)).toList().equals(installed.get()),
                            "实体存档须保留安装序");
                    savedTag.set(tag.copy());
                    savedHealth.set(shell.getHealth());
                    shell.discard();
                })
                .thenWaitUntil(() -> assertDisposed(helper, level, coreIdRef.get(), shellRef.get(), coreRef.get(),
                        "移除壳应注销核心并等待物理资源释放"))
                .thenExecute(() -> {
                    UUID coreId = coreIdRef.get();
                    ArmsEntity restored = new ArmsEntity(ArmsEntities.ARMS_ENTITY.get(), level);
                    restored.load(savedTag.get());
                    helper.assertTrue(coreId.equals(restored.getCoreId()), "读档后应保留原装配体 UUID");
                    assertSpawnBody(helper, restored, coreId, installed.get());
                    var beforeEntry = new CompoundTag();
                    helper.assertTrue(restored.save(beforeEntry), "读档后的壳应可再次保存");
                    var key = ArmsEntities.ARMS_BODY.getId().toString();
                    helper.assertTrue(beforeEntry.getCompound("neoforge:attachments").getCompound(key)
                                    .equals(savedTag.get().getCompound("neoforge:attachments").getCompound(key)),
                            "入世前存盘应保留完整附件");
                    helper.assertTrue(level.addFreshEntity(restored), "读档后的壳应能加入服务端维度");
                    restoredShell.set(restored);
                })
                .thenWaitUntil(() -> {
                    ArmsEntity shellAfter = restoredShell.get();
                    helper.assertTrue(shellAfter != null, "等待实体读档和入场");
                    ArmsCore rebuilt = shellAfter.getControlledArmsCore();
                    helper.assertTrue(rebuilt != null && rebuilt != coreRef.get(),
                            "读档应重建新的运行期核心，而不是复用已释放实例");
                    helper.assertTrue(rebuilt.isInLevel(),
                            "读档核心应在服务端物理空间就绪后重新入世" + entryWaitDetail(level, coreIdRef.get(), rebuilt));
                })
                .thenExecute(() -> {
                    UUID coreId = coreIdRef.get();
                    ArmsEntity shellAfter = restoredShell.get();
                    ArmsCore rebuilt = shellAfter.getControlledArmsCore();
                    helper.assertTrue(MechaCoreRegistry.get(level, coreId) == rebuilt,
                            "重载后维度内只能登记一份同 UUID 核心");
                    helper.assertTrue(rebuilt.getCorePart().uuid.equals(rootPartIdRef.get())
                                    && Set.copyOf(rebuilt.getPartMap().keySet()).equals(partIdsRef.get()),
                            "重载应保持核心零件与成员 UUID");
                    helper.assertTrue(rebuilt.getTopology().nodes().stream().map(part -> part.uuid).toList().equals(installed.get())
                            && rebuilt.getAssemblyName().equals("shell-save"), "重载应保持机体名称与成员安装序");
                    helper.assertTrue(Math.abs(shellAfter.getHealth() - savedHealth.get()) < 0.001f,
                            "读档应保留壳的真实生命值");
                    shellAfter.invulnerableTime = 0;
                    shellAfter.setHealth(1f);
                    helper.assertTrue(shellAfter.hurt(level.damageSources().generic(), 5f)
                                    && shellAfter.isDeadOrDying(),
                            "致命伤应进入原版死亡流程");
                    helper.assertTrue(MechaCoreRegistry.get(level, coreId) == null,
                            "死亡时应立即注销运行期核心");
                    helper.assertTrue(!shellAfter.hasData(ArmsEntities.ARMS_BODY), "死亡的壳不能携带机体附件");
                })
                .thenWaitUntil(() -> {
                    ArmsEntity shellAfter = restoredShell.get();
                    helper.assertTrue(shellAfter.isRemoved() && shellAfter.getControlledArmsCore() == null,
                            "死亡动画结束后应移除壳且不留下运行期核心引用");
                })
                .thenExecute(() -> {
                    previous.forEach(level::setBlockAndUpdate);
                    if (!wasForced) level.setChunkForced(supportChunk.x, supportChunk.z, false);
                })
                .thenSucceed();
    }

    /**
     * 服务端主线程核对运行中和待恢复的壳在开始追踪时发送的机体。
     * @param helper 当前测试场景
     * @param shell 发送生成数据的实体
     * @param coreId 初次绑定的装配体身份
     * @param installed 初次绑定时按安装序排列的零件身份
     */
    private static void assertSpawnBody(GameTestHelper helper, ArmsEntity shell, UUID coreId, List<UUID> installed) {
        var spawn = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
        try {
            shell.writeSpawnData(spawn);
            helper.assertTrue(spawn.readVarInt() == ArmsEntity.SPAWN_DATA_VERSION
                    && coreId.equals(spawn.readUUID()) && spawn.readBoolean(), "开始追踪应发送当前机体身份");
            var payload = spawn.readNbt();
            helper.assertTrue(payload != null && payload.getList("parts", net.minecraft.nbt.Tag.TAG_COMPOUND)
                    .stream().noneMatch(part -> ((CompoundTag) part).contains("kind")), "生成包不能含存档种类标记");
            var body = ArmsBodyData.codec(false).parse(NbtOps.INSTANCE, payload).getOrThrow();
            var initial = AssemblySync.readValues(spawn);
            helper.assertTrue(!spawn.isReadable() && body.name().equals("shell-save")
                    && body.parts().stream().map(p -> UUID.fromString(p.uuid)).toList().equals(installed)
                    && initial.stream().anyMatch(v -> v.id() == ArmsCore.DATA_POS.id())
                    && initial.stream().anyMatch(v -> v.id() == ArmsCore.DATA_YAW.id()),
                    "生成包应携带追踪时的完整成员顺序、名称和位姿");
            if (shell.getControlledArmsCore() == null) {
                var center = new org.joml.Vector3f((float) shell.getX(),
                        (float) (shell.getY() + MechaBodyPreset.HALF_TOTAL), (float) shell.getZ());
                helper.assertTrue(initial.size() == 2
                                && initial.stream().anyMatch(v -> v.id() == ArmsCore.DATA_POS.id() && center.equals(v.value()))
                                && initial.stream().anyMatch(v -> v.id() == ArmsCore.DATA_YAW.id()
                                && ((net.minecraft.core.Rotations) v.value()).getY() == shell.getYRot()),
                        "机体入场前的生成初值应为宿主脚底换算的中心与当前偏航");
            }
        } finally {
            spawn.release();
        }
    }

    /**
     * 服务端主线程用同一玩家身份走自动存盘、登出存盘和重新入场，覆盖混装成员及其子零件声明序。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = BATCH)
    public static void playerBodySurvivesLogoutAndRebind(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        GameProfile profile = new GameProfile(UUID.randomUUID(), "arms-test");
        FakePlayer first = new FakePlayer(level, profile);
        FakePlayer next = new FakePlayer(level, profile);
        var host = (IArmsHost) first;
        var newHost = (IArmsHost) next;
        var id = UUID.randomUUID();
        ArmsCore core = ArmsCore.fromFrame(level, id, ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "m18_exosuit"),
                new Transform());
        try {
            helper.assertTrue(!first.hasData(ArmsEntities.ARMS_BODY), "普通玩家不应具有默认机体");
            host.setControlledArmsCore(core);
            helper.assertTrue(MechaCoreRegistry.addServer(core, first.getId()), "应能登记测试机体");
            var order = core.getTopology().nodes().stream().map(part -> part.uuid).toList();
            var children = core.getTopology().nodes().stream().map(part -> List.copyOf(part.subParts.keySet())).toList();
            core.setAssemblyName("auto-save");
            var auto = first.saveWithoutId(new CompoundTag());
            var body = ArmsBodyData.DISK_CODEC.parse(NbtOps.INSTANCE, auto.getCompound("neoforge:attachments")
                    .getCompound(ArmsEntities.ARMS_BODY.getId().toString())).getOrThrow();
            helper.assertTrue(body.assemblyId().equals(id) && body.name().equals("auto-save")
                            && body.parts().stream().map(part -> UUID.fromString(part.uuid)).toList().equals(order),
                    "玩家自动存盘应采集当前名称和有序混装成员");
            core.setAssemblyName("logout");
            ArmsCoreServerEvents.onPlayerLoggedOut(new PlayerEvent.PlayerLoggedOutEvent(first));
            helper.assertTrue(MechaCoreRegistry.get(level, id) == null && host.getControlledArmsCore() == null,
                    "登出应释放维度登记和双向绑定");
            next.load(first.saveWithoutId(new CompoundTag()));
            var pending = next.getExistingDataOrNull(ArmsEntities.ARMS_BODY);
            helper.assertTrue(pending != null && pending.name().equals("logout") && newHost.getControlledArmsCore() == null,
                    "登出后写盘应保留最后修改，反序列化不能创建运行核心");
            var join = new EntityJoinLevelEvent(next, level);
            ArmsCoreServerEvents.onPlayerJoinLevel(join);
            ArmsCore restored = newHost.getControlledArmsCore();
            ArmsCoreServerEvents.onPlayerJoinLevel(join);
            helper.assertTrue(restored != null && restored != core && restored == MechaCoreRegistry.get(level, id)
                            && restored == newHost.getControlledArmsCore() && restored.getHost() == newHost,
                    "重新入场应只恢复一个同身份机体");
            helper.assertTrue(restored.getTopology().nodes().stream().map(part -> part.uuid).toList().equals(order)
                            && restored.getTopology().nodes().stream().map(part -> List.copyOf(part.subParts.keySet()))
                            .toList().equals(children), "玩家重连须保留零部件顺序");
            MechaCoreRegistry.removeServer(restored);
            helper.assertTrue(!next.hasData(ArmsEntities.ARMS_BODY), "主动注销不能残留待恢复的附件");
        } finally {
            host.releaseArmsBody(false);
            newHost.releaseArmsBody(false);
            core.disposeBody();
            first.discard();
            next.discard();
        }
        helper.succeed();
    }

    /**
     * 服务端主线程验证换维度、末地返回和两种死亡规则只交接一份机体。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = BATCH)
    public static void playerBodyFollowsWorldAndClone(GameTestHelper helper) {
        var level = helper.getLevel();
        var nether = level.getServer().getLevel(Level.NETHER);
        var profile = new GameProfile(UUID.randomUUID(), "arms-clone");
        var first = new FakePlayer(level, profile);
        var endReturn = new FakePlayer(level, profile);
        var kept = new FakePlayer(level, profile);
        var dropped = new FakePlayer(level, profile);
        var keep = level.getGameRules().getRule(GameRules.RULE_KEEPINVENTORY);
        boolean initial = keep.get();
        UUID id = UUID.randomUUID();
        var core = ArmsCore.fromFrame(level, id, FRAME, new Transform());
        try {
            ArmsCore.bindHostOf(first, core);
            helper.assertTrue(MechaCoreRegistry.addServer(core, first.getId()), "跨维度测试机体登记失败");
            core.setAssemblyName("travel");
            first.setServerLevel(nether);
            ArmsCoreServerEvents.onPlayerJoinLevel(new EntityJoinLevelEvent(first, nether));
            var moved = ((IArmsHost) first).getControlledArmsCore();
            helper.assertTrue(moved != null && moved != core && moved.getLevel() == nether
                            && moved.getAssemblyName().equals("travel") && MechaCoreRegistry.get(level, id) == null
                            && MechaCoreRegistry.get(nether, id) == moved, "跨维度只能在目标世界登记机体");

            moved.setAssemblyName("end");
            endReturn.restoreFrom(first, true);
            ArmsCoreServerEvents.onPlayerJoinLevel(new EntityJoinLevelEvent(endReturn, level));
            var returned = ((IArmsHost) endReturn).getControlledArmsCore();
            helper.assertTrue(returned != null && returned.getAssemblyName().equals("end")
                            && returned == MechaCoreRegistry.get(level, id) && MechaCoreRegistry.get(nether, id) == null
                            && !first.hasData(ArmsEntities.ARMS_BODY), "非死亡克隆应由框架交接最新附件");

            keep.set(true, level.getServer());
            returned.setAssemblyName("kept");
            kept.restoreFrom(endReturn, false);
            ArmsCoreServerEvents.onPlayerJoinLevel(new EntityJoinLevelEvent(kept, level));
            var after = ((IArmsHost) kept).getControlledArmsCore();
            helper.assertTrue(after != null && after != returned && after == MechaCoreRegistry.get(level, id)
                            && after.getAssemblyName().equals("kept") && !endReturn.hasData(ArmsEntities.ARMS_BODY),
                    "保留物品时机体应随玩家重建");

            keep.set(false, level.getServer());
            dropped.restoreFrom(kept, false);
            ArmsCoreServerEvents.onPlayerJoinLevel(new EntityJoinLevelEvent(dropped, level));
            helper.assertTrue(!dropped.hasData(ArmsEntities.ARMS_BODY) && !kept.hasData(ArmsEntities.ARMS_BODY)
                            && MechaCoreRegistry.get(level, id) == null, "掉落物品时不能从机体附件复活");
        } finally {
            keep.set(initial, level.getServer());
            for (var player : List.of(first, endReturn, kept, dropped)) {
                ((IArmsHost) player).releaseArmsBody(false);
                player.discard();
            }
            core.disposeBody();
        }
        helper.succeed();
    }

    /**
     * 服务端主线程直接挂载独立身体数据，验证无机体、待入场和恢复后的壳。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = BATCH)
    public static void entityRestoresFromAttachmentOnly(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var shell = new ArmsEntity(ArmsEntities.ARMS_ENTITY.get(), level);
        var spawn = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            shell.writeSpawnData(spawn);
            helper.assertTrue(spawn.readVarInt() == ArmsEntity.SPAWN_DATA_VERSION && spawn.readUUID().equals(net.minecraft.Util.NIL_UUID)
                            && !spawn.readBoolean() && !spawn.isReadable() && !shell.hasData(ArmsEntities.ARMS_BODY),
                    "空壳没有机体时只发送缺席标记且不创建附件");
            UUID id = UUID.randomUUID();
            var core = ArmsCore.fromFrame(level, id, FRAME, new Transform());
            var order = core.getTopology().nodes().stream().map(part -> part.uuid).toList();
            try {
                core.setAssemblyName("shell-save");
                shell.setData(ArmsEntities.ARMS_BODY, new ArmsBodyData(core));
            } finally {
                core.disposeBody();
            }
            shell.setPos(4, 64, -3);
            shell.setYRot(90f);
            helper.assertTrue(id.equals(shell.getCoreId()) && shell.getControlledArmsCore() == null,
                    "附件在入场前应独立提供机体身份");
            assertSpawnBody(helper, shell, id, order);
            shell.setPos(Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 1, 2))));
            helper.assertTrue(level.addFreshEntity(shell), "直接挂载附件的实体应能入场");
            ArmsCore restored = shell.getControlledArmsCore();
            helper.assertTrue(restored != null && restored.getAssemblyId().equals(id)
                            && restored.getTopology().nodes().stream().map(part -> part.uuid).toList().equals(order),
                    "附件应独立恢复装配体身份与安装序");
        } finally {
            spawn.release();
            shell.discard();
        }
        helper.succeed();
    }

    /**
     * 服务端主线程只运行实体生成包的读写与增量入队，验证协议边界和镜像的身份校验。
     * @param helper 当前测试场景
     */
    @GameTest(template = "empty_platform", batch = BATCH)
    public static void entitySpawnQueuesOnlyMatchingDeltas(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var sender = new ArmsEntity(ArmsEntities.ARMS_ENTITY.get(), level);
        var receiver = new ArmsEntity(ArmsEntities.ARMS_ENTITY.get(), level);
        var packet = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        var id = UUID.randomUUID();
        var delta = new ArmsAssemblySyncPayload(receiver.getId(), new AssemblySync(id, List.of()), List.of(), List.of(), false);
        try {
            helper.assertTrue(!receiver.queueClientDelta(delta), "增量不能单独触发镜像创建");
            packet.writeVarInt(ArmsEntity.SPAWN_DATA_VERSION + 1);
            try {
                receiver.readSpawnData(packet);
                helper.fail("生成包应拒绝不匹配的协议版本");
            } catch (IllegalArgumentException expected) {
                helper.assertTrue(!receiver.queueClientDelta(delta), "无效生成包不能开启增量队列");
            }
            packet.clear();
            var core = ArmsCore.fromFrame(level, id, FRAME, new Transform());
            try {
                sender.setData(ArmsEntities.ARMS_BODY, new ArmsBodyData(core));
            } finally {
                core.disposeBody();
            }
            sender.writeSpawnData(packet);
            receiver.readSpawnData(packet);
            var other = new ArmsAssemblySyncPayload(receiver.getId(), new AssemblySync(UUID.randomUUID(), List.of()),
                    List.of(), List.of(), false);
            helper.assertTrue(!packet.isReadable() && receiver.queueClientDelta(delta) && !receiver.queueClientDelta(other)
                            && receiver.getControlledArmsCore() == null && !receiver.hasData(ArmsEntities.ARMS_BODY),
                    "生成包解码仅按身份暂存后续增量，不创建机体或持久化附件");
        } finally {
            packet.release();
            sender.discard();
            receiver.discard();
        }
        helper.succeed();
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 600)
    public static void debugEntitySpawnCreatesManagedShell(GameTestHelper helper) throws Exception {
        ServerLevel level = helper.getLevel();
        BlockPos feet = helper.absolutePos(new BlockPos(2, 1, 2));
        Vec3 position = new Vec3(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
        CommandSourceStack source = level.getServer().createCommandSourceStack()
                .withLevel(level).withPosition(position).withRotation(new Vec2(0f, 60f)).withPermission(4);
        int result = level.getServer().getCommands().getDispatcher()
                .execute("arms entity spawn arms_core:regular", source);
        helper.assertTrue(result == 1, "调试命令应成功生成一台无人壳，实际返回值 " + result);
        var shells = level.getEntitiesOfClass(ArmsEntity.class, new AABB(feet).inflate(4.0));
        helper.assertTrue(shells.size() == 1, "命令应只生成一个 ArmsEntity，实际 " + shells.size());
        ArmsEntity shell = shells.getFirst();
        ArmsCore core = shell.getControlledArmsCore();
        helper.assertTrue(core != null && MechaCoreRegistry.get(level, shell.getCoreId()) == core,
                "命令生成的壳应绑定并登记自己的核心");
        helper.assertTrue(Math.abs(shell.getYRot() - 60f) < 0.001f, "壳初始偏航应取命令源朝向");
        helper.assertTrue(Math.abs(shell.getY() - (feet.getY())) < 0.01, "壳的实体位置应为脚底基准");
        shell.discard();
        helper.startSequence()
                .thenWaitUntil(() -> assertDisposed(helper, level, core.getAssemblyId(), shell, core,
                        "注销后命令生成的壳和核心都应被清理"))
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 2000)
    public static void spawnedShellWalksAndCarriesHost(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(12, 159, 12);
        Map<BlockPos, BlockState> previous = new HashMap<>();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                BlockPos block = support.offset(dx, 0, dz);
                previous.put(block, level.getBlockState(block));
                level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
            }
        }
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();
        float feet = support.getY() + 1f;
        Vector3f center = new Vector3f(12.5f, feet + MechaBodyPreset.HALF_TOTAL, 12.5f);
        var shellRef = new AtomicReference<ArmsEntity>();
        var coreRef = new AtomicReference<ArmsCore>();
        var coreIdRef = new AtomicReference<UUID>();
        var moved = new CompletableFuture<Boolean>();
        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待自建地板刷新");
                })
                .thenExecute(() -> {
                    ArmsEntity shell = ArmsEntity.spawn(level, FRAME, center, 0f);
                    shellRef.set(shell);
                    coreRef.set(shell.getControlledArmsCore());
                    coreIdRef.set(shell.getCoreId());
                })
                .thenWaitUntil(() -> helper.assertTrue(coreRef.get().isInLevel(),
                        "等待无人壳核心在自建地板入世" + entryWaitDetail(level, coreIdRef.get(), coreRef.get())))
                .thenExecute(() -> {
                    ArmsCore core = coreRef.get();
                    core.writeConditionSnapshot(MechaConditionSnapshot.builder()
                            .moveWorld(new WorldDirection(0, 1)).build());
                    physics.submitDelayedTask(PPhase.POST, 40, () -> {
                        // 物理线程核对第 40 步的真实位置，同步位姿只在主线程按刻刷新。
                        moved.complete(core.getRootSubPart().body.getPhysicsLocation(null).z > center.z + 0.1f);
                        return null;
                    });
                })
                .thenWaitUntil(() -> helper.assertTrue(moved.isDone(), "等待 40 个物理步完成"))
                .thenExecute(() -> {
                    ArmsEntity shell = shellRef.get();
                    ArmsCore core = coreRef.get();
                    helper.assertTrue(moved.join(), "无人壳核心应能由服务端输入驱动前进，当前根 z="
                            + core.getRootSubPart().getPosition().z);
                    var synced = core.getSyncedData().get(ArmsCore.DATA_POS);
                    helper.assertTrue(Math.abs(shell.getZ() - synced.z) < 1e-4,
                            "服务端壳位置应来自核心同 tick 同步采样");
                    helper.assertTrue(Math.abs(shell.getY() - (synced.y - MechaBodyPreset.HALF_TOTAL)) < 1e-4,
                            "服务端壳脚底应为探针中心减 HALF_TOTAL");
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        coreRef.get().getMechaControl().getBody().getLastAppliedForce().lengthSquared() > 1.0e-4f,
                        "有效控制应产生主动行走力"))
                .thenExecute(() -> {
                    ArmsCore core = coreRef.get();
                    helper.assertTrue(core.getControllerSubsystem().isActive()
                                    && !core.getBodyPhysics().rootConstraint().isSuspended(),
                            "有效中枢应保持根约束接合");
                    core.getControllerSubsystem().setActive(false);
                })
                .thenWaitUntil(() -> {
                    ArmsCore core = coreRef.get();
                    var body = core.getMechaControl().getBody();
                    helper.assertTrue(core.getBodyPhysics().rootConstraint().isSuspended(),
                            "中枢失效后应放开根约束的六个自由度并关闭偏航伺服");
                    helper.assertTrue(body.getLastAppliedForce().lengthSquared() == 0f,
                            "中枢失效后不得继续施加行走或轮履辅助力");
                    helper.assertTrue(body.getTractionLegCount() == 0, "中枢失效后轮腿不得参与牵引");
                    helper.assertTrue(body.getLastEffectiveLoad() == 0d, "中枢失效后不得生成主动附着载荷");
                })
                .thenExecute(() -> coreRef.get().getControllerSubsystem().setActive(true))
                .thenWaitUntil(() -> {
                    ArmsCore core = coreRef.get();
                    helper.assertTrue(!core.getBodyPhysics().rootConstraint().isSuspended(),
                            "中枢恢复后应重新接回根约束与偏航伺服");
                    helper.assertTrue(core.getMechaControl().getBody().getLastAppliedForce().lengthSquared() > 1.0e-4f,
                            "中枢恢复后应按当前连续输入重新施加行走力");
                })
                .thenExecute(() -> {
                    ArmsCore core = coreRef.get();
                    core.writeConditionSnapshot(MechaConditionSnapshot.EMPTY);
                    MechaCoreRegistry.removeServer(core);
                })
                .thenWaitUntil(() -> assertDisposed(helper, level, coreIdRef.get(), shellRef.get(), coreRef.get(),
                        "走行验证结束应清理核心与壳"))
                .thenExecute(() -> previous.forEach(level::setBlockAndUpdate))
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 4000)
    public static void incomingHitRoutesThroughSubPartThenDeliversToShell(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(100, 159, -84);
        Map<BlockPos, BlockState> previous = buildStonePad(level, support);
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();

        var shellRef = new AtomicReference<ArmsEntity>();
        var coreRef = new AtomicReference<ArmsCore>();
        var coreIdRef = new AtomicReference<UUID>();
        var target = new AtomicReference<TargetHitBox>();
        var durabilityBefore = new AtomicReference<Float>();
        var healthBefore = new AtomicReference<Float>();

        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待受击验证地板刷新");
                })
                .thenExecute(() -> {
                    ArmsEntity shell = spawnOnSupport(level, support, 0f);
                    shellRef.set(shell);
                    coreRef.set(shell.getControlledArmsCore());
                    coreIdRef.set(shell.getCoreId());
                })
                .thenWaitUntil(() -> helper.assertTrue(coreRef.get().isInLevel(),
                        "等待无人壳核心入世并进入物理快照" + entryWaitDetail(level, coreIdRef.get(), coreRef.get())))
                .thenExecuteAfter(20, () -> {
                    ArmsEntity shell = shellRef.get();
                    ArmsCore core = coreRef.get();
                    TargetHitBox chest = findHitBox(core, "ChestHitBox");
                    helper.assertTrue(chest != null, "regular 素体应有可命中的 ChestHitBox");
                    target.set(chest);
                    Vec3 aim = chest.hitBox().point(1f);
                    // 从正南向胸箱中心发射一根未入世的箭。伤害来源提供投射物起点与速度，
                    // BFHitResolver.searchRay 会据此构造复检射线；箭本身不参与飞行或重力。
                    Arrow arrow = new Arrow(EntityType.ARROW, level);
                    arrow.setPos(aim.add(0.0, 0.0, 2.0));
                    arrow.setDeltaMovement(new Vec3(0.0, 0.0, -1.0));
                    DamageSource source = level.damageSources().arrow(arrow, null);
                    var projectileContext = chest.subPart().createContextFromVanilla(source, 6f);
                    helper.assertTrue(projectileContext.hitVelocity().z < -1.0
                                    && Math.abs(projectileContext.hitVelocity().x) < 1.0e-4
                                    && Math.abs(projectileContext.hitVelocity().y) < 1.0e-4,
                            "原版投射物来源应补出飞行方向的命中速度，实际 " + projectileContext.hitVelocity());
                    Zombie attacker = new Zombie(EntityType.ZOMBIE, level);
                    attacker.setYRot(180f);
                    Vec3 view = attacker.getViewVector(1.0f);
                    var meleeContext = chest.subPart().createContextFromVanilla(
                            level.damageSources().mobAttack(attacker), 6f);
                    helper.assertTrue(meleeContext.hitVelocity().lengthSqr() > 0.5
                                    && meleeContext.hitVelocity().dot(view) > 0.99,
                            "站立近战来源应补出攻击者视线方向，不依赖攻击者位移，实际 " + meleeContext.hitVelocity());
                    durabilityBefore.set(chest.subPart().getDurability());
                    healthBefore.set(shell.getHealth());
                    shell.invulnerableTime = 0;
                    boolean accepted = shell.hurt(source, 6f);
                    helper.assertTrue(accepted, "带几何的 incoming 伤害应被协议解析并转发给零件");
                    helper.assertTrue(Math.abs(shell.getHealth() - healthBefore.get()) < 1.0e-4f,
                            "第一趟只应把伤害交给 SubPart，壳的生命值必须等零件结算后才变化");
                    helper.assertTrue(Math.abs(chest.subPart().getDurability() - durabilityBefore.get()) < 1.0e-4f,
                            "SubPart 耐久在主线程结算前不应被同步改写");
                })
                .thenExecuteAfter(2, () -> {
                    ArmsEntity shell = shellRef.get();
                    TargetHitBox chest = target.get();
                    helper.assertTrue(chest != null, "应已解析 ChestHitBox");
                    float durabilityLoss = durabilityBefore.get() - chest.subPart().getDurability();
                    float healthLoss = healthBefore.get() - shell.getHealth();
                    helper.assertTrue(durabilityLoss > 0.1f,
                            "伤害应实际消耗被命中 SubPart 的耐久，实际 " + durabilityLoss);
                    helper.assertTrue(healthLoss > 0.1f,
                            "零件结算后应把 damage 投递回壳的原版生命值，实际 " + healthLoss);
                    helper.assertTrue(Math.abs(healthLoss - durabilityLoss) < 0.02f,
                            "壳生命值损失应与零件上账的装配体伤害一致：" + healthLoss + " / " + durabilityLoss);
                    shell.discard();
                })
                .thenWaitUntil(() -> assertDisposed(helper, level, coreIdRef.get(), shellRef.get(), coreRef.get(),
                        "受击验证结束应注销核心并移除壳"))
                .thenExecute(() -> previous.forEach(level::setBlockAndUpdate))
                .thenSucceed();
    }

    @GameTest(template = "empty_platform", batch = BATCH, timeoutTicks = 2000)
    public static void destroyedSubPartRemainsResolvableAndHittable(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var terrain = physics.getTerrainManager();
        BlockPos support = new BlockPos(132, 159, -84);
        Map<BlockPos, BlockState> previous = buildStonePad(level, support);
        long afterPaving = physics.getTickCount() + physics.getDynamicRepeat();

        var shellRef = new AtomicReference<ArmsEntity>();
        var coreRef = new AtomicReference<ArmsCore>();
        var coreIdRef = new AtomicReference<UUID>();
        var target = new AtomicReference<TargetHitBox>();

        helper.startSequence()
                .thenWaitUntil(() -> {
                    var floor = terrain.getSectionForBlockPos(support);
                    helper.assertTrue(physics.getTickCount() > afterPaving && (floor == null || !floor.isBuilding()),
                            "等待残骸验证地板刷新");
                })
                .thenExecute(() -> {
                    ArmsEntity shell = spawnOnSupport(level, support, 0f);
                    shellRef.set(shell);
                    coreRef.set(shell.getControlledArmsCore());
                    coreIdRef.set(shell.getCoreId());
                })
                .thenWaitUntil(() -> helper.assertTrue(coreRef.get().isInLevel(),
                        "等待无人壳核心入世并进入物理快照" + entryWaitDetail(level, coreIdRef.get(), coreRef.get())))
                .thenExecuteAfter(20, () -> {
                    TargetHitBox chest = findHitBox(coreRef.get(), "ChestHitBox");
                    helper.assertTrue(chest != null, "regular 素体应有可命中的 ChestHitBox");
                    target.set(chest);
                    chest.subPart().setDurability(0f);
                })
                .thenWaitUntil(() -> helper.assertTrue(target.get().subPart().isDestroyed(),
                        "耐久归零后应标记为已摧毁"))
                .thenExecute(() -> {
                    ArmsEntity shell = shellRef.get();
                    ArmsCore core = coreRef.get();
                    TargetHitBox chest = target.get();
                    helper.assertTrue(!chest.subPart().isRemoved(), "已摧毁但倒计时未结束的 SubPart 仍应留在世界");
                    Vec3 aim = chest.hitBox().point(1f);
                    var resolved = core.resolveHitFor(aim.add(0.0, 0.0, 2.0), new Vec3(0.0, 0.0, -4.0));
                    helper.assertTrue(resolved != null && resolved.actualTarget() == chest.subPart(),
                            "已摧毁且命中箱仍激活的 SubPart 应继续被路由解析到");

                    Arrow arrow = new Arrow(EntityType.ARROW, level);
                    arrow.setPos(aim.add(0.0, 0.0, 2.0));
                    arrow.setDeltaMovement(new Vec3(0.0, 0.0, -1.0));
                    DamageSource source = level.damageSources().arrow(arrow, null);
                    shell.invulnerableTime = 0;
                    float healthBefore = shell.getHealth();
                    helper.assertTrue(shell.hurt(source, 6f), "命中已摧毁残骸仍应被协议接受");
                    helper.assertTrue(Math.abs(shell.getHealth() - healthBefore) < 1.0e-4f,
                            "第一趟仍只登记残骸命中，壳生命值等待零件结算后回投");
                })
                .thenExecuteAfter(2, () -> shellRef.get().discard())
                .thenWaitUntil(() -> assertDisposed(helper, level, coreIdRef.get(), shellRef.get(), coreRef.get(),
                        "残骸命中验证结束应注销核心并移除壳"))
                .thenExecute(() -> previous.forEach(level::setBlockAndUpdate))
                .thenSucceed();
    }

}
