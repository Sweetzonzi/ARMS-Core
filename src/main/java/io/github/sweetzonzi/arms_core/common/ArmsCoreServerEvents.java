package io.github.sweetzonzi.arms_core.common;

import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.MechaCharacter;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.debug.MechaTelemetry;
import io.github.sweetzonzi.arms_core.network.payload.MechaCoreSyncPayload;
import net.minecraft.core.Rotations;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@link ArmsCore} 的生命周期与两个相位的双端事件接线。
 * <p>
 * 类名保留了它最初只接服务端时的形态。落地之后两个订阅者都在两端生效、职责按相位划分，
 * 权威侧与客户端各自做属于自己的一半；重命名会牵动文档里数十处 {@code 路径#符号} 引用，
 * 因此以这段说明承接，不以此为由把类名与实现拉齐。
 * <p>
 * 两个相位的职责：
 * <ul>
 *   <li>{@code PhysicsLevelTickEvent.Pre}（物理线程，两端）：按 Level 扇出
 *       {@link ArmsCore#prePhysicsTick(float)}，每步恰好一次。两端各有自己的物理级别
 *       （服务端 {@code tps = 100}、客户端 {@code tps = 60}），而 {@code dt = 1f / tps} 是同一个
 *       公式，因此动画在两端都按物理子步推进。与 {@code VehicleCore} 的
 *       {@code ObjectManager.onPrePhysicsTick} 同相位。</li>
 *   <li>{@code LevelTickEvent.Post}（主线程，两端）：服务端读逻辑状态快照与控制器位姿 →
 *       写 {@code syncedData} → {@code packDirty()} → 非空则广播；客户端从 {@code syncedData}
 *       读出六项 → 翻成枚举 → 发布到下行通道（{@link #projectLogicState(ArmsCore)}）。</li>
 * </ul>
 * <p>
 * 两端都注册的根据是本类不标注 {@code Dist}，而两个事件在客户端同样触发：物理级别由
 * Spark-Core 在客户端建立（{@code ClientPhysicsLevelApplier}），{@code LevelTickEvent} 由
 * {@code Minecraft#tick} 与 {@code MinecraftServer#tickChildren(BooleanSupplier)} 两处发出。
 * 客户端的 {@link ArmsCore} 实例由创建包构造，因此客户端注册表也可用。
 * <p>
 * 不在 {@code LevelTickEvent.Pre} 做同步：Spark-Core 自身在该相位（{@code HIGH}）调用
 * {@code physicsLevel.requestStep()}，避开与请求步进竞争。
 *
 * @author Sweetzonzi
 */
@EventBusSubscriber(modid = ARMS.MOD_ID)
public final class ArmsCoreServerEvents {

    private ArmsCoreServerEvents() {
    }

    // ==========================================
    // 物理线程：唯一的物理步驱动
    // ==========================================

    /**
     * 按 Level 扇出物理步。
     * <p>
     * 驱动源是 Level 级注册表而不是宿主：宿主形态各异、驱动时机不同，漏调一次就停摆。
     * <p>
     * {@code dt} 取 {@code 1f / tps}：单步 dt 是恒定值，负载自适应调整的是每 tick 的步数。
     */
    @SubscribeEvent
    public static void onPrePhysicsTick(PhysicsLevelTickEvent.Pre event) {
        Level level = event.getLevel().getMcLevel();
        float dt = 1f / event.getLevel().getTps();
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            core.prePhysicsTick(dt);
        }
    }

    /**
     * Post 相位（求解之后、物理线程）：把每个控制器刚体本步的支撑法向冲量交给它自己缓存。
     *
     * <p>相位是这套缓存存在的全部理由：窄相回调（{@code Collide.Pre} / {@code Collide.Processed}，
     * 写组合摩擦的地方）早于求解器，那一刻本步的法向冲量还不存在，读到的只是上一步的值
     * （实测逐点相等）。因此唯一能拿到
     * 「本步最终法向冲量」的时点是这里，而它只能供下一步使用。
     *
     * <p>聚合规则与摩擦写入共用同一条门：{@code |n.y| ≥ }
     * {@code common/control/MechaCharacter.java#SUPPORT_NORMAL_Y} 的点才算承重接触，侧墙、顶棚与
     * 非承重接触不进腿的载荷。整机求和后再交给缓存，不逐点各给一份——附着预算只有一份。
     *
     * <p>复杂度是「manifold 数 × 控制器数」的线性扫描：控制器数是个位数，而按刚体反查 manifold
     * 在引擎里没有索引。一次扫描覆盖本 Level 的所有控制器，不每个刚体扫一遍。
     */
    @SubscribeEvent
    public static void onPostPhysicsTick(PhysicsLevelTickEvent.Post event) {
        PhysicsLevel physicsLevel = event.getLevel();
        Level level = physicsLevel.getMcLevel();
        collectSupportImpulses(level, 1f / physicsLevel.getTps());
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            core.postPhysicsTick();
        }
    }

    /**
     * 扫一遍本 Level 物理空间的 manifold，把每个控制器的支撑法向冲量之和写进它的缓存。
     *
     * <p>没有承重接触（离地、站立在无接触的帧）时写入 0，缓存据此失效、下一步回落到静态估算；
     * 调用方不需要区分「没有接触」与「载荷为零」。
     *
     * <p>所有控制器刚体都假定在同一个物理空间（每个 Level 一个）。跨维度的装配体注册在目标
     * Level 的表里，因此这里不需要分组。
     *
     * @param level 该 Level（物理级别与它一一对应）
     * @param dt    本步步长（s），沿用 {@code 1 / PhysicsLevel#getTps()}
     */
    private static void collectSupportImpulses(Level level, float dt) {
        List<MechaCharacter> bodies = new ArrayList<>();
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            if (!core.isInLevel()) continue;
            MechaControl control = core.getMechaControl();
            if (control == null || !control.hasBody()) continue;
            MechaCharacter body = control.getBody();
            if (body == null || !body.isInWorld()) continue;
            bodies.add(body);
        }
        if (bodies.isEmpty()) return;

        int count = bodies.size();
        double[] normalImpulse = new double[count];
        if (bodies.get(0).getCollisionSpace() instanceof PhysicsSpace space) {
            Vector3f normal = new Vector3f();
            for (long manifoldId : space.listManifoldIds()) {
                int index = indexOfBody(bodies, PersistentManifolds.getBodyAId(manifoldId));
                if (index < 0) {
                    index = indexOfBody(bodies, PersistentManifolds.getBodyBId(manifoldId));
                }
                if (index < 0) continue;
                for (long pointId : PersistentManifolds.listPointIds(manifoldId)) {
                    ManifoldPoints.getNormalWorldOnB(pointId, normal);
                    if (Math.abs(normal.y) < MechaCharacter.SUPPORT_NORMAL_Y) continue;
                    normalImpulse[index] += Math.abs(ManifoldPoints.getAppliedImpulse(pointId));
                }
            }
        }
        for (int i = 0; i < count; i++) {
            bodies.get(i).recordSupportImpulse(normalImpulse[i], dt);
        }
    }

    /** 按原生 id 找控制器刚体在本次收集里的下标；找不到返回 {@code -1}。 */
    private static int indexOfBody(List<MechaCharacter> bodies, long nativeId) {
        for (int i = 0; i < bodies.size(); i++) {
            if (bodies.get(i).nativeId() == nativeId) return i;
        }
        return -1;
    }

    // ==========================================
    // 主线程：同步写包
    // ==========================================

    /**
     * 主线程每 tick 一次，两端各做一件事。
     * <p>
     * 权威侧：采样位姿与逻辑状态，按脏数据发包。
     * <p>
     * 客户端：把同步数据里的六项投影进本地变量容器（{@link #projectLogicState(ArmsCore)}）。
     * 这一遍是客户端唯一的逻辑状态来源，也是表现层能按姿态选片的前提。
     * <p>
     * 呈现位姿的推进<b>不在</b>本相位：它必须早于实体 tick，见
     * {@code client/MechaPoseDelayTick.java#onClientTickPre}。
     */
    @SubscribeEvent(priority = EventPriority.NORMAL)
    public static void onPostTick(LevelTickEvent.Post event) {
        Level level = event.getLevel();
        if (level.isClientSide()) {
            MechaCoreRegistry.flushClientSnapshots(level);
            for (ArmsCore core : MechaCoreRegistry.all(level)) {
                core.tickBody();
                projectLogicState(core);
                MechaTelemetry.onClientMainTick(core);
            }
            MechaTelemetry.flushClient();
            return;
        }
        for (ArmsCore core : MechaCoreRegistry.all(level)) {
            if (!core.isInLevel()) continue;
            core.tickBody();
            syncToClients(core);
            MechaTelemetry.onServerMainTick(core);
        }
        MechaTelemetry.flushServer();
    }

    /**
     * 客户端主线程投影：把同步数据里的六项读出来、翻成枚举，发布到下行通道。
     * <p>
     * 四个字符串字段的换算走各枚举的 fromMolangName；任一字段暂时读不出枚举（同步数据还没到过、
     * 或服务端写入了本端不认识的取值）就整份跳过，保留上一次发布的快照，不把 {@code null}
     * 写进容器。能量是浮点，直接透传。
     * <p>
     * 发布本身按值比较，六项都没变时不替换引用（见
     * {@code common/control/MechaControl.java#applySyncedLogicState(LogicStateSnapshot)}），
     * 因此这里的每 tick 调用不会持续产生新对象。
     */
    private static void projectLogicState(ArmsCore core) {
        MechaControl control = core.getMechaControl();
        if (control == null) return;

        SynchedEntityData data = core.getSyncedData();
        Posture posture = Posture.fromMolangName(data.get(ArmsCore.DATA_POSTURE));
        Gait gait = Gait.fromMolangName(data.get(ArmsCore.DATA_GAIT));
        Vertical vertical = Vertical.fromMolangName(data.get(ArmsCore.DATA_VERTICAL));
        LocomotionMode mode = LocomotionMode.fromMolangName(data.get(ArmsCore.DATA_LOCOMOTION_MODE));
        if (posture == null || gait == null || vertical == null || mode == null) return;

        control.applySyncedLogicState(new MechaControl.LogicStateSnapshot(
                posture, gait, vertical, data.get(ArmsCore.DATA_ENERGY), mode, data.get(ArmsCore.DATA_LOCOMOTION_MODES)));
    }

    /**
     * 把一个装配体的当前状态写进同步容器并在有脏数据时广播。
     * <p>
     * <b>{@code DATA_POS} 取每 tick 的位姿快照，不读实时刚体。</b> 物理步进是异步的
     * （{@code PhysicsLevel#requestStep} 在主线程 {@code LevelTickEvent.Pre} 发请求，物理线程随后
     * 跑完 {@code dynamicRepeat} 个子步），而本方法是同一 tick 的 {@code Post} 相位，此刻那一批
     * 子步可能刚起步、跑到一半、或已经跑完。直接读实时刚体就会按「本 tick 已经走了几个子步」取样，
     * 于是相邻 tick 的位移在半个子步到一个半子步之间摆动：稳态行走时，每 tick 的位移量抖动得
     * 比真实轨迹本身的变化还大。
     * 快照由 {@code requestStep} 在发请求之前写入（{@code stateOf(body).update()}），一批子步对应一份，
     * 因此它永远是「一个完整批次之后」的位姿，与物理线程自己看到的读数逐 tick 一致。
     * <p>
     * 与 Machine-Max 同源是这条规则的第二个理由：{@code DestroyableRigidObject#postTick()} 也读
     * {@code stateOf(body).getTransform()}。两个通道取同一相位，机上各零件的相对位置才是常量；
     * 只要一边读实时刚体，锚点与子零件就会各带一份相位误差，表现为互相超前一两个 tick。
     * <p>
     * 速度与朝向仍读实时刚体：它们不进入插值轨道，相位误差只会让速度值多一层噪声，
     * 而 {@code DATA_VEL} 的消费者（MoLang 运动量、客户端运动学镜像的速度）不关心这个。
     * <p>
     * 回写宿主实体与写包同相位，使同步出去的 {@code DATA_POS} 与宿主实体位置取自同一次采样。
     * <b>宿主为 {@code null} 时只跳过回写两步，写包照常执行</b>：客户端可视锚点依赖
     * {@code DATA_POS}，连写包一起跳过会让未绑定宿主的装配体在客户端停在上一次采样上。
     * <p>
     * <b>为什么服务端回写不能放在 {@code PlayerTickEvent.Post}</b>：服务端玩家不在 {@code Entity#tick}
     * 路径上，{@code ServerGamePacketListenerImpl#tick} 在调用 {@code ServerPlayer#doTick} 之后紧接着
     * 把玩家位置重置为本次连接 tick 开始时记录的基准坐标，在该相位写的位置会被直接抹掉。
     * 本相位在关卡循环内触发，位于那次基准记录之前，写入的坐标会被原样保留。
     */
    public static void syncToClients(ArmsCore core) {
        MechaControl control = core.getMechaControl();
        if (control == null) return;
        MechaCharacter body = control.getBody();

        // 位姿与速度：每次读都取新对象，不能把复用缓冲直接交给 set
        // （DataItem.setValue 直接存引用，复用会让已入队的旧值被改写）
        Vector3f bodyPosition = sampleSnapshotPosition(body);
        Vector3f velocity = body.getLinearVelocity(null);

        // pin：外部位移被采纳之后、warp 真正落地之前，DATA_POS 取 pin 的目标而不是刚体位置。
        // 没有这一笔，客户端会在 warp 生效前收到旧位置并把自己放回旧处；这也是 DATA_POS 的第二
        // 个取值来源。
        HostPositionIntake.PinView pin = core.getPositionIntake().getPin();
        Vector3f position = bodyPosition;
        if (pin != null) {
            position = new Vector3f(pin.x(), pin.y(), pin.z());
        }
        core.getSyncedData().set(ArmsCore.DATA_POS, toJoml(position));
        core.getSyncedData().set(ArmsCore.DATA_VEL, toJoml(velocity));

        // 朝向：控制器侧绝对 Y 朝向（弧度，[−π, π)），同步出去的是度。
        // 读数优先取刚体姿态里局部 +Z 的水平投影，因此这一份就是躯干约束实际看到的朝向
        // （见 `common/control/MechaCharacter.java#getCurrentYaw`）
        core.getSyncedData().set(ArmsCore.DATA_YAW,
                new Rotations(0f, (float) Math.toDegrees(body.getCurrentYaw()), 0f));

        applyPoseToHost(core, body, bodyPosition, velocity);

        // 逻辑层六项：主线程不得读 StateVariableContainer，只读物理线程发布的不可变快照
        MechaControl.LogicStateSnapshot state = core.getLogicState();
        if (state != null) {
            core.getSyncedData().set(ArmsCore.DATA_POSTURE, state.posture().molangName());
            core.getSyncedData().set(ArmsCore.DATA_GAIT, state.gait().molangName());
            core.getSyncedData().set(ArmsCore.DATA_VERTICAL, state.vertical().molangName());
            core.getSyncedData().set(ArmsCore.DATA_ENERGY, state.energy());
            core.getSyncedData().set(ArmsCore.DATA_LOCOMOTION_MODE, state.locomotionMode().molangName());
            core.getSyncedData().set(ArmsCore.DATA_LOCOMOTION_MODES, state.availableModes());
        }

        // 宿主实体的冲刺旗标与逻辑层同源：原版对它的三处消费（视野缩放、攻击击退、疾跑速度修饰符）
        // 在受控宿主上都应当与机体同义。每 tick 断言一次是必须的——原版的取消条件读宿主实体自己的
        // 碰撞与输入，而受控宿主的位移由控制器写回，那些条件与机体无关。
        // 幂等性由宿主实现负责（IArmsHost#applySprinting）。
        IArmsHost host = core.getHost();
        if (host != null) {
            host.applySprinting(core.isSprintGait());
        }

        // 位姿心跳：这条包同时喂客户端的呈现缓冲，而缓冲按「每 tick 一个样本」播放，
        // 样本只认「包里出现过 DATA_POS 或 DATA_YAW」，不认值有没有变（见
        // `common/ArmsCore.java#onSyncedDataUpdated(List)`）。判断因此必须落在键上：
        // 按「脏列表是否为空」不够——只有速度或逻辑项在变的 tick 会发出包、却不含位姿，
        // 客户端不入队样本，缓冲挨饿；挨饿会把它已积累的呈现滞后吃掉一格且不再补回
        // （见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/PoseDelayBuffer.java#advance`），
        // 于是模型锚点与机体的呈现滞后逐渐分叉。
        SynchedEntityData syncedData = core.getSyncedData();
        List<SynchedEntityData.DataValue<?>> dirty = syncedData.packDirty();
        List<SynchedEntityData.DataValue<?>> payload =
                dirty == null ? new ArrayList<>(2) : new ArrayList<>(dirty);
        int positionId = ArmsCore.DATA_POS.id();
        int yawId = ArmsCore.DATA_YAW.id();
        boolean hasPosition = false;
        boolean hasYaw = false;
        for (SynchedEntityData.DataValue<?> value : payload) {
            int id = value.id();
            if (id == positionId) hasPosition = true;
            else if (id == yawId) hasYaw = true;
        }
        if (!hasPosition) payload.add(SynchedEntityData.DataValue.create(ArmsCore.DATA_POS, syncedData.get(ArmsCore.DATA_POS)));
        if (!hasYaw) payload.add(SynchedEntityData.DataValue.create(ArmsCore.DATA_YAW, syncedData.get(ArmsCore.DATA_YAW)));
        PacketDistributor.sendToPlayersInDimension((ServerLevel) core.getLevel(),
                new MechaCoreSyncPayload(core.getAssemblyId(), payload));

        // pin 的生命周期收尾：warp 已落地（或超预算）就解除，下一 tick 起 DATA_POS 回到 KCC 位置
        releaseLandedPin(core, pin);

        // 只读断言：作用域深度必须归零。非零说明某个注入点的压栈没配对，不修改任何状态
        assertScopeBalanced(core);
    }

    /**
     * 解除已落地的 pin。
     * <p>
     * {@code landed} 由物理线程在 warp 执行后置起；主线程在本次采样里观察到它就解除，因此 pin 的实际
     * 存活窗口是「采纳的那一 tick」加「warp 执行所在的物理步」，正常路径下不超过两个 tick。
     * <p>
     * 解除后 {@code DATA_POS} 回到 KCC 位置，两者此时是同一个值（warp 已把 KCC 放到 pin 的目标上），
     * 因此不会产生「目标 → 回退 → 目标」的抖动。
     */
    private static void releaseLandedPin(ArmsCore core, HostPositionIntake.@Nullable PinView pin) {
        HostPositionIntake intake = core.getPositionIntake();
        intake.tickPinBudget();
        if (pin != null && pin.landed()) {
            intake.clearPin();
        }
    }

    /**
     * 每 tick 的只读断言：作用域深度必须归零。
     * <p>
     * 作用域的平衡由两个 {@code @WrapMethod} 包装体与两端运行时回写（{@code applyPoseToHost}、
     * {@code client/ClientHostPoseEvents.java#applySyncedPose}）的 {@code try/finally} 保证，
     * 因此这里只报告、不清状态。清理会把「某个注入点没配对」这个状态错误藏起来，而它的
     * 后果是此后<b>每一次</b>位置写入都被当作已知镜像、外部位移永远不再被摄入。
     */
    private static void assertScopeBalanced(ArmsCore core) {
        HostPositionIntake intake = core.getPositionIntake();
        int depth = intake.getScopeDepth();
        if (depth != 0) {
            ARMS.LOGGER.warn("[ARMS-Core] {} 的作用域栈在本 tick 结束时深度为 {}（栈顶类别={}）；"
                            + "说明某个位置写入的作用域压栈没配对，此后的外部位移将不再被摄入",
                    core.getAssemblyId(), depth,
                    HostPositionIntake.scopeName(intake.topScopeReason()));
        }
    }

    private static org.joml.Vector3f toJoml(Vector3f source) {
        return new org.joml.Vector3f(source.x, source.y, source.z);
    }

    /**
     * 取控制器刚体的「每 tick 一份」位姿快照（世界坐标，刚体原点），取不到时退回实时刚体。
     * <p>
     * 快照由 {@code PhysicsLevel#requestStep} 在每个 tick 发物理步进请求之前写入，一份快照对应一个
     * 完整批次；实时刚体则可能在批次中途被读到。取舍的成因与实测见
     * {@link #syncToClients(ArmsCore)} 的注释。
     * <p>
     * 退回实时刚体的条件是「刚体不在物理世界里」：此时 {@code stateOf} 的那份快照停留在刚体入世之前的
     * 初值上、不会随 tick 前进，继续取它会让 {@code DATA_POS} 冻在出生位姿。
     * <p>
     * 返回新对象：快照里的 {@code Transform} 下一个 tick 会被整体换掉，但调用方会把结果交给
     * {@code SynchedEntityData}，那里存的是引用，因此不能把内部缓冲交出去。
     *
     * @param body 控制器刚体
     * @return 世界坐标下的刚体原点（胶囊中心），调用方可安全持有
     */
    private static Vector3f sampleSnapshotPosition(MechaCharacter body) {
        if (!body.isInWorld()) return body.getPhysicsLocation(null);
        return PhysicsBodyExtensionKt.stateOf(body).getTransform().getTranslation();
    }

    /**
     * 把控制器刚体的位姿与速度写进宿主实体，并按固定间隔记录刚体与宿主实体的偏移。
     * <p>
     * 位置按 {@code 宿主位置 = 胶囊中心 − MechaBodyPreset.HALF_TOTAL} 换算到包围盒底面，换算由
     * 宿主实现负责（{@code IArmsHost#applyPose} 的入参就是胶囊中心）。直接把胶囊中心写进实体位置
     * 会把宿主整体抬高 {@code HALF_TOTAL}，当前素体取值下为 {@code 1.2 m}。
     * <p>
     * 速度也写：{@code noPhysics} 为真时 {@code Entity#move} 不参与碰撞求解，写进去的
     * {@code deltaMovement} 不产生实际位移，作用只是让外部查询（动画、其它模组、调试）看到控制器的
     * 真实速度，因此它与位置回写不构成两个运动权威。
     * <p>
     * <b>换算因子不必再传。</b> 刚体的速度三个轴统一是 m/s，而 {@code deltaMovement} 的三个分量统一是
     * 每 tick 位移，换算就是 {@code ÷ 20}（1 tick = 1/20 s），与物理空间自己的 {@code baseStep} 无关。
     * <p>
     * 宿主引用为 {@code null}（尚未绑定宿主、或客户端实例）时整个回写是 no-op。
     */
    private static void applyPoseToHost(ArmsCore core, MechaCharacter body,
                                        Vector3f position, Vector3f velocity) {
        IArmsHost host = core.getHost();
        if (host == null) return;
        Vec3 entityBefore = host.getHostEntity().position();
        float yRot = (float) Math.toDegrees(body.getCurrentYaw());
        // 第 4 类作用域（本模组运行时回写）：本模组自己写的这一笔不能被判成外部位移，否则每 tick 一次误判。
        // 用 try/finally 而不是「每个返回点各注入一次」——异常路径也要把栈弹干净。
        // 类别码只影响日志标注与锚点推进：判定只看栈空不空，见 common/HostPositionIntake.java#isInScope
        int outerDepth = core.getPositionIntake()
                .enterScope(HostPositionIntake.SCOPE_RUNTIME_WRITEBACK);
        try {
            host.applyPose(new Vec3(position.x, position.y, position.z), yRot, yRot);
        } finally {
            core.getPositionIntake().exitScope(outerDepth);
        }
        host.applyVelocity(new Vec3(velocity.x, velocity.y, velocity.z));
        logHostDrift(core, host, entityBefore, position, velocity);
    }

    /** 宿主偏移日志的采样间隔（tick） */
    private static final int HOST_DRIFT_LOG_INTERVAL = 40;

    /** 上述日志的全局节流计数 */
    private static long hostDriftTicks;

    /**
     * 记录宿主实体回写前后的位置与控制器刚体位置，用于定位「刚体与宿主不同步」的成因。
     * <p>
     * 三个数各自回答一个问题：
     * <ul>
     *   <li><b>实体自走量</b>（回写前后位置之差）：本 tick 期间实体自己走了多远。应当接近 0；
     *       明显非零说明实体仍有独立的运动来源，例如上一步写进去的 {@code deltaMovement}。</li>
     *   <li><b>刚体-to-实体 before</b>：回写前实体与刚体的偏移。它的<b>水平分量</b>持续增大说明刚体没有
     *       跟着实体走（回写没生效，或刚体被别的写入拉回）；<b>垂直分量</b>持续增大说明刚体在持续
     *       下坠（着地判据没接住它）。</li>
     *   <li><b>刚体速度</b>：判断刚体是在自己走，还是停在原地被拖。</li>
     * </ul>
     */
    private static void logHostDrift(ArmsCore core, IArmsHost host,
                                     Vec3 entityBefore, Vector3f body, Vector3f velocity) {
        if (++hostDriftTicks % HOST_DRIFT_LOG_INTERVAL != 0) return;
        Vec3 entityAfter = host.getHostEntity().position();
        double dx = body.x - entityBefore.x;
        double dy = body.y - entityBefore.y;
        double dz = body.z - entityBefore.z;
        ARMS.LOGGER.info(
                "[ARMS-Core] 宿主偏移 {}：水平={} 垂直={} 分量=({}, {}, {})；实体自走量=({}, {}, {})；"
                        + "控制器速度=({}, {}, {})",
                core.getAssemblyId(),
                fmt(Math.sqrt(dx * dx + dz * dz)), fmt(Math.abs(dy)),
                fmt(dx), fmt(dy), fmt(dz),
                fmt(entityAfter.x - entityBefore.x),
                fmt(entityAfter.y - entityBefore.y),
                fmt(entityAfter.z - entityBefore.z),
                fmt(velocity.x), fmt(velocity.y), fmt(velocity.z));
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    // ==========================================
    // 登录 / 换维度 / 重生补发
    // ==========================================

    /**
     * 玩家登录或换维度后把所在维度的装配体逐个补发。
     * <p>
     * 用 {@link EntityJoinLevelEvent} 而不是 {@code PlayerLoggedInEvent}：前者在玩家实体真正
     * 加入维度后触发，此时 {@code player.level()} 已是目标维度，正是创建包需要校验的维度。
     * 换维度路径同时由 {@link PlayerEvent.PlayerChangedDimensionEvent} 覆盖（重生也走该事件）。
     */
    @SubscribeEvent
    public static void onPlayerJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        MechaCoreRegistry.sendAllTo(player);
    }

    /** 换维度 / 重生：清掉该玩家的绑定，再补发新维度。 */
    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        releaseCoresControlledBy(event.getEntity());
        if (event.getEntity() instanceof ServerPlayer player) {
            MechaCoreRegistry.sendAllTo(player);
        }
    }

    /**
     * 断线：该玩家控制的装配体必须回到空快照，否则状态机卡在最后一帧（R11）。
     * <p>
     * 同时解绑：玩家实体即将退场，绑定字段留在它上面没有意义，而 {@code ArmsCore} 侧的宿主引用
     * 若继续指向这个实体，位姿回写会写到一个已经不在世界里的对象上（静默无效）。
     */
    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        releaseCoresControlledBy(event.getEntity());
    }

    /**
     * 释放某个玩家承载的装配体。
     * <p>
     * 判据取自绑定字段本身（{@link IArmsHost#getControlledArmsCore}），因此不需要按玩家 UUID
     * 反查「他控制着哪些装配体」——那个方向的信息就是绑定字段。
     */
    private static void releaseCoresControlledBy(Entity entity) {
        if (!(entity instanceof IArmsHost host)) return;
        ArmsCore core = host.getControlledArmsCore();
        if (core != null) {
            host.setControlledArmsCore(null);
        }
    }

    // ==========================================
    // 维度卸载
    // ==========================================

    /**
     * 维度卸载时清空注册表。
     * <p>
     * 服务端卸载与客户端退出共用同一入口：客户端换维度时同样会卸载旧的 {@code ClientLevel}，
     * 此时清空本地表，随后由服务端补发的创建包重新填充。
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof Level level)) return;
        MechaTelemetry.stopAll();
        MechaCoreRegistry.onLevelUnload(level);
    }
}
