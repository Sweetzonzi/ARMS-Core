package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.physics.body.CollisionGroups;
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
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaControlAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaJumpAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaWalkingAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.util.control.GroundDrive;
import io.github.sweetzonzi.arms_core.util.control.WheelDrive;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.jetbrains.annotations.Nullable;

import io.github.sweetzonzi.machine_max.common.mech.vehicle.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;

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
    private final MechaControlAttr controlAttr;
    private final GroundProbe groundProbe;
    private final float bodyHalfTotal;
    @Getter(AccessLevel.PACKAGE)
    private volatile float inputDirX;
    /** 本步移动方向的世界坐标 Z 分量（已归一化），与 {@link #inputDirX} 同一次变换的产物 */
    @Getter(AccessLevel.PACKAGE)
    private volatile float inputDirZ;
    /** 是否有移动意图 */
    @Getter(AccessLevel.PACKAGE)
    private volatile boolean inputHasMove;
    /** 跳跃键是否按住 */
    @Getter(AccessLevel.PACKAGE)
    private volatile boolean jumpHeld;
    /** 跳跃键本帧松开（单帧标记，物理线程消费后清零） */
    private volatile boolean jumpReleased;

    /** 整机世界偏航（弧度，0 朝南 +Z，正方向转向西 -X） */
    private volatile float bodyYaw;
    /** 玩家能动性缩放，作用于行走与轮履的主动出力（WASD 连续量）。1.0 = 正常，0.0 = 全锁。由 MoLang ctrl.set_input_scale 改写 */
    @Setter
    private volatile float inputScale = 1.0f;
    @Getter
    private volatile float moveSpeedModifier = 1.0f;
    private float dodgeImpulseX;
    private float dodgeImpulseZ;
    /** 是否存在待施加的闪避冲量；为 false 时上面两个分量视为 0 */
    private boolean dodgeImpulsePending;

    /** 闪避无敌剩余时长 (s)，物理线程递减 */
    private float dodgeInvulnerableTimer;
    @Getter
    private boolean invulnerable;
    private float jumpBoostRemainingS;
    private float coyoteRemainingS;
    @Getter
    private boolean steppedUpThisStep;

    /** 逻辑着地允许静态地表短暂漏检，实际承重只认本步命中。 */
    private boolean grounded;
    private PhysicsRigidBody deckSupport;
    private final GroundProbeState groundProbeState = new GroundProbeState();
    private volatile DriveInput driveInput;
    private WheelInput wheelInput;
    private LocomotionAssembly.DriveSupport primarySupport;
    private float driveSoleY;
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

    /** 一步内的行走能力快照。腿集合在装配刷新时会复用，发布时必须复制。 */
    public record DriveInput(List<LegDriveAttr> attrs, double[] weights) {
        public DriveInput {
            attrs = List.copyOf(attrs);
            weights = weights.clone();
        }
    }
    /**
     * 写入本步的驱动输入。由编排层在 {@link #prePhysicsTick} 之前调用（物理线程）。
     *
     * @param attrs   有效驱动源
     * @param weights 档位权重
     */
    public void setDriveInput(List<LegDriveAttr> attrs, double[] weights) {
        wheelInput = null;
        this.driveInput = new DriveInput(attrs, weights);
    }


    /** 清空本步的行走和轮履请求。 */
    public void clearDriveInput() {
        wheelInput = null;
        this.driveInput = null;
    }

    /**
     * 控制器失能时丢弃待发动作与持续输入，避免恢复后回放旧油门、闪避或跳跃。
     * 只清控制请求，不改刚体已有的位置、速度与碰撞状态。
     */
    void clearActiveControl() {
        flight.clearEvents();
        inputDirX = inputDirZ = 0f;
        inputHasMove = false;
        jumpHeld = false;
        jumpReleased = false;
        jumpBoostRemainingS = 0f;
        coyoteRemainingS = 0f;
        dodgeImpulseX = dodgeImpulseZ = 0f;
        dodgeImpulsePending = false;
        dodgeInvulnerableTimer = 0f;
        invulnerable = false;
        driveInput = null;
        wheelInput = null;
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
    private final Vector3f deckArm = new Vector3f();
    private final Vector3f velocity = new Vector3f();
    private final Vector3f center = new Vector3f();
    private final Vector3f comStart = new Vector3f();
    /** 入世可能发生在角色 PRE 之后，只有同一步采集过的质心才能用来积分。 */
    private boolean hasMotionBaseline;
    private final Vector3f comNow = new Vector3f();
    private final Quaternion facing = new Quaternion();
    @Getter
    private float offsetY;
    @Getter
    private float groundY = Float.NaN;
    /** 步行根关节相对支撑面的指令高度（m）。仅在获得支撑时用实测高度初始化。 */
    @Getter
    private float loadHeight;
    @Getter
    private boolean loadHeightValid;
    /** 逻辑脚底高度 (m)。接地时取实测支撑面，腾空时随整机质心位移。 */
    @Getter
    private float bottomY;
    private boolean bottomInitialized;
    /** 迈阶时足底迎向立面的边缘相对圆心的偏移，直到足底圆柱接管承重或实测失去覆盖。 */
    private @Nullable Vector3f stepRim;
    @Getter
    private boolean supported;
    /** 最近一次写入根约束的绝对下限 (m)，无支撑时为 NaN，仅供诊断读取。 */
    @Getter
    private float lastFloorY = Float.NaN;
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
    /**
     * 髋部竖直辅助力（N），向上为正。
     */
    @Getter
    private float lastHipForce;
    @Getter
    private float lastStepProbeTop = Float.NaN;
    @Getter
    private boolean lastStepProbeAccepted;
    /**
     * 本步行走附着预算使用的持续法向载荷（N）。
     */
    @Getter
    private double lastEffectiveLoad;

    /** 与根部件同一物理步的站高偏移、逻辑脚底高度（米）、整机质心速度（米/秒）和控制偏航（弧度）。 */
    public record SyncState(float offsetY, float bottomY, float vx, float vy, float vz, float yaw) {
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
        syncState = new SyncState(offsetY, bottomY, velocity.x, velocity.y, velocity.z, bodyYaw);
    }

    /** 主线程读取上次交接的量。跳过物理步时与根部件一起保持上一帧。 */
    public SyncState syncState() {
        return syncState;
    }

    /** 查询空间由宿主提供，离世界探针本身没有所属物理空间。 */
    public MechaCharacter(MechaControlAttr attr, PhysicsSpace physicsSpace) {
        this(attr.newBodyShape(), physicsSpace, attr);
    }

    /** 供指定碰撞边距的调用方使用，圆柱尺寸应与 {@link MechaBodyPreset} 一致。 */
    public MechaCharacter(CollisionShape shape, PhysicsSpace physicsSpace) {
        this(shape, physicsSpace, MechaControlAttr.DEFAULT);
    }

    /** 形状和质量由宿主配置，探针永远不参与世界积分。 */
    private MechaCharacter(CollisionShape shape, PhysicsSpace physicsSpace, MechaControlAttr attr) {
        super(shape, attr.mass());
        this.space = physicsSpace;
        this.controlAttr = attr;
        this.groundProbe = new GroundProbe(attr);
        this.bodyHalfTotal = attr.height() / 2f;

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
        inputDirX = move.x();
        inputDirZ = move.z();
        inputHasMove = move.present();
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

    /** 控制状态只影响主动出力，不抹除身体已有动量。 */
    public void setMoveSpeedModifier(float modifier) {
        this.moveSpeedModifier = Math.max(0f, modifier);
    }

    /** 沿世界水平轴累积闪避请求，物理子步内统一结算。 */
    public void requestDodgeImpulse(float dirX, float dirZ, float impulse,
                                    float invulnerableS) {
        float len = (float) Math.sqrt(dirX * dirX + dirZ * dirZ);
        if (len < 0.001f || impulse <= 0f) return;
        float scale = impulse / len;
        this.dodgeImpulseX += dirX * scale;
        this.dodgeImpulseZ += dirZ * scale;
        this.dodgeImpulsePending = true;
        this.dodgeInvulnerableTimer = invulnerableS;
    }

    /** 在物理线程消费本步累积请求，模式切换不能触发第二次闪避。 */
    private boolean consumeDodgeImpulse() {
        if (!dodgeImpulsePending) return false;
        dodgeImpulsePending = false;
        return true;
    }

    /** 出生和传送重置支撑历史，不能把跨越的距离当作物理速度。 */
    public void warp(Vector3f location) {
        resetFlight();
        primarySupport = null;
        landingSpeed = 0f;
        hasMotionBaseline = false;
        center.set(location);
        bottomY = location.y - bodyHalfTotal;
        bottomInitialized = true;
        groundY = groundGap = lastFloorY = Float.NaN;
        velocity.y = 0f;
        releaseSupport();
        jumpBoostRemainingS = 0f;
        publish();
    }

    /**
     * 入世前写入由装配支撑几何求得的初始站高偏移（m）。
     * <p>偏移只参与身体的初始布放和站高请求，探针位置由逻辑脚底决定。</p>
     *
     * @param offset 根相对控制器中心的初始竖直偏移，必须为有限数
     */
    public void initializeSupportOffset(float offset) {
        if (!Float.isFinite(offset)) throw new IllegalArgumentException("offset");
        offsetY = offset;
        captureSyncState();
    }

    /** 从求解后的身体采样位置与动量，腾空时用质心位移推进脚底。 */
    void sampleBody(AssemblyMotion motion, PhysicsRigidBody root) {
        motion.position(comNow);
        root.getPhysicsLocation(center);
        if (!bottomInitialized) {
            bottomY = center.y - bodyHalfTotal;
            bottomInitialized = true;
        } else if (supported) {
            bottomY = groundY;
        } else if (hasMotionBaseline) {
            bottomY += comNow.y - comStart.y;
        }
        hasMotionBaseline = false;
        center.y = bottomY + bodyHalfTotal;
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

    /**
     * 消费本步动画、移动请求和地面样本。所有刚体读写必须位于物理线程。
     * @param rawOffset 目标根相对探针中心的竖直偏移（m）
     * @param canSupport 身体是否有可用支撑几何，与腿能否主动出力分开
     * @param canDrive 是否有仍能主动提供行驶辅助的部件
     * @param riding 正在乘坐的装配，不能作为脚下平台
     */
    /**
     * 控制器物理步。{@code state == ControllerState.DISABLED} 时仍采样支撑以维持探针位置与同步，
     * 但停止全部主动出力与动作事件，并把根约束放开为六个自由轴。
     */
    void prePhysicsTick(float dt, AssemblyMotion motion, PhysicsRigidBody root, MechaRootConstraint joint,
                        Transform pose, float rawOffset, boolean canSupport, boolean driving, boolean canDrive,
                        @Nullable IPartAssembly riding, LocomotionMode mode, List<LocomotionAssembly.DriveSupport> supports,
                        ControllerState state) {
        boolean active = state == ControllerState.ACTIVE;
        this.riding = riding;
        mass = motion.mass();
        if (!(mass > 0f)) throw new IllegalStateException("控制根必须连接到动态身体");
        // 各部件可按 PartType 的重力倍率或状态折减而有不同重力，整机取连通质量加权平均。
        gravity = Math.abs(motion.gravity(tmp1).y);
        writeFacing();
        motion.velocity(velocity);
        motion.position(comStart);
        hasMotionBaseline = true;
        root.getPhysicsLocation(center);
        if (!bottomInitialized) {
            bottomY = center.y - bodyHalfTotal;
            bottomInitialized = true;
        }
        boolean wasGrounded = grounded;
        offsetY = rawOffset;
        float actualRootY = center.y;
        float targetHeight = bodyHalfTotal + rawOffset;
        // 无支撑几何的旧装配保留中央圆柱。具备实体支撑时不以动画目标移动探针。
        center.y = driving && supports.isEmpty() ? actualRootY - offsetY : bottomY + bodyHalfTotal;
        driveSoleY = center.y - bodyHalfTotal;
        updateGround(dt, motion, canSupport, driving, supported, supports);
        landingSpeed = !wasGrounded && supported
                ? Math.max(0f, deckVelocity.dot(groundNormal) - velocity.dot(groundNormal)) : 0f;
        boolean beforeJump = grounded;
        boolean launched = active && updateJump(dt, motion);
        if (riding != null) resetFlight();
        else if (active) flight.advance(dt, beforeJump, landingSpeed, launched);
        if (active) updateDodge(motion);
        lastHipForce = 0f;
        lastAppliedForce.zero();
        lastEffectiveLoad = 0;
        steppedUpThisStep = false;
        lastStepProbeTop = Float.NaN;
        lastStepProbeAccepted = false;
        if (driving) {
            if (active && canDrive && !isBoosting()) updateWheels(dt, motion, root);
            if (active && supported && canDrive) {
                // 前探只为本步髋弹簧选目标，保留脚下实测表面，供切回 WALK 时复核。
                lastStepProbeAccepted = tryStepUp(dt, motion, true);
                float hipTargetY = lastStepProbeAccepted ? lastStepProbeTop : groundY;
                lastHipForce = hipForce(mass, hipTargetY + targetHeight - actualRootY,
                        deckVelocity.y - root.getLinearVelocity(tmp1).y, gravity);
                root.applyCentralForce(tmp1.set(0f, lastHipForce, 0f));
            }
        } else {
            if (active) {
                updateWalk(dt, motion);
                if (supported && deckSupport == null) steppedUpThisStep = tryStepUp(dt, motion, false);
                else if (!supported) blockLowWall(motion, dt);
            }
        }
        float minimum = Float.NaN;
        if (active && supported && !driving) {
            float target = bodyHalfTotal + offsetY;
            float measured = root.getPhysicsLocation(tmp1).y - groundY;
            loadHeight = loadHeightValid
                    ? SupportHeight.advance(loadHeight, target, measured, gravity, dt)
                    : measured;
            loadHeightValid = true;
            minimum = groundY + loadHeight;
        } else {
            loadHeightValid = false;
        }
        center.y = bottomY + bodyHalfTotal;
        lastFloorY = minimum;
        lastDriving = driving;
        if (active) joint.followControllerStep(pose, minimum, deckVelocity.y, mode, getHSpeed());
        else joint.suspend();
        updateInvulnerability(dt);
        // 只更新物理线程读口，跨线程样本等求解完成后再发布。
        setPhysicsLocation(center);
        setLinearVelocity(motion.velocity(velocity));
    }

    /**
     * 髋部辅助力（N）。向上最多托举一个体重，回弹阻尼最多下压四分之一个体重。
     * 名义站高不承担静载，避免从轮胎抽走附着。速度只读物理量，整格台阶不会形成阻尼尖峰。
     */
    static float hipForce(float mass, float error, float relativeVy, float gravity) {
        float a = 16f * Math.clamp(error, -1.25f, 1.25f) + 4f * relativeVy;
        return mass * Math.clamp(a, -0.25f * gravity, gravity);
    }

    /** 释放支撑时同时清除平台参考和姿态残差，空中不得沿用历史支撑。 */
    private void releaseSupport() {
        stepRim = null;
        grounded = supported = false;
        missedSteps = 0;
        deckSupport = null;
        deckVelocity.zero();
        loadHeightValid = false;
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
    private void updateGround(float dt, AssemblyMotion motion,
                              boolean canSupport, boolean driving, boolean continuous,
                              List<LocomotionAssembly.DriveSupport> supports) {
        boolean previousGrounded = grounded;
        boolean previousDeckSupport = deckSupport != null;
        boolean mayHold = previousGrounded && !previousDeckSupport;
        groundProbeState.reset(driving ? "drive_body_sweep" : "walk_sole_probe",
                continuous, previousGrounded, mayHold);
        deckSupport = null;
        deckVelocity.zero();
        supported = false;
        float best = Float.POSITIVE_INFINITY;
        for (var support : supports) support.sampled = support.hadContact = false;
        if (!driving || !canSupport || supports.isEmpty()) primarySupport = null;
        if (!canSupport) {
            groundProbeState.path = "no_support_geometry";
            groundProbeState.decision = "no_support_geometry";
            releaseSupport();
            return;
        }
        if (!driving) {
            // 只复用 WALK 确认过的表面。刚从 DRIVE 切回时，宽范围下扫可能已命中更高的台面。
            boolean nearKnownSurface = bottomY < groundY && groundY - bottomY <= RECOVERY_PENETRATION;
            float querySole = !lastDriving && Float.isFinite(groundY) && (continuous || nearKnownSurface)
                    ? groundY : bottomY;
            float drop = Math.max(GROUND_WINDOW_BELOW, (gravity * dt - velocity.y) * dt + STEP_RISE_MIN);
            List<GroundProbe.Hit> hits = groundProbe.query(space, this, motion, center, querySole, drop, riding);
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
                if (gap > Math.max(reach, (approach / normal.y + gravity * dt) * dt)) {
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
            if (stepRim != null) {
                if (deckSupport == null && best > STEP_RISE_TOLERANCE
                        && groundProbe.coversTread(space, center, stepRim, groundY)) {
                    groundProbeState.path = "walk_sole_plus_tread_ray";
                    groundProbeState.accepted++;
                    best = 0f;
                    groundNormal.set(0f, 1f, 0f);
                    groundProbeState.gap = 0f;
                    groundProbeState.normalY = 1f;
                } else {
                    stepRim = null;
                }
            }
            finishGroundSample(mayHold, querySole - best, best);
            return;
        }
        stepRim = null;
        if (!supports.isEmpty()) {
            sampleDriveGround(dt, motion, supports, previousGrounded, mayHold);
            return;
        }
        float above = Math.max(1.25f, controlAttr.stepHeight(true));
        float below = Math.max(GROUND_WINDOW_BELOW, (gravity * dt - velocity.y) * dt + STEP_RISE_MIN);
        float feet = center.y - bodyHalfTotal;
        groundProbeState.startY = feet + above;
        groundProbeState.endY = feet - below;
        sweep(center.add(0f, above, 0f), center.add(0f, -below, 0f));
        groundProbeState.rawResults = sweepResults.size();
        for (var result : sweepResults) {
            var hit = result.getCollisionObject();
            if (hit == null || hit == this || motion.contains(hit)) {
                groundProbeState.rejectedOwner++;
                continue;
            }
            if (!hit.isContactResponse()) {
                groundProbeState.rejectedContact++;
                continue;
            }
            PhysicsRigidBody deck = null;
            if (hit.getCollisionGroup() != CollisionGroups.TERRAIN) {
                if (!(hit instanceof PhysicsRigidBody rigid) || hit.getCollisionGroup() != CollisionGroups.PHYSICS_BODY
                        || ignores(rigid) || rigid.ignores(this)
                        || (hit.getCollideWithGroups() & CollisionGroups.PAWN) == 0
                        || riding != null && hit.getUserObject() instanceof SubPart part && part.part.assembly == riding) {
                    groundProbeState.rejectedGroup++;
                    continue;
                }
                deck = rigid;
            }
            Vector3f normal = result.getHitNormalLocal(tmp3);
            if (normal.y < GROUND_NORMAL_THRESHOLD) {
                groundProbeState.rejectedNormal++;
                continue;
            }
            float gap = result.getHitFraction() * (above + below) - above;
            candidateDeckVelocity.zero();
            if (deck != null && deck.isDynamic()) {
                Vector3f arm = deck.getPhysicsLocation(tmp4).negateLocal().addLocal(center.x, feet - gap, center.z);
                deck.getAngularVelocity(candidateDeckVelocity).crossLocal(arm.x, arm.y, arm.z)
                        .addLocal(deck.getLinearVelocity(tmp4));
            }
            float approach = candidateDeckVelocity.dot(normal) - velocity.dot(normal);
            if (approach < -GROUNDED_VERTICAL_SNAP
                    && (!continuous || gap >= 0f)) {
                groundProbeState.rejectedApproach++;
                continue;
            }
            float reach = continuous || driving ? GROUND_WINDOW_BELOW : STEP_RISE_MIN;
            if (gap > Math.max(reach, (approach / normal.y + gravity * dt) * dt)) {
                groundProbeState.rejectedRange++;
                continue;
            }
            groundProbeState.accepted++;
            if (gap >= best) continue;
            best = gap;
            groundNormal.set(normal);
            deckSupport = deck;
            deckVelocity.set(candidateDeckVelocity);
            groundProbeState.gap = gap;
            groundProbeState.normalY = normal.y;
            groundProbeState.approach = approach;
        }
        finishGroundSample(mayHold, feet - best, best);
    }

    /** 每个支撑形状独立向下查询。真实接触优先，同类候选在一厘米内沿用原支撑件。 */
    private void sampleDriveGround(float dt, AssemblyMotion motion, List<LocomotionAssembly.DriveSupport> supports,
                                   boolean previousGrounded, boolean mayHold) {
        var trace = groundProbeState;
        trace.path = "drive_support_sweep";
        float reach = previousGrounded && lastDriving ? GROUND_WINDOW_BELOW : 0.03f;
        float drop = Math.max(reach, (gravity * dt - velocity.y) * dt + STEP_RISE_MIN);
        float best = Float.POSITIVE_INFINITY;
        float bestScore = Float.POSITIVE_INFINITY;
        LocomotionAssembly.DriveSupport chosen = null;
        for (var support : supports) {
            if (!motion.contains(support.part.body) || !support.part.getHitBox(support.convex.nativeId()).isActive()) continue;
            support.sample();
            support.sampled = true;
            var contact = support.contact == null ? null : GroundProbe.confirmed(support.contact, this, motion, riding);
            // 主动起跳后，忽略上一求解步的接触。
            if (contact != null && (isBoosting() || !previousGrounded
                    && velocity.dot(contact.normal()) - contact.deckVelocity().dot(contact.normal()) > GROUNDED_VERTICAL_SNAP)) {
                contact = null;
            }
            float startY = Float.NaN;
            float endY = Float.NaN;
            List<GroundProbe.Hit> hits;
            support.hadContact = contact != null;
            if (contact != null) {
                hits = List.of(contact);
                trace.rawResults++;
            } else {
                hits = groundProbe.queryShape(space, this, motion, support.convex, support.center, support.rotation,
                        support.soleY, 0.06f, RECOVERY_PENETRATION, drop, riding);
                var d = groundProbe.lastDiagnostics();
                trace.rawResults += d.rawResults();
                trace.rejectedOwner += d.rejectedOwner();
                trace.rejectedContact += d.rejectedContact();
                trace.rejectedGroup += d.rejectedGroup();
                trace.rejectedNormal += d.rejectedNormal();
                trace.rejectedRange += d.rejectedRange();
                startY = support.soleY + 0.06f;
                endY = startY - (d.startY() - d.endY());
                if (chosen == null) {
                    trace.startY = startY;
                    trace.endY = endY;
                }
            }
            for (var hit : hits) {
                float approach = hit.deckVelocity().dot(hit.normal()) - velocity.dot(hit.normal());
                if (isBoosting() || !previousGrounded && approach < -GROUNDED_VERTICAL_SNAP) {
                    trace.rejectedApproach++;
                    continue;
                }
                if (hit.gap() > Math.max(reach, (approach / hit.normal().y + gravity * dt) * dt)) {
                    trace.rejectedRange++;
                    continue;
                }
                trace.accepted++;
                float score = hit.gap() - (primarySupport == support ? GroundProbe.EPSILON : 0f);
                if (chosen != null && (chosen.hadContact != support.hadContact
                        ? chosen.hadContact : score >= bestScore)) continue;
                bestScore = score;
                best = hit.gap();
                chosen = support;
                driveSoleY = support.soleY;
                groundNormal.set(hit.normal());
                deckSupport = hit.deck();
                deckVelocity.set(hit.deckVelocity());
                trace.startY = startY;
                trace.endY = endY;
                trace.path = contact == null ? "drive_support_sweep" : "drive_support_contact";
                trace.gap = best;
                trace.approach = approach;
                trace.normalY = groundNormal.y;
                groundY = hit.surfaceY();
            }
        }
        primarySupport = chosen;
        finishGroundSample(mayHold, groundY, best);
        if (chosen != null && deckSupport != null && deckSupport.isDynamic()) {
            deckArm.set(chosen.center.x, groundY, chosen.center.z).subtractLocal(deckSupport.getPhysicsLocation(tmp4));
        }
    }

    /** 按本步筛选出的最近有效支撑写入支撑状态，不把有效区间外的命中带入承重。 */
    private void finishGroundSample(boolean mayHold, float surfaceY, float best) {
        if (Float.isFinite(best)) {
            groundY = surfaceY;
            groundGap = best;
            grounded = supported = true;
            missedSteps = 0;
            groundProbeState.decision = groundProbeState.path.equals("walk_sole_plus_tread_ray")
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

    /** 对动态甲板施加接触式动作的反冲。闪避与空中助推没有脚下反力。 */
    private void react(float x, float y, float z) {
        if (deckSupport == null || !deckSupport.isDynamic()) return;
        deckSupport.activate();
        deckSupport.applyImpulse(tmp4.set(-x, -y, -z), deckArm);
    }

    /** 沿闪避轴保留同向速度，反向和侧向分量只在动作触发步重设一次。 */
    private void updateDodge(AssemblyMotion motion) {
        if (!consumeDodgeImpulse()) return;
        float magnitude = (float) Math.hypot(dodgeImpulseX, dodgeImpulseZ);
        float ix = dodgeImpulseX, iz = dodgeImpulseZ;
        dodgeImpulseX = dodgeImpulseZ = 0f;
        if (magnitude <= EPSILON) return;
        float along = Math.max(0f, (velocity.x * ix + velocity.z * iz) / magnitude);
        float scale = along / magnitude + 1f / mass;
        motion.accelerate(ix * scale - velocity.x, 0f, iz * scale - velocity.z);
        motion.velocity(velocity);
    }

    /** 将甲板的实际摩擦换入地形基准组合，供步行与轮履共用。 */
    private float supportFriction() {
        return deckSupport == null ? getEffectiveFriction()
                : Math.min(10f, getEffectiveFriction() * deckSupport.getFriction() / MechaWalkingAttr.TERRAIN_FRICTION);
    }

    /**
     * 轮履只沿实际前轴驱动，侧滑由轮胎接触求解。各段同速增量不引入转动，
     * 故另将偏心出力产生的偏航冲量交给控制根，俯仰与横滚留给姿态约束。
     */
    private void updateWheels(float dt, AssemblyMotion motion, PhysicsRigidBody root) {
        var input = wheelInput;
        if (input == null) return;
        var front = input.forward;
        var legs = input.assembly.groundedWheels(comStart, front);
        if (legs.isEmpty()) return;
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
        lastEffectiveLoad = mass * gravity * (supported ? groundNormal.y : 1f);
        // 轮履档位决定力速曲线。原地差速也需要主动转矩，不能乘上待机的零步速倍率。
        float scale = input.enabled ? Math.clamp(inputScale, 0f, 1f) : 0f;
        var plan = WheelDrive.evaluate(legs, input.weights, input.throttle, turn, speed, rate,
                scale, mass, dt, supportFriction(), lastEffectiveLoad);
        lastAppliedForce.set(front).multLocal((float) plan.force());
        double assistedRate = WheelDrive.targetRate(error, limit);
        double lateralForce = WheelDrive.lateralAssistForce(mass, horizontalSpeed, assistedRate,
                steering.lateralAssist() * (input.enabled ? Math.clamp(inputScale, 0f, 1f) : 0f));
        if (lateralForce != 0 && horizontalSpeed > EPSILON) {
            float sideX = (float) (-relativeZ / horizontalSpeed);
            float sideZ = (float) (relativeX / horizontalSpeed);
            float forceX = sideX * (float) lateralForce;
            float forceZ = sideZ * (float) lateralForce;
            lastAppliedForce.addLocal(forceX, 0f, forceZ);
            react(forceX * dt, 0f, forceZ * dt);
            motion.accelerate(forceX * dt / mass, 0f, forceZ * dt / mass);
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
        react((float) plan.force() * front.x * dt, 0f, (float) plan.force() * front.z * dt);
        motion.accelerate((float) plan.force() * front.x * dt / mass, 0f,
                (float) plan.force() * front.z * dt / mass);
        motion.velocity(velocity);
    }

    /** 行走按甲板相对速度制动。中央竖直约束承担重力，坡向重力只在附着不足时产生下滑。 */
    private void updateWalk(float dt, AssemblyMotion motion) {
        var drive = driveInput;
        if (drive == null || drive.attrs().isEmpty()) return;
        float x = velocity.x - deckVelocity.x, z = velocity.z - deckVelocity.z;
        float speed = (float) Math.hypot(x, z);
        float dx = inputDirX, dz = inputDirZ;
        if (!supported) {
            if (!inputHasMove || grounded) return;
            float capability = 0f;
            for (var leg : drive.attrs()) capability += leg.maxForce();
            float control = capability * MechaWalkingAttr.AIR_CONTROL * controlForceScale();
            // 空中只能改变速度方向或加速到巡航上限，外部冲量带来的超速仍保留。
            float nextX = x + dx * control * dt / mass, nextZ = z + dz * control * dt / mass;
            float limit = Math.max(speed, MechaWalkingAttr.V_REF);
            float scale = limit / Math.max(limit, (float) Math.hypot(nextX, nextZ));
            lastAppliedForce.set((nextX * scale - x) * mass / dt, 0f, (nextZ * scale - z) * mass / dt);
        } else {
            float friction = supportFriction();
            lastEffectiveLoad = mass * gravity * groundNormal.y;
            double along = inputHasMove ? x * dx + z * dz : speed;
            var plan = GroundDrive.evaluate(drive.attrs(), drive.weights(), inputHasMove, along,
                    -x * dz + z * dx, dt, mass, friction, lastEffectiveLoad, gravity);
            if (inputHasMove) {
                float force = (float) plan.forceAlong() * controlForceScale();
                float side = (float) plan.forceSide();
                lastAppliedForce.set(force * dx - side * dz, 0f, force * dz + side * dx);
            } else if (speed > EPSILON) {
                float brake = (float) plan.brakeMagnitude() / speed;
                lastAppliedForce.set(-x * brake, 0f, -z * brake);
            }
            float downhill = (float) Math.hypot(groundNormal.x, groundNormal.z);
            if (downhill > EPSILON) {
                float slide = Math.max(0f, downhill - friction * groundNormal.y) * mass * gravity * groundNormal.y;
                lastAppliedForce.addLocal(groundNormal.x * slide / downhill, 0, groundNormal.z * slide / downhill);
            }
            react(lastAppliedForce.x * dt, 0, lastAppliedForce.z * dt);
        }
        motion.accelerate(lastAppliedForce.x * dt / mass, 0f, lastAppliedForce.z * dt / mass);
        motion.velocity(velocity);
    }

    /** 输入倍率只限制主动加速，外部击退仍按有限制动力消散。 */
    private float controlForceScale() {
        return inputScale * moveSpeedModifier;
    }

    /**
     * 静态立面按真实运动方向预判。前探深度只用于找踏板，不能追加水平里程。
     * 轮足只读台面高度，连通部件整体抬升仅适用于主动步行。
     */
    private boolean tryStepUp(float dt, AssemblyMotion motion, boolean driving) {
        if (deckSupport != null) return false;
        float speed = (float) Math.hypot(velocity.x, velocity.z);
        if (speed < EPSILON) return false;
        float dx = velocity.x / speed, dz = velocity.z / speed;
        float advance = speed * dt;
        float feet = driving ? driveSoleY : bottomY;
        float gap = probeForward(motion, feet, dx, dz, Math.max(STEP_PROBE_FORWARD, advance + STEP_CONTACT_MARGIN));
        if (!Float.isFinite(gap) || gap > advance + STEP_CONTACT_MARGIN) return false;
        boolean active = inputHasMove && inputDirX * dx + inputDirZ * dz > 0f
                && driveInput != null && !driveInput.attrs().isEmpty();
        // 台面探针要沿立面法线越过圆角。斜向走时沿速度前探同样的距离可能仍停在棱边。
        float probe = Math.max(advance, driving ? gap + STEP_STAND_ON : gap);
        float depth = -(dx * faceNormal.x + dz * faceNormal.z) * (probe - gap);
        float inset = driving ? 0f : Math.max(0f, STEP_STAND_ON - depth);
        float stepHeight = controlAttr.stepHeight(driving);
        float top = probeLandingBySweep(motion, feet, center.x + dx * probe - faceNormal.x * inset,
                center.z + dz * probe - faceNormal.z * inset, stepHeight);
        lastStepProbeTop = top;
        if (Float.isFinite(top) && (driving || active)) {
            if (driving) return true;
            if (gap > advance) return false;
            float rise = top - feet;
            if (clearToRise(rise, dx, dz, advance, motion)) {
                motion.lift(rise);
                bottomY = top;
                stepRim = faceNormal.mult(-controlAttr.radius());
                groundY = top;
                return true;
            }
        }
        // 低墙可能完全落在关闭地形碰撞的小腿区间。只截掉进入立面的速度，保留沿墙滑动。
        if (!driving) blockLowWall(motion, dt);
        return false;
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
        float distance = probeForward(motion, bottomY, dx, dz, Math.max(STEP_PROBE_FORWARD, advance + STEP_CONTACT_MARGIN));
        if (!Float.isFinite(distance) || distance > advance + STEP_CONTACT_MARGIN) return;
        if (bodyBlocked(motion, 0f, dx * advance, dz * advance)) return;
        float into = velocity.x * faceNormal.x + velocity.z * faceNormal.z;
        if (into >= 0f) return;
        float dvx = -into * faceNormal.x, dvz = -into * faceNormal.z;
        motion.accelerate(dvx, 0f, dvz);
        velocity.x += dvx;
        velocity.z += dvz;
    }

    /** 依次检查上抬和前移通道，避免迈步时把身体推入低顶或其他装配体。 */
    private boolean clearToRise(float rise, float dirX, float dirZ, float advance, AssemblyMotion motion) {
        Vector3f raised = center.add(0, rise, 0);
        sweep(center, raised);
        if (blocked(motion, 0, 1, 0) || bodyBlocked(motion, rise, dirX * advance, dirZ * advance)) return false;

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
                    || body.getUserObject() instanceof SubPart part && ArmsCore.driveTerrainOnly(part)) continue;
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
        if (rise > 0f) {
            raised.getTranslation().y += rise;
            space.sweepTest(convex, start, raised, sweepResults, 0f);
            if (blocked(motion, 0, 1, 0)) return true;
        }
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
                center.x, feet + STEP_PROBE_LIFT + bodyHalfTotal, center.z);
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
        // 坡交给地面力律（越障是位置写入，底面之前那一点在坡上本来就比脚底高，判据会每步成立）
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
                feet + landingProbe + bodyHalfTotal, probeZ);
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

    /** 起跳冲量按整机质量分配，平台只承受蹬地反冲。持续助推由角色自身提供。 */
    private boolean updateJump(float dt, AssemblyMotion motion) {
        boolean launched = false;
        boolean released = jumpReleased;
        jumpReleased = false;
        if (supported) {
            coyoteRemainingS = MechaJumpAttr.COYOTE_TIME;
        }
        if (jumpBoostRemainingS <= 0f && (supported || coyoteRemainingS > 0f) && jumpHeld) {
            float dv = Math.min(computeJumpImpulse() / mass, getJumpSpeedCap() + deckVelocity.y - velocity.y);
            if (dv > 0f) {
                motion.accelerate(0f, dv, 0f);
                react(0f, dv * mass, 0f);
                velocity.y += dv;
                launched = true;
                groundProbeState.decision = "jump_release";
                releaseSupport();
                jumpBoostRemainingS = MechaJumpAttr.T_BOOST_MAX;
            }
        }
        if (!supported && coyoteRemainingS > 0f) {
            coyoteRemainingS = Math.max(0f, coyoteRemainingS - dt);
        }
        if (released || !jumpHeld || velocity.y <= 0f) cancelBoost();
        if (jumpBoostRemainingS > 0f) {
            float dv = getBoostForce() * Math.min(dt, jumpBoostRemainingS) / mass;
            motion.accelerate(0f, dv, 0f);
            velocity.y += dv;
            jumpBoostRemainingS -= dt;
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

    /** 蹬地冲量（N·s）。 */
    protected float computeJumpImpulse() {
        return MechaJumpAttr.I_BASE;
    }

    /** 持续助推力（N）。 */
    protected float getBoostForce() {
        return MechaJumpAttr.F_BOOST;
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
