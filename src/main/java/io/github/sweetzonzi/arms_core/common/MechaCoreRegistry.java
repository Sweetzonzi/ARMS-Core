package io.github.sweetzonzi.arms_core.common;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.event.PhysicsLevelInitEvent;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import io.github.sweetzonzi.arms_core.network.payload.ArmsAssemblySyncPayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreCreatePayload;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreRemovePayload;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.player.Player;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 装配体注册表 —— 同时服务物理步扇出与同步写包。
 * <p>
 * 对应 Machine-Max 的 {@code ObjectManager}（`common/mech/ObjectManager.java`）：它是装配体
 * 注册表而非网络类型，因此放在 {@code common/} 下。
 * <p>
 * 两张表各管一头：
 * <ul>
 *   <li>{@link #SERVER_CORES} 键为服务端 {@link ServerLevel} 对象。断线清理需要枚举
 *       「当前存在哪些维度」，而 {@code Level} 对象是现成的枚举源，不必再把维度 id
 *       反查回 Level。</li>
 *   <li>{@link #CLIENT_CORES} 为客户端单维度表（一个客户端同一时刻只在一个维度）。</li>
 * </ul>
 * <p>
 * 线程模型：注册与注销都在主线程；物理步扇出在物理线程只读遍历
 * （{@code ConcurrentHashMap} 的弱一致迭代器允许并发读，且不在遍历中做结构性修改）。
 *
 * @author Sweetzonzi
 */
public final class MechaCoreRegistry {

    private MechaCoreRegistry() {
    }

    /**
     * 服务端：Level → 装配体 UUID → 实例。
     * <p>
     * 键是 {@link ServerLevel} 对象本身而不是维度 id。这不是风格问题：客户端和服务端
     * 在同一个 JVM 里（单人游戏、以及 {@code runClient} 的集成服务端），两端各有自己的
     * {@code Level} 实例，但维度 id 相同。若按维度 id 建表，客户端换维度时的清表会把
     * 服务端同维度的表项一并删掉，表现为「换维度后服务端装配体凭空消失」。
     * <p>
     * 这与 Machine-Max 的 {@code ObjectManager.levelVehicles}（`common/mech/ObjectManager.java:45`）
     * 的做法一致：按 {@code Level} 索引，两端天然分表。
     */
    private static final Map<ServerLevel, Map<UUID, ArmsCore>> SERVER_CORES = new ConcurrentHashMap<>();
    /** 主线程独占。维度关闭时还需释放已注销、物理移除任务尚未执行的实例。 */
    private static final Map<ServerLevel, Set<ArmsCore>> RETIRING_CORES = new HashMap<>();

    /** 客户端：当前维度的装配体 UUID → 实例 */
    private static final Map<UUID, ArmsCore> CLIENT_CORES = new ConcurrentHashMap<>();

    /**
     * 客户端：由 {@link ArmsEntity} 的生成快照创建、由该实体独家拥有的只读镜像。
     * 与玩家宿主的本地核心分表，不参与输入认领、全局创建包与全局移除包。
     */
    private static final Map<UUID, ArmsCore> CLIENT_ENTITY_MIRRORS = new ConcurrentHashMap<>();

    /** 客户端定义就绪前的创建请求；期间到达的状态增量合并进初值。 */
    private static final Map<UUID, PendingClientCore> PENDING_CLIENT_CORES = new ConcurrentHashMap<>();

    private record PendingClientCore(Level level, Player player, ArmsCoreCreatePayload payload,
                                     ArmsAssemblySyncPayload.Pending sync) {}

    /** 收到未知 {@code coreId} 增量包的累计次数，用于告警节流 */
    private static final AtomicLong UNKNOWN_SYNC_COUNT = new AtomicLong();

    // ==========================================
    // 查询
    // ==========================================

    /**
     * 按所在 Level 与 UUID 取实例；两端通用。
     *
     * @return 未注册时返回 {@code null}
     */
    public static @Nullable ArmsCore get(Level level, UUID coreId) {
        if (level instanceof ServerLevel serverLevel) {
            Map<UUID, ArmsCore> inLevel = SERVER_CORES.get(serverLevel);
            return inLevel == null ? null : inLevel.get(coreId);
        }
        return level.isClientSide() ? CLIENT_CORES.get(coreId) : null;
    }

    /**
     * 取某维度当前全部实例的可遍历视图。
     * <p>
     * 物理线程每步都要遍历，因此不复制集合；返回值是并发映射的视图。
     */
    public static Iterable<ArmsCore> all(Level level) {
        if (level instanceof ServerLevel serverLevel) {
            Map<UUID, ArmsCore> inLevel = SERVER_CORES.get(serverLevel);
            return inLevel == null ? List.of() : inLevel.values();
        }
        return level.isClientSide() ? CLIENT_CORES.values() : List.of();
    }

    /**
     * 客户端主线程通知独立登记的实体镜像更新物理几何，呈现采集由客户端刻驱动。
     * @param level 已完成刚体采样的客户端维度
     */
    static void invalidateMirrorGeometry(Level level) {
        for (var core : CLIENT_ENTITY_MIRRORS.values()) {
            if (core.getLevel() == level) core.getAssemblyGeometry().invalidatePhysics();
        }
    }

    /** 客户端物理线程仅推进当前世界的实体镜像，玩家核心走宿主登记表。 */
    static void advanceEntityMirrors(Level level, float dt) {
        for (var core : CLIENT_ENTITY_MIRRORS.values()) {
            if (core.getLevel() == level) core.prePhysicsTick(dt);
        }
    }

    /** 某维度当前的实例个数。 */
    public static int size(Level level) {
        if (level instanceof ServerLevel serverLevel) {
            Map<UUID, ArmsCore> inLevel = SERVER_CORES.get(serverLevel);
            return inLevel == null ? 0 : inLevel.size();
        }
        return level.isClientSide() ? CLIENT_CORES.size() : 0;
    }

    /** 服务端已登记的全部维度（快照，可安全在遍历中注销）。 */
    public static List<ServerLevel> serverLevels() {
        return new ArrayList<>(SERVER_CORES.keySet());
    }

    /** 该服务端维度当前登记的装配体（快照）。 */
    public static List<ArmsCore> snapshot(ServerLevel level) {
        Map<UUID, ArmsCore> inLevel = SERVER_CORES.get(level);
        return inLevel == null ? List.of() : new ArrayList<>(inLevel.values());
    }

    /**
     * 客户端主线程：当前维度需要推进呈现、动画与主线程 tick 的全部核心，
     * 合并玩家宿主的本地核心和 {@link ArmsEntity} 的只读镜像。输入认领等玩家路径仍用 {@link #all(Level)}，
     * 那里不包含实体镜像。
     */
    public static Iterable<ArmsCore> clientPresentationCores(Level level) {
        if (!level.isClientSide()) return List.of();
        List<ArmsCore> cores = new ArrayList<>(CLIENT_CORES.size() + CLIENT_ENTITY_MIRRORS.size());
        for (ArmsCore core : CLIENT_CORES.values()) {
            if (core.getLevel() == level) cores.add(core);
        }
        for (ArmsCore core : CLIENT_ENTITY_MIRRORS.values()) {
            if (core.getLevel() == level) cores.add(core);
        }
        return cores;
    }

    // ==========================================
    // 服务端注册 / 注销
    // ==========================================

    /**
     * 服务端注册一个装配体。玩家宿主的装配体向该维度广播创建包；{@link ArmsEntity} 拥有的
     * 装配体以实体生成数据为创建载体，不广播独立核心包。
     * <p>
     * 创建包携带 {@code getNonDefaultValues()} 全量初值：增量包只在变化时发出，
     * 后加入的客户端否则永远看不到当前状态。
     *
     * @param core         待注册实例
     * @param hostEntityId 宿主实体 id；无实体宿主传
     *                     {@link ArmsCoreCreatePayload#NO_HOST_ENTITY}
     * @return 是否注册成功（已存在同 UUID 时返回 {@code false} 且不重复注册）
     */
    public static boolean addServer(ArmsCore core, int hostEntityId) {
        Level level = core.getLevel();
        if (!(level instanceof ServerLevel serverLevel)) {
            throw new IllegalArgumentException("addServer 只能在服务端调用");
        }
        if (inLevel(serverLevel).putIfAbsent(core.getAssemblyId(), core) != null) {
            ARMS.LOGGER.warn("[ARMS-Core] 服务端重复注册装配体 {}，忽略", core.getAssemblyId());
            return false;
        }
        // 尚未入世的身体由首个有效 tick 广播，避免把构造坐标作为客户端初始位姿。
        // ArmsEntity 拥有的核心以实体生成包为自己客户端的唯一创建载体。
        if (core.isInLevel() && !(core.getHost() instanceof ArmsEntity)) {
            PacketDistributor.sendToPlayersInDimension(serverLevel, createPayload(core, hostEntityId));
            var full = core.getSubsystemController().snapshotSyncedValues(core.getAssemblyId());
            if (full != null) PacketDistributor.sendToPlayersInDimension(serverLevel, full);
        }
        ARMS.LOGGER.info("[ARMS-Core][register] 装配体 {} 于 {}", core.getAssemblyId(), level.dimension().location());
        return true;
    }

    /**
     * 服务端注销一个装配体：先解绑宿主，再注销；玩家宿主的核心广播移除包，
     * {@link ArmsEntity} 拥有的核心随壳的移除一起消失。
     * <p>
     * <b>解绑必须在这里做。</b> 宿主实体上的绑定字段不随注册表清理而消失，若只从注册表移除，
     * 玩家仍会认为自己承载着装配体（{@code isController} 为真），而输入路径在注册表里找不到
     * 这个装配体——表现为「人成了机娘、按什么键都没反应」。客户端一侧同理，见
     * {@link ArmsCoreRemovePayload#handle}。
     *
     * @return 该 UUID 此前是否已注册
     */
    public static boolean removeServer(ArmsCore core) {
        return removeServerInternal(core, false);
    }

    /**
     * 宿主 {@link ArmsEntity} 自己正在移除时注销运行期核心；外壳的移除由原版回调负责，
     * 这里不再反向丢弃实体。
     */
    public static boolean detachOwnedServerCore(ArmsCore core) {
        return removeServerInternal(core, true);
    }

    private static boolean removeServerInternal(ArmsCore core, boolean shellAlreadyRemoving) {
        Level level = core.getLevel();
        if (!(level instanceof ServerLevel serverLevel)) {
            throw new IllegalArgumentException("removeServer 只能在服务端调用");
        }
        Map<UUID, ArmsCore> inLevel = SERVER_CORES.get(serverLevel);
        if (inLevel == null || !inLevel.remove(core.getAssemblyId(), core)) {
            return false;
        }
        IArmsHost bound = core.getHost();
        ArmsEntity shell = bound instanceof ArmsEntity entity ? entity : null;
        if (shell != null) {
            shell.setControlledArmsCore(null);
        } else {
            unbindHosts(serverLevel, core);
        }
        RETIRING_CORES.computeIfAbsent(serverLevel, ignored -> new HashSet<>()).add(core);
        core.disposeBody().thenRun(() -> {
            var retiring = RETIRING_CORES.get(serverLevel);
            if (retiring != null && retiring.remove(core) && retiring.isEmpty()) RETIRING_CORES.remove(serverLevel);
        });
        MechaInputHandler.forget(core.getAssemblyId());
        if (shell == null) {
            PacketDistributor.sendToPlayersInDimension(serverLevel,
                    new ArmsCoreRemovePayload(level.dimension(), core.getAssemblyId()));
        } else if (!shellAlreadyRemoving) {
            shell.discardFromCoreRemoval();
        }
        ARMS.LOGGER.info("[ARMS-Core][unregister] 装配体 {} 于 {}", core.getAssemblyId(), level.dimension().location());
        return true;
    }

    /** 解绑该维度内所有承载着 {@code core} 的玩家。 */
    private static void unbindHosts(ServerLevel level, ArmsCore core) {
        for (ServerPlayer player : level.players()) {
            if (player instanceof IArmsHost host && host.getControlledArmsCore() == core) {
                host.setControlledArmsCore(null);
            }
        }
    }

    /** 解绑该维度内承载着任一 {@code cores} 的玩家，用于维度卸载路径。 */
    private static void unbindHosts(ServerLevel level, List<ArmsCore> cores) {
        for (ServerPlayer player : level.players()) {
            if (!(player instanceof IArmsHost host)) continue;
            ArmsCore controlled = host.getControlledArmsCore();
            // 仅驾驶 MM 载具的玩家没有机体。不可变快照不接受 contains(null)。
            if (controlled != null && cores.contains(controlled)) host.setControlledArmsCore(null);
        }
    }

    /** 服务端某个 Level 卸载时清理它自己的表项，不广播（连接已经不在了）。 */
    public static void clearLevel(Level level) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        Map<UUID, ArmsCore> removed = SERVER_CORES.remove(serverLevel);
        var retiring = RETIRING_CORES.remove(serverLevel);
        if (removed != null) {
            for (ArmsCore core : removed.values()) {
                IArmsHost bound = core.getHost();
                if (bound != null) bound.setControlledArmsCore(null);
                core.disposeBodyAfterWorldClosed();
            }
        }
        if (retiring != null) retiring.forEach(ArmsCore::disposeBodyAfterWorldClosed);
        if (removed != null && !removed.isEmpty()) {
            ARMS.LOGGER.info("[ARMS-Core] 清理维度 {} 的 {} 个装配体",
                    level.dimension().location(), removed.size());
        }
    }

    /**
     * Level 卸载的统一入口。
     * <p>
     * <b>只清理被卸载的那个 Level 实例</b>，不做「按端整体清空」：客户端与服务端同处一个
     * JVM，客户端换维度时会卸载旧的 {@code ClientLevel}，若此时顺手清掉服务端的表，
     * 服务端的装配体会凭空消失（本类的 {@link #SERVER_CORES} 注释记录了这个坑）。
     * 客户端那一侧同理，只需要清掉自己这一个 {@code Level} 的条目。
     * <p>
     * 客户端清空后由服务端补发的创建包重新填充：服务端在玩家换维度、重生、登录时都会
     * 遍历该维度注册表逐个发创建包，因此客户端不需要额外的反向请求包。
     */
    public static void onLevelUnload(Level level) {
        if (level.isClientSide()) {
            clearClient();
            return;
        }
        if (level instanceof ServerLevel serverLevel) {
            List<ArmsCore> cores = snapshot(serverLevel);
            unbindHosts(serverLevel, cores);
            for (ArmsCore core : cores) {
                MechaInputHandler.forget(core.getAssemblyId());
            }
        }
        clearLevel(level);
    }

    // ==========================================
    // 客户端注册 / 注销
    // ==========================================

    /** 客户端注册由创建包构造的实例（不广播）。 */
    public static void addClient(ArmsCore core) {
        try {
            core.enterClientBody();
        } catch (RuntimeException failure) {
            core.disposeBody();
            throw failure;
        }
        ArmsCore previous = CLIENT_CORES.put(core.getAssemblyId(), core);
        if (previous != null && previous != core) previous.disposeBody();
    }

    /**
     * 客户端注销实例。
     *
     * @return 该 UUID 此前是否已注册或有待创建请求
     */
    public static boolean removeClient(Level level, UUID coreId) {
        if (!level.isClientSide()) return false;
        boolean pending = PENDING_CLIENT_CORES.remove(coreId) != null;
        ArmsCore removed = CLIENT_CORES.remove(coreId);
        if (removed != null) removed.disposeBody();
        return removed != null || pending;
    }

    /**
     * 客户端换维度 / 重连时清空本地表。
     * <p>
     * 清空后由服务端补发的创建包重新填充：服务端在玩家换维度、重生、登录时都会
     * 遍历该维度注册表逐个发创建包，因此客户端不需要额外的反向请求包。
     */
    public static void clearClient() {
        PENDING_CLIENT_CORES.clear();
        CLIENT_CORES.values().forEach(ArmsCore::disposeBody);
        CLIENT_CORES.clear();
        CLIENT_ENTITY_MIRRORS.values().forEach(core -> {
            IArmsHost bound = core.getHost();
            if (bound instanceof ArmsEntity) bound.setControlledArmsCore(null);
            core.disposeBody();
        });
        CLIENT_ENTITY_MIRRORS.clear();
    }

    /** 客户端：为一台 ArmsEntity 登记它自建并独占的只读镜像。 */
    public static void addClientEntityMirror(ArmsEntity owner, ArmsCore mirror) {
        if (!owner.level().isClientSide) throw new IllegalArgumentException("实体镜像只能注册在客户端");
        if (!owner.getAssemblyId().equals(mirror.getAssemblyId())) {
            throw new IllegalArgumentException("镜像 UUID 与实体拥有的核心不一致");
        }
        try {
            mirror.enterClientBody();
        } catch (RuntimeException failure) {
            mirror.disposeBody();
            throw failure;
        }
        ArmsCore previous = CLIENT_ENTITY_MIRRORS.put(mirror.getAssemblyId(), mirror);
        if (previous != null && previous != mirror) previous.disposeBody();
    }

    /** 客户端：仅当记录仍是该镜像时移除并释放它。 */
    public static boolean removeClientEntityMirror(Level level, UUID coreId, ArmsCore expected) {
        if (!level.isClientSide()) return false;
        if (!CLIENT_ENTITY_MIRRORS.remove(coreId, expected)) return false;
        expected.disposeBody();
        return true;
    }

    /** 暂存最新完整快照，核心与成员均就绪后才允许创建客户端装配体。 */
    public static void queueClientSnapshot(ArmsCoreCreatePayload payload, Player player) {
        PENDING_CLIENT_CORES.put(payload.coreId(), new PendingClientCore(player.level(), player, payload,
                new ArmsAssemblySyncPayload.Pending()));
    }

    /** 将延迟创建期间的增量合并到待应用初值，返回是否已接收该增量。 */
    public static boolean queuePendingSync(Level level, ArmsAssemblySyncPayload payload) {
        PendingClientCore pending = PENDING_CLIENT_CORES.get(payload.common().assemblyId());
        if (pending == null || pending.level() != level) return false;
        pending.sync().merge(payload);
        return true;
    }

    /** 客户端主线程在定义发布后消费创建请求，避免暴露没有核心的实例。 */
    public static void flushClientSnapshots(Level level) {
        if (!level.isClientSide() || !PartDefinitions.isReady(true)) return;
        for (var entry : PENDING_CLIENT_CORES.entrySet()) {
            PendingClientCore pending = entry.getValue();
            // 先从队列取走，确保无效快照只报告一次；跨维度的请求由维度清理负责取消。
            if (pending.level() != level || !PENDING_CLIENT_CORES.remove(entry.getKey(), pending)) continue;
            if (pending.player().level() != level) continue;
            try {
                pending.payload().applyClientSnapshot(pending.player(), pending.sync());
            } catch (RuntimeException error) {
                ARMS.LOGGER.error("[ARMS-Core] 装配体 {} 的组成快照无效", entry.getKey(), error);
            }
        }
    }

    // ==========================================
    // 登录 / 换维度补发
    // ==========================================

    /**
     * 把某维度内全部装配体的创建包发给单个玩家。
     * <p>
     * 与 {@link #addServer} 使用同一份 {@link #createPayload} 构造逻辑，因此全量初值与
     * {@code hostEntityId} 的语义不会在两处漂移。宿主 id 必须取真实绑定：客户端的绑定判据是
     * 「{@code hostEntityId} 等于本地玩家实体 id」，补发时写成
     * {@link ArmsCoreCreatePayload#NO_HOST_ENTITY} 会让换维度、重生、登录后的客户端认不出自己的机体。
     */
    public static void sendAllTo(ServerPlayer player) {
        if (!(player.level() instanceof ServerLevel serverLevel)) return;
        List<ArmsCore> cores = snapshot(serverLevel);
        if (cores.isEmpty()) return;
        for (ArmsCore core : cores) {
            if (core.getHost() instanceof ArmsEntity) continue;
            if (!core.isInLevel()) continue;
            PacketDistributor.sendToPlayer(player, createPayload(core, core.getBoundHostEntityId()));
            core.getSubsystemController().pushAllTo(core.getAssemblyId(), player);
        }
        ARMS.LOGGER.info("[ARMS-Core] 向玩家 {} 补发维度 {} 的 {} 个装配体",
                player.getGameProfile().getName(), player.level().dimension().location(), cores.size());
    }

    // ==========================================
    // 物理入世
    // ==========================================

    /** 服务端主线程为已注册机体申请出生地形，坐标取控制器圆柱中心。 */
    public static void enterPhysicsSpace(ArmsCore core, Vector3f controllerCenter) {
        core.requestPhysicsEntry(controllerCenter);
    }

    /** 主线程在地形就绪后提交一次入场任务，创建包与首次位姿同步共用出生中心。 */
    static void submitPhysicsEntry(ArmsCore core, Vector3f target) {
        ServerLevel level = (ServerLevel) core.getLevel();
        core.getSyncedData().set(ArmsCore.DATA_POS, new org.joml.Vector3f(target.x, target.y, target.z));
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            try {
                core.enterPhysicsSpace(target);
            } catch (RuntimeException failure) {
                ARMS.LOGGER.error("机体 {} 入世失败", core.getAssemblyId(), failure);
                level.getServer().execute(() -> {
                    if (!removeServer(core)) core.disposeBody();
                });
            }
            return null;
        });
    }

    /** 记录物理空间就绪，便于排查「构造早于物理空间初始化」。 */
    public static void onPhysicsLevelInit(PhysicsLevelInitEvent event) {
        ARMS.LOGGER.debug("[ARMS-Core] 维度 {} 物理空间就绪",
                event.getLevel().getMcLevel().dimension().location());
    }

    // ==========================================
    // 告警计数
    // ==========================================

    /** 记录一次「增量包先于创建包到达」。按 2 的幂节流打印，避免刷屏。 */
    public static void reportUnknownSync(UUID coreId) {
        long count = UNKNOWN_SYNC_COUNT.incrementAndGet();
        if (Long.bitCount(count) == 1) {
            ARMS.LOGGER.warn("[ARMS-Core] 收到未知装配体 {} 的增量包，累计丢弃 {} 次", coreId, count);
        }
    }

    // ==========================================
    // 内部
    // ==========================================

    private static Map<UUID, ArmsCore> inLevel(ServerLevel level) {
        return SERVER_CORES.computeIfAbsent(level, key -> new ConcurrentHashMap<>());
    }

    private static ArmsCoreCreatePayload createPayload(ArmsCore core, int hostEntityId) {
        core.getSyncPoses().invalidate();
        return new ArmsCoreCreatePayload(
                core.getLevel().dimension(),
                core.getAssemblyId(),
                hostEntityId,
                core.getSyncedData().getNonDefaultValues(), ArmsCore.networkBody(core.saveBodyTag()));
    }

    /** 广播身体组成，登录补发与成员变动使用相同的创建包格式。 */
    public static void syncBody(ArmsCore core) {
        if (core.getLevel() instanceof ServerLevel level) {
            if (core.getHost() instanceof ArmsEntity) return;
            PacketDistributor.sendToPlayersInDimension(level, createPayload(core, core.getBoundHostEntityId()));
        }
    }
}
