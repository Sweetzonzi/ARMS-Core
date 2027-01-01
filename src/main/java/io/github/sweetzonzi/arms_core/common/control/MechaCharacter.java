package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.PhysicsSweepTestResult;
import com.jme3.bullet.collision.shapes.CollisionShape;
import com.jme3.bullet.collision.shapes.ConvexShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import jme3utilities.math.MyMath;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaJumpAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.SkimDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPresenter;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.util.control.GearResponse;
import io.github.sweetzonzi.arms_core.util.control.GroundDrive;
import io.github.sweetzonzi.arms_core.util.control.HoverDrive;
import io.github.sweetzonzi.arms_core.util.control.WheelDrive;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 物理线程上的中央探针。圆柱只提供扫掠形状和宿主位姿读口，不注册进物理空间。
 * 水平位置取腹部根，竖直位置取逻辑脚底加半高，速度取连通身体的质心速度。所有外力和运动冲量都由真实部件承担。
 * 逻辑读上一子步的支撑结果，动画与伺服目标就绪后才计算本步的支撑高度。
 */
public class MechaCharacter extends PhysicsRigidBody {
    private static final float EPSILON = MechaWalkingAttr.EPSILON;
    private static final float GROUND_NORMAL_THRESHOLD = 0.35f;
    private static final float GROUND_WINDOW_ABOVE = 0.3f;
    private static final float GROUND_WINDOW_BELOW = 0.1f;
    private static final float GROUNDED_VERTICAL_SNAP = 0.5f;
    /** 行驶时预留的向下伸展行程占当前装配目标站高的比例。 */
    private static final float DRIVE_SUSPENSION_TRAVEL_RATIO = 0.2f;
    private static final float STEP_PROBE_FORWARD = 1.2f;
    private static final float STEP_STAND_ON = 0.1f;
    private static final float STEP_FACE_MAX_UP = 0.3f;
    private static final float STEP_CONTACT_MARGIN = 0.05f;
    public static final float STEP_HEIGHT_BASE = MechaWalkingAttr.STEP_HEIGHT_BASE;

    /** 台阶落差的下限 (m)：低于它视为「几乎无落差」，不是台阶。 */
    private static final float STEP_RISE_MIN = 0.01f;
    private static final float STEP_RISE_TOLERANCE = 1.0e-3f;

    /** 抬升后水平扫掠的允许侵入量 (m)，避免与踏面相切的圆柱被棱边拦住。 */
    private static final float STEP_CLEARANCE_PENETRATION = 0.002f;

    /** 越障前向探针起点相对脚底的高度 (m)，见 {@link #probeForward}。 */
    private static final float STEP_PROBE_LIFT = 0.01f;

    /** 下扫探针相对步高的余量 (m)。 */
    private static final float STEP_LANDING_MARGIN = 0.4f;
    /** 重新找地面时允许逻辑底部最多低于上一已知表面这么多 (m)，超出后必须按底部真实高度查询。 */
    private static final float RECOVERY_PENETRATION = 0.05f;

    private static final Quaternion IDENTITY_ROTATION = new Quaternion();
    private final PhysicsSpace space;
    @Nullable
    private final PhysicsLevel physicsLevel;
    private final MechaControlAttr controlAttr;
    private final GroundProbe groundProbe;
    private final WalkSupport walkSupport = new WalkSupport();

    /** 供服务端 debug record 使用，逐足记录足印、支点、挡墙、预报高程及越棱剩余时间。 */
    public String walkSupportTrace() { return walkSupport.trace(walkTerrainDelta); }
    private float walkTerrainDelta;
    private final java.util.IdentityHashMap<Object, HoverDrive.PartState> hoverPartStates = new java.util.IdentityHashMap<>();
    private final java.util.ArrayList<HoverDrive.PartState> hoverStateScratch = new java.util.ArrayList<>();
    private final java.util.ArrayList<SkimDriveAttr> skimAttrScratch = new java.util.ArrayList<>();
    private final java.util.ArrayList<HoverDriveAttr> hoverAttrScratch = new java.util.ArrayList<>();
    @Nullable
    private SkimInput skimInput;
    @Nullable
    private HoverDriveInput hoverDriveInput;
    @Nullable
    private GroundProbe.HoverSurface lastSkimSurface;
    private float lastHoverClearance = Float.NaN;
    private boolean lastHoverOnWater;

    /** 最近一次物理步探测到的竖直离地间隙（m），未探测或探空时为 {@link Float#NaN}。 */
    public float getHoverClearance() {
        return lastHoverClearance;
    }

    /** 最近一次悬浮探测命中的表面是否为水面。 */
    public boolean isHoverOnWater() {
        return lastHoverOnWater;
    }
    private final LegIk.Frame legFrame = new LegIk.Frame();
    private boolean idleFeet;
    private float driveStanceOffset;

    /** 本步允许参与站高协调的满权重腿数，物理线程读取。 */
    public int getPlantedLegCount() { return legFrame.height.count(); }

    /** 腿部在本步提出的相对自然站高偏移（m），经净空筛选，限速前。 */
    @Getter
    private float legHeightOffset;

    private final StepProfile stepProfile;
    private final Vector3f stepDownhill = new Vector3f();
    /** 台阶对整机的等效力（N），独立于主动驱动力。行驶时包含法向冲量的竖直分量。 */
    @Getter
    private final Vector3f lastStepForce = new Vector3f();
    private final float controllerHalfHeight;
    /** 控制器实际接收的世界水平移动意图，含运动许可与失能清理的结果。 */
    @Getter
    private volatile WorldDirection moveIntent = WorldDirection.NONE;
    /** 跳跃键是否按住 */
    @Getter(AccessLevel.PACKAGE)
    private volatile boolean jumpHeld;
    /** 跳跃键本帧松开（单帧标记，物理线程消费后清零） */
    private volatile boolean jumpReleased;
    @Getter(AccessLevel.PACKAGE)
    private int hoverLift;
    private boolean hoverSprint;

    /** 整机世界偏航（弧度，0 朝南 +Z，正方向转向西 -X） */
    private volatile float bodyYaw;
    /** 玩家能动性缩放，作用于行走与轮履的主动出力（WASD 连续量）。1.0 = 正常，0.0 = 全锁。由 MoLang ctrl.set_input_scale 改写 */
    @Setter
    private volatile float inputScale = 1.0f;
    @Getter
    private volatile float moveSpeedModifier = 1.0f;
    final LegPushOff pushOff = new LegPushOff();
    private WorldDirection dodgeRequest = WorldDirection.NONE;
    @Nullable ThrusterDrive thrusters;
    private @Nullable LocomotionAssembly groundAssembly;
    private boolean sliding;
    private final BlockPos.MutableBlockPos surfacePos = new BlockPos.MutableBlockPos();
    private float surfaceFriction = MechaWalkingAttr.TERRAIN_FRICTION;
    private float surfaceRolling = 1f;
    private final Vector3f departureDeck = new Vector3f();

    /** 闪避无敌剩余时长 (s)，物理线程递减 */
    private float dodgeInvulnerableTimer;
    @Getter
    private boolean invulnerable;
    private float jumpBoostRemainingS;
    private float jumpBoostForce;
    private float coyoteRemainingS;
    @Getter
    private boolean steppedUpThisStep;

    /** 逻辑着地允许静态地表短暂漏检，实际承重只认本步命中。 */
    private boolean grounded;
    private PhysicsRigidBody deckSupport;
    private final GroundProbeState groundProbeState = new GroundProbeState();
    private volatile DriveInput driveInput;
    private WheelInput wheelInput;
    private final AirborneTracker flight = new AirborneTracker();

    public boolean isAirConfirmed() { return flight.airborne(); }
    public List<MotionEvent> motionEvents() { return flight.events(); }
    List<MotionEvent> takeMotionEvents() { return flight.takeEvents(); }
    void resetFlight() { flight.reset(); }

    /** 本物理步的接地探针诊断，供 /arms debug record 写入 support 行。 */
    public record GroundProbeTrace(String path, float startY, float endY, int rawResults, int accepted,
                                   int rejectedOwner, int rejectedContact, int rejectedGroup,
                                   int rejectedNormal, int rejectedApproach, int rejectedRange,
                                   boolean continuous, boolean previousGrounded, boolean holdEligible,
                                   int missedSteps, String decision, float gap, float normalY, float approach) {
        public String toCsv() {
            return String.format(Locale.ROOT,
                    "probe=%s|start_y=%.6f|end_y=%.6f|raw=%d|accepted=%d|reject_owner=%d|reject_contact=%d"
                            + "|reject_group=%d|reject_normal=%d|reject_approach=%d|reject_range=%d"
                            + "|continuous=%b|previous_grounded=%b|hold_eligible=%b|missed=%d|decision=%s"
                            + "|gap=%.6f|normal_y=%.6f|approach=%.6f",
                    path, startY, endY, rawResults, accepted, rejectedOwner, rejectedContact, rejectedGroup,
                    rejectedNormal, rejectedApproach, rejectedRange, continuous, previousGrounded,
                    holdEligible, missedSteps, decision, gap, normalY, approach);
        }
    }

    private static final class GroundProbeState {
        private String path = "none";
        private float startY = Float.NaN;
        private float endY = Float.NaN;
        private int rawResults;
        private int accepted;
        private int rejectedOwner;
        private int rejectedContact;
        private int rejectedGroup;
        private int rejectedNormal;
        private int rejectedApproach;
        private int rejectedRange;
        private boolean continuous;
        private boolean previousGrounded;
        private boolean holdEligible;
        private String decision = "uninitialized";
        private float gap = Float.NaN;
        private float normalY = Float.NaN;
        private float approach = Float.NaN;

        private void reset(String path, boolean continuous, boolean previousGrounded, boolean holdEligible) {
            this.path = path;
            startY = endY = gap = normalY = approach = Float.NaN;
            rawResults = accepted = rejectedOwner = rejectedContact = rejectedGroup = 0;
            rejectedNormal = rejectedApproach = rejectedRange = 0;
            this.continuous = continuous;
            this.previousGrounded = previousGrounded;
            this.holdEligible = holdEligible;
            decision = "sampling";
        }

        private GroundProbeTrace snapshot(int missedSteps) {
            return new GroundProbeTrace(path, startY, endY, rawResults, accepted,
                    rejectedOwner, rejectedContact, rejectedGroup, rejectedNormal,
                    rejectedApproach, rejectedRange, continuous, previousGrounded,
                    holdEligible, missedSteps, decision, gap, normalY, approach);
        }
    }

    public GroundProbeTrace getGroundProbeTrace() {
        return groundProbeState.snapshot(missedSteps);
    }

    /** 仅在物理线程使用，装配与车头在本步提交后到施力前保持不变。 */
    private record WheelInput(LocomotionAssembly assembly, Vector3f forward, float throttle, boolean enabled, double[] weights) {}

    /** 提交轮履出力请求。接地与力臂在施力时读取，避免误用站高预测。 */
    void setWheelInput(LocomotionAssembly assembly, Vector3f forward, float throttle,
                       boolean enabled, double[] weights) {
        driveInput = null;
        wheelInput = new WheelInput(assembly, forward, throttle, enabled, weights);
    }

    /** 地效悬浮（{@code skim}）单步输入快照。 */
    private record SkimInput(List<LocomotionAssembly.SkimPart> parts, double[] weights,
                             boolean crouching, float maxRange, boolean overWater,
                             boolean inWater, boolean hasUnderwaterLift) {}

    /** 自由悬浮（{@code hover}）单步输入快照；{@code creativeBoost} 为真时叠加创造虚拟悬浮源。 */
    private record HoverDriveInput(List<LocomotionAssembly.HoverPart> parts, double[] weights,
                                   float maxProbeRange, boolean creativeBoost, boolean inWater) {}

    private static final double[] FALLBACK_JOG_WEIGHTS = {0.0, 1.0, 0.0};
    private static final double[] FALLBACK_SPRINT_WEIGHTS = {0.0, 0.0, 1.0};

    void setSkimInput(List<LocomotionAssembly.SkimPart> parts, double[] weights,
                      boolean crouching, float maxRange, boolean overWater) {
        setSkimInput(parts, weights, crouching, maxRange, overWater, false, false);
    }

    void setSkimInput(List<LocomotionAssembly.SkimPart> parts, double[] weights,
                      boolean crouching, float maxRange, boolean overWater,
                      boolean inWater, boolean hasUnderwaterLift) {
        driveInput = null;
        wheelInput = null;
        hoverDriveInput = null;
        skimInput = new SkimInput(List.copyOf(parts), weights.clone(), crouching, maxRange,
                overWater, inWater, hasUnderwaterLift);
    }

    void setHoverDriveInput(List<LocomotionAssembly.HoverPart> parts, double[] weights,
                            float maxProbeRange, boolean creativeOverride) {
        setHoverDriveInput(parts, weights, maxProbeRange, creativeOverride, false);
    }

    void setHoverDriveInput(List<LocomotionAssembly.HoverPart> parts, double[] weights,
                            float maxProbeRange, boolean creativeOverride, boolean inWater) {
        driveInput = null;
        wheelInput = null;
        skimInput = null;
        hoverDriveInput = new HoverDriveInput(List.copyOf(parts), weights.clone(), maxProbeRange,
                creativeOverride, inWater);
    }

    /** 一步内的行走能力快照。腿集合在装配刷新时会复用，发布时必须复制。 */
    public record DriveInput(List<LegDriveAttr> attrs, double[] weights) {
        public DriveInput {
            attrs = List.copyOf(attrs);
            weights = weights.clone();
        }
    }
    /**
     * 物理线程由编排层先写入本步驱动输入，再调用 {@link #prePhysicsTick}。
     *
     * @param attrs   有效驱动源
     * @param weights 档位权重
     */
    public void setDriveInput(List<LegDriveAttr> attrs, double[] weights) {
        wheelInput = null;
        skimInput = null;
        hoverDriveInput = null;
        this.driveInput = new DriveInput(attrs, weights);
    }


    /** 清空本步的行走、轮履与悬浮请求。 */
    public void clearDriveInput() {
        wheelInput = null;
        skimInput = null;
        hoverDriveInput = null;
        this.driveInput = null;
    }

    /**
     * 控制器失能时丢弃待发动作与持续输入，避免恢复后回放旧油门、闪避或跳跃。
     * 只清控制请求，不改刚体已有的位置、速度与碰撞状态。
     */
    void clearActiveControl() {
        flight.clearEvents();
        moveIntent = WorldDirection.NONE;
        jumpHeld = false;
        jumpReleased = false;
        hoverLift = 0;
        hoverSprint = false;
        jumpBoostRemainingS = 0f;
        coyoteRemainingS = 0f;
        dodgeRequest = WorldDirection.NONE;
        dodgeInvulnerableTimer = 0f;
        invulnerable = false;
        driveInput = null;
        wheelInput = null;
        skimInput = null;
        hoverDriveInput = null;
        lastSkimSurface = null;
        lastHoverClearance = Float.NaN;
        lastHoverOnWater = false;
        hoverPartStates.clear();
    }
    private final Vector3f deckVelocity = new Vector3f();
    private final Vector3f candidateDeckVelocity = new Vector3f();
    private final Vector3f groundNormal = new Vector3f(0f, 1f, 0f);
    private float groundGap = GROUND_WINDOW_ABOVE;
    private final List<PhysicsSweepTestResult> sweepResults = new ArrayList<>();
    @Getter
    private final Vector3f lastAppliedForce = new Vector3f();
    private final Vector3f tmp1 = new Vector3f();
    private final Vector3f tmp2 = new Vector3f();
    private final Vector3f tmp3 = new Vector3f();
    private final Vector3f tmp4 = new Vector3f();

    private final Vector3f faceNormal = new Vector3f();
    private float walkWallX, walkWallZ;
    private final Vector3f deckArm = new Vector3f();
    private final Vector3f velocity = new Vector3f();
    private final Vector3f center = new Vector3f();
    private final Vector3f comStart = new Vector3f();
    /** 入世可能发生在角色 PRE 之后，只有同一步采集过的质心才能用来积分。 */
    private boolean hasMotionBaseline;
    private final Vector3f comNow = new Vector3f();
    private final Quaternion facing = new Quaternion();
    @Getter
    private float poseRootOffsetY;
    @Getter
    private float groundY = Float.NaN;
    /** 身体跟随的连续支撑面世界高度（m）。无支撑时无效，不能用于授权着地或起跳。 */
    @Getter
    private float smoothGroundY = Float.NaN;
    private boolean followingSteps;
    /** 行驶时轮腿相对承重站高的伸展需求和可用余量（m）。越过最后一条棱后仍须等机身回落。 */
    @Getter
    private float driveExtension = Float.NaN;
    @Getter
    private float driveTravel = Float.NaN;
    /** 上一步施加台阶冲量后的竖直速度（m/s），用于识别额外的外部上抛。 */
    private float driveStepVy;
    /** 上一物理步的整机水平行程。姿态动画可以移动根刚体，不能单独推动台阶过渡。 */
    private float stepTravel;
    /** 仅当上一物理步确实站在相邻的静态踏面上，才允许向指定下一级延伸探针。 */
    private float lowerTreadY = Float.NaN;
    /** 只续接主动进入的连续下阶，停住、离开阶面或实际反向即失效。 */
    private @Nullable StepProfile.Edge descentEdge;
    /** 根关节相对支撑面的指令高度（m）。仅在获得支撑时用实测高度初始化。 */
    @Getter
    private float minRootHeight;
    @Getter
    private boolean minRootHeightValid;
    /** 逻辑脚底高度 (m)。接地时取实测支撑面，腾空时随整机质心位移。 */
    @Getter
    private float controllerBottomY;
    /** 本步地面探测前的逻辑脚底（m），供诊断区分入步偏差和触地修正。 */
    @Getter
    private float preProbeBottomY;
    private boolean bottomInitialized;
    /** 布放姿态的根到脚底距离（m），只在空中脚底与根上下倒置时重建探测区间。 */
    private float initialRootHeight;
    /** 迈阶时足底迎向立面的边缘相对圆心的偏移，直到足底圆柱接管承重或实测失去覆盖。 */
    private @Nullable Vector3f stepRim;
    @Getter
    private boolean supported;
    /** 最近一次写入根约束的绝对下限 (m)，无支撑时为 NaN，仅供诊断读取。 */
    @Getter
    private float lastMinRootY = Float.NaN;
    @Getter
    private boolean lastDriving;
    /**
     * 首次接地时吸收前沿法线的相对接近速率（m/s），只保留一个物理步。
     */
    @Getter
    private float landingSpeed;
    private @Nullable IPartAssembly riding;
    private int missedSteps;
    private float mass;
    private float gravity;
    /** 本步参与牵引与制动的动力轮腿数。 */
    @Getter
    private int tractionLegCount;
    @Getter
    private float lastStepTopY = Float.NaN;
    /**
     * 本步附着预算使用的持续法向载荷（N）。
     */
    @Getter
    private double lastEffectiveLoad;

    public float getPoseRootHeight() { return controllerHalfHeight + poseRootOffsetY; }

    // 脚底与根偏移读数和 SyncState 使用相同的世界高度与站高基准。
    public float getBottomY() { return controllerBottomY; }
    public float getOffsetY() { return poseRootOffsetY; }
    public float getLoadHeight() { return minRootHeight; }
    public boolean isLoadHeightValid() { return minRootHeightValid; }
    public float getLastFloorY() { return lastMinRootY; }
    public float getLastStepProbeTop() { return lastStepTopY; }

    /** 与根部件同一物理步的站高偏移、逻辑脚底高度（米）、整机质心速度（米/秒）、控制偏航（弧度）和移动意图。 */
    public record SyncState(float offsetY, float bottomY, float vx, float vy, float vz, float yaw,
                            WorldDirection moveIntent) {
        /** 默认协议半高下的宿主中心。 */
        public Vector3f centerAt(Vector3f root) {
            return bottomCenterAt(root, MechaBodyPreset.HALF_TOTAL);
        }

        /**
         * 宿主与协议共用的中心：X/Z 取根部件，Y 取逻辑脚底加固定协议半高。
         * 站高请求、蹲起和空中收腿都不能改写这个位置。
         */
        public Vector3f bottomCenterAt(Vector3f root, float wireHalfHeight) {
            return new Vector3f(root.x, bottomY + wireHalfHeight, root.z);
        }

        /** 躯干随动画摆动，宿主速度应反映整机动量。 */
        public Vector3f velocity() {
            return new Vector3f(vx, vy, vz);
        }
    }

    private SyncState syncState;

    /** 只在构造期或 Spark 暂停物理步、向主线程交接刚体状态时读取这些量。 */
    public final void captureSyncState() {
        syncState = new SyncState(poseRootOffsetY, controllerBottomY, velocity.x, velocity.y, velocity.z, bodyYaw, moveIntent);
    }

    /** 主线程读取上次交接的量。跳过物理步时与根部件一起保持上一帧。 */
    public SyncState syncState() {
        return syncState;
    }

    /** 查询空间由宿主提供，离世界探针本身没有所属物理空间。 */
    public MechaCharacter(MechaControlAttr attr, PhysicsSpace physicsSpace) {
        this(attr.newBodyShape(), physicsSpace, null, attr);
    }

    /** 提供物理世界引用以便悬浮模式在物理线程查询 Spark-Core 流体液面。 */
    public MechaCharacter(MechaControlAttr attr, PhysicsSpace physicsSpace, @Nullable PhysicsLevel physicsLevel) {
        this(attr.newBodyShape(), physicsSpace, physicsLevel, attr);
    }

    /** 供指定碰撞边距的调用方使用，圆柱尺寸应与 {@link MechaBodyPreset} 一致。 */
    public MechaCharacter(CollisionShape shape, PhysicsSpace physicsSpace) {
        this(shape, physicsSpace, null, MechaControlAttr.DEFAULT);
    }

    /** 形状和质量由宿主配置，探针永远不参与世界积分。 */
    private MechaCharacter(CollisionShape shape, PhysicsSpace physicsSpace, @Nullable PhysicsLevel physicsLevel,
                           MechaControlAttr attr) {
        super(shape, attr.mass());
        this.space = physicsSpace;
        this.physicsLevel = physicsLevel;
        this.controlAttr = attr;
        this.groundProbe = new GroundProbe(attr);
        this.stepProfile = new StepProfile(physicsSpace, attr.radius());
        this.controllerHalfHeight = attr.height() / 2f;
        this.initialRootHeight = controllerHalfHeight;

        captureSyncState();
        setContactResponse(false);
        setCollisionGroup(CollisionGroups.PAWN);
        setCollideWithGroups(CollisionGroups.TERRAIN);
    }

    /**
     * 设置整机姿态锚点，下一次同步直接发布新角度。
     * @param degrees 世界偏航（度），南为零，向西为正
     */
    public void setBodyYaw(float degrees) {
        this.bodyYaw = (float) Math.toRadians(normalizeBodyYaw(degrees));
    }

    /**
     * @param degrees 整机世界偏航（度）
     * @deprecated 直接使用 {@link #setBodyYaw(float)} 指定整机朝向
     */
    @Deprecated
    public void setViewYaw(float degrees) {
        setBodyYaw(degrees);
    }

    /**
     * 把偏航角（度）归约到 [−180, 180)。
     * <p>
     * 归约在度制上做，而不是先转弧度再取模：180 与 360 在 float 里可精确表示，因此 ±180
     * 这类边界值不会因为弧度换算的舍入被判到区间的另一侧（{@code 540°} 与 {@code 180°}
     * 都归到 {@code −180°}）。
     */
    private static float normalizeBodyYaw(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }

    /**
     * 接受世界水平意图，整机转身不改变已选路线。
     * @param move 世界水平单位方向，零表示松键
     */
    public void setMoveIntent(WorldDirection move) {
        moveIntent = move;
    }

    /**
     * 供局部控制和物理台架输入。
     * @param forward 相对机体的前进量
     * @param strafe 相对机体的左移量
     */
    public void setMoveIntent(float forward, float strafe) {
        setMoveIntent(WorldDirection.relative((float) Math.toDegrees(bodyYaw), forward, strafe));
    }

    /** 松开边沿保持到物理步消费，避免同一步内的新输入覆盖它。 */
    public void setJumpInput(boolean held, boolean released) {
        this.jumpHeld = held;
        if (released) {
            this.jumpReleased = true;
        }
    }

    /** 升降接管跳跃键，截断残留助推和离地宽限。 */
    void setHoverInput(boolean ascend, boolean descend, boolean sprint) {
        hoverLift = (ascend ? 1 : 0) - (descend ? 1 : 0);
        hoverSprint = sprint;
        jumpHeld = jumpReleased = false;
        cancelBoost();
        coyoteRemainingS = 0f;
    }

    /** 控制状态只影响主动出力，不抹除身体已有动量。 */
    public void setMoveSpeedModifier(float modifier) {
        this.moveSpeedModifier = Math.max(0f, modifier);
    }

    /** 步态和驱动图共用本次支撑样本，切换到另一套足端后也只结算一次。 */
    void samplePushOff(LocomotionAssembly assembly, LocomotionMode mode) {
        if (supported || isCoyoteJumpAvailable()) assembly.collectPushOff(mode, supported, walkSupport, pushOff);
        else pushOff.clear();
    }

    /** 闪避需要实际承重。逻辑接地的漏检容差和起跳宽限都不能提供水平蹬地冲量。 */
    boolean canDodge() {
        return isSupported() && riding == null && lastSkimSurface == null && pushOff.dodgeImpulse > 0f;
    }

    void requestDodgeImpulse(WorldDirection direction) {
        if ((canDodge() || thrusters != null) && !dodgeRequest.present()) dodgeRequest = direction;
    }

    /** 出生和传送重置支撑历史，不能把跨越的距离当作物理速度。 */
    public void warp(Vector3f location) {
        walkSupport.leave();
        resetFlight();
        landingSpeed = 0f;
        hasMotionBaseline = false;
        center.set(location);
        controllerBottomY = location.y - controllerHalfHeight;
        bottomInitialized = true;
        groundY = groundGap = lastMinRootY = Float.NaN;
        velocity.y = 0f;
        releaseSupport();
        dodgeRequest = WorldDirection.NONE;
        jumpBoostRemainingS = 0f;
        publish();
    }

    /**
     * 入世前写入由装配支撑几何求得的初始站高偏移（m）。
     * <p>初始站高是脚底坐标失效时的几何基准，空中收腿和 IK 不改变它。</p>
     *
     * @param offset 根相对控制器中心的初始竖直偏移，必须为有限数
     */
    public void initializeSupportOffset(float offset) {
        if (!Float.isFinite(offset)) throw new IllegalArgumentException("offset");
        poseRootOffsetY = offset;
        initialRootHeight = controllerHalfHeight + offset;
        captureSyncState();
    }

    /** 从求解后的身体采样位置与动量，腾空时用质心位移推进脚底。 */
    void sampleBody(AssemblyMotion motion, PhysicsRigidBody root) {
        motion.position(comNow);
        root.getPhysicsLocation(center);
        if (!bottomInitialized) {
            controllerBottomY = center.y - controllerHalfHeight;
            bottomInitialized = true;
        } else if (supported && lastSkimSurface == null) {
            controllerBottomY = groundY;
        } else if (hasMotionBaseline) {
            controllerBottomY += comNow.y - comStart.y;
        }
        stepTravel = hasMotionBaseline ? (float) Math.hypot(comNow.x - comStart.x, comNow.z - comStart.z) : 0f;
        hasMotionBaseline = false;
        center.y = controllerBottomY + controllerHalfHeight;
        motion.velocity(velocity);
        publish();
    }

    /** 在物理线程更新空间外的探针，供下一步查询和传送使用。 */
    private void publish() {
        setPhysicsLocation(center);
        setLinearVelocity(velocity);
    }

    /** 跟随 Minecraft 的正偏航方向，把探针局部 +Z 对齐到水平移动前向。 */
    private void writeFacing() {
        float half = -0.5f * bodyYaw;
        setPhysicsRotation(facing.set(0f, (float) Math.sin(half), 0f, (float) Math.cos(half)));
    }

    /** 步行沿坡 3D 速度折算所允许的最大坡度（dh/ds，1.25 ≈ 51.3°），防止单步极陡峰值过度拖慢水平推进。 */
    static final float MAX_WALK_SLOPE_GRADE = 1.25f;

    /** 按沿行进方向的地形坡度（dh/ds）计算 3D 弧长相对水平投影的倍率（1 / cos θ）。平地恒为 1。 */
    static float slopePathScale(float grade) {
        if (!Float.isFinite(grade) || Math.abs(grade) <= EPSILON) return 1f;
        float clamped = Math.min(Math.abs(grade), MAX_WALK_SLOPE_GRADE);
        return (float) Math.hypot(1.0, clamped);
    }

    /** 沿单位水平方向 (dirX, dirZ) 的有效表面坡度 dh/ds（上坡/上梯为正，下坡/下梯为负）。 */
    private float surfaceGradeAlong(float dirX, float dirZ) {
        if (!supported || deckSupport != null) return 0f;
        float gradX = 0f, gradZ = 0f;
        if (stepProfile.active() || followingSteps && walkSupport.enabled()) {
            gradX += stepDownhill.x;
            gradZ += stepDownhill.z;
        }
        if (groundNormal.y > GROUND_NORMAL_THRESHOLD) {
            gradX += groundNormal.x / groundNormal.y;
            gradZ += groundNormal.z / groundNormal.y;
        }
        return -(gradX * dirX + gradZ * dirZ);
    }

    /** 当前步行沿运动方向的 3D 弧长倍率（1 / cos θ），供动画步频与落点预测与 3D 行程对齐。 */
    public float getWalkPathScale() {
        if (!supported || deckSupport != null) return 1f;
        getHorizontalVelocity(tmp1);
        float speed = (float) Math.hypot(tmp1.x, tmp1.z);
        if (speed > EPSILON) return slopePathScale(surfaceGradeAlong(tmp1.x / speed, tmp1.z / speed));
        var intent = moveIntent;
        if (intent.present()) return slopePathScale(surfaceGradeAlong(intent.x(), intent.z()));
        return 1f;
    }

    private float walkClimbRate(Vector3f walkVelocity) {
        if (!supported || deckSupport != null) return 0f;
        float speed = (float) Math.hypot(walkVelocity.x, walkVelocity.z);
        if (speed <= EPSILON) return 0f;
        float grade = Math.clamp(surfaceGradeAlong(walkVelocity.x / speed, walkVelocity.z / speed),
                -MAX_WALK_SLOPE_GRADE, MAX_WALK_SLOPE_GRADE);
        return speed * grade;
    }

    boolean isIdleFeet() {
        return idleFeet;
    }

    /**
     * 服务端物理线程登记腿部任务并预判支撑面。
     *
     * @param assembly 当前装配与足端绑定
     * @param dt 本步时长（s）
     * @param mode 当前运动模式
     * @param gait 逻辑步态，决定迈步与滑行
     * @param driveGear 用于轨迹预测的驱动档位，超速滑行时随输入选择
     * @param overspeed 实速是否超出步行能力
     * @param active 是否允许主动控制
     * @param standing 当前是否为站姿
     * @param presenter 动画呈现器，缺失时为空
     */
    void prepareLegs(LocomotionAssembly assembly, float dt, LocomotionMode mode, Gait gait,
                     Gait driveGear, boolean overspeed,
                     boolean active, boolean standing, @Nullable MechaAnimPresenter presenter) {
        groundAssembly = assembly;
        if (!assembly.hasFeet()) {
            walkSupport.leave();
            legFrame.height.begin();
            idleFeet = false;
            return;
        }
        boolean stepping = mode == LocomotionMode.WALK;
        boolean enabled = active && supported && deckSupport == null && Float.isFinite(smoothGroundY)
                && mode.isGroundMode() && mode != LocomotionMode.SKIM
                && gait != Gait.DODGE && !jumpHeld && !isBoosting();
        var intent = moveIntent;
        legFrame.driftWithoutSteps = stepping && assembly.driftWithoutSteps(gait, overspeed);
        idleFeet = enabled && stepping && standing && !legFrame.driftWithoutSteps && !intent.present()
                && getHSpeed() < (idleFeet ? 0.20f : 0.10f);
        boolean walking = enabled && stepping && standing && !idleFeet;
        boolean travelling = walking && !legFrame.driftWithoutSteps && walkPredictionVelocity(legFrame.walkVelocity);
        if (!travelling) getHorizontalVelocity(legFrame.walkVelocity);
        var drive = driveInput;
        if (walking && drive != null && !drive.attrs().isEmpty()
                && dt > 0f && Float.isFinite(dt) && mass > 0f && gravity > 0f) {
            float friction = walkFriction();
            float slide = slideForce(friction);
            float slope = intent.present() ? slopePathScale(surfaceGradeAlong(intent.x(), intent.z())) : getWalkPathScale();
            assembly.walkTrajectory().drive(drive.attrs(), drive.weights(), GearResponse.GEARS.indexOf(driveGear),
                    intent.present(), intent.x(), intent.z(),
                    slope, controlForceScale(), dt, mass, friction, mass * gravity * groundNormal.y, gravity,
                    groundNormal.x * slide, groundNormal.z * slide, walkWallX, walkWallZ);
        } else if (walking || idleFeet) {
            assembly.walkTrajectory().reset();
        }
        legFrame.running = gait == Gait.JOG || gait == Gait.SPRINT;
        legFrame.poseRootHeight = getPoseRootHeight();
        legFrame.steeringSpeed = controlAttr.locomotion().walk().steeringSpeed();
        float walkPathScale = travelling ? getWalkPathScale() : 1f;
        float walkClimbRate = travelling ? walkClimbRate(legFrame.walkVelocity) : 0f;
        boolean acceptHeight = idleFeet || (!followingSteps && !trackingDriveStep());
        boolean checkSoles = active && mode == LocomotionMode.WALK && bottomInitialized;
        legFrame.begin(enabled || checkSoles ? assembly.reference() : null, space, groundProbe, mode, dt, smoothGroundY,
                controlAttr.stepHeight(mode), !stepping || idleFeet, walking, presenter, travelling,
                walkPathScale, walkClimbRate, acceptHeight, bodyYaw);
        if (checkSoles) {
            boolean continuing = supported && walkSupport.enabled() && !isBoosting();
            float drop = Math.max(continuing ? GROUND_WINDOW_BELOW : STEP_RISE_MIN,
                    (gravity * dt - velocity.y) * dt);
            walkSupport.begin(legFrame, this, assembly.motion, controllerBottomY, drop, continuing,
                    !isBoosting() && (continuing || velocity.y <= GROUNDED_VERTICAL_SNAP),
                    drive != null && !drive.attrs().isEmpty(), controlAttr.stepHeight(false));
            assembly.probeWalk(walkSupport);
        } else walkSupport.leave();
        assembly.prepareFeet(legFrame, enabled);
        if (enabled && walkSupport.enabled() && !jumpHeld) {
            walkSupport.resolve();
            if (walkSupport.count > 0 && walkSupport.deck == null) {
                float delta = terrainDelta(dt, liftDistance(dt), getHSpeed());
                if (delta != 0 && !bodyBlocked(assembly.motion, delta, velocity.x * dt, velocity.z * dt)) {
                    legFrame.terrainDelta = delta;
                }
            }
        }
    }

    /**
     * 物理线程消费本步动画、移动请求和地面样本，按施加蹬地冲量前的支撑选择落地声源。
     * <p>失能时仍采样支撑以维持探针位置与同步，停止全部主动出力与动作事件，并放开根约束。
     *
     * @param dt 正物理步长，s
     * @param motion 控制根所在的连通装配运动
     * @param root 运动参考根刚体
     * @param joint 根姿态约束，负责转向目标与剩余伺服额度
     * @param pose 本步动画混合的根局部位姿
     * @param requestedRootOffsetY 目标根相对探针中心的竖直偏移（m）
     * @param canSupport 身体是否有可用支撑几何，与腿能否主动出力分开
     * @param canDrive 当前模式是否有可用动力
     * @param riding 正在乘坐的装配，不能作为脚下平台
     * @param mode 本步运动模式
     * @param state 运动控制器工作状态
     */
    void prePhysicsTick(float dt, AssemblyMotion motion, PhysicsRigidBody root, MechaRootConstraint joint,
                        Transform pose, float requestedRootOffsetY, boolean canSupport, boolean canDrive,
                        @Nullable IPartAssembly riding, LocomotionMode mode,
                        ControllerState state) {
        boolean active = state == ControllerState.ACTIVE;
        boolean driving = mode == LocomotionMode.DRIVE;
        sliding = mode == LocomotionMode.SLIDE;
        boolean skimming = mode == LocomotionMode.SKIM;
        boolean hovering = mode == LocomotionMode.HOVER;
        boolean flying = mode == LocomotionMode.FLIGHT;
        if (!skimming && !hovering && !hoverPartStates.isEmpty()) {
            hoverPartStates.clear();
        }
        lastSkimSurface = null;
        lastHoverClearance = Float.NaN;
        lastHoverOnWater = false;
        this.riding = riding;
        mass = motion.mass();
        if (!(mass > 0f)) throw new IllegalStateException("控制根必须连接到动态身体");
        // 各部件可按 PartType 的重力倍率或状态折减而有不同重力，整机取连通质量加权平均。
        gravity = motion.verticalGravity();
        writeFacing();
        motion.velocity(velocity);
        motion.position(comStart);
        hasMotionBaseline = true;
        root.getPhysicsLocation(center);
        if (!bottomInitialized) {
            controllerBottomY = center.y - controllerHalfHeight;
            bottomInitialized = true;
        }
        // 台阶法向冲量本身能超过起身速度。只对超出已知上升速度的外部上抛立即释放支撑。
        if (followingSteps && velocity.y > Math.max(SupportHeight.MAX_SPEED, driveStepVy) + GROUNDED_VERTICAL_SNAP
                && (!walkSupport.enabled() || root.getPhysicsLocation(tmp1).y > lastMinRootY + GROUND_WINDOW_BELOW)) {
            walkSupport.separate();
            releaseSupport();
        }
        walkWallX = walkWallZ = 0f;
        boolean wasGrounded = grounded;
        poseRootOffsetY = requestedRootOffsetY;
        float rootY = center.y;
        // 质心位移只能保持相对高度。脚底一旦高过根，躯干先撞地会让探针永久停在空中。
        preProbeBottomY = controllerBottomY;
        boolean rebaseSole = active && riding == null && canSupport && !supported && !trackingDriveStep()
                && controllerBottomY >= rootY && initialRootHeight > GroundProbe.EPSILON;
        if (rebaseSole) controllerBottomY = rootY - initialRootHeight;
        center.y = controllerBottomY + controllerHalfHeight;
        boolean adapt = active && riding == null && !hovering && !skimming && !flying;
        float stepHeight = controlAttr.stepHeight(mode);
        List<WheelDrive.Leg> wheels = active && driving && canDrive && wheelInput != null
                ? wheelInput.assembly.poweredWheels(comStart, wheelInput.forward) : List.of();
        boolean powered = canDrive && (wheelInput == null || !wheels.isEmpty());
        if (!walkSupport.enabled()) prepareSteps(adapt && powered, driving, stepHeight, rootY);
        else {
            resetDriveContact();
            stepProfile.clear();
            descentEdge = null;
            stepRim = null;
            lowerTreadY = Float.NaN;
        }
        boolean activeSkim = active && skimming && canDrive && riding == null
                && skimInput != null && !skimInput.parts().isEmpty() && skimInput.maxRange() > 0f
                && (!skimInput.inWater() || skimInput.hasUnderwaterLift());
        if (activeSkim) {
            updateSkimGround(motion, skimInput);
        } else {
            // 冲坡期间继续核实脚下几何，让下一阶能够接住轮子。几何命中不授予超行程的轮子牵引。
            updateGround(dt, motion, canSupport, supported || trackingDriveStep(),
                    adapt ? Math.min(rootY, center.y) : controllerBottomY, rebaseSole);
        }
        if (trackingDriveStep()) updateDriveContact(rootY);
        landingSpeed = !wasGrounded && supported
                ? Math.max(0f, deckVelocity.dot(groundNormal) - velocity.dot(groundNormal)) : 0f;
        boolean beforeJump = grounded;
        var walking = active && mode == LocomotionMode.WALK && supported && walkSupport.count > 0
                ? groundAssembly : null;
        var landing = walking == null ? MotionEvent.LAND
                : walking.landing(walkSupport, landingSpeed, controlAttr.locomotion().heavyLandSpeed());
        if (thrusters != null) departureDeck.set(deckVelocity);
        boolean legDodge = active && dodgeRequest.present() && (thrusters == null || canDodge());
        if (legDodge) updateDodge(motion);
        boolean handleJump = active && !dodgeRequest.present() && !hovering && !flying;
        boolean launched = handleJump && updateJump(dt, motion, !skimming && canDrive && riding == null);
        if (thrusters != null && !flying) {
            var intent = moveIntent;
            if (driving && wheelInput != null) {
                float throttle = wheelInput.enabled ? wheelInput.throttle : 0;
                intent = new WorldDirection(wheelInput.forward.x * throttle, wheelInput.forward.z * throttle);
            }
            // 垂直状态取自上步接触，本步支撑命中时立即收起缓降推力。
            float descentSpeed = grounded ? 0 : controlAttr.locomotion().descentAssistSpeed();
            if (thrusters.deliver(motion, velocity, departureDeck, intent, dodgeRequest,
                    legDodge, launched, isBoosting(), descentSpeed, dt, joint, pose, getHSpeed())) confirmDodge();
        } else if (legDodge) confirmDodge();
        // 腿和喷口共用本步的蹬伸窗口，交付后再扣时，避免交接空中推进时中断一帧。
        if (handleJump && isBoosting()) jumpBoostRemainingS -= dt;
        dodgeRequest = WorldDirection.NONE;
        if (riding != null) resetFlight();
        else if (walking != null) flight.advance(dt, beforeJump, landingSpeed, launched, landing, walking.stepSounds());
        else if (active) flight.advance(dt, beforeJump, landingSpeed, launched);
        tractionLegCount = 0;
        lastAppliedForce.zero();
        lastStepForce.zero();
        float nextTerrainDelta = 0f;
        lastEffectiveLoad = 0;
        steppedUpThisStep = false;
        lastStepTopY = Float.NaN;
        if (active) {
            switch (mode) {
                case WALK -> updateWalk(dt, motion);
                case DRIVE -> {
                    if (supported && !wheels.isEmpty() && !isBoosting()) updateWheels(dt, motion, root, wheels);
                }
                case SLIDE -> {
                    if (supported && !isBoosting() && riding == null) updateSlide(dt, motion);
                }
                case SKIM -> {
                    if (canDrive && riding == null) updateSkim(dt, motion, launched);
                }
                case HOVER -> {
                    if (canDrive && riding == null) updateHover(dt, motion);
                }
            }
            if (hovering || flying || skimming || !supported && !trackingDriveStep()) blockLowWall(motion, dt);
        }

        if (adapt && (supported || trackingDriveStep()) && deckSupport == null) {
            if (supported && !Float.isFinite(smoothGroundY)) smoothGroundY = groundY;
            var rise = walkSupport.enabled() ? null : tryStepUp(dt, motion, stepHeight, powered);
            if (driving) driveSteps(dt, motion, rootY, rise);
            else if (walkSupport.enabled()) nextTerrainDelta = followSoles(dt, motion);
            else followSteps(dt, motion, stepHeight, rise);
            // 整机质心提供水平行程上限。步行时探针跟随根刚体，只有根也能在本步越过立面才换层。
            if (rise != null && -velocity.dot(faceNormal) * dt >= rise.normalGap()
                    && (driving || -root.getLinearVelocity(tmp1).dot(faceNormal) * dt >= rise.normalGap())) {
                groundY = rise.top();
                if (supported) controllerBottomY = groundY;
                // 根刚体随关节摆动，求解后的行程会略短于质心预测。仅在复核已获准的
                // 上沿时沿用净空扫掠的几何容差，不能用它提早换层或增加实际行程。
                stepRim = faceNormal.mult(-(controlAttr.radius() + STEP_CLEARANCE_PENETRATION));
                steppedUpThisStep = true;
            }
        } else {
            resetStepProfile();
            if (supported) smoothGroundY = groundY;
        }

        walkTerrainDelta = nextTerrainDelta;
        float minRootY = Float.NaN;
        legHeightOffset = 0f;
        if (!active || !supported || !adapt || deckSupport != null
                || (!idleFeet && followingSteps) || trackingDriveStep()) {
            legFrame.height.begin();
        }
        boolean skimFloating = skimming && lastSkimSurface != null && lastSkimSurface.clearance() > GroundProbe.EPSILON;
        if (active && supported && !skimFloating) {
            // 轮子伸出时可以继续伸腿。收腿动画须等重新压实后再降低承重站高，避免挤占行程。
            float actualRootHeight = root.getPhysicsLocation(tmp1).y - smoothGroundY;
            float natural = getPoseRootHeight();
            if (trackingDriveStep()) {
                legHeightOffset = driveStanceOffset;
            } else {
                legHeightOffset = legFrame.height.offset(smoothGroundY, natural);
                if (legHeightOffset != 0f) {
                    float delta = natural + legHeightOffset - actualRootHeight;
                    if (Math.abs(delta) > GroundProbe.EPSILON && bodyBlocked(motion, delta, 0f, 0f)) {
                        legHeightOffset = Math.clamp(actualRootHeight - natural,
                                Math.min(0f, legHeightOffset), Math.max(0f, legHeightOffset));
                    }
                }
            }
            float target = natural + legHeightOffset;
            if (walkSupport.enabled() && deckSupport == null) {
                float previous = minRootHeightValid ? minRootHeight : actualRootHeight;
                float speed = (float) Math.hypot(velocity.x, velocity.z);
                float travel = speed * MAX_WALK_SLOPE_GRADE;
                var heights = walkSupport.heights;
                float world = smoothGroundY + target;
                float h = heights.project(world, smoothGroundY + previous, travel + SupportHeight.MAX_SPEED,
                        travel, velocity.y, gravity);
                if (Float.isFinite(h) && Math.abs(h - world) > GroundProbe.EPSILON) {
                    target = h - smoothGroundY;
                    legHeightOffset = target - natural;
                }
                float rise = target - actualRootHeight;
                if (rise > GroundProbe.EPSILON && bodyBlocked(motion, rise, 0, 0)) {
                    target = actualRootHeight;
                    minRootHeight = Math.min(minRootHeight, actualRootHeight);
                }
            }
            if (driveExtension > GroundProbe.EPSILON) target = Math.max(minRootHeight, target);
            minRootHeight = minRootHeightValid || trackingDriveStep()
                    ? SupportHeight.advance(minRootHeight, target, actualRootHeight, gravity, dt)
                    : actualRootHeight;
            minRootHeightValid = true;
            minRootY = smoothGroundY + minRootHeight;
        } else {
            minRootHeightValid = false;
        }
        center.y = controllerBottomY + controllerHalfHeight;
        lastMinRootY = minRootY;
        lastDriving = driving;
        if (active && flying) joint.freeFlight();
        else if (active) joint.followControllerStep(pose, minRootY, deckVelocity.y, mode, getHSpeed(), dt);
        else joint.suspend();
        updateInvulnerability(dt);
        // 只更新物理线程读口，跨线程样本等求解完成后再发布。
        setPhysicsLocation(center);
        setLinearVelocity(motion.velocity(velocity));
    }

    private float liftDistance(float dt) {
        float lift = 0;
        if (driveInput != null && mass > 0 && gravity > 0) {
            var legs = driveInput.attrs();
            for (int i = 0; i < legs.size(); i++) lift += legs.get(i).liftPower();
            lift *= dt / (mass * gravity);
        }
        return lift;
    }

    private float terrainDelta(float dt, float lift, float speed) {
        float desired = walkSupport.terrain - smoothGroundY;
        boolean settling = !moveIntent.present() && walkSupport.count > 0;
        if (Math.abs(desired) <= GroundProbe.EPSILON && Math.abs(walkSupport.ground - smoothGroundY) <= GroundProbe.EPSILON
                && (!settling || Math.abs(walkTerrainDelta) <= gravity * dt * dt)) return 0;
        float travel = MAX_WALK_SLOPE_GRADE * stepTravel;
        float up = gravity > 0 ? Math.min(Math.max(travel, lift), lift + speed * speed / (2 * gravity)) : travel;
        float down = Math.max(travel, Math.max(0, gravity * dt - velocity.y) * dt);
        if (settling) {
            desired = SupportHeight.settleDelta(desired, walkTerrainDelta, gravity, dt);
            // 水平速度可以先归零，已开始的下行仍可按重力继续收束。
            down = Math.max(down, gravity * dt * dt - walkTerrainDelta);
        }
        return Math.clamp(desired, -down, up);
    }

    /** 静态踏面只结算实际执行的升高。先用驱动腿抬升功率，再扣除不足的水平动能。 */
    private float followSoles(float dt, AssemblyMotion motion) {
        if (walkSupport.wall.lengthSquared() > 0f) stopAtWall(motion, walkSupport.wall);
        stepDownhill.zero();
        float speed = (float) Math.hypot(velocity.x, velocity.z);
        float lift = liftDistance(dt);
        float delta = terrainDelta(dt, lift, speed);
        if (delta == 0 && Math.abs(groundY - smoothGroundY) <= GroundProbe.EPSILON) smoothGroundY = groundY;
        if (delta != 0 && !bodyBlocked(motion, delta, velocity.x * dt, velocity.z * dt)) {
            motion.translateY(delta);
            comStart.y += delta;
            smoothGroundY += delta;
            if (speed > EPSILON && stepTravel > EPSILON) {
                float slope = Math.clamp(delta / stepTravel, -MAX_WALK_SLOPE_GRADE, MAX_WALK_SLOPE_GRADE);
                stepDownhill.set(-velocity.x * slope / speed, 0f, -velocity.z * slope / speed);
            }
            if (delta > lift && speed > EPSILON) {
                float remaining = (float) Math.sqrt(Math.max(0, speed * speed - 2 * gravity * (delta - lift)));
                float scale = remaining / speed - 1;
                float dx = velocity.x * scale, dz = velocity.z * scale;
                motion.accelerate(dx, 0, dz);
                velocity.addLocal(dx, 0, dz);
                lastStepForce.set(dx, 0, dz).multLocal(mass / dt);
            }
        } else delta = 0;
        followingSteps = delta != 0 || Math.abs(groundY - smoothGroundY) > STEP_RISE_TOLERANCE;
        return delta;
    }

    private void resetStepProfile() {
        resetDriveContact();
        stepProfile.clear();
        stepDownhill.zero();
        descentEdge = null;
        smoothGroundY = lowerTreadY = Float.NaN;
        followingSteps = false;
    }

    private boolean trackingDriveStep() {
        return Float.isFinite(driveTravel);
    }

    private void resetDriveContact() {
        driveTravel = driveExtension = Float.NaN;
        driveStepVy = 0f;
    }

    /** 行驶按实际车头与有符号油门判断，瞄准转向和制动都不产生迈阶请求。 */
    private boolean propellingAlong(float dx, float dz) {
        if (wheelInput != null) {
            var front = wheelInput.forward;
            return wheelInput.enabled && wheelInput.throttle * (front.x * dx + front.z * dz) > 0f;
        }
        var intent = moveIntent;
        return intent.present() && intent.x() * dx + intent.z() * dz > 0f
                && (sliding || driveInput != null && !driveInput.attrs().isEmpty());
    }

    /** 下行必须从上一已确认的静态支撑出发。被动移动不能发起下阶。 */
    private void prepareSteps(boolean adapt, boolean driving, float stepHeight, float rootY) {
        lowerTreadY = Float.NaN;
        if (!driving) resetDriveContact();
        if (!adapt || (!supported && !trackingDriveStep()) || deckSupport != null || stepHeight <= STEP_RISE_MIN) {
            resetStepProfile();
            return;
        }
        float speed = (float) Math.hypot(velocity.x, velocity.z);
        // 伸腿时根仍压在上一物理步的单向限位上，质心上升不代表足底离地。
        boolean extending = rootY <= lastMinRootY + GroundProbe.EPSILON
                && velocity.y <= SupportHeight.MAX_SPEED + GROUNDED_VERTICAL_SNAP;
        boolean descending = supported && speed > EPSILON && (velocity.y <= GROUNDED_VERTICAL_SNAP || extending)
                && !jumpHeld && !isBoosting();
        stepProfile.validate(center, stepHeight, driving && descending ? velocity : null);
        // 制动距离可能跨越多级。只要仍沿上一次主动进入的楼梯向下走，就逐级复核相邻踏面。
        boolean continuing = descentEdge != null && velocity.x * descentEdge.nx() + velocity.z * descentEdge.nz() > 0f;
        if (!descending || !(continuing || propellingAlong(velocity.x, velocity.z))) {
            descentEdge = null;
            return;
        }
        float suspensionTravel = driving ? Math.max(0f, getPoseRootHeight()) * DRIVE_SUSPENSION_TRAVEL_RATIO
                : Float.NaN;
        stepProfile.observeDrop(center, velocity, speed, groundY, stepHeight, gravity, suspensionTravel);
        var edge = stepProfile.descent(velocity, groundY);
        // 足底后缘离开上一级后，当前过渡区还有一小段。仅保留探测方向，不沿用旧落点。
        if (edge != null || !continuing || !stepProfile.active()) descentEdge = edge;
        if (edge != null && edge.distance(center) < 0f) {
            // 够不到时只复核上沿，后缘一离开便由常规离地和落地逻辑接手。
            if (!edge.outOfReach()) lowerTreadY = edge.lowY();
            // 下行时同样复核仍覆盖上一级的后缘，避免把圆柱倒角当成一段陡坡。
            stepRim = new Vector3f(-edge.nx() * controlAttr.radius(), 0f, -edge.nz() * controlAttr.radius());
        }
    }

    /** 当前下阶的预测伸展需求（m）。无行驶下阶记录时返回 NaN。 */
    public float getRequiredDropExtension() {
        return descentEdge == null ? Float.NaN : descentEdge.requiredExtension();
    }

    /** 本级入口处的可用伸展行程（m）。无行驶下阶记录时返回 NaN。 */
    public float getDropSuspensionTravel() {
        return descentEdge == null ? Float.NaN : descentEdge.suspensionTravel();
    }

    /** 轮子伸展只改变可触地范围。即使仍在棱线附近，超出行程也要在牵引和起跳判定前撤掉支撑。 */
    private void updateDriveContact(float rootY) {
        if (!supported || deckSupport != null) {
            resetDriveContact();
            return;
        }
        smoothGroundY = stepProfile.referenceY(center, groundY, stepDownhill);
        float previousExtension = driveExtension;
        driveExtension = Math.max(0f, rootY - minRootHeight - smoothGroundY);
        if (driveExtension > driveTravel) {
            supported = grounded = false;
            controllerBottomY = rootY - minRootHeight;
            smoothGroundY = groundGap = Float.NaN;
            groundProbeState.decision = "suspension_extended";
        } else {
            // 空中也可能已越过一条或多条棱。重新触地的当步只能从当前踏面继续前探。
            controllerBottomY = groundY;
            if (!stepProfile.active() && driveExtension <= GroundProbe.EPSILON
                    && (previousExtension > driveExtension || velocity.y <= 0f)) {
                resetDriveContact();
            }
        }
        center.y = controllerBottomY + controllerHalfHeight;
    }

    /**
     * 行驶以曲面法向 n=(-∇h,1) 施加单向冲量。预测本步重力后，仅抵消会穿入支撑面的速度，
     * 伸展时先走完间隙。水平反力与抬升来自同一次动量投影，越过棱线后保留真实的上升惯性。
     */
    private void driveSteps(float dt, AssemblyMotion motion, float rootY, @Nullable StepUp rise) {
        if (!supported) return;
        if (!stepProfile.active() && !trackingDriveStep()) {
            followingSteps = false;
            smoothGroundY = groundY;
            return;
        }
        followingSteps = true;
        float supportY = rise == null ? groundY : rise.top();
        smoothGroundY = stepProfile.referenceY(center, supportY, stepDownhill);
        if (!trackingDriveStep()) {
            driveTravel = Math.max(0f, getPoseRootHeight()) * DRIVE_SUSPENSION_TRAVEL_RATIO;
            // 台阶冲量与悬挂只参考进入时已施加的站姿修正，轮腿伸缩不产生额外行程。
            driveStanceOffset = minRootHeightValid ? Math.clamp(minRootHeight - getPoseRootHeight(),
                    Math.min(0f, legHeightOffset), Math.max(0f, legHeightOffset)) : 0f;
            if (!minRootHeightValid) minRootHeight = rootY - smoothGroundY;
        }
        driveExtension = Math.max(0f, rootY - minRootHeight - smoothGroundY);
        driveStepVy = velocity.y;
        // 在预测行程中点取法向，避免在坡脚晚一拍起升。相对站高由根约束独立处理。
        tmp2.set(center).addLocal(velocity.x * dt * .5f, 0f, velocity.z * dt * .5f);
        stepProfile.referenceY(tmp2, supportY, stepDownhill);
        float slope2 = stepDownhill.lengthSquared();
        if (slope2 <= EPSILON * EPSILON) return;
        float downhill = stepDownhill.dot(velocity);
        float approach = gravity * dt - velocity.y - downhill - driveExtension / dt;
        if (approach <= 0f) return;
        float dv = approach / (1f + slope2);
        // 上坡失速时由静摩擦驻停，不能因支撑纠偏而倒车。
        if (downhill <= 0f) dv = Math.min(dv, -downhill / slope2);
        float dx = stepDownhill.x * dv, dz = stepDownhill.z * dv;
        motion.accelerate(dx, dv, dz);
        velocity.addLocal(dx, dv, dz);
        driveStepVy = velocity.y;
        lastStepForce.set(dx, dv, dz).multLocal(mass / dt);
    }

    /** 步行只对静态阶差平移装配体。普通地面、斜面和动态甲板使用根约束承重。 */
    private void followSteps(float dt, AssemblyMotion motion, float stepHeight, @Nullable StepUp rise) {
        if (!stepProfile.active() && !followingSteps && rise == null) {
            stepDownhill.zero();
            smoothGroundY = groundY;
            return;
        }
        float supportY = rise == null ? groundY : rise.top();
        float targetY = stepProfile.referenceY(center, supportY, stepDownhill);
        // 正常跟踪由空间曲线决定。仅限制晚发现棱线、模式切换或地形编辑造成的目标突变。
        float limit = stepTravel * stepHeight / controlAttr.radius();
        // 刚发现或已离开棱线时允许补齐高度差。仍在阶面上时，失速后随质心停住。
        if (!followingSteps || !stepProfile.active()) limit = Math.max(2f * dt, limit);
        limit = Math.min(0.25f * stepHeight, limit);
        float deltaY = Math.clamp(targetY - smoothGroundY, -limit, limit);
        if (deltaY != 0f) {
            if (bodyBlocked(motion, deltaY, velocity.x * dt, velocity.z * dt)) {
                deltaY = 0f;
                stepDownhill.zero();
            } else {
                motion.translateY(deltaY);
                comStart.y += deltaY;
            }
        }
        smoothGroundY += deltaY;
        applyStepGravity(dt, motion);
        followingSteps = stepProfile.active() || Math.abs(supportY - smoothGroundY) > STEP_RISE_TOLERANCE;
    }

    /**
     * WALK 以跨棱上行速度 v 计算抬升需求 mg·坡度·v（W）。有效腿的独立功率先承担抬升，
     * 剩余功率由水平动能支付。冲量最多抵消上行速度，沿棱速度保持不变。
     * 下阶由腿吸收势能，驻停和下行均无水平助推。
     */
    private void applyStepGravity(float dt, AssemblyMotion motion) {
        float slope = stepDownhill.length();
        if (slope <= 0f) return;
        float nx = stepDownhill.x / slope, nz = stepDownhill.z / slope;
        float uphill = -(velocity.x * nx + velocity.z * nz);
        if (uphill <= 0f) return;

        float deficit = mass * gravity * slope * uphill;
        if (driveInput != null) {
            var legs = driveInput.attrs();
            for (int i = 0; i < legs.size(); i++) deficit -= legs.get(i).liftPower();
        }
        if (deficit <= 0f) return;
        float dv = Math.min(uphill, deficit / uphill * dt / mass);
        lastStepForce.set(nx, 0f, nz).multLocal(mass * dv / dt);
        motion.accelerate(nx * dv, 0f, nz * dv);
        velocity.addLocal(nx * dv, 0f, nz * dv);
    }

    /** 释放支撑时同时清除平台参考和姿态残差，空中不得沿用历史支撑。 */
    private void releaseSupport() {
        resetStepProfile();
        stepRim = null;
        grounded = supported = false;
        missedSteps = 0;
        deckSupport = null;
        deckVelocity.zero();
        minRootHeightValid = false;
        coyoteRemainingS = 0f;
    }

    /** 按秒消费无敌窗口，物理频率变化不改变持续时间。 */
    private void updateInvulnerability(float dt) {
        if (dodgeInvulnerableTimer > 0f) {
            dodgeInvulnerableTimer -= dt;
            invulnerable = true;
            if (dodgeInvulnerableTimer <= 0f) {
                dodgeInvulnerableTimer = 0f;
                invulnerable = false;
            }
        } else {
            invulnerable = false;
        }
    }

    /**
     * 探针从名义鞋底上方起扫，按本步预计下落距离延长。只有即将触地或已经承重才启用限位，
     * 否则单向关节会在空中提前刹车。短时漏检只保留步态，不沿用已消失的平台。
     */
    private void updateGround(float dt, AssemblyMotion motion, boolean canSupport, boolean continuous,
                              float recoveryTopY, boolean rebaseSole) {
        boolean previousGrounded = grounded;
        boolean previousDeckSupport = deckSupport != null;
        boolean mayHold = previousGrounded && !previousDeckSupport;
        groundProbeState.reset(rebaseSole ? "sole_rebase" : "sole_probe",
                continuous, previousGrounded, mayHold);
        deckSupport = null;
        deckVelocity.zero();
        supported = false;
        float best = Float.POSITIVE_INFINITY;
        if (!canSupport) {
            groundProbeState.path = "no_support_geometry";
            groundProbeState.decision = "no_support_geometry";
            releaseSupport();
            return;
        }
        boolean nearKnownSurface = controllerBottomY < groundY && groundY - controllerBottomY <= RECOVERY_PENETRATION;
        float querySole = !rebaseSole && Float.isFinite(groundY) && (continuous || nearKnownSurface)
                ? groundY : controllerBottomY;
        float drop = Math.max(GROUND_WINDOW_BELOW, (gravity * dt - velocity.y) * dt + STEP_RISE_MIN);
        if (Float.isFinite(lowerTreadY)) drop = Math.max(drop, querySole - lowerTreadY);
        List<GroundProbe.Hit> hits = rebaseSole
                ? groundProbe.queryFromRoot(space, this, motion, center, querySole, initialRootHeight, drop)
                : groundProbe.query(space, this, motion, center, querySole, drop,
                        continuous ? querySole : recoveryTopY, riding);
        GroundProbe.Diagnostics diagnostics = groundProbe.lastDiagnostics();
        groundProbeState.startY = diagnostics.startY();
        groundProbeState.endY = diagnostics.endY();
        groundProbeState.rawResults = diagnostics.rawResults();
        groundProbeState.rejectedOwner = diagnostics.rejectedOwner();
        groundProbeState.rejectedContact = diagnostics.rejectedContact();
        groundProbeState.rejectedGroup = diagnostics.rejectedGroup();
        groundProbeState.rejectedNormal = diagnostics.rejectedNormal();
        groundProbeState.rejectedRange = diagnostics.rejectedRange();
        for (var hit : hits) {
            Vector3f normal = hit.normal();
            float gap = hit.gap();
            float approach = hit.deckVelocity().dot(normal) - velocity.dot(normal);
            if (!continuous && approach < -GROUNDED_VERTICAL_SNAP) {
                groundProbeState.rejectedApproach++;
                continue;
            }
            float reach = continuous ? GROUND_WINDOW_BELOW : STEP_RISE_MIN;
            boolean lowerTread = hit.deck() == null && Math.abs(hit.surfaceY() - lowerTreadY) <= GroundProbe.EPSILON;
            if (Float.isFinite(lowerTreadY) && hit.deck() == null && !lowerTread
                    && gap > STEP_RISE_TOLERANCE && gap < querySole - lowerTreadY) {
                groundProbeState.rejectedRange++;
                continue;
            }
            if (!lowerTread && gap > Math.max(reach, (approach / normal.y + gravity * dt) * dt)) {
                groundProbeState.rejectedRange++;
                continue;
            }
            groundProbeState.accepted++;
            if (gap >= best) continue;
            best = gap;
            groundNormal.set(normal);
            deckSupport = hit.deck();
            deckVelocity.set(hit.deckVelocity());
            groundProbeState.gap = gap;
            groundProbeState.normalY = normal.y;
            groundProbeState.approach = approach;
        }
        if (walkSupport.enabled() && riding == null) {
            walkSupport.resolve();
            deckSupport = walkSupport.deck;
            deckVelocity.zero();
            if (deckSupport != null) GroundProbe.deckVelocity(deckSupport, walkSupport.deckX, walkSupport.ground,
                    walkSupport.deckZ, deckVelocity, tmp4);
            if (walkSupport.count == 0) {
                groundProbeState.path = "walk_unsupported";
                finishGroundSample(mayHold, Float.NaN, Float.POSITIVE_INFINITY);
            } else {
                boolean common = deckSupport == null && walkSupport.commonPlane(space, groundProbe, center, best,
                        querySole, groundNormal);
                float y = walkSupport.ground;
                groundProbeState.path = common ? "walk_plane" : "walk_soles";
                if (!common) groundNormal.set(walkSupport.normal);
                groundProbeState.gap = querySole - y;
                groundProbeState.normalY = groundNormal.y;
                finishGroundSample(mayHold, y, querySole - y);
            }
            return;
        }
        if (stepRim != null) {
            if (deckSupport == null && best > STEP_RISE_TOLERANCE
                    && groundProbe.coversTread(space, center, stepRim, groundY)) {
                groundProbeState.path = "sole_plus_tread_ray";
                groundProbeState.accepted++;
                best = 0f;
                groundNormal.set(0f, 1f, 0f);
                groundProbeState.gap = 0f;
                groundProbeState.normalY = 1f;
            } else {
                stepRim = null;
            }
        }
        boolean recovered = best < -GroundProbe.EPSILON;
        if (recovered || Math.abs(querySole - best - lowerTreadY) <= GroundProbe.EPSILON && deckSupport == null) {
            // 修正逻辑脚底。根关节从当前实测站高重新承重，按正常起身速率伸展。
            if (!rebaseSole) groundProbeState.path = recovered ? "sole_recovery" : "lower_tread";
            controllerBottomY = querySole - best;
            center.y = controllerBottomY + controllerHalfHeight;
        }
        finishGroundSample(mayHold, querySole - best, best);
    }

    private void finishGroundSample(boolean mayHold, float surfaceY, float best) {
        if (Float.isFinite(best)) {
            groundY = surfaceY;
            sampleSurface();
            groundGap = best;
            grounded = supported = true;
            missedSteps = 0;
            groundProbeState.decision = groundProbeState.path.equals("sole_plus_tread_ray")
                    ? "tread_ray_hit" : "hit";
            if (deckSupport != null && deckSupport.isDynamic()) {
                deckArm.set(center.x, groundY, center.z).subtractLocal(deckSupport.getPhysicsLocation(tmp4));
            }
        } else {
            String miss = groundProbeState.rawResults == 0 ? "no_hit" : "all_filtered";
            if (!mayHold) {
                grounded = false;
                groundProbeState.decision = groundProbeState.previousGrounded
                        ? "miss_dynamic_deck_no_hold" : "miss_not_previously_grounded";
            } else if (velocity.y > GROUNDED_VERTICAL_SNAP) {
                grounded = false;
                groundProbeState.decision = miss + "_upward_velocity";
            } else {
                grounded = ++missedSteps <= 2;
                groundProbeState.decision = grounded ? miss + "_held" : miss + "_expired";
            }
            groundGap = Float.NaN;
        }
    }

    /** 圆柱在世界中没有代理体，扫掠需要显式传入目标空间及运动区间。 */
    private void sweep(Vector3f from, Vector3f to) {
        sweep(from, to, 0f);
    }

    private void sweep(Vector3f from, Vector3f to, float allowedPenetration) {
        space.sweepTest((ConvexShape) getCollisionShape(),
                new Transform(from, IDENTITY_ROTATION, Vector3f.UNIT_XYZ),
                new Transform(to, IDENTITY_ROTATION, Vector3f.UNIT_XYZ), sweepResults, allowedPenetration);
    }

    /** 逻辑层可容忍短时漏检；实际施力必须另查本步的支撑许可。 */
    public boolean isOnGround() { return grounded; }

    /** 动态甲板承受蹬地和牵引的反冲。离地后的持续助推没有脚下反力。 */
    private void react(float x, float y, float z) {
        if (deckSupport == null || !deckSupport.isDynamic()) return;
        deckSupport.activate();
        deckSupport.applyImpulse(tmp4.set(-x, -y, -z), deckArm);
    }

    /** 蹬地按整机质量给所有连通刚体同一速度增量，抬离支撑面时释放根约束。 */
    private void applyPushOff(AssemblyMotion motion, float x, float y, float z) {
        motion.accelerate(x / mass, y / mass, z / mass);
        velocity.addLocal(x / mass, y / mass, z / mass);
        react(x, y, z);
        if (y > 0f) {
            walkSupport.separate();
            releaseSupport();
        }
    }

    /** 闪避优先占用本步蹬地机会，仰角产生的腾空不触发主动跳跃和按键助推。 */
    private void updateDodge(AssemblyMotion motion) {
        var impulse = pushOff.dodge(dodgeRequest, mass, velocity.x - deckVelocity.x, velocity.z - deckVelocity.z, tmp1);
        applyPushOff(motion, impulse.x, impulse.y, impulse.z);
        if (impulse.y > 0f) groundProbeState.decision = "dodge_release";
    }

    /** 每次被实际冲量确认的闪避只开启一次整机窗口。 */
    private void confirmDodge() {
        dodgeInvulnerableTimer = MechaControl.DODGE_INVULNERABLE_SECONDS;
        jumpReleased = false;
        cancelBoost();
    }

    /** 物理线程读取本步承载甲板或支撑点下方的方块快照。独立物理空间使用通用地形系数。 */
    private void sampleSurface() {
        if (deckSupport != null) {
            surfaceFriction = Math.max(0f, deckSupport.getFriction());
            surfaceRolling = Math.max(0f, deckSupport.getRollingFriction());
            return;
        }
        var block = physicsLevel == null ? null : physicsLevel.getTerrainManager().getBlockSnapshotAt(
                surfacePos.set(center.x, (double) groundY - GroundProbe.EPSILON, center.z));
        surfaceFriction = block == null ? MechaWalkingAttr.TERRAIN_FRICTION : Math.max(0f, block.getFriction());
        surfaceRolling = block == null ? 1f : Math.max(0f, block.getRollingFriction());
    }

    /** 物理线程按给定水平作用方向组合足端与地面摩擦，未声明支撑几何的角色使用裸足值。 */
    private float footFriction(LocomotionMode mode, float x, float z) {
        float mu = groundAssembly == null ? Float.NaN : groundAssembly.footFriction(mode, walkSupport, x, z);
        if (Float.isNaN(mu)) mu = getEffectiveFriction() / MechaWalkingAttr.TERRAIN_FRICTION;
        return Math.min(10f, mu * surfaceFriction);
    }

    /** 物理线程让足迹预测和实际步行按同一牵引方向取样，松键时取相对滑动方向。 */
    private float walkFriction() {
        var intent = moveIntent;
        return footFriction(LocomotionMode.WALK,
                intent.present() ? intent.x() : velocity.x - deckVelocity.x,
                intent.present() ? intent.z() : velocity.z - deckVelocity.z);
    }

    /**
     * 物理线程只抵消相对支撑面的滑移。坡向重力先计入预测速度，静摩擦和滑动摩擦共用一份载荷。
     * @param dt 正物理步长（s）
     * @param motion 本步的连通装配运动
     */
    private void updateSlide(float dt, AssemblyMotion motion) {
        lastEffectiveLoad = mass * gravity * groundNormal.y;
        float x = velocity.x - deckVelocity.x, z = velocity.z - deckVelocity.z;
        float slope = gravity * groundNormal.y * dt;
        float mu = footFriction(LocomotionMode.SLIDE, x + groundNormal.x * slope, z + groundNormal.z * slope);
        GroundDrive.slideForce(x, z, groundNormal, mu, lastEffectiveLoad, mass, dt, lastAppliedForce);
        applyGroundForce(dt, motion);
        motion.velocity(velocity);
    }

    /**
     * 轮履只沿实际前轴驱动，接地由共用足底探针确认。各段同速增量不引入转动，
     * 故另将偏心出力产生的偏航冲量交给控制根，俯仰与横滚留给姿态约束。
     */
    private void updateWheels(float dt, AssemblyMotion motion, PhysicsRigidBody root, List<WheelDrive.Leg> legs) {
        var input = wheelInput;
        var front = input.forward;
        tractionLegCount = legs.size();
        double relativeX = velocity.x - deckVelocity.x;
        double relativeZ = velocity.z - deckVelocity.z;
        double speed = relativeX * front.x + relativeZ * front.z;
        double horizontalSpeed = Math.hypot(relativeX, relativeZ);
        double rate = -root.getAngularVelocity(tmp1).y;
        double actual = Math.atan2(-front.x, front.z);
        double error = Math.IEEEremainder(bodyYaw - actual, Math.TAU);
        var steering = controlAttr.locomotion().drive();
        double limit = steering.steeringSpeedAt((float) horizontalSpeed);
        double turn = WheelDrive.steering(error, rate, limit);
        float loadFraction = driveTravel > 0f ? 1f - Math.clamp(driveExtension / driveTravel, 0f, 1f) : 1f;
        lastEffectiveLoad = mass * gravity * groundNormal.y * loadFraction;
        // 轮履档位决定力速曲线。原地差速也需要主动转矩，不能乘上待机的零步速倍率。
        float scale = input.enabled ? Math.clamp(inputScale, 0f, 1f) : 0f;
        var grip = input.assembly.wheelGrip(surfaceFriction, surfaceRolling);
        double sideSpeed = -relativeX * front.z + relativeZ * front.x;
        var plan = WheelDrive.evaluate(legs, input.weights, input.throttle, turn, speed, rate,
                scale, mass, dt, grip, lastEffectiveLoad, sideSpeed);
        lastAppliedForce.set(front).multLocal((float) plan.force())
                .addLocal(-front.z * (float) plan.sideForce(), 0f, front.x * (float) plan.sideForce());
        double assistedRate = WheelDrive.targetRate(error, limit);
        double lateralForce = WheelDrive.lateralAssistForce(mass, horizontalSpeed, assistedRate,
                steering.lateralAssist() * loadFraction * (input.enabled ? Math.clamp(inputScale, 0f, 1f) : 0f));
        if (lateralForce != 0 && horizontalSpeed > EPSILON) {
            float sideX = (float) (-relativeZ / horizontalSpeed);
            float sideZ = (float) (relativeX / horizontalSpeed);
            float forceX = sideX * (float) lateralForce;
            float forceZ = sideZ * (float) lateralForce;
            lastAppliedForce.addLocal(forceX, 0f, forceZ);
        }
        float impulse = (float) (plan.yawTorque() * dt);
        if (impulse != 0f) {
            root.activate();
            root.applyTorqueImpulse(tmp1.set(0f, -impulse, 0f));
            if (deckSupport != null && deckSupport.isDynamic()) {
                deckSupport.activate();
                deckSupport.applyTorqueImpulse(tmp1.set(0f, impulse, 0f));
            }
        }
        applyGroundForce(dt, motion, (float) grip.front());
        motion.velocity(velocity);
    }

    /** 地效悬浮期间的广义支撑探测：窗口放宽至最大地效高度；浸入水中时忽略水面、仅探测水底实体面。 */
    private void updateSkimGround(AssemblyMotion motion, SkimInput input) {
        boolean includeWater = !input.inWater() && input.overWater();
        var surface = groundProbe.probeHoverSurface(space, physicsLevel, this, motion,
                center, controllerBottomY, input.maxRange(), includeWater, riding);
        lastSkimSurface = surface;
        lastHoverClearance = surface != null ? surface.clearance() : Float.NaN;
        lastHoverOnWater = surface != null && surface.water();
        if (surface != null) {
            supported = true;
            grounded = true;
            missedSteps = 0;
            groundY = surface.surfaceY();
            smoothGroundY = surface.surfaceY();
            groundNormal.set(surface.normal());
            deckSupport = surface.deck();
            deckVelocity.set(surface.deckVelocity());
            if (controllerBottomY < surface.surfaceY()) {
                controllerBottomY = surface.surfaceY();
            }
        } else {
            releaseSupport();
        }
    }

    /** 地效悬浮（{@code skim}）物理步：逐件斜距地效托举 + 水平力速曲线与推力偏转。 */
    private void updateSkim(float dt, AssemblyMotion motion, boolean launched) {
        var input = skimInput;
        if (input == null || input.parts().isEmpty()) return;
        double fwdX = -Math.sin(bodyYaw);
        double fwdZ = Math.cos(bodyYaw);
        double rightX = -Math.cos(bodyYaw);
        double rightZ = -Math.sin(bodyYaw);

        double relVx = velocity.x - deckVelocity.x;
        double relVz = velocity.z - deckVelocity.z;
        double relVy = velocity.y - deckVelocity.y;
        double velFwd = relVx * fwdX + relVz * fwdZ;
        double velRight = relVx * rightX + relVz * rightZ;
        var intent = moveIntent;
        double dirFwd = intent.x() * fwdX + intent.z() * fwdZ;
        double dirRight = intent.x() * rightX + intent.z() * rightZ;

        var surface = lastSkimSurface;
        boolean inWater = input.inWater();
        double clearance = surface != null ? surface.clearance() : Double.NaN;
        boolean onWater = surface != null && surface.water();
        double normFwd = surface != null ? surface.normal().x * fwdX + surface.normal().z * fwdZ : 0.0;
        double normRight = surface != null ? surface.normal().x * rightX + surface.normal().z * rightZ : 0.0;
        double normUp = surface != null ? surface.normal().y : 1.0;

        skimAttrScratch.clear();
        hoverStateScratch.clear();
        var parts = input.parts();
        for (int i = 0; i < parts.size(); i++) {
            var part = parts.get(i);
            var attr = part.attr();
            skimAttrScratch.add(attr);
            Object key = part.part() != null ? part.part() : attr;
            var prev = hoverPartStates.getOrDefault(key, HoverDrive.PartState.ZERO);
            double measuredDist = Double.NaN;
            if (surface != null && attr.providesLift() && attr.efficiency(inWater) > 0.0
                    && attr.horizontal().maxTiltAngle() > 0f) {
                double theta = Math.hypot(prev.tiltPitchDeg(), prev.tiltRollDeg());
                if (theta > 0.5) {
                    measuredDist = probePartPlumeDistance(prev.tiltPitchDeg(), prev.tiltRollDeg(),
                            fwdX, fwdZ, rightX, rightZ, attr.maxHeight(), !inWater && attr.overWater(), motion);
                }
            }
            hoverStateScratch.add(new HoverDrive.PartState(prev.tiltPitchDeg(), prev.tiltRollDeg(), measuredDist));
        }

        var result = HoverDrive.evaluateSkim(
                skimAttrScratch, hoverStateScratch, input.weights(),
                intent.present(), dirFwd, dirRight, input.crouching(),
                velFwd, velRight, relVy,
                clearance, onWater, inWater, normFwd, normRight, normUp,
                mass, gravity, dt
        );

        double fy = (launched || isBoosting()) ? Math.max(0.0, result.forceUp()) : result.forceUp();
        double fx = result.forceFwd() * fwdX + result.forceRight() * rightX;
        double fz = result.forceFwd() * fwdZ + result.forceRight() * rightZ;
        applyHoverForce(fx, fy, fz, dt, motion);

        var outs = result.parts();
        for (int i = 0; i < parts.size() && i < outs.size(); i++) {
            var out = outs.get(i);
            Object key = parts.get(i).part() != null ? parts.get(i).part() : parts.get(i).attr();
            hoverPartStates.put(key,
                    new HoverDrive.PartState(out.nextTiltPitchDeg(), out.nextTiltRollDeg()));
        }
    }

    /** 整机连通成员共享速度增量，保留关节相对运动与角动量。创造与部件悬浮统一复用 {@link HoverDrive#evaluateHover}。 */
    private void updateHover(float dt, AssemblyMotion motion) {
        var input = hoverDriveInput;
        List<LocomotionAssembly.HoverPart> parts = input != null ? input.parts() : List.of();
        boolean creativeBoost = input == null || input.creativeBoost();
        boolean inWater = input != null && input.inWater();
        if (!creativeBoost && parts.isEmpty()) return;
        double[] weights = input != null ? input.weights()
                : (hoverSprint ? FALLBACK_SPRINT_WEIGHTS : FALLBACK_JOG_WEIGHTS);
        float maxProbeRange = input != null ? input.maxProbeRange() : 0f;

        double fwdX = -Math.sin(bodyYaw);
        double fwdZ = Math.cos(bodyYaw);
        double rightX = -Math.cos(bodyYaw);
        double rightZ = -Math.sin(bodyYaw);
        double velFwd = velocity.x * fwdX + velocity.z * fwdZ;
        double velRight = velocity.x * rightX + velocity.z * rightZ;
        var intent = moveIntent;
        double dirFwd = intent.x() * fwdX + intent.z() * fwdZ;
        double dirRight = intent.x() * rightX + intent.z() * rightZ;

        GroundProbe.HoverSurface surface = maxProbeRange > 0f
                ? groundProbe.probeHoverSurface(space, physicsLevel, this, motion,
                        center, controllerBottomY, maxProbeRange, !inWater, riding)
                : null;
        lastHoverClearance = surface != null ? surface.clearance() : Float.NaN;
        lastHoverOnWater = surface != null && surface.water();
        double clearance = surface != null ? surface.clearance() : Double.NaN;
        double normFwd = surface != null ? surface.normal().x * fwdX + surface.normal().z * fwdZ : 0.0;
        double normRight = surface != null ? surface.normal().x * rightX + surface.normal().z * rightZ : 0.0;
        double normUp = surface != null ? surface.normal().y : 1.0;

        hoverAttrScratch.clear();
        hoverStateScratch.clear();
        for (int i = 0; i < parts.size(); i++) {
            var part = parts.get(i);
            var attr = part.attr();
            hoverAttrScratch.add(attr);
            Object key = part.part() != null ? part.part() : attr;
            var prev = hoverPartStates.getOrDefault(key, HoverDrive.PartState.ZERO);
            double measuredDist = Double.NaN;
            if (surface != null && attr.efficiency(inWater) > 0.0
                    && attr.groundEffectForce() > 0f && attr.horizontal().maxTiltAngle() > 0f) {
                double theta = Math.hypot(prev.tiltPitchDeg(), prev.tiltRollDeg());
                if (theta > 0.5) {
                    measuredDist = probePartPlumeDistance(prev.tiltPitchDeg(), prev.tiltRollDeg(),
                            fwdX, fwdZ, rightX, rightZ, attr.groundEffectHeight(), !inWater, motion);
                }
            }
            hoverStateScratch.add(new HoverDrive.PartState(prev.tiltPitchDeg(), prev.tiltRollDeg(), measuredDist));
        }
        if (creativeBoost) {
            hoverAttrScratch.add(HoverDrive.creativeSource(mass, gravity));
            hoverStateScratch.add(HoverDrive.PartState.ZERO);
        }

        var result = HoverDrive.evaluateHover(
                hoverAttrScratch, hoverStateScratch, weights,
                intent.present(), dirFwd, dirRight, hoverLift,
                velFwd, velRight, velocity.y,
                center.y, clearance, inWater, normFwd, normRight, normUp,
                mass, gravity, dt
        );

        double fx = result.forceFwd() * fwdX + result.forceRight() * rightX;
        double fz = result.forceFwd() * fwdZ + result.forceRight() * rightZ;
        applyHoverForce(fx, result.forceUp(), fz, dt, motion);

        var outs = result.parts();
        for (int i = 0; i < parts.size() && i < outs.size(); i++) {
            var out = outs.get(i);
            Object key = parts.get(i).part() != null ? parts.get(i).part() : parts.get(i).attr();
            hoverPartStates.put(key,
                    new HoverDrive.PartState(out.nextTiltPitchDeg(), out.nextTiltRollDeg()));
        }

        if (supported && velocity.y - gravity * dt > deckVelocity.y + GROUNDED_VERTICAL_SNAP) {
            releaseSupport();
        }
    }

    private void applyHoverForce(double fx, double fy, double fz, float dt, AssemblyMotion motion) {
        float dvx = (float) (fx / mass * dt);
        float dvy = (float) (fy / mass * dt);
        float dvz = (float) (fz / mass * dt);
        motion.accelerate(dvx, dvy, dvz);
        velocity.addLocal(dvx, dvy, dvz);
        lastAppliedForce.set((float) fx, (float) fy, (float) fz);
    }

    private double probePartPlumeDistance(double pitchDeg, double rollDeg,
                                          double fwdX, double fwdZ, double rightX, double rightZ,
                                          float maxDistance, boolean includeWater, AssemblyMotion motion) {
        double thetaDeg = Math.hypot(pitchDeg, rollDeg);
        if (thetaDeg <= 1e-4) return Double.NaN;
        double thetaRad = Math.toRadians(Math.min(thetaDeg, 89.0));
        double sinT = Math.sin(thetaRad);
        double cosT = Math.cos(thetaRad);
        double dFwd = (pitchDeg / thetaDeg) * sinT;
        double dRight = -(rollDeg / thetaDeg) * sinT;
        float dirX = (float) (dFwd * fwdX + dRight * rightX);
        float dirY = (float) -cosT;
        float dirZ = (float) (dFwd * fwdZ + dRight * rightZ);
        float hit = groundProbe.probeObliqueDistance(space, physicsLevel, this, motion,
                center.x, controllerBottomY, center.z, dirX, dirY, dirZ, maxDistance, includeWater, riding);
        return Float.isFinite(hit) ? hit : Double.NaN;
    }

    /** 行走按甲板相对速度制动。中央竖直约束承担重力，坡向重力只在附着不足时产生下滑。 */
    private void updateWalk(float dt, AssemblyMotion motion) {
        var drive = driveInput;
        if (drive == null || drive.attrs().isEmpty()) return;
        float x = velocity.x - deckVelocity.x, z = velocity.z - deckVelocity.z;
        float speed = (float) Math.hypot(x, z);
        var intent = moveIntent;
        float dx = intent.x(), dz = intent.z();
        if (!supported) {
            if (!intent.present() || grounded) return;
            float capability = 0f;
            for (var leg : drive.attrs()) capability += leg.maxForce();
            float control = capability * MechaWalkingAttr.AIR_CONTROL * controlForceScale();
            // 空中只能改变速度方向或加速到巡航上限，外部冲量带来的超速仍保留。
            float nextX = x + dx * control * dt / mass, nextZ = z + dz * control * dt / mass;
            float limit = Math.max(speed, MechaWalkingAttr.V_REF);
            float scale = limit / Math.max(limit, (float) Math.hypot(nextX, nextZ));
            lastAppliedForce.set((nextX * scale - x) * mass / dt, 0f, (nextZ * scale - z) * mass / dt);
            motion.accelerate(lastAppliedForce.x * dt / mass, 0f, lastAppliedForce.z * dt / mass);
        } else {
            float friction = walkFriction();
            lastEffectiveLoad = mass * gravity * groundNormal.y;
            float pathScale = intent.present() ? slopePathScale(surfaceGradeAlong(dx, dz)) : 1f;
            GroundDrive.driveForce(drive.attrs(), drive.weights(), intent.present(), dx, dz, x, z, pathScale,
                    controlForceScale(), dt, mass, friction, lastEffectiveLoad, gravity, lastAppliedForce);
            applyGroundForce(dt, motion, friction);
        }
        motion.velocity(velocity);
    }

    private float slideForce(float friction) {
        float downhill = (float) Math.hypot(groundNormal.x, groundNormal.z);
        return downhill > EPSILON
                ? Math.max(0f, downhill - friction * groundNormal.y) * mass * gravity * groundNormal.y / downhill
                : 0f;
    }

    /** 物理线程给步行与轮履追加超出静摩擦的坡向重力。 */
    private void applyGroundForce(float dt, AssemblyMotion motion, float friction) {
        float slide = slideForce(friction);
        lastAppliedForce.addLocal(groundNormal.x * slide, 0, groundNormal.z * slide);
        applyGroundForce(dt, motion);
    }

    /** 物理线程向装配和承载甲板施加相反的水平冲量，保持各段相对速度。 */
    private void applyGroundForce(float dt, AssemblyMotion motion) {
        react(lastAppliedForce.x * dt, 0, lastAppliedForce.z * dt);
        motion.accelerate(lastAppliedForce.x * dt / mass, 0f, lastAppliedForce.z * dt / mass);
    }

    /** 输入倍率只限制主动加速，外部击退仍按有限制动力消散。 */
    private float controlForceScale() {
        return inputScale * moveSpeedModifier;
    }

    private record StepUp(float top, float normalGap) {}

    /**
     * 静态立面按真实运动方向预判。前探深度只用于找踏板，不能追加水平里程。
     * 主动移动才可换层，低墙阻挡同样作用于滑行或击退。
     */
    private @Nullable StepUp tryStepUp(float dt, AssemblyMotion motion, float stepHeight, boolean powered) {
        if (deckSupport != null) return null;
        float speed = (float) Math.hypot(velocity.x, velocity.z);
        if (speed < EPSILON) return null;
        float dx = velocity.x / speed, dz = velocity.z / speed;
        float advance = speed * dt;
        float feet = trackingDriveStep() ? groundY : controllerBottomY;
        float gap = probeForward(motion, feet, dx, dz, Math.max(STEP_PROBE_FORWARD, advance + STEP_CONTACT_MARGIN));
        float near = advance + STEP_CONTACT_MARGIN;
        if (!Float.isFinite(gap) || gap > near + stepProfile.lookAhead()) return null;
        boolean active = powered && propellingAlong(dx, dz);
        // 台面探针沿立面法线越过圆角。额外的前探只参与剖面计算，不改变承重面和水平行程。
        float probe = Math.max(advance, gap);
        float depth = -(dx * faceNormal.x + dz * faceNormal.z) * (probe - gap);
        float inset = Math.max(0f, STEP_STAND_ON - depth);
        float top = probeLandingBySweep(motion, feet, center.x + dx * probe - faceNormal.x * inset,
                center.z + dz * probe - faceNormal.z * inset, stepHeight);
        lastStepTopY = top;
        if (active && Float.isFinite(top) && clearToRise(top, dx, dz, Math.max(gap, advance), motion)) {
            stepProfile.observeRise(center, faceNormal, dx, dz, gap, feet, top);
            if (gap > advance) return null;
            return new StepUp(top, -gap * (dx * faceNormal.x + dz * faceNormal.z));
        }
        if (gap > near) return null;
        // 低墙可能完全落在关闭地形碰撞的小腿区间。只截掉进入立面的速度，保留沿墙滑动。
        blockLowWall(motion, dt);
        return null;
    }

    /**
     * 真实身体碰撞没有覆盖的低墙：只截掉朝立面的水平速度，不授权抬升、接地或起跳。
     * 腾空和已接地都可调用；真实躯干会撞到的对象仍交给 Bullet 处理，避免二次施冲。
     */
    private void blockLowWall(AssemblyMotion motion, float dt) {
        float speed = (float) Math.hypot(velocity.x, velocity.z);
        if (speed < EPSILON) return;
        float dx = velocity.x / speed, dz = velocity.z / speed;
        float advance = speed * dt;
        float distance = probeForward(motion, controllerBottomY, dx, dz, Math.max(STEP_PROBE_FORWARD, advance + STEP_CONTACT_MARGIN));
        // 前探余量只用于识别候选，不能把它计入实际停车距离。
        if (!Float.isFinite(distance) || distance > advance + STEP_CLEARANCE_PENETRATION) return;
        // 已排除可迈上的台阶。只给下一次预测保留阻挡法线，真实碰撞仍由原路径处理。
        walkWallX = faceNormal.x;
        walkWallZ = faceNormal.z;
        if (bodyBlocked(motion, 0f, dx * advance, dz * advance)) return;
        stopAtWall(motion, faceNormal);
    }

    private void stopAtWall(AssemblyMotion motion, Vector3f normal) {
        walkWallX = normal.x;
        walkWallZ = normal.z;
        float into = velocity.x * normal.x + velocity.z * normal.z;
        if (into >= 0f) return;
        float dvx = -into * normal.x, dvz = -into * normal.z;
        motion.accelerate(dvx, 0f, dvz);
        velocity.x += dvx;
        velocity.z += dvz;
    }

    /** 依次检查上抬和前移通道，避免迈步时把身体推入低顶或其他装配体。 */
    private boolean clearToRise(float topY, float dirX, float dirZ, float advance, AssemblyMotion motion) {
        Vector3f raised = new Vector3f(center.x, topY + controllerHalfHeight, center.z);
        sweep(center, raised);
        float remaining = supported ? topY - smoothGroundY : Math.max(0f, topY - controllerBottomY);
        if (blocked(motion, 0, 1, 0) || bodyBlocked(motion, remaining, dirX * advance, dirZ * advance)) return false;

        // 只延长查询，实际前进距离之外的命中不参与净空判定。侵入量由扫掠处理，法线只判朝向。
        float length = Math.max(advance, GroundProbe.MIN_SWEEP);
        sweep(raised, raised.add(dirX * length, 0f, dirZ * length), STEP_CLEARANCE_PENETRATION);
        float maxFraction = advance / length;
        for (var result : sweepResults) {
            if (result.getHitFraction() > maxFraction || !isObstacle(motion, result)) continue;
            Vector3f n = result.getHitNormalLocal(tmp3);
            if (n.x * dirX + n.z * dirZ < 0f) return false;
        }
        return true;
    }

    /**
     * 检查真正参与地形接触的躯干及外挂。迈步时检查上升和前进两段，平移时若实体会撞墙，
     * 则保留入射速度交给刚体碰撞解算，以免用圆柱提前截掉撞击。
     */
    private boolean bodyBlocked(AssemblyMotion motion, float rise, float dx, float dz) {
        for (var body : motion.members()) {
            if (!body.isContactResponse() || (body.getCollideWithGroups() & CollisionGroups.TERRAIN) == 0
                    || body.getUserObject() instanceof SubPart part && ArmsCore.usesControllerTerrain(part)) continue;
            var start = body.getTransform(null);
            if (body.getCollisionShape() instanceof CompoundCollisionShape compound) {
                for (var child : compound.listChildren()) {
                    var pose = MyMath.combine(child.copyTransform(null), start, new Transform());
                    if (shapeBlocked(motion, child.getShape(), pose, rise, dx, dz)) return true;
                }
            } else if (shapeBlocked(motion, body.getCollisionShape(), start, rise, dx, dz)) return true;
        }
        return false;
    }

    /** 子形状按真实朝向扫掠，不能用包围整个装配体的方盒代替，否则低顶附近会卡住。 */
    private boolean shapeBlocked(AssemblyMotion motion, CollisionShape shape, Transform start,
                                 float rise, float dx, float dz) {
        if (!(shape instanceof ConvexShape convex)) return false;
        var raised = start.clone();
        if (rise != 0f) {
            raised.getTranslation().y += rise;
            space.sweepTest(convex, start, raised, sweepResults, 0f);
            if (blocked(motion, 0, Math.signum(rise), 0)) return true;
        }
        if (dx == 0f && dz == 0f) return false;
        var end = raised.clone();
        end.getTranslation().addLocal(dx, 0f, dz);
        space.sweepTest(convex, raised, end, sweepResults, 0f);
        return blocked(motion, dx, 0, dz);
    }

    /** 出发时已经接触的地板和沿运动方向分离的表面不妨碍净空。 */
    private boolean blocked(AssemblyMotion motion, float x, float y, float z) {
        for (var result : sweepResults) {
            if (!isObstacle(motion, result)) continue;
            Vector3f n = result.getHitNormalLocal(tmp3);
            if (n.x * x + n.y * y + n.z * z < -EPSILON) return true;
        }
        return false;
    }

    private boolean isObstacle(AssemblyMotion motion, PhysicsSweepTestResult result) {
        var hit = result.getCollisionObject();
        if (hit == null || !hit.isContactResponse() || motion.contains(hit) || ignores(hit)) return false;
        return riding == null || !(hit.getUserObject() instanceof SubPart part) || part.part.assembly != riding;
    }

    /** 最近的近竖直面到圆柱边缘的距离，沿扫掠方向度量。 */
    private float probeForward(AssemblyMotion motion, float feet, float dirX, float dirZ, float distance) {
        Vector3f start = new Vector3f(
                center.x, feet + STEP_PROBE_LIFT + controllerHalfHeight, center.z);
        Vector3f end = new Vector3f(
                start.x + dirX * distance, start.y, start.z + dirZ * distance);

        sweep(start, end);
        // 结果顺序随地形分块变化，只认最近立面。
        PhysicsSweepTestResult nearest = null;
        float bestFraction = Float.POSITIVE_INFINITY;
        for (PhysicsSweepTestResult result : sweepResults) {
            if (motion.contains(result.getCollisionObject()) || !result.getCollisionObject().isContactResponse()) continue;
            if (result.getCollisionObject().getCollisionGroup() != CollisionGroups.TERRAIN) continue;
            if (result.getHitFraction() < bestFraction) {
                bestFraction = result.getHitFraction();
                nearest = result;
            }
        }
        if (nearest == null) return Float.NaN;
        // 命中比例 1 是「障碍恰好在探针终点」，交给下一步再判；命中比例 0 是<b>合法且常见</b>的
        // 信号（出发即接触），必须限幅而不能判失败
        if (bestFraction >= 1f) return Float.NaN;

        // 命中的必须是**立面**：竖直分量超过 {@link #STEP_FACE_MAX_UP} 的面是地面或坡。
        // 坡交给地面力律。上坡时前方地面持续高于脚底，按越障处理会每步写入位置。
        if (nearest.getHitNormalLocal(tmp3).y > STEP_FACE_MAX_UP) return Float.NaN;
        nearest.getHitNormalLocal(faceNormal);
        faceNormal.y = 0f;
        if (faceNormal.lengthSquared() < 1e-8f) return Float.NaN;
        faceNormal.divideLocal(faceNormal.length());
        return Math.max(bestFraction, 0f) * distance;
    }

    /** 候选踏板必须一次可达，禁止把高墙拆成多次抬升。 */
    private float probeLandingBySweep(AssemblyMotion motion, float feet, float probeX, float probeZ, float stepHeight) {
        float landingProbe = stepHeight + STEP_LANDING_MARGIN;
        Vector3f from = new Vector3f(probeX,
                feet + landingProbe + controllerHalfHeight, probeZ);
        Vector3f to = new Vector3f(probeX, from.y - landingProbe, probeZ);

        sweep(from, to);
        PhysicsSweepTestResult nearest = null;
        float bestFraction = Float.POSITIVE_INFINITY;
        for (PhysicsSweepTestResult result : sweepResults) {
            if (motion.contains(result.getCollisionObject()) || !result.getCollisionObject().isContactResponse()) continue;
            if (result.getCollisionObject().getCollisionGroup() != CollisionGroups.TERRAIN) continue;
            if (result.getHitFraction() < bestFraction) {
                bestFraction = result.getHitFraction();
                nearest = result;
            }
        }
        // 比例 1 是「落脚面恰在探针末端之外」——那已经不是落脚面，按无面处理
        if (nearest == null || bestFraction >= 1f) return Float.NaN;
        if (nearest.getHitNormalLocal(tmp3).y < GROUND_NORMAL_THRESHOLD) return Float.NaN;

        // 抬高量 = 起点高度 − 落差。**不能**写成 (1 − 比例) × 长度，那会把余量当成免费行程
        float rise = landingProbe - Math.max(bestFraction, 0f) * landingProbe;
        if (rise <= STEP_RISE_MIN || rise > stepHeight + STEP_RISE_TOLERANCE) return Float.NaN;
        return feet + rise;
    }

    /**
     * 物理线程结算起跳与本步腿部助推，平台只承受蹬地反冲。喷口交付后统一扣减蹬伸时间。
     * @param dt 本步时长，单位秒，正数
     * @param motion 整机运动样本与冲量施加入口
     * @param canPushOff 当前驱动与姿态是否允许蹬地
     * @return 仅实际交付蹬地冲量的首步为真
     */
    private boolean updateJump(float dt, AssemblyMotion motion, boolean canPushOff) {
        boolean launched = false;
        boolean released = jumpReleased;
        jumpReleased = false;
        if (!canPushOff || pushOff.jumpImpulse <= 0f) coyoteRemainingS = 0f;
        else if (supported) coyoteRemainingS = MechaJumpAttr.COYOTE_TIME;
        if (!isBoosting() && canPushOff && (supported || coyoteRemainingS > 0f) && jumpHeld) {
            float impulse = Math.min(pushOff.jumpImpulse, mass * (getJumpSpeedCap() + deckVelocity.y - velocity.y));
            if (impulse > 0f) {
                applyPushOff(motion, 0f, impulse, 0f);
                launched = true;
                groundProbeState.decision = "jump_release";
                // 后续物理步已无足底支撑，助推沿用起跳瞬间参与蹬地的腿。
                jumpBoostForce = pushOff.boostForce;
                jumpBoostRemainingS = jumpBoostForce > 0f || thrusters != null && thrusters.hasJumpBoost()
                        ? MechaJumpAttr.T_BOOST_MAX : 0f;
            }
        }
        if (!supported && coyoteRemainingS > 0f) {
            coyoteRemainingS = Math.max(0f, coyoteRemainingS - dt);
        }
        if (released || !jumpHeld || velocity.y <= 0f) cancelBoost();
        if (jumpBoostRemainingS > 0f) {
            float dv = jumpBoostForce * Math.min(dt, jumpBoostRemainingS) / mass;
            motion.accelerate(0f, dv, 0f);
            velocity.y += dv;
        }
        return launched;
    }

    /** 持续助推是否还有可用时间。 */
    public boolean isBoosting() {
        return jumpBoostRemainingS > 0f;
    }

    /** 离地后是否仍处在可起跳的土狼宽限内；实际起跳还须有按住输入且不在助推中。 */
    public boolean isCoyoteJumpAvailable() {
        return coyoteRemainingS > 0f;
    }

    /** 松键、耗尽或到达最高点时结束助推。 */
    public void cancelBoost() {
        jumpBoostRemainingS = 0f;
    }

    /** 相对支撑面的起跳速度上限（m/s）。 */
    protected float getJumpSpeedCap() {
        return MechaJumpAttr.V_EXTEND;
    }

    /** 地形与角色的基准组合摩擦。 */
    protected float getEffectiveFriction() {
        return MechaWalkingAttr.MU_NAKED * MechaWalkingAttr.TERRAIN_FRICTION;
    }

    /** 当前物理连通的身体质量（kg）。 */
    public float getControllerMass() { return mass; }

    /** 世界偏航角（弧度）。 */
    public float getCurrentYaw() {
        return bodyYaw;
    }

    /** 返回相对脚下支撑点的速度，甲板匀速运动不触发行走。 */
    public void getHorizontalVelocity(Vector3f storeResult) {
        getLinearVelocity(storeResult).subtractLocal(deckVelocity);
    }

    /** 行进节奏需要移动输入与实际位移。松键后切入收步，继续从实测速率预测制动。 */
    public boolean walkPredictionVelocity(Vector3f velocity) {
        if (!supported || deckSupport != null || !moveIntent.present() || jumpHeld || isBoosting()) return false;
        getHorizontalVelocity(velocity);
        return velocity.x * velocity.x + velocity.z * velocity.z > EPSILON * EPSILON;
    }

    /** 相对于支撑面的水平速率（m/s）。 */
    public float getHSpeed() {
        getHorizontalVelocity(tmp1);
        return (float) Math.sqrt(tmp1.x * tmp1.x + tmp1.z * tmp1.z);
    }

    /** 探针底面至支撑面的间隙（m），正值表示悬空。 */
    public float getGroundGap() {
        return groundGap;
    }

}
