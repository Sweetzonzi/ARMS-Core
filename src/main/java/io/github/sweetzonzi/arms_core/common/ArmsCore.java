package io.github.sweetzonzi.arms_core.common;

import net.neoforged.neoforge.network.PacketDistributor;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolveResult;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.ArmAim;
import io.github.sweetzonzi.arms_core.common.control.MechaCharacter;
import io.github.sweetzonzi.arms_core.common.control.ControllerState;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaBodyAnimation;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMotionInputs;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.debug.MechaStateTrace;
import io.github.sweetzonzi.arms_core.common.debug.MechaTelemetry;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import io.github.sweetzonzi.arms_core.common.mech.subsystem.MechaControllerSubsystem;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyData;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyAssembly;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyPhysics;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrameModule;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.arms_core.common.part.BodyPartType;
import io.github.sweetzonzi.arms_core.network.payload.ArmsCoreCreatePayload;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.PoseDelayBuffer;
import io.github.sweetzonzi.arms_core.common.control.MotionChannel;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.presentation.PoseMotionBuffer;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyGeometry;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyTopology;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalTopology;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPartHitDamage;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.CollisionPostSettlement;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import lombok.Getter;
import lombok.Setter;
import net.minecraft.core.Rotations;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SyncedDataHolder;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraft.server.level.ServerLevel;
import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 机娘核心类 —— 装配体级逻辑机甲单元。
 * <p>
 * 与 Machine-Max 的 {@code VehicleCore} 同级：由 {@link AbstractPart} 通过 {@link AbstractConnector}
 * 组装而成，实现 {@link IPartAssembly}，并额外持有角色运动控制器 {@link MechaControl}
 * 与逻辑状态机。与载具不同，它不注册为世界实体，生命周期跟随宿主装配体。
 * <p>
 * <b>权威归属</b>：服务端是唯一权威端，客户端不运行角色控制器、不推进逻辑状态树。
 * 两条构造路径都持有
 * {@link MechaControl}——表现层编排住在它里面，客户端也要有——差别只在身体与逻辑树：
 * <ul>
 *   <li><b>服务端</b>（{@link #ArmsCore(Level, UUID, BodyPart)}）：构造控制器刚体与逻辑状态树，由 Level 级
 *       注册表在物理线程驱动；</li>
 *   <li><b>客户端</b>（{@link #newClientInstance(Level, UUID, ArmsBodyData)}）：构造一个没有控制器刚体、没有逻辑树的
 *       {@link MechaControl}，并作为 {@link SynchedEntityData} 的客户端副本载体与可视锚点的宿主。
 *       逻辑各项不在这里推导，由下行通道写入。</li>
 * </ul>
 * <p>
 * <b>构造前置（仅服务端路径）</b>：构造器会直接从所在 Level 取物理空间
 * （{@code SparkLevel.getPhysicsLevel(level).getWorld()}）并把控制器刚体建在该空间上。该前置在正常流程下由
 * Spark-Core 的初始化顺序保证——
 * `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/physics/level/PhysicsLevelApplier.kt#load`
 * 在 {@code LevelEvent.Load}
 * 中设置 `PhysicsLevel` 并 `start()`，而 {@code ArmsCore} 总是由更晚的创建路径（宿主登录、
 * 装配体创建包、调试命令）构造。
 * <p>
 * <b>线程模型</b>：构造与同步写入（{@link SynchedEntityData#set}）在主线程；
 * {@link #prePhysicsTick(double)} 和身体入世均在物理线程执行。主线程从根部件读取位置，
 * 用同一轮交接的 {@link MechaCharacter.SyncState} 换算探针中心和宿主速度。
 *
 * @author Sweetzonzi
 */
public class ArmsCore implements IPartAssembly, SyncedDataHolder {

    private static final ResourceLocation DRIVE_TERRAIN =
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "drive_terrain");
    public static final ResourceLocation DEFAULT_FRAME_ID =
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "allbody_joint_test");

    // ═══════════════════════════════════════════════
    // 同步字段（accessor 表）
    // ═══════════════════════════════════════════════

    // 全部 accessor 必须是 static final，且其静态初始化先于任何实例构造，
    // 这样 SynchedEntityData.Builder 在构造器内看到的是完整 id 区间 [0, count)。

    /** 由身体根和当前支撑偏移换算的探针中心（世界坐标） */
    public static final EntityDataAccessor<org.joml.Vector3f> DATA_POS =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.VECTOR3);

    /** 控制器刚体的线速度（三个分量同为 m/s） */
    public static final EntityDataAccessor<org.joml.Vector3f> DATA_VEL =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.VECTOR3);

    /** 控制器侧绝对 Y 朝向（度，仅偏航有效） */
    public static final EntityDataAccessor<Rotations> DATA_YAW =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.ROTATIONS);

    /** 姿态（{@code Posture.molangName()}） */
    public static final EntityDataAccessor<String> DATA_POSTURE =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.STRING);

    /** 水平移动模式（{@code Gait.molangName()}） */
    public static final EntityDataAccessor<String> DATA_GAIT =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.STRING);

    /** 垂直模式（{@code Vertical.molangName()}） */
    public static final EntityDataAccessor<String> DATA_VERTICAL =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.STRING);

    /** 逻辑层能量值 */
    public static final EntityDataAccessor<Float> DATA_ENERGY =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.FLOAT);

    public static final EntityDataAccessor<String> DATA_LOCOMOTION_MODE =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.STRING);
    public static final EntityDataAccessor<Integer> DATA_LOCOMOTION_MODES =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.INT);

    /** 相对机体的头部目标角（度），X 俯仰、Y 偏航。 */
    public static final EntityDataAccessor<Rotations> DATA_HEAD =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.ROTATIONS);

    /** 保留字段，当前不读写。 */
    public static final EntityDataAccessor<String> DATA_DRIVE_PHASE =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.STRING);
    public static final EntityDataAccessor<Float> DATA_DRIVE_PHASE_TIME =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.FLOAT);
    public static final EntityDataAccessor<Boolean> DATA_AIR_CONFIRMED =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.BOOLEAN);
    public static final EntityDataAccessor<Byte> DATA_DODGE_DIRECTION =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.BYTE);
    /** 服务端按支撑面相对速率计算的 WALK 播放倍率。 */
    public static final EntityDataAccessor<Float> DATA_WALK_RATE =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.FLOAT);
    /** 操作模式（{@code OperatorMode.molangName()}）。 */
    public static final EntityDataAccessor<String> DATA_OPERATOR_MODE =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.STRING);
    public static final EntityDataAccessor<Byte> DATA_COMBAT_POSE =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.BYTE);

    /** 服务端机构行程，0 为收拢，1 为完全展开。首次跟踪也使用同一读数。 */
    public static final EntityDataAccessor<Float> DATA_HOVER_DEPLOYMENT =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.FLOAT);

    /** 跟随呈现快照交付飞行作动器的三轴控制量。 */
    public static final EntityDataAccessor<Rotations> DATA_FLIGHT_INPUT =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.ROTATIONS);

    /** 随控制器速度交接的世界水平意图，按整机在方向变化时发送。 */
    public static final EntityDataAccessor<Integer> DATA_MOVE_INTENT =
            SynchedEntityData.defineId(ArmsCore.class, EntityDataSerializers.INT);

    /** 全部 accessor 的标签与默认值，供构造器一次性定义。与上面的 accessor 声明一一对应。 */
    private static final Map<EntityDataAccessor<?>, Object> DEFAULT_VALUES = new HashMap<>();

    static {
        DEFAULT_VALUES.put(DATA_POS, new org.joml.Vector3f());
        DEFAULT_VALUES.put(DATA_VEL, new org.joml.Vector3f());
        DEFAULT_VALUES.put(DATA_YAW, new Rotations(0f, 0f, 0f));
        DEFAULT_VALUES.put(DATA_HEAD, new Rotations(0, 0, 0));
        DEFAULT_VALUES.put(DATA_POSTURE, "stand");
        DEFAULT_VALUES.put(DATA_GAIT, "idle");
        DEFAULT_VALUES.put(DATA_VERTICAL, "ground");
        DEFAULT_VALUES.put(DATA_ENERGY, 0f);
        DEFAULT_VALUES.put(DATA_LOCOMOTION_MODE, LocomotionMode.WALK.molangName());
        DEFAULT_VALUES.put(DATA_LOCOMOTION_MODES, LocomotionMode.WALK.bit());
        DEFAULT_VALUES.put(DATA_DRIVE_PHASE, "GROUND");
        DEFAULT_VALUES.put(DATA_DRIVE_PHASE_TIME, 0f);
        DEFAULT_VALUES.put(DATA_AIR_CONFIRMED, false);
        DEFAULT_VALUES.put(DATA_DODGE_DIRECTION, (byte) 0);
        DEFAULT_VALUES.put(DATA_WALK_RATE, 1f);
        DEFAULT_VALUES.put(DATA_OPERATOR_MODE, OperatorMode.EXPLORE.molangName());
        DEFAULT_VALUES.put(DATA_COMBAT_POSE, (byte) 0);
        DEFAULT_VALUES.put(DATA_HOVER_DEPLOYMENT, 0f);
        DEFAULT_VALUES.put(DATA_FLIGHT_INPUT, new Rotations(0, 0, 0));
        DEFAULT_VALUES.put(DATA_MOVE_INTENT, WorldDirection.NONE.packed());
    }

    // ═══════════════════════════════════════════════
    // 身份与持有关系
    // ═══════════════════════════════════════════════

    /** 装配体网络身份，构造时注入，不可变 */
    @Getter
    private final UUID assemblyId;

    /** 所在世界，构造时注入 */
    @Getter
    private final Level level;

    /** 是否持有控制器刚体与状态机（服务端为 true，客户端为 false） */
    @Getter
    private final boolean authoritative;

    /**
     * 运动控制编排器，两端都非 {@code null}。
     * <p>
     * 两端持有的是不同形态：服务端有控制器刚体与逻辑状态树，客户端两者都没有、只有表现层
     * （动画层的建立与推进住在编排器里，因此客户端也必须有它）。判据是
     * {@link MechaControl#hasBody()} 而不是本引用是否为空。
     */
    @Getter
    private final MechaControl mechaControl;

    /** 核心内唯一被选中的运动控制中枢；两端从同一核心定义解析，运行时由它持有。 */
    @Getter
    private final MechaControllerSubsystem controllerSubsystem;

    /** 选中中枢的安装 SubPart，即运动参考根 C；根约束、支撑遍历、同步与插值共用。 */
    @Getter
    private final SubPart motionReference;

    /** 同步数据容器（服务端为唯一写入方，客户端只读） */
    @Getter
    private final SynchedEntityData syncedData;
    @Getter
    private final AssemblySync.PoseBaseline syncPoses = new AssemblySync.PoseBaseline();

    /**
     * 客户端呈现位姿的抖动缓冲；服务端为 {@code null}。
     * <p>
     * 服务端按 20 Hz 发送位姿样本（{@link #DATA_POS} 和 {@link #DATA_YAW} 或整组复用标志），
     * 客户端也按 20 Hz 走 tick，
     * 两者相位不同步：某些 tick 里一个包都没有、另一些 tick 里挤进两个。呈现位姿若直接取
     * {@code DATA_POS}，就会出现「冻结一帧 + 下一帧补两倍」的拍频，表现是角色与相机一起顿。
     * 本缓冲让呈现位姿按<b>客户端 tick</b>前进、与到达事件无关；规则与三档余量的取舍见
     * {@link PoseDelayBuffer}。
     * <p>
     * 本缓冲提供站高换算后的中心 Y 和控制偏航。水平坐标直接取根部件的呈现位姿，
     * 使本地宿主与身体即使遇到不同的包到达节奏也能共用水平位置。
     */
    private final @Nullable PoseDelayBuffer presentationPose;

    /** 稳态余量（样本数）；{@code 1} 即呈现落后最新样本 1～2 tick。与 {@code DestroyableObject#PRESENTATION_SPARE} 取同一个值 */
    public static final int PRESENTATION_SPARE = 1;

    /**
     * 逻辑层状态的不可变快照，物理线程每步发布、主线程读取。
     * <p>
     * 主线程安全：该引用指向不可变 record，物理线程只会替换引用、不会修改已发布对象。
     * 客户端路径恒为 {@code null}——客户端不从容器反推状态，发布它没有消费者
     * （见 {@link #prePhysicsTick(double)}）；物理线程尚未步进过时同样为 {@code null}。
     */
    private final MotionChannel outgoing = new MotionChannel();
    private final @Nullable PoseMotionBuffer presentationMotion;

    /** 主线程最新的同步方向。动画应读取与呈现位姿对齐的 {@link #getPresentedMotion()}。 */
    @Getter
    private WorldDirection syncedMoveIntent = WorldDirection.NONE;

    /** 客户端位姿缓冲右端的不可变样本。服务端或首次收到运动数据前返回空。 */
    public @Nullable MechaMotionInputs.Sample getPresentedMotion() {
        return presentationMotion == null ? null : presentationMotion.presentedMotion();
    }

    public MechaControl.@Nullable LogicStateSnapshot getLogicState() { return outgoing.latest(); }
    MotionChannel.Frame drainMotion() { return outgoing.drain(); }

    /**
     * 承载本装配体的宿主实体；{@code null} 表示尚未绑定宿主。
     * <p>
     * <b>可空是常态，{@code null} 不是错误状态。</b> 装配体在「已注册、尚未绑定宿主」这段区间里
     * 合法存在；客户端在创建包指定本地玩家时绑定宿主。三条使用路径的空值行为：位姿回写只跳过
     * {@code applyPose} / {@code applyVelocity} 两步而写包照常、伤害解析返回 {@code null}
     * （等价于「线段与宿主包围盒无交点」这一出口）、环境字段与控制权校验的调用方本身持有判据
     * 因此拿不到 {@code null}。
     * <p>
     * 反向兜底——引用为 {@code null} 时去查「哪个玩家在控制这个装配体」——是禁止的：那会让
     * 「装配体属于谁」有两个来源。
     * <p>
     * 只在主线程读写。宿主实体的全部已知用途（位姿回写、伤害解析的包围盒、环境字段来源）都在
     * 主线程相位，物理线程不读它。
     * <p>
     * Lombok 生成的宿主访问器对应本字段；写入只由
     * {@link IArmsHost#setControlledArmsCore} 调用。
     */
    @Getter
    @Setter
    private volatile @Nullable IArmsHost host;

    /** 是否已加入物理空间（避免重复 addCollisionObject） */
    private final AtomicBoolean inPhysicsSpace = new AtomicBoolean(false);
    /** 仅服务端主线程持有，覆盖从申请入场到注销的整个生命周期。 */
    private @Nullable ArmsTerrain terrainHold;

    /**
     * 宿主位置写入的来源分类与位移摄入（作用域栈 + 锚点 + pin）。
     * <p>
     * 由 {@code mixin/EntityPositionWriteMixin} 的判定点写入、{@link #applyExternalDisplacement} 采纳，
     * 并在 {@code common/ArmsCoreServerEvents.java#syncToClients} 的位姿采样处消费 pin。两端各持有一份：
     * 客户端实例也持有它，因为客户端玩家实体走的是同一条 {@code Entity#setPos} 注入链。
     */
    @Getter
    private final HostPositionIntake positionIntake;

    /** 主线程维护身体成员和外部连接。运动控制与 IK 共享同一份关节快照。 */
    @Getter
    private final AssemblyTopology<AbstractPart<?>> topology = new AssemblyTopology<>(this, this::getRootSubPart);

    /** 主线程读取机体拓扑持有的几何缓存，参考系由运动控制中枢确定。 */
    @Override
    public AssemblyGeometry getAssemblyGeometry() {
        return topology.geometry();
    }
    @Getter
    private final Map<UUID, AbstractPart<?>> partMap = topology.parts();
    /** 核心在构造时确定，换核心需要创建另一具装配体。 */
    @Getter
    private final @NotNull BodyPart corePart;
    /** 身体组成引用的素体 ID；直接构造的身体可以没有素体。 */
    @Getter
    private final Optional<ResourceLocation> frameId;
    @Getter
    private final ArmsFrame.Camera cameraSettings;
    @Getter
    private final @Nullable MechaBodyAnimation bodyAnimation;
    private final MechaMotionInputs animationMotion;
    private final @Nullable ArmAim armAim;
    @Getter
    private final MechaControlAttr controlAttr;
    /** 身体的外部连接。双端都持有关节对象，客户端仅用于解析装配和动画链。 */
    @Getter
    private List<ArmsBodyAssembly.Link> bodyLinks;
    @Getter
    private final SubsystemController subsystemController;
    private boolean subsystemsInitialized;
    @Getter
    private String assemblyName = "ArmsCore";
    private boolean bodyDirty;
    private volatile boolean isRemoved;
    /** 只在物理线程读写，维度关闭后由主线程清空。 */
    @Getter
    @Nullable
    private ArmsBodyPhysics bodyPhysics;
    private final CompletableFuture<Void> bodyReleased = new CompletableFuture<>();
    /**
     * 已由 SubPart 结算、等待本 tick 零件全部收尾后投递回宿主实体的伤害。
     * <p>
     * 零件 {@code postTick} 在 Machine-Max 的 NORMAL 相位逐件通告，组装体只能在更晚的 LOW 相位
     * 统一投递，保证同批多件伤害只落地一次，且投递发生在零件伤害协议帧之外。
     * 玩家宿主与 {@link ArmsEntity} 宿主共用这份账本，最终都落到宿主实体的原版 {@code hurt}。
     * 多条命中合并为一次投递：金额与残余穿深求和，来源、命中几何、扩展与回调取本批第一条命中。
     */
    private final List<HostDamageEntry> pendingHostDamage = new ArrayList<>();
    /** 本批第一条命中的协议上下文，与 {@link #pendingHostDamage} 同批写入、取出与清空。 */
    private @Nullable BFDamageContext pendingHostDamageContext;

    /** 一次已入账的零件伤害在命中时刻冻结的金额与残余穿深。 */
    private record HostDamageEntry(float damage, float residualPenetration) {
    }

    // ==========================================
    // 构造
    // ==========================================

    /**
     * 服务端构造：创建控制器刚体与状态机。
     * <p>
     * 控制器几何取自 {@link MechaControlAttr}，物理空间直接取自所在 Level（见类注释的构造前置），
     * 着地扫掠与越障探针都从这个空间发起。
     * <p>
     * 刚体只被构造、<b>尚未加入物理空间</b>：入世需要调用方另经
     * {@code SparkLevel.submitImmediateTask} 执行 {@link #enterPhysicsSpace(com.jme3.math.Vector3f)}。
     * 入世之前
     * {@code getCollisionSpace()} 返回 {@code null}，控制器只依赖构造时注入的那一份空间引用。
     *
     * @param level      所在世界；其物理空间必须已初始化（见类注释的构造前置）
     * @param assemblyId 装配体 UUID
     * @param corePart   尚未归属装配体、尚未入世的核心部件
     */
    public ArmsCore(Level level, UUID assemblyId, BodyPart corePart) {
        this(level, assemblyId, BodySource.ASSEMBLY, Optional.empty(), null,
                new ArmsBodyAssembly(corePart, List.of(corePart), List.of(), "ArmsCore"));
    }

    /** 从素体构造服务端机体，核心根使用指定世界位姿；成员和关节均未入世。 */
    public static ArmsCore fromFrame(Level level, UUID assemblyId, ResourceLocation frameId, Transform rootPose) {
        if (level.isClientSide()) throw new IllegalArgumentException("素体只能由服务端新建");
        ArmsFrame frame = requireFrame(frameId);
        var prepared = ArmsBodyAssembly.create(level, frame, rootPose);
        try {
            return new ArmsCore(level, assemblyId, BodySource.FRAME, Optional.of(frameId), frame, prepared);
        } catch (RuntimeException | Error failure) {
            prepared.parts().forEach(AbstractPart::discardUnattached);
            throw failure;
        }
    }

    private static UUID requireSameAssembly(UUID assemblyId, ArmsBodyData data) {
        if (!assemblyId.equals(data.assemblyId())) {
            throw new IllegalArgumentException("装配体 UUID 与身体快照不一致：" + assemblyId + " / " + data.assemblyId());
        }
        return assemblyId;
    }

    /** 先解析素体定义，再按存档中的实际成员和连接恢复身体；装配体身份取自快照。 */
    public ArmsCore(Level level, ArmsBodyData data) {
        this(level, data.assemblyId(), BodySource.ASSEMBLY, data.frameId(),
                data.frameId().map(ArmsCore::requireFrame).orElse(null),
                ArmsBodyAssembly.restore(level, data, true));
    }

    private static ArmsFrame requireFrame(ResourceLocation id) {
        ArmsFrame frame = ArmsFrameModule.INSTANCE.get(false, id);
        if (frame == null) throw new IllegalArgumentException("找不到已发布的素体 " + id);
        return frame;
    }

    /** 只有从完整素体定义直接新建的身体可共用步态。快照即便带素体 ID，也可能已经换装。 */
    private enum BodySource { FRAME, ASSEMBLY, CLIENT }

    private ArmsCore(Level level, UUID assemblyId, BodySource source, Optional<ResourceLocation> frameId,
                     @Nullable ArmsFrame frame, ArmsBodyAssembly bodyData) {
        this.level = level;
        this.assemblyId = assemblyId;
        this.authoritative = source != BodySource.CLIENT;
        this.corePart = java.util.Objects.requireNonNull(bodyData.core());
        this.frameId = frameId;
        // 客户端从已发布的客户端素体配置取行动参数；服务端用本次构造/恢复的素体定义。
        ArmsFrame definition = authoritative ? frame
                : frameId.map(id -> ArmsFrameModule.INSTANCE.get(true, id)).orElse(null);
        this.cameraSettings = definition == null ? ArmsFrame.Camera.DEFAULT : definition.camera();
        this.controlAttr = MechaControlAttr.forCharacter(
                definition == null ? ArmsFrame.Locomotion.DEFAULT : definition.locomotion());
        this.bodyLinks = bodyData.links();
        this.subsystemController = new ArmsSubsystemController(this, level);
        // 先校验核心和成员的归属，再建立控制器，防止无效输入产生半成品装配体。
        bodyData.parts().forEach(this::validateMember);
        // 唯一中枢只从核心 Part 的全部 SubPart 按类型解析；失败发生在分配身体与发布之前。
        this.controllerSubsystem = MechaControllerSubsystem.requireUnique(corePart);
        this.motionReference = controllerSubsystem.getSubPart();
        if (authoritative) {
            var physicsLevel = SparkLevel.getPhysicsLevel(level);
            MechaCharacter body = new MechaCharacter(
                    controlAttr,
                    physicsLevel.getWorld(),
                    physicsLevel);
            this.mechaControl = new MechaControl(controlAttr, body);
        } else {
            // 客户端也建编排器，但不给身体：表现层编排（常驻并行动画层、姿态状态机）住在它里面，
            // 客户端必须有一个实例才能推进动画。客户端的那一份不推进逻辑树、不碰刚体，
            // 各项由下行通道写入（见 common/control/MechaControl.java 的类注释）。
            this.mechaControl = new MechaControl(controlAttr, null);
        }
        mechaControl.getPresentation().setAutoHeadRotation(definition == null || definition.autoHeadRotation());
        this.bodyAnimation = DEFAULT_FRAME_ID.equals(frameId.orElse(null)) ? new MechaBodyAnimation(this) : null;
        this.animationMotion = new MechaMotionInputs(bodyAnimation != null
                ? bodyAnimation.getMolangContext() : corePart.getMechaMolangContext());
        this.armAim = authoritative && definition != null
                ? definition.aimArm().filter(ArmsFrame.AimArm::ik).map(ArmAim::new).orElse(null) : null;
        this.syncedData = buildSyncedData(this);
        // 呈现缓冲只在客户端分配：服务端没有呈现路径，{@code DATA_POS} 在那边就是权威值本身
        this.presentationMotion = level.isClientSide() ? new PoseMotionBuffer() : null;
        this.presentationPose = level.isClientSide()
                ? new PoseDelayBuffer(PRESENTATION_SPARE, PoseDelayBuffer.DEFAULT_SNAP_DISTANCE)
                : null;
        // 放在最后：HostPositionIntake 的判据会读 level 与 authoritative，两者此时都已就位。
        // 不以字段初始化器写在声明处，那样会在 level 赋值之前构造它
        this.positionIntake = new HostPositionIntake(this);
        bodyData.parts().forEach(this::addPart);
        for (var link : bodyLinks) topology.addConnection(link.advanced(), link.simple());
        // 成员归属已建立：中枢显式绑定唯一运行时，动画目标与支撑装配随后就绪，再触发子系统回调。
        controllerSubsystem.bindRuntime(mechaControl);
        refreshBodyBindings();
        subsystemController.initAllSubsystems();
        finishBodyBindings(source == BodySource.FRAME ? frame : null);
        subsystemsInitialized = true;
        this.assemblyName = bodyData.name();
    }

    private void refreshBodyBindings() {
        mechaControl.getLocomotion().bind(getRootSubPart(), topology,
                List.of(LocomotionAttr.DEFAULT_LEG, LocomotionAttr.DEFAULT_LEG));
        if (authoritative) mechaControl.bindThrusters(subsystemController);
        List<IAnimatable<?>> targets = new ArrayList<>();
        if (bodyAnimation != null) targets.add(bodyAnimation);
        targets.add(corePart);
        for (var part : topology.nodes()) if (part != corePart) targets.add(part);
        mechaControl.getPresentation().attach(targets);
    }

    /** 装配加载收尾。先重建信号和驱动器索引，再按实际关节采样步态，入场时可直接使用。 */
    private void finishBodyBindings(@Nullable ArmsFrame template) {
        SignalTopology.clearSignalStorage(partMap.values(), subsystemController);
        SignalTopology.rebuildSignalTargets(partMap.values());
        subsystemController.onVehicleStructureChanged();
        mechaControl.getLocomotion().loadWalkCycles(template);
    }

    /**
     * 客户端主线程恢复刚体与关节，关节只供动画链绑定，不加入物理空间。
     * <p>
     * 客户端不运行物理模拟（D1），因此这里不读物理空间，也就不受服务端那条
     * 「物理空间必须已初始化」的构造前置约束。表现层编排器同时建立（见 {@link #mechaControl}），
     * 但没有身体、没有逻辑树。
     *
     * @param level      客户端所在世界
     * @param assemblyId 装配体 UUID（与服务端一致）
     * @param data       完整身体组成，构造前会校验并恢复成员
     * @return 客户端侧实例
     */
    public static ArmsCore newClientInstance(Level level, UUID assemblyId, ArmsBodyData data) {
        return new ArmsCore(level, requireSameAssembly(assemblyId, data), BodySource.CLIENT, data.frameId(), null,
                ArmsBodyAssembly.restore(level, data, true));
    }

    public static ArmsCore newClientInstance(Level level, ArmsBodyData data) {
        return newClientInstance(level, data.assemblyId(), data);
    }

    /**
     * 服务端存档或新实体入世前建立静态起始状态：保留装配结构与已恢复的部件状态，
     * 清掉瞬时速度，并把同步位姿种子设为指定探针中心与偏航。
     * <p>
     * 只在运行期核心尚未进入物理空间时由主线程调用。控制器与子零件的速度都不续接线，
     * 控制器内部逻辑变量保持构造时默认值。
     */
    public void initializePlacementState(Vector3f controllerCenter, float yawDegrees) {
        if (!authoritative) throw new IllegalStateException("客户端镜像不能写入服务端种子");
        if (isInLevel()) throw new IllegalStateException("已入世的装配体不能重置起始位姿");
        MechaCharacter body = getBody();
        body.setBodyYaw(yawDegrees);
        body.setLinearVelocity(Vector3f.ZERO);
        body.setAngularVelocity(Vector3f.ZERO);
        for (SubPart child : collectSubParts(partMap.values())) {
            Vector3f zeroLinear = new Vector3f();
            Vector3f zeroAngular = new Vector3f();
            child.setLinearVelocity(zeroLinear);
            child.setAngularVelocity(zeroAngular);
            // 输入的门控只允许解锁后的同步写回落到刚体；构造期 updateLock 为真，这里必须同时直写物理体。
            child.body.setLinearVelocity(zeroLinear);
            child.body.setAngularVelocity(zeroAngular);
        }
        syncedData.set(DATA_POS, new org.joml.Vector3f(controllerCenter.x, controllerCenter.y, controllerCenter.z));
        syncedData.set(DATA_VEL, new org.joml.Vector3f());
        syncedData.set(DATA_YAW, new Rotations(0f, yawDegrees, 0f));
        syncedData.set(DATA_HEAD, new Rotations(0f, 0f, 0f));
    }

    /** 客户端注册服务端分配的子部件 ID，并仅将运动学刚体加入物理空间。 */
    synchronized void enterClientBody() {
        var children = collectSubParts(partMap.values());
        children.forEach(ObjectManager::addDestroyableObject);
        SparkLevel.getPhysicsLevel(level).submitImmediateTask(PPhase.PRE, () -> {
            synchronized (this) {
                if (isRemoved) return null;
                var world = SparkLevel.getPhysicsLevel(level).getWorld();
                for (var child : children) {
                    if (!child.isRemoved() && !child.body.isInWorld()) world.addCollisionObject(child.body);
                }
            }
            return null;
        });
    }

    private static List<SubPart> collectSubParts(Collection<? extends AbstractPart<?>> parts) {
        return parts.stream().flatMap(part -> part.subParts.values().stream()).toList();
    }

    /**
     * 按 {@link #DEFAULT_VALUES} 定义并构建同步数据容器。
     * <p>
     * {@code Builder} 以运行时类 {@code ArmsCore.class} 取容量（沿父类链起点为 0），
     * {@code build()} 要求 id 区间连续且无空槽，因此这里必须定义全部 accessor。
     */
    private static SynchedEntityData buildSyncedData(ArmsCore holder) {
        SynchedEntityData.Builder builder = new SynchedEntityData.Builder(holder);
        Defaults.applyTo(builder);
        return builder.build();
    }

    /**
     * 把 {@link #DEFAULT_VALUES} 里的每一项按 accessor 定义进 builder。
     * <p>
     * 单独抽成一个方法而不用 {@code DEFAULT_VALUES.forEach(builder::define)}：后者的
     * {@code BiConsumer} 无法承载 {@code EntityDataAccessor<?>} 与 {@code Object} 之间的
     * 通配符捕获，编译期推不出 {@code define} 的类型参数。
     */
    private static final class Defaults {
        private Defaults() {
        }

        @SuppressWarnings("unchecked")
        static void applyTo(SynchedEntityData.Builder builder) {
            for (Map.Entry<EntityDataAccessor<?>, Object> entry : DEFAULT_VALUES.entrySet()) {
                builder.define((EntityDataAccessor<Object>) entry.getKey(), entry.getValue());
            }
        }
    }

    // ==========================================
    // 同步
    // ==========================================

    /** 仅在字段变化时解码。两端的同步值均供只读采样，禁止回写控制器。 */
    @Override
    public void onSyncedDataUpdated(@NotNull EntityDataAccessor<?> key) {
        if (key == DATA_MOVE_INTENT) syncedMoveIntent = WorldDirection.unpack(syncedData.get(DATA_MOVE_INTENT));
    }

    /** 核心位姿完整写入同步表后入队一次。重复位姿由机体包显式推进。 */
    @Override
    public void onSyncedDataUpdated(@NotNull List<SynchedEntityData.DataValue<?>> dataValues) {
        if (presentationPose != null && containsPose(dataValues)) pushSyncedPose();
    }

    public static boolean containsPose(List<SynchedEntityData.DataValue<?>> dataValues) {
        for (SynchedEntityData.DataValue<?> value : dataValues) {
            if (value.id() == DATA_POS.id() || value.id() == DATA_YAW.id()) return true;
        }
        return false;
    }

    private void pushSyncedPose() {
        org.joml.Vector3f position = syncedData.get(DATA_POS);
        float yaw = syncedData.get(DATA_YAW).getY();
        presentationPose.push(new Vector3f(position.x, position.y, position.z), yawQuaternion(yaw));
    }

    /** 先推进核心位姿样本，再关联本 tick 动作。 */
    public void repeatPresentationPose() {
        if (presentationPose != null && !presentationPose.repeatLatest()) pushSyncedPose();
    }

    // ==========================================
    // 呈现位姿（客户端）
    // ==========================================

    /**
     * 把一个客户端 tick 的时间推进到呈现位姿上。
     * <p>
     * <b>调用线程：客户端主线程，每 tick 恰好一次</b>，由
     * {@code client/MechaPoseDelayTick.java#onClientTickPre} 在 {@code ClientTickEvent.Pre} 扇出。
     * <p>
     * <b>相位是硬约束，必须早于实体 tick。</b> 本对样本有两个消费者：{@code PlayerTickEvent.Post}
     * 把宿主实体摆到右端（机体模型画在宿主实体的渲染原点上），渲染期按 {@code partialTick} 在两端之间
     * 插值。放到本 tick 更晚的相位（例如 {@code LevelTickEvent.Post}），宿主实体那一步读到的就是上一
     * tick 推进出来的右端，模型的样对整体比子零件调试框落后一份样本，行走时相差 0.3 m 上下。
     * @return 随本次呈现交付的一次性动作，服务端和停帧时返回空列表
     */
    public List<MotionEvent> advancePresentationPose() {
        PoseDelayBuffer buffer = this.presentationPose;
        if (buffer == null) return List.of();
        buffer.advance();
        return presentationMotion.advance(buffer, mechaControl);
    }

    /**
     * 客户端主线程在位姿写入后关联动作事件，首次跟踪时断开连续运动历史。
     * @param events 本批动作事件
     * @param reset 是否建立跟踪基线
     * @param phases 步态相位样本
     */
    public void receiveMotion(List<MotionEvent> events, boolean reset, ByteImmutableList phases) {
        if (presentationMotion == null) return;
        if (reset) {
            animationMotion.resetMotionFilters();
            getAssemblyGeometry().invalidate();
        }
        var state = ArmsCoreServerEvents.readLogicState(syncedData);
        if (state != null) presentationMotion.push(presentationPose,
                new MotionChannel.Frame(state, events, reset, syncedData.get(DATA_WALK_RATE), phases, null),
                mechaControl, MechaMotionInputs.Sample.read(this, presentationPose.newestIndex()));
    }

    /**
     * 在现有同步字段上补齐 {@code DATA_POS} 与 {@code DATA_YAW}。
     * 完整位姿批次和实体生成快照都要携带这两个字段。
     * 入参可以为 {@code null}，返回新列表，不修改调用方的脏列表。
     */
    public List<SynchedEntityData.DataValue<?>> withPoseHeartbeat(
            @Nullable List<SynchedEntityData.DataValue<?>> source) {
        List<SynchedEntityData.DataValue<?>> values = source == null
                ? new ArrayList<>(2) : new ArrayList<>(source);
        int positionId = DATA_POS.id();
        int yawId = DATA_YAW.id();
        boolean hasPosition = false;
        boolean hasYaw = false;
        for (SynchedEntityData.DataValue<?> value : values) {
            if (value.id() == positionId) hasPosition = true;
            else if (value.id() == yawId) hasYaw = true;
        }
        if (!hasPosition) {
            values.add(SynchedEntityData.DataValue.create(DATA_POS, syncedData.get(DATA_POS)));
        }
        if (!hasYaw) {
            values.add(SynchedEntityData.DataValue.create(DATA_YAW, syncedData.get(DATA_YAW)));
        }
        return values;
    }

    /**
     * 取呈现区间的探针中心（世界坐标）。水平位置与身体共用根部件的样本对，
     * 竖直位置沿用服务端已扣除动态站高偏移的中心高度。
     *
     * @param partialTick 渲染部分 tick，{@code [0, 1)}；取 {@code 1f} 即区间右端
     * @param dest        输出（{@code org.joml.Vector3f}），避免渲染期分配
     * @return {@code false} 表示还没有样本，{@code dest} 未被写入
     */
    public boolean lerpPresentationPosition(float partialTick, org.joml.@NotNull Vector3f dest) {
        PoseDelayBuffer buffer = this.presentationPose;
        if (buffer == null || !buffer.hasSample()) return false;
        SubPart root = getRootSubPart();
        Vector3f from = root.oldTransform.getTranslation();
        Vector3f to = root.transform.getTranslation();
        float fromY = buffer.left().getTranslation().y;
        float toY = buffer.right().getTranslation().y;
        dest.set(from.x + (to.x - from.x) * partialTick,
                fromY + (toY - fromY) * partialTick,
                from.z + (to.z - from.z) * partialTick);
        return true;
    }

    /** 取呈现区间内运动参考根零件的实际位置，供相机跟随物理机体。 */
    public boolean lerpPresentationRootPosition(float partialTick, org.joml.@NotNull Vector3f dest) {
        PoseDelayBuffer buffer = this.presentationPose;
        if (buffer == null || !buffer.hasSample()) return false;
        SubPart root = getRootSubPart();
        Vector3f from = root.oldTransform.getTranslation();
        Vector3f to = root.transform.getTranslation();
        dest.set(from.x + (to.x - from.x) * partialTick,
                from.y + (to.y - from.y) * partialTick,
                from.z + (to.z - from.z) * partialTick);
        return true;
    }

    /**
     * 取呈现区间的插值朝向（度，归约到 {@code [-180, 180)}）。
     * <p>
     * 走最短角路径：样本里的旋转是「只由偏航构造的四元数」，两端各自解出偏航后按
     * {@link Mth#rotLerp} 插值，因此 {@code 350° → 10°} 走 {@code +20°} 而不是绕一整圈。
     *
     * @param partialTick 渲染部分 tick，{@code [0, 1)}
     * @return 朝向（度）；还没有样本时退化为同步值本身
     */
    public float lerpPresentationYaw(float partialTick) {
        PoseDelayBuffer buffer = this.presentationPose;
        if (buffer == null || !buffer.hasSample()) {
            return getSyncedData().get(DATA_YAW).getY();
        }
        return Mth.wrapDegrees(Mth.rotLerp(partialTick,
                yawDegrees(buffer.left().getRotation()),
                yawDegrees(buffer.right().getRotation())));
    }

    /**
     * 呈现缓冲累计停住的 tick 数：余量耗尽、这一 tick 没有前进。
     * <p>
     * 诊断用（录制进 CSV 的附加列）。它与 {@link #presentationReserve()} 一起回答「停帧是供给不足
     * 还是播放太快」：停住数持续增长而余量始终为 0，就是供给的样本比播放的 tick 少。
     *
     * @return 累计次数；服务端或缓冲未建立时为 0
     */
    public long presentationStarvedTicks() {
        PoseDelayBuffer buffer = this.presentationPose;
        return buffer == null ? 0L : buffer.starvedTicks();
    }

    /**
     * 呈现缓冲累计丢掉的样本数：积压超过 {@code spare + 2} 时向前跳、把延迟限回稳态值的累计量。
     *
     * @return 累计样本数；服务端或缓冲未建立时为 0
     */
    public long presentationSkippedSamples() {
        PoseDelayBuffer buffer = this.presentationPose;
        return buffer == null ? 0L : buffer.skippedSamples();
    }

    /**
     * 当前余量（样本数）：除了呈现区间右端之外还留着的样本数，{@code 0} 表示下一 tick 就会停住。
     *
     * @return 余量；服务端或缓冲未建立时为 {@code -1}
     */
    public long presentationReserve() {
        PoseDelayBuffer buffer = this.presentationPose;
        return buffer == null ? -1L : buffer.reserve();
    }

    /** 把偏航（度）打包成只绕世界 Y 轴的四元数。 */
    private static Quaternion yawQuaternion(float degrees) {
        // 只给 Y 分量：x = z = 0 时 fromAngles 就是一次纯偏航旋转，与 yawDegrees 的取法互为逆
        return new Quaternion().fromAngles(0f, (float) Math.toRadians(degrees), 0f);
    }

    /** 从只绕世界 Y 轴的四元数解回偏航（度）。 */
    private static float yawDegrees(Quaternion rotation) {
        // 纯偏航四元数：y = sin(θ/2)、w = cos(θ/2)，θ ∈ (-π, π]
        return (float) Math.toDegrees(2.0 * Math.atan2(rotation.getY(), rotation.getW()));
    }

    // ==========================================
    // 物理步驱动
    // ==========================================

    /**
     * 单个物理步的时长 (s)。
     * <p>
     * 取自已初始化的物理空间，两端各自成立：服务端 {@code ServerPhysicsLevel(level, 5, ...)} 给出
     * {@code tps = baseStep × 20 = 100}，即 {@code 0.01 s}；客户端 {@code ClientPhysicsLevel(level, 3, ...)}
     * 给出 {@code tps = 60}，即约 {@code 0.0167 s}。
     * <p>
     * 刚体的 {@code getLinearVelocity} 三轴统一为 m/s，而宿主实体上
     * {@code deltaMovement} 的三个分量统一是「每 tick 位移」，换算就是 {@code ÷ 20}，与物理步长无关。
     * 本值用于按时长累加的量——物理步长本身、按秒计时的参数（跳跃助推窗口、闪避无敌）以及诊断。
     *
     * @return 物理步长 (s)
     * @throws IllegalStateException 所在 Level 的物理空间尚未初始化（见类注释的构造前置）
     */
    public float physicsStepSeconds() {
        return 1f / SparkLevel.getPhysicsLevel(level).getTps();
    }

    /**
     * 每物理步调用一次，由 Level 级注册表在 {@code PhysicsLevelTickEvent.Pre} 中扇出。
     * <p>
     * 执行顺序（硬约束）：
     * <ol>
     *   <li>服务端裁决逻辑状态，客户端应用同步快照。</li>
     *   <li>子系统读取本步状态，随后推进整机表现层、控制器与部件动画。</li>
     *   <li>消费本步控制器位姿和速度，更新身体约束的目标，再交给 Bullet 求解。</li>
     *   <li>发布逻辑状态快照供主线程读取（仅权威侧，见下）</li>
     * </ol>
     *
     * @param seconds 物理线程的单步时长（秒），非正或非有限时跳过
     */
    public void prePhysicsTick(double seconds) {
        if (!(seconds > 0) || !Double.isFinite(seconds)) return;
        float dt = (float) seconds;
        // 乘客态每步刷新：窄相否决的判据必须与本步的乘坐状态一致
        riddenAssembly = isRemoved ? null : resolveRiddenAssembly();
        MechaControl control = this.mechaControl;
        if (control == null || isRemoved || authoritative && !isInLevel()) return;
        var ik = authoritative ? subsystemController.ik() : null;
        MechaStateTrace.beginPhysicsStep(this, ++physicsTickCount);
        try {
            subsystemController.beginPhysicsStep(this, seconds);
            ControllerState controllerState = !authoritative || controllerSubsystem.isActive()
                    ? ControllerState.ACTIVE : ControllerState.DISABLED;
            boolean warped = authoritative && positionIntake.applyPendingWarp();
            control.beginPhysicsStep(dt, warped, controllerState);
            float rootYaw = Float.NaN;
            if (authoritative) {
                var body = control.getBody();
                rootYaw = animationMotion.updateServerInputs(body, getRootSubPart().body, dt, warped);
                var vel = body.getLinearVelocity(new Vector3f());
                var loc = body.getPhysicsLocation(new Vector3f());
                animationMotion.updateHoverPresentation(this, vel.x, vel.y, vel.z,
                        (float) Math.toDegrees(body.getCurrentYaw()), loc.y,
                        body.getHoverClearance(), body.isHoverOnWater(), dt);
            }
            if (bodyAnimation != null) {
                bodyAnimation.ensureModel();
                if (authoritative) bodyAnimation.updateServerPosition(control);
            }
            if (warped) {
                for (var subsystem : subsystemController.getAllSubsystems()) {
                    if (subsystem instanceof WeaponControllerSubsystem weapon) weapon.resetAim();
                }
            }
            // 需要实际起跳结果的机体在地面判定后交付本步动力，武器和关节仍在动画采样前接收控制量。
            if (bodyPhysics != null && control.hasThrusters()) subsystemController.preparePhysicsInputs();
            else subsystemController.prePhysicsTick();
            boolean active = !warped && controllerState == ControllerState.ACTIVE;
            if (authoritative) control.updateCombatPose(dt, controllerSubsystem.isMainWeaponHeld(), active);
            control.finishPhysicsStep(dt, controllerState, controllerSubsystem.getWeaponDirection(), rootYaw);
            if (armAim != null) armAim.requestPose(this, dt, !active);
            if (authoritative) control.prepareLegs(dt, active && riddenAssembly == null);
            partMap.values().forEach(AbstractPart::onPrePhysicsTick);

            var rig = ik == null ? null : ik.sample();
            if (rig != null) {
                var locomotion = control.getLocomotion();
                if (armAim != null) armAim.submitTarget(rig);
                locomotion.submitFootTargets(rig);
                rig.solve();
                locomotion.evaluateFeet(rig);
            }
            if (ik != null) subsystemController.applyAnimationTargets();
            else subsystemController.postAnimationPhysicsTick();
            if (bodyPhysics != null) {
                control.updateRootConstraint(bodyPhysics.rootConstraint(), dt, riddenAssembly, controllerState,
                        rig == null ? null : rig.getBasePose());
            }
            MechaStateTrace.recordSnapshotChanges(this, control);
            // 调试录制：未开启时只是一次 volatile 读，开销可忽略（见 common/debug/MechaTelemetry）
            MechaTelemetry.onPhysicsStep(this, dt, warped);

            // ③ 发布逻辑状态到主线程（位姿由主线程直接读控制器刚体）。
            // 仅权威侧：客户端不从容器反推状态——它的各项是下行通道送来的，发布它们没有消费者，
            // 而同一条容器又会被下一步的下行写入覆盖，等于给同一个量造出两个来源。
            if (!authoritative) return;
            // 各项与上一步全同时沿用旧对象、不新建：读取端（common/ArmsCoreServerEvents.java#syncToClients）
            // 每 tick 取一次组件值、不比较引用，因此沿用旧对象对它不可见；而逻辑层每个物理子步推进一次、
            // 主线程每 tick 才取一次读，多数子步的各项与上一步相同。
            var previous = getLogicState();
            var state = previous == null ? control.snapshotLogicState() : control.snapshotLogicStateIfChanged(previous);
            outgoing.publishPhysics(state, control.motionEvents(), warped, control.getPresentation());
        } finally {
            subsystemController.endPhysicsStep();
            if (ik != null) ik.finish();
            MechaStateTrace.endPhysicsStep();
        }
    }

    /** 求解完成后由 Level 的物理 Post 相位调用。 */
    public void postPhysicsTick() {
        if (isRemoved || authoritative && !isInLevel()) return;
        if (bodyPhysics != null) mechaControl.sampleBody();
        subsystemController.postPhysicsTick();
        partMap.values().forEach(AbstractPart::onPostPhysicsTick);
        MechaTelemetry.onFeetIntegrated(this);
    }

    /** 主线程申请出生地形。身体入场前没有动态刚体参与求解。 */
    void requestPhysicsEntry(Vector3f target) {
        if (!authoritative || isRemoved || isInLevel() || terrainHold != null) return;
        terrainHold = new ArmsTerrain(SparkLevel.getPhysicsLevel(level).getTerrainManager(), assemblyId, target);
    }

    void updateTerrainHold() {
        if (terrainHold != null) terrainHold.update(this);
    }

    /** 在物理线程一次性定位身体。探针保留在空间外，避免额外质量和重复的碰撞响应。 */
    public synchronized void enterPhysicsSpace(Vector3f controllerCenter) {
        if (!authoritative || isRemoved || isInLevel()) return;
        var space = SparkLevel.getPhysicsLevel(level).getWorld();
        MechaCharacter body = getBody();
        // 初始站高由连接已建立、支撑已绑定的实际布放姿态求得；同一结果写入探针与根目标。
        float initialOffset = mechaControl.initialSupportOffsetY();
        body.warp(controllerCenter);
        body.initializeSupportOffset(initialOffset);
        var physicalBody = new ArmsBodyPhysics(getRootSubPart(), partMap.values(), body, initialOffset,
                controlAttr.locomotion());
        if (!controllerSubsystem.isActive()) physicalBody.rootConstraint().suspend();
        try {
            physicalBody.enter(space);
            bodyPhysics = physicalBody;
            inPhysicsSpace.set(true);
        } catch (RuntimeException | Error failure) {
            physicalBody.leave(space);
            physicalBody.release();
            throw failure;
        }
    }

    /** 在同一物理阶段传送控制器和身体，保持关节之间的相对姿态。 */
    void warpController(Vector3f target) {
        if (isRemoved) return;
        var controller = getBody();
        // 两端都以脚底加固定半高为中心，姿态请求和髋部跟随误差不能参与整体平移。
        var delta = target.subtract(controller.getPhysicsLocation(null));
        controller.warp(target);
        if (bodyPhysics != null) bodyPhysics.warp(delta);
    }

    // ==========================================
    // 宿主绑定
    // ==========================================

    /**
     * 采纳一次外部位移：暂时钉住 {@code DATA_POS}，下一物理步开始时整体传送。
     * <p>
     * 由 {@code mixin/EntityPositionWriteMixin} 在 {@code Entity#setPos(double,double,double)} 的 {@code HEAD}
     * 处、且作用域栈为空时调用。分类判据（栈空不空、目标是否等于锚点）在
     * {@link HostPositionIntake#isInScope()} 与 {@link HostPositionIntake#isAtAnchor(double, double, double)}，
     * 采纳与投递在 {@link HostPositionIntake#intake}，本方法只负责把这次写入的目标转交过去。
     * <p>
     * 目标由调用方传入而不是在这里从实体读：{@code HEAD} 注入点的时点早于原版方法体，此刻
     * {@code Entity#getX()} 一族返回的仍是<b>上一次</b>写入的值，只有入参是这一次的目标。
     * <p>
     * 宿主由本类自己的 {@link #host} 承担，不入参：发起这次写入的实体与该引用由绑定关系维持一致
     * （{@code IArmsHost#setControlledArmsCore} 同时写两个方向），调用方已经用它取到了本实例。
     * <p>
     * 摄入成立时发生三件事：
     * <ol>
     *   <li><b>pin</b> —— 在 warp 真正落地之前，{@code ArmsCoreServerEvents#syncToClients} 用目标填
     *       {@code DATA_POS}，客户端因此不会被旧的刚体位置拉回旧处；</li>
     *   <li><b>warp</b> —— 在步初调用 {@link MechaCharacter#warp}，保留水平动量、清垂直分量；</li>
     *   <li><b>落点合并</b> —— 两次物理步之间只采纳最后一次传送目标。</li>
     * </ol>
     * 客户端实例同样走这条路径：它没有控制器刚体，只武装 pin，客户端手里的
     * {@code DATA_POS} 因此与实体位置一致。
     *
     * @param x 这次写入的目标 X（包围盒底面基准）
     * @param y 这次写入的目标 Y
     * @param z 这次写入的目标 Z
     * @return 已采纳时返回判定结果（目标 + 判定路径）；未采纳时为 {@code null}
     */
    public @Nullable HostPositionIntake.Decision applyExternalDisplacement(double x, double y, double z) {
        return positionIntake.intake(x, y, z);
    }

    /**
     * 宿主实体的网络 id，供创建包携带。
     * <p>
     * 未绑定宿主时返回 {@link ArmsCoreCreatePayload#NO_HOST_ENTITY} —— 客户端的绑定判据是
     * 「{@code hostEntityId} 等于本地玩家实体 id」，用 {@code 0} 兜底会让世界里的第 0 号实体
     * 错误地收到绑定。
     */
    public int getBoundHostEntityId() {
        IArmsHost current = this.host;
        return current == null
                ? ArmsCoreCreatePayload.NO_HOST_ENTITY
                : current.getHostEntity().getId();
    }

    /**
     * 建立 / 解除绑定：宿主实体一侧的便捷入口。
     * <p>
     * 等价的直接写法是
     * {@code ((IArmsHost) host).setControlledArmsCore(core)}——绑定关系的唯一入口就是它，
     * 本方法只负责把参数从 {@link Entity} 转成宿主身份，便于 {@code Entity} 类型的调用点使用。
     * 两个方向的一致性、单宿主唯一性、以及绑定变化时的输入重置都在
     * {@link IArmsHost#setControlledArmsCore} 内完成。
     *
     * @param host 宿主实体；{@code null} 表示不做任何事
     * @param core 该宿主现在承载的装配体；{@code null} 表示解绑
     */
    public static void bindHostOf(@Nullable Entity host, @Nullable ArmsCore core) {
        if (host instanceof IArmsHost armsHost) {
            armsHost.setControlledArmsCore(core);
        }
    }

    /**
     * 返回本核心的控制器刚体。
     * <p>
     * 它由 {@link MechaControl} 持有（服务端构造时创建），此处只是转发，便于外部在
     * 创建路径中直接拿到它做入世与出生点设置。
     *
     * @return 本核心的动力学角色控制器（胶囊刚体）
     * @throws IllegalStateException 在客户端实例上调用（客户端不持有控制器，见 D1）
     */
    public MechaCharacter getBody() {
        MechaControl control = this.mechaControl;
        if (control == null || !control.hasBody()) {
            throw new IllegalStateException(
                    "客户端 ArmsCore 不持有控制器（计划 D1：客户端不运行物理模拟）");
        }
        return control.getBody();
    }

    /**
     * 本装配体当前是否处于冲刺步态。主线程可读，两端同义。
     * <p>
     * 权威侧读逻辑树发布的快照，客户端读下行通道送来的那一份；两者都是
     * {@link MechaControl.LogicStateSnapshot}，主线程读它们不需要碰物理线程独占的状态变量容器。
     * <p>
     * 消费者是宿主实体的冲刺旗标：绑定期间该旗标连同 {@code MOVEMENT_SPEED} 上的冲刺修饰符由本方法
     * 决定，见 {@link IArmsHost#applySprinting(boolean)}。原版把「冲刺」用于视野缩放、攻击击退与
     * 疾跑速度修饰符三处，因此宿主实体必须与机体同义，不能各说各话。
     *
     * @return 步态为 {@link Gait#SPRINT} 时为 {@code true}；尚未发布过逻辑状态时为 {@code false}
     */
    /** 外部输入入口的薄委托：物理步开始时由编排器消费。 */
    public void writeConditionSnapshot(MechaConditionSnapshot snapshot) {
        if (snapshot == MechaConditionSnapshot.EMPTY && armAim != null) armAim.invalidate();
        mechaControl.applyConditionSnapshot(snapshot);
    }

    /** 离散事件入口的薄委托：事件锁存到下一物理步消费。 */
    public void postEvent(MechaEvent event) {
        mechaControl.postEvent(event);
    }

    /** 批量投递离散事件。 */
    public void postEvents(Collection<MechaEvent> events) {
        for (MechaEvent event : events) mechaControl.postEvent(event);
    }

    public boolean isSprintGait() {
        MechaControl control = this.mechaControl;
        if (control == null) return false;
        MechaControl.LogicStateSnapshot state = authoritative
                ? getLogicState()
                : control.getSyncedLogicState();
        return state != null && state.gait() == Gait.SPRINT;
    }

    /** 当前操作模式。权威侧读逻辑快照，客户端读下行快照；尚无快照时为一般模式。 */
    public OperatorMode getOperatorMode() {
        MechaControl control = this.mechaControl;
        if (control == null) return OperatorMode.EXPLORE;
        MechaControl.LogicStateSnapshot state = authoritative
                ? getLogicState()
                : control.getSyncedLogicState();
        return state == null ? OperatorMode.EXPLORE : state.operatorMode();
    }

    // ==========================================
    // IPartAssembly
    // ==========================================

    @Override
    public boolean isInLevel() {
        return inPhysicsSpace.get();
    }

    /** 修改名称同时标记组成快照待发送，因此保留带业务逻辑的 setter。 */
    @Override
    public void setAssemblyName(String name) {
        assemblyName = java.util.Objects.requireNonNull(name);
        bodyDirty = true;
    }

    @Override
    public float getTotalMass() {
        return (float) partMap.values().stream().mapToDouble(AbstractPart::getTotalMass).sum();
    }

    @Override
    public boolean acceptsPartType(AbstractPartType type) {
        return type instanceof BodyPartType || type instanceof RegularPartType;
    }

    /** 添加普通身体成员；核心身份由构造器确定。 */
    @Override
    public synchronized void addPart(AbstractPart<?> part) {
        validateMember(part);
        if (partMap.get(part.uuid) == part) return;
        topology.addPart(part);
        part.assembly = this;
        // 肢体刚体的窄相处理与控制器同源：乘坐时本装配体的任何刚体都不与载具的 SubPart 产生接触响应
        for (SubPart subPart : part.subParts.values()) {
            attachContactHandlers(subPart.body);
        }
        subsystemController.addSubsystems(part.getAllSubsystems());
        if (subsystemsInitialized) {
            refreshBodyBindings();
            finishBodyBindings(null);
        }
        bodyDirty = true;
    }

    /** 检查主线程装配入口的共同前置条件。 */
    private void validateMember(AbstractPart<?> part) {
        if (isRemoved) throw new IllegalStateException("装配体已释放");
        if (isInLevel()) throw new IllegalStateException("身体入世后暂不支持更换成员");
        if (!acceptsPartType(part.type) || part.level != level || part.isDestroyed()
                || part instanceof BodyPart body && body.isDisposed()
                || part.assembly != null && part.assembly != this) {
            throw new IllegalArgumentException("部件必须是同世界中尚未归属其他装配体的有效身体部件或普通部件");
        }
        if (part.subParts.isEmpty() || part.subParts.values().stream().anyMatch(child -> child.body.isInWorld())) {
            throw new IllegalArgumentException("身体部件必须具有尚未入世的子结构");
        }
    }

    /** 移除非核心成员并释放其结构；核心随整个装配体一起释放。 */
    @Override
    public synchronized void removePart(AbstractPart<?> part) {
        if (isInLevel()) throw new IllegalStateException("身体入世后暂不支持更换成员");
        if (part == corePart) throw new IllegalArgumentException("核心不能单独移除，请释放整个装配体");
        if (partMap.get(part.uuid) != part) return;
        topology.removePart(part);
        subsystemController.removeSubsystems(part.getAllSubsystems(), false);
        bodyLinks = bodyLinks.stream().filter(link -> link.advanced().subPart.part != part
                && link.simple().subPart.part != part).toList();
        part.assembly = null;
        part.destroy();
        if (subsystemsInitialized) {
            refreshBodyBindings();
            finishBodyBindings(null);
        }
        bodyDirty = true;
    }

    @Override
    public void connect(AbstractConnector connector1, AbstractConnector connector2, @Nullable AbstractPart<?> newPart) {
        throw new UnsupportedOperationException("身体连接尚未实现");
    }

    @Override
    public void disconnect(AbstractConnector connector) {
        // MM 也会从冲击路径请求断开；身体分裂接入前保留约束。
    }

    @Override
    public void onPartDamage(AbstractPart<?> part, float damage) {
        // 批次通告走下面的列表重载；这里只保留接口的单值入口。
    }

    /**
     * 把一次命中的几何复检到本装配体当前存在的 SubPart，供宿主代理实现 {@code BFHitResolver}。
     * <p>
     * 只在只读物理快照上查询，不修改零件、耐久或宿主状态，因此对同一入参可重复调用。只有属于本
     * 装配体、仍在场且命中箱激活的 SubPart 才是目标；已摧毁但尚未移除的残骸仍可命中，以继续
     * 推进其摧毁倒计时，未激活的命中箱与其它装配体的形状不参与本次路由。命中箱写入
     * {@code MMDamageExtensions.HIT_BOX}，使下游按真实命中的装甲箱而不是零件最厚箱结算。
     *
     * @param hitPoint 世界坐标射线起点
     * @param delta    搜索矢量，{@code hitPoint.add(delta)} 为终点
     * @return 命中目标及修正几何；核心当前不可路由、射线非有限或未命中本机零件时为 {@code null}
     */
    public @Nullable BFHitResolveResult resolveHitFor(Vec3 hitPoint, Vec3 delta) {
        if (!isHitRoutingActive() || hitPoint == null || delta == null) return null;
        if (!isFinite(hitPoint) || !isFinite(delta) || delta.lengthSqr() < 1.0e-12) return null;
        Vec3 end = hitPoint.add(delta);
        if (!isFinite(end)) return null;
        for (RayHit hit : RayQueryContext.begin(level, null, hitPoint, end, null).hits()) {
            if (!(hit instanceof SubPartRayHit target)) continue;
            SubPart subPart = target.subPart();
            if (subPart.part.assembly != this || subPart.isRemoved()) continue;
            HitBox hitBox = target.hitBox();
            if (!hitBox.isActive()) continue;
            BFDamageExtensions extensions = new BFDamageExtensions();
            extensions.set(MMDamageExtensions.HIT_BOX, hitBox);
            return new BFHitResolveResult(subPart, target.point(), target.normal(), extensions);
        }
        return null;
    }

    /**
     * 本核心当前是否能把宿主的 incoming 命中解析到零件：服务端权威实例、已入世且未释放。
     * <p>
     * 宿主代理据此区分“射线没打中任何零件”与“当前不是一具可路由的机体”：前者返回
     * {@code null} 表示假阳性，后者必须交还原版伤害流程。
     */
    public boolean isHitRoutingActive() {
        return authoritative && !isRemoved && isInLevel();
    }

    private static boolean isFinite(Vec3 value) {
        return Double.isFinite(value.x) && Double.isFinite(value.y) && Double.isFinite(value.z);
    }

    /** 当前绑定且仍可承伤的宿主实体；未绑定、绑定不一致或已移除/濒死时为 {@code null}。 */
    private @Nullable LivingEntity damageCarrier() {
        IArmsHost bound = this.host;
        if (bound == null || bound.getControlledArmsCore() != this) return null;
        LivingEntity carrier = bound.getHostEntity();
        return carrier.isRemoved() || carrier.isDeadOrDying() ? null : carrier;
    }

    /**
     * 零件结算后的伤害通告入口：只记账，不在这里投递。
     * <p>
     * 投递必须排在所有零件完成本 tick 结算之后，否则同一装配体后面的零件尚未通告，宿主只收到
     * 半批伤害；这里只把每条记录按 {@code vehicleDamage} 与命中时刻算出的残余穿深入账，
     * 并保留本批第一条命中的协议上下文供汇总投递使用。
     */
    @Override
    public void onPartDamage(AbstractPart<?> part, List<SubPartHitDamage> hits) {
        if (!authoritative || isRemoved || hits == null || hits.isEmpty()) return;
        if (damageCarrier() == null) return;
        synchronized (pendingHostDamage) {
            for (SubPartHitDamage hit : hits) {
                if (hit == null || !(hit.vehicleDamage() > 0f) || !Float.isFinite(hit.vehicleDamage())) continue;
                BFDamageContext ctx = hit.ctx();
                if (ctx == null) continue;
                HitBox hitBox = ctx.extensions().get(MMDamageExtensions.HIT_BOX);
                float residual = 0f;
                if (hitBox != null) {
                    float rha = hitBox.subPart.getRHA(ctx);
                    if (Float.isFinite(rha) && Float.isFinite(ctx.penetration())) {
                        residual = Math.max(0f, ctx.penetration() - rha);
                    }
                }
                if (pendingHostDamage.isEmpty()) pendingHostDamageContext = ctx;
                pendingHostDamage.add(new HostDamageEntry(hit.vehicleDamage(), residual));
            }
        }
    }

    /**
     * 主线程在零件结算后的 LOW 相位把本 tick 全部零件伤害汇总成一次投递：金额与残余穿深求和，
     * 来源、命中几何、扩展与回调沿用本批第一条命中。
     * <p>
     * 使用 {@link BFDamageApi#deliverTo} 而非直接写生命值：它临时把壳压为协议承载者，让原版
     * {@code LivingEntity#hurt} 的护甲、事件、无敌帧与死亡流程照常执行，同时不会把这次已归属
     * 零件的伤害再次路由回零件。每次取出即清空账本，投递失败也不重试。
     */
    public void deliverPendingDamage() {
        if (!authoritative) return;
        List<HostDamageEntry> batch;
        BFDamageContext first;
        synchronized (pendingHostDamage) {
            if (pendingHostDamage.isEmpty()) return;
            batch = List.copyOf(pendingHostDamage);
            pendingHostDamage.clear();
            first = pendingHostDamageContext;
            pendingHostDamageContext = null;
        }
        if (isRemoved) return;
        LivingEntity carrier = damageCarrier();
        if (carrier == null) return;
        float totalDamage = 0f;
        float totalResidual = 0f;
        for (HostDamageEntry entry : batch) {
            totalDamage += entry.damage();
            totalResidual += entry.residualPenetration();
        }
        if (!(totalDamage > 0f) || !Float.isFinite(totalDamage)) return;
        if (!Float.isFinite(totalResidual) || totalResidual < 0f) totalResidual = 0f;
        if (first == null) return;
        BFDamageContext delivery = new BFDamageContext(first.source(), totalDamage, first.hitVelocity(),
                first.hitPoint(), first.hitNormal(), totalResidual, first.extensions().copy(), first.handler());
        BFDamageApi.deliverTo(carrier, delivery);
    }

    @Override
    public void broadcastInteractionEvent(String eventName) {
        partMap.values().forEach(part -> part.triggerInteractionEvent(eventName));
    }

    @Override
    public void activatePhysics() {
        if (authoritative) getRootSubPart().body.activate();
    }

    /** 运动参考根 C：选中的运动控制中枢安装所在的 SubPart，不等同于核心件按质量选出的布放根。 */
    public SubPart getRootSubPart() {
        return motionReference;
    }

    /** 本步运动能力：权威侧读最近发布的逻辑快照，未步进过的实例现刷新一次；客户端读同步结果。 */
    public int getAvailableLocomotionModes() {
        if (!authoritative) {
            var synced = mechaControl.getSyncedLogicState();
            return synced == null ? 0 : synced.availableModes();
        }
        var published = getLogicState();
        return published != null ? published.availableModes() : mechaControl.refreshAvailableLocomotionModes();
    }

    /** 最近一次刷新的逐件步行参数；物理线程在刷新后读取，查询与测试只读当前列表视图。 */
    public List<LegDriveAttr> getDrivingAttrs() {
        return mechaControl.getLocomotion().walkingLegs();
    }

    /** 标记为 drive_terrain 的轮腿由控制器统一承重，避免与实体地形接触重复施力。 */
    public static boolean usesControllerTerrain(SubPart child) {
        return child.part instanceof BodyPart && child.part.variant.tags.contains(DRIVE_TERRAIN);
    }

    /** 即时查询。物理步内直接使用控制层在帧首汇总的质量。 */
    public float supportedMass() {
        var locomotion = mechaControl.getLocomotion();
        locomotion.refresh();
        return locomotion.supportedMass();
    }

    @Override
    public AbstractPart<?> findPart(UUID id) {
        return partMap.get(id);
    }

    /**
     * 本装配体当前乘坐的载具装配体；物理线程每步刷新，窄相回调里只读。
     *
     * <p>乘客态是窄相否决的判据，而 {@code Collide.Pre} 的回调本身不带「本装配体是否在乘坐」的信息，
     * 只能由这里提供。两端都刷新：客户端的运动学肢体同样不该与所乘客的载具产生接触对。</p>
     */
    @Nullable
    private volatile IPartAssembly riddenAssembly;

    /** 本实例实际进入控制流程的物理步序号，由物理线程递增。 */
    @Getter
    private long physicsTickCount;

    /**
     * 宿主当前乘坐的载具装配体。解析链：宿主实体 → {@code getVehicle()} → {@link MMVehicleEntity}
     * 绑定的核心；客户端代理尚未绑定时按载具 UUID 在 {@code ObjectManager} 反查，并检查根载具以覆盖
     * 乘坐在中间载具实体上的情形。只有仍在物理步进的载具算数。
     */
    public @Nullable IPartAssembly getRiddenAssembly() {
        return resolveRiddenAssembly();
    }

    private @Nullable IPartAssembly resolveRiddenAssembly() {
        IArmsHost host = this.host;
        if (host == null) return null;
        LivingEntity entity = host.getHostEntity();
        if (entity == null) return null;
        Entity vehicle = entity.getVehicle();
        if (!(vehicle instanceof MMVehicleEntity) && entity.getRootVehicle() instanceof MMVehicleEntity root) {
            vehicle = root;
        }
        if (!(vehicle instanceof MMVehicleEntity actor)) return null;
        var core = actor.getVehicleCore();
        if (core == null && actor.getVehicleUuid() != null) {
            core = ObjectManager.getVehicle(actor.level(), actor.getVehicleUuid());
        }
        // 载具总表也能查到已登记但未参与物理步进的载具。
        return core != null && ObjectManager.isVehicleActive(core) ? core : null;
    }

    /**
     * 窄相否决：本装配体的刚体与所乘客的载具的 SubPart 之间不产生接触点（物理线程）。
     *
     * <p><b>为什么不用 {@code NeedsCollisionEvent}</b>：Spark 的 {@code needsCollision} 挂在 Bullet 的
     * 重叠过滤回调上（{@code ../Libbulletjme/src/main/native/glue/jmeCollisionSpace.cpp} 的
     * {@code jmeFilterCallback::needBroadphaseCollision}），而该回调只在配对进入重叠缓存时被求值
     * （{@code ../Libbulletjme/src/main/native/bullet3/BulletCollision/BroadphaseCollision/btOverlappingPairCache.h}
     * 的 {@code btHashedOverlappingPairCache::addOverlappingPair}）；上/下车改变的是<b>已有配对</b>的结论，
     * 缓存不重算，于是乘坐期间早已存在的肢体-车体配对继续参与求解。</p>
     *
     * <p><b>为什么不用 ignore list</b>：忽略条目确实每个物理步都重查（{@code btCollisionDispatcher::needsCollision}
     * 里两向 {@code checkCollideWith}，见 {@code ../Libbulletjme/src/main/native/bullet3/BulletCollision/CollisionDispatch/btCollisionDispatcher.cpp}），
     * 但它让 {@code processCollision} 整个跳过，那条 manifold 不再刷新：残留接触点仍被求解器按旧冲量
     * 积分：机体被恒速推开且不衰减。</p>
     *
     * <p><b>为什么只有否决不够</b>：{@code onContactConceived} 只在新接触点产生时被问，上车前已有的
      * 接触点由各算法的 {@code refreshContactPoints()} 继续维持——接触点建立之后再开始否决没有用，
      * 旧点每步仍在派发、机体继续下沉。
     * 这批旧点由 {@link #neutralizeDisabledContact} 在同一物理步里取消求解。</p>
     *
     * <p><b>为什么是这里</b>：{@code Collide.Pre} 由窄相里的 {@code onContactConceived} 派发
     * （{@code ../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/physics/level/PhysicsWorld.kt} 的
     * {@code PhysicsWorld.onContactConceived}），返回 {@code false} 即丢弃该接触点：接触点不进 manifold，
     * 求解器没有约束，也不触发 {@code Collide.Processed}——MM 的碰撞音效与 {@code part_collision} 伤害
     * 都挂在那条路径上（{@code ../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/collision/CollisionHandler.java}
     * 的 {@code CollisionHandler.onContactProcessed}）。判据每个接触点现算，与配对何时建立无关，
     * 因此上/下车立即生效。</p>
     *
     * <p>本判据同时用于新接触点和缓存点。上车或切回步行之前就已经存在的接触点由
     * {@link #neutralizeDisabledContact} 在同一个物理步里取消求解。</p>
     *
     * @param event 窄相接触点事件；{@code o1} 是挂着本监听器的刚体，{@code o2} 是对方
     * @return true 表示保留这条接触
     */
    private boolean allowContact(PhysicsBodyEvent.Collide event) {
        if (event.getO2().getCollisionGroup() == CollisionGroups.TERRAIN
                && event.getO1().getUserObject() instanceof SubPart child && usesControllerTerrain(child)) {
            return false;
        }
        IPartAssembly vehicle = riddenAssembly;
        return vehicle == null || !(event.getO2().getUserObject() instanceof SubPart other && other.part.assembly == vehicle);
    }

    /**
     * 为刚体挂上乘坐与轮腿地形过滤共用的两段窄相处理：拒绝新的接触点（{@link #allowContact}），
     * 并取消已有接触点的求解（{@link #neutralizeDisabledContact}）。
     *
     * <p>两段必须成对：只挂前者，上车前已存在的接触点会一直留在 manifold 里被求解；
     * 只挂后者，新接触点会在被取消之前先求解一步。</p>
     *
     * @param body 本装配体的刚体（控制器或某个 SubPart）
     */
    private void attachContactHandlers(PhysicsCollisionObject body) {
        PhysicsBodyExtensionKt.onCollidePre(body, this::allowContact);
        PhysicsBodyExtensionKt.onCollideProcessed(body, event -> {
            neutralizeDisabledContact(event);
            return null;
        });
    }

    /**
     * 已存在接触点的取消求解：把这一步的距离改成「分离」，让求解器建不出有效约束（物理线程）。
     *
     * <p><b>为什么需要</b>：{@link #allowContact} 挂在 {@code onContactConceived} 上，只拦新接触点。
     * 上车时肢体与载具已经接触的话，那条 manifold 里的旧点不会被删除——各算法的
     * {@code refreshContactPoints()} 只要两个刚体保持接触就持续刷新它们
     * （{@code ../Libbulletjme/src/main/native/bullet3/BulletCollision/NarrowPhaseCollision/btPersistentManifold.cpp}
     * 的 {@code btPersistentManifold::refreshContactPoints}），求解器于是继续按旧冲量积分：
     * 应用侧收不到任何接触回调，两个刚体却仍被稳定推开。</p>
     *
     * <p><b>为什么改距离有效</b>：{@code Collide.Processed} 由 {@code onContactProcessed} 派发，
     * 位置在 {@code refreshContactPoints()} 重算完距离之后、同一个物理步的求解器之前
     * （{@code ../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/physics/level/PhysicsWorld.kt}
     * 的 {@code PhysicsWorld.onContactProcessed}）。把距离写成
     * {@link CollisionPostSettlement#DISABLED_DISTANCE} 后，求解器读到的
     * {@code penetration = distance + linearSlop} 为正
     * （{@code ../Libbulletjme/src/main/native/bullet3/BulletDynamics/ConstraintSolver/btSequentialImpulseConstraintSolver.cpp}
     * 的 {@code setupContactConstraint}）：位置修正项归零、速度项被推成大负值、冲量在下界 0 处截断，
     * 这条点本步不再产生推力。三个缓存冲量一并清零，否则 warm start 会在本步先施加一次旧冲量
     * （同文件 {@code convertContact}）。下一步 {@code refreshContactPoints()} 会按真实几何重算距离，
     * 所以每步都要重做。</p>
     *
     * <p>球-球接触不派发 {@code onContactProcessed}（见 {@code PhysicsSpace#onContactProcessed} 的注释），
     * 本装配体的刚体不是球体，与载具 SubPart 的配对不会落到那一路。</p>
     *
     * @param event 窄相接触点事件；{@code o1} 是挂着本监听器的刚体，{@code o2} 是对方
     */
    private void neutralizeDisabledContact(PhysicsBodyEvent.Collide.Processed event) {
        if (allowContact(event)) return;
        var point = event.getO1Point();
        point.setDistance(CollisionPostSettlement.DISABLED_DISTANCE);
        point.setAppliedImpulse(0f);
        point.setAppliedImpulseLateral1(0f);
        point.setAppliedImpulseLateral2(0f);
    }

    /**
     * 主线程保存身体组成。
     * @return 按安装序采集的独立数据，核心已释放时抛出异常
     */
    public ArmsBodyData saveBody() {
        if (isRemoved) throw new IllegalStateException("已释放的装配体不能保存");
        return new ArmsBodyData(this);
    }

    /**
     * 服务端主线程移去网络包中的存档种类标记与发射器库存。客户端从部件定义解析种类。
     * @param body 本次发送独占的身体标签
     * @return 已清理的同一标签
     */
    public static CompoundTag networkBody(CompoundTag body) {
        for (var part : body.getList("parts", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            ((CompoundTag) part).remove("kind");
            var subs = ((CompoundTag) part).getCompound("sub_parts");
            for (var name : subs.getAllKeys()) {
                var data = subs.getCompound(name).getCompound("subsystem_data");
                for (var subsystem : data.getAllKeys())
                    io.github.sweetzonzi.machine_max.common.mech.part.data.SubPartData
                            .omitLauncherInventory(data.getCompound(subsystem));
            }
        }
        return body;
    }

    /**
     * 主线程按本端内容定义编码身体组成。
     * @return 本次采集的独立标签，包含完整的发射器库存
     */
    public CompoundTag saveBodyTag() {
        return (CompoundTag) ArmsBodyData.codec(level.isClientSide()).encodeStart(NbtOps.INSTANCE, saveBody()).getOrThrow();
    }

    /**
     * 主线程应用同一具机体的组成快照，保持核心实例及成员容器的身份稳定。
     * @param data 身体组成，必须与当前机体、核心和素体的身份一致
     */
    public synchronized void applyBodySnapshot(ArmsBodyData data) {
        if (isRemoved) throw new IllegalStateException("装配体已释放");
        if (!assemblyId.equals(data.assemblyId())) {
            throw new IllegalArgumentException("组成快照不能更换装配体 UUID");
        }
        if (!corePart.uuid.equals(data.corePartId())) {
            throw new IllegalArgumentException("组成快照不能更换核心");
        }
        if (!frameId.equals(data.frameId())) {
            throw new IllegalArgumentException("组成快照不能更换素体 ID");
        }
        if (authoritative && (isInLevel() || !bodyLinks.isEmpty() || !data.connections().isEmpty())) {
            throw new IllegalArgumentException("服务端连接由构造和恢复入口建立");
        }
        ArmsBodyAssembly prepared = ArmsBodyAssembly.restore(level, data, false);
        // 临时核心只用于验证恢复，发布的核心仍使用原实例。
        List<ArmsBodyAssembly.Link> nextLinks;
        try {
            corePart.applySavedState(prepared.core().save());
            nextLinks = prepared.rebindSnapshot(corePart, bodyLinks);
        } catch (RuntimeException | Error failure) {
            prepared.parts().forEach(AbstractPart::discardUnattached);
            throw failure;
        }
        prepared.core().discardUnattached();
        Map<UUID, AbstractPart<?>> next = new LinkedHashMap<>();
        prepared.parts().forEach(part -> next.put(part.uuid, part == prepared.core() ? corePart : part));
        var previous = new ArrayList<>(partMap.values());
        previous.stream().filter(part -> part != corePart)
                .forEach(part -> subsystemController.removeSubsystems(part.getAllSubsystems(), false));
        next.values().forEach(part -> part.assembly = this);
        // 修改固定容器的内容；外部持有的只读视图始终对应这一份容器。
        topology.clear();
        next.values().forEach(topology::addPart);
        bodyLinks = nextLinks;
        for (var link : bodyLinks) topology.addConnection(link.advanced(), link.simple());
        assemblyName = data.name();
        previous.stream().filter(part -> part != corePart).forEach(part -> {
            part.assembly = null;
            part.destroy();
        });
        next.values().forEach(part -> subsystemController.addSubsystems(part.getAllSubsystems()));
        subsystemsInitialized = true;
        refreshBodyBindings();
        finishBodyBindings(null);
        if (!authoritative) enterClientBody();
        bodyDirty = true;
    }

    /** 主线程推进身体成员，并发送成员变化产生的完整组成快照。 */
    public void tickBody() {
        if (isRemoved) return;
        if (armAim != null) armAim.tick(this);
        if (!authoritative) {
            mechaControl.setSyncedHeadRotation(syncedData.get(DATA_HEAD));
            var sample = getPresentedMotion();
            var resolved = sample != null ? sample : MechaMotionInputs.Sample.read(this);
            animationMotion.updateClientInputs(resolved);
            animationMotion.updateClientHoverPresentation(this, resolved);
        }
        if (bodyAnimation != null) {
            if (!authoritative) bodyAnimation.updateClientPosition();
            bodyAnimation.getAnimController().tick();
        }
        partMap.values().forEach(AbstractPart::onTick);
        subsystemController.tick();
        // 同一业务刻内选态稳定。跨槽共享看发令站归属，不能按发射管反查。
        if (authoritative && controllerSubsystem.mainWeaponFiredThisTick()) mechaControl.onMainWeaponShot();
        subsystemController.postTick();
        boolean entityOwned = getHost() instanceof ArmsEntity;
        if (authoritative && bodyDirty && !entityOwned && MechaCoreRegistry.get(level, assemblyId) == this) {
            MechaCoreRegistry.syncBody(this);
            // 先发布组成，再登记子件。本轮机体同步包按这些运行时 ID 寻址。
            collectSubParts(partMap.values()).forEach(ObjectManager::addDestroyableObject);
            // 已挂入者先消费当前刻事件。首次挂入者在全量之前不消费武器事件。
            subsystemController.flushSync(assemblyId);
            if (level instanceof ServerLevel serverLevel) {
                var full = subsystemController.snapshotSyncedValues(assemblyId);
                if (full != null) PacketDistributor.sendToPlayersInDimension(serverLevel, full);
            }
            bodyDirty = false;
            return;
        } else if (authoritative && entityOwned) {
            // 实体生成包已经携带完整组成；活动装配体不支持换件，首次 tick 不另发维度创建包。
            if (bodyDirty) collectSubParts(partMap.values()).forEach(ObjectManager::addDestroyableObject);
            bodyDirty = false;
        }
        subsystemController.flushSync(assemblyId);
    }

    /** 停止步进，先在物理线程移除约束与刚体，再回主线程释放成员。 */
    public synchronized CompletableFuture<Void> disposeBody() {
        if (isRemoved) return bodyReleased;
        isRemoved = true;
        // 物理空间异步拆除前就撤销中枢操作权，旧机体不能继续持锁。
        controllerSubsystem.unbindRuntime(mechaControl);
        if (terrainHold != null) {
            terrainHold.release();
            terrainHold = null;
        }
        collectSubParts(partMap.values()).forEach(ObjectManager::removeDestroyableObject);
        if (authoritative && isInLevel()) {
            var physicsLevel = SparkLevel.getPhysicsLevel(level);
            physicsLevel.submitImmediateTask(PPhase.PRE, () -> {
                var space = physicsLevel.getWorld();
                if (bodyPhysics != null) {
                    bodyPhysics.leave(space);
                    bodyPhysics.release();
                }
                bodyPhysics = null;
                inPhysicsSpace.set(false);
                java.util.Objects.requireNonNull(level.getServer()).execute(this::releaseMembers);
                return null;
            });
        } else {
            releaseMembers();
        }
        return bodyReleased;
    }

    /** Spark 先关闭维度物理空间，此处只完成尚未执行的主线程清理。 */
    synchronized void disposeBodyAfterWorldClosed() {
        isRemoved = true;
        terrainHold = null; // Spark 在关闭地形管理器时统一释放区块票。
        collectSubParts(partMap.values()).forEach(ObjectManager::removeDestroyableObject);
        inPhysicsSpace.set(false);
        if (bodyPhysics != null) {
            bodyPhysics.release();
            bodyPhysics = null;
        }
        releaseMembers();
    }

    private void releaseMembers() {
        if (bodyReleased.isDone()) return;
        synchronized (pendingHostDamage) {
            pendingHostDamage.clear();
            pendingHostDamageContext = null;
        }
        controllerSubsystem.unbindRuntime(mechaControl);
        subsystemController.destroy();
        var previous = new ArrayList<>(partMap.values());
        topology.clear();
        bodyLinks = List.of();
        previous.forEach(part -> {
            part.assembly = null;
            part.destroy();
            part.subParts.values().forEach(child -> PhysicsBodyExtensionKt.setOwner(child.body, null));
        });
        bodyDirty = false;
        bodyReleased.complete(null);
    }

    private static final class ArmsSubsystemController extends SubsystemController {
        private final ArmsCore core;

        private ArmsSubsystemController(ArmsCore core, Level level) {
            super(level);
            this.core = core;
        }

        @Override
        public void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                                  @Nullable Object payload, int priority) {
            if (pin == SignalPins.ANIM_EVENT) {
                core.broadcastInteractionEvent(channelName);
            }
        }
    }

    @Override
    public String toString() {
        return "ArmsCore[" + assemblyId + (authoritative ? ", server" : ", client") + "]";
    }
}
