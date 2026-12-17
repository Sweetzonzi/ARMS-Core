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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.jetbrains.annotations.Nullable;

import io.github.sweetzonzi.machine_max.common.mech.vehicle.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;

import java.util.ArrayList;
import java.util.List;

/**
 * 物理线程上的中央探针。圆柱只提供扫掠形状和宿主位姿读口，不注册进物理空间。
 * 位姿来自腹部根，速度取连通身体的质心速度。所有外力和运动冲量都由真实部件承担。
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

    /** 越障前向探针起点相对脚底的高度 (m)，见 {@link #probeForward}。 */
    private static final float STEP_PROBE_LIFT = 0.01f;

    /** 下扫探针相对步高的余量 (m)，见 {@link #stepLandingProbe}。 */
    private static final float STEP_LANDING_MARGIN = 0.4f;

    private static final Quaternion IDENTITY_ROTATION = new Quaternion();
    private final PhysicsSpace space;
    private final MechaControlAttr controlAttr;
    private final float bodyHalfTotal;
    private final float stepLandingProbe;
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
    /** 玩家能动性缩放，只作用于行走净力（WASD 连续量）。1.0 = 正常，0.0 = 全锁。由 MoLang ctrl.set_input_scale 改写 */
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
    private volatile DriveInput driveInput;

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
        this.driveInput = new DriveInput(attrs, weights);
    }


    /** 非步行模式不参与步行驱动和制动。 */
    public void clearDriveInput() {
        this.driveInput = null;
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
    private final Quaternion facing = new Quaternion();
    private final SupportHeight height = new SupportHeight();
    private float offsetY;
    private float groundY;
    /** 跨上台阶后的圆角过渡，只有扫掠仍命中同高度附近的迎面斜缘才延续。 */
    private boolean enteringStep;
    private boolean supported;
    private float legSpeed;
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
    /**
     * 本步行走附着预算使用的持续法向载荷（N）。
     */
    @Getter
    private double lastEffectiveLoad;

    /** 与根部件同一物理步的站高偏移（米）、整机质心速度（米/秒）和控制偏航（弧度）。 */
    public record SyncState(float offsetY, float vx, float vy, float vz, float yaw) {
        /** 根部件的平移由 MM 发布。只换算竖直方向，不能改写共享的根位姿。 */
        public Vector3f centerAt(Vector3f root) {
            return new Vector3f(root.x, root.y - offsetY, root.z);
        }

        /** 躯干随动画摆动，宿主速度应反映整机动量。 */
        public Vector3f velocity() {
            return new Vector3f(vx, vy, vz);
        }
    }

    private SyncState syncState;

    /** 只在构造期或 Spark 暂停物理步、向主线程交接刚体状态时读取这些量。 */
    public final void captureSyncState() {
        syncState = new SyncState(offsetY, velocity.x, velocity.y, velocity.z, bodyYaw);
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
        this.bodyHalfTotal = attr.height() / 2f;
        this.stepLandingProbe = attr.stepHeight() + STEP_LANDING_MARGIN;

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
        landingSpeed = 0f;
        center.set(location);
        velocity.y = 0f;
        releaseSupport();
        jumpBoostRemainingS = 0f;
        publish();
    }

    /**
     * 入世前写入由装配支撑几何求得的初始站高偏移（m）。
     * <p>偏移表示根刚体相对控制器中心的高度，同步时中心由根位置减去它得到。仅用于尚未入世、
     * 未发布过探针状态的探针；运行时由每步的支撑高度更新接管。</p>
     *
     * @param offset 根相对控制器中心的初始竖直偏移，必须为有限数
     */
    public void initializeSupportOffset(float offset) {
        if (!Float.isFinite(offset)) throw new IllegalArgumentException("offset");
        offsetY = offset;
        captureSyncState();
    }

    /** 从求解后的根重建圆柱，保留本步使用的动画站高。 */
    void sampleBody(AssemblyMotion motion, PhysicsRigidBody root) {
        root.getPhysicsLocation(center);
        center.y -= offsetY;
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
    void prePhysicsTick(float dt, AssemblyMotion motion, PhysicsRigidBody root, MechaRootConstraint joint,
                        Transform pose, float rawOffset, boolean canSupport, boolean driving, boolean canDrive,
                        @Nullable IPartAssembly riding, LocomotionMode mode) {
        this.riding = riding;
        mass = motion.mass();
        if (!(mass > 0f)) throw new IllegalStateException("控制根必须连接到动态身体");
        gravity = Math.abs(space.getGravity(tmp1).y);
        writeFacing();
        motion.velocity(velocity);
        root.getPhysicsLocation(center);
        boolean wasGrounded = grounded;
        float previousOffset = offsetY;
        offsetY = height.update(rawOffset, supported && !driving, dt);
        // 伸腿会让根自然上升，只用超出腿长变化的分离速度判断离地。
        legSpeed = supported && !driving ? (offsetY - previousOffset) / dt : 0f;
        center.y -= offsetY;
        updateGround(dt, motion, canSupport, driving, supported);
        landingSpeed = !wasGrounded && supported
                ? Math.max(0f, deckVelocity.dot(groundNormal) - velocity.dot(groundNormal)) : 0f;
        updateJump(dt, motion);
        updateDodge(motion);
        lastHipForce = 0f;
        lastAppliedForce.zero();
        lastEffectiveLoad = 0;
        steppedUpThisStep = false;
        if (driving) {
            if (supported && canDrive) {
                tryStepUp(dt, motion, true);
                lastHipForce = hipForce(mass, groundY - (center.y - bodyHalfTotal),
                        deckVelocity.y - root.getLinearVelocity(tmp1).y, gravity);
                root.applyCentralForce(tmp1.set(0f, lastHipForce, 0f));
            }
        } else {
            updateWalk(dt, motion);
            if (supported && deckSupport == null) steppedUpThisStep = tryStepUp(dt, motion, false);
        }
        float minimum = supported && !driving ? groundY + bodyHalfTotal + offsetY : Float.NaN;
        joint.followControllerStep(pose, minimum, deckVelocity.y, mode);
        updateInvulnerability(dt);
        // 只更新物理线程读口，跨线程样本等求解完成后再发布。
        setPhysicsLocation(center);
        setLinearVelocity(motion.velocity(velocity));
    }

    /**
     * 髋部弱辅助（N）。最多托举半个体重，回弹阻尼最多下压四分之一个体重。
     * 名义站高不承担静载，避免从轮胎抽走附着。速度只读物理量，整格台阶不会形成阻尼尖峰。
     */
    static float hipForce(float mass, float error, float relativeVy, float gravity) {
        float a = 16f * Math.clamp(error, -1.25f, 1.25f) + 4f * relativeVy;
        return mass * Math.clamp(a, -0.25f * gravity, 0.5f * gravity);
    }

    /** 释放支撑时同时清除平台参考和姿态残差，空中不得沿用历史支撑。 */
    private void releaseSupport() {
        enteringStep = false;
        grounded = supported = false;
        missedSteps = 0;
        deckSupport = null;
        deckVelocity.zero();
        height.reset();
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
                              boolean canSupport, boolean driving, boolean continuous) {
        boolean mayHold = grounded && deckSupport == null;
        deckSupport = null;
        deckVelocity.zero();
        supported = false;
        if (!canSupport) {
            releaseSupport();
            return;
        }
        float above = driving ? Math.max(1.25f, controlAttr.stepHeight()) : GROUND_WINDOW_ABOVE;
        float below = Math.max(GROUND_WINDOW_BELOW, (gravity * dt - velocity.y) * dt + STEP_RISE_MIN);
        float feet = center.y - bodyHalfTotal;
        float best = Float.POSITIVE_INFINITY;
        sweep(center.add(0f, above, 0f), center.add(0f, -below, 0f));
        for (var result : sweepResults) {
            var hit = result.getCollisionObject();
            if (hit == null || hit == this || motion.contains(hit) || !hit.isContactResponse()) continue;
            PhysicsRigidBody deck = null;
            if (hit.getCollisionGroup() != CollisionGroups.TERRAIN) {
                if (!(hit instanceof PhysicsRigidBody rigid) || hit.getCollisionGroup() != CollisionGroups.PHYSICS_BODY
                        || ignores(rigid) || rigid.ignores(this)
                        || (hit.getCollideWithGroups() & CollisionGroups.PAWN) == 0
                        || riding != null && hit.getUserObject() instanceof SubPart part && part.part.assembly == riding) continue;
                deck = rigid;
            }
            Vector3f normal = result.getHitNormalLocal(tmp3);
            if (normal.y < GROUND_NORMAL_THRESHOLD) continue;
            float gap = result.getHitFraction() * (above + below) - above;
            candidateDeckVelocity.zero();
            if (deck != null && deck.isDynamic()) {
                Vector3f arm = deck.getPhysicsLocation(tmp4).negateLocal().addLocal(center.x, feet - gap, center.z);
                deck.getAngularVelocity(candidateDeckVelocity).crossLocal(arm.x, arm.y, arm.z)
                        .addLocal(deck.getLinearVelocity(tmp4));
            }
            float approach = candidateDeckVelocity.dot(normal) - velocity.dot(normal);
            // 向下收腿时下限自行下降，不能因此将身体识别成向上击飞。
            if (approach + Math.max(0f, legSpeed) * normal.y < -GROUNDED_VERTICAL_SNAP
                    && (!continuous || gap >= 0f)) continue;
            float reach = continuous || driving ? GROUND_WINDOW_BELOW : STEP_RISE_MIN;
            if (gap > Math.max(reach, (approach / normal.y + gravity * dt) * dt)) continue;
            if (gap >= best) continue;
            best = gap;
            groundNormal.set(normal);
            deckSupport = deck;
            deckVelocity.set(candidateDeckVelocity);
        }
        if (Float.isFinite(best)) {
            float surface = feet - best;
            // 圆柱刚搭上台阶时会先扫到圆角。已验证过的台面高度仅在继续向台面运动时有效。
            enteringStep = enteringStep && !driving && deckSupport == null
                    && groundNormal.y < 0.999f && velocity.x * groundNormal.x + velocity.z * groundNormal.z < 0f
                    && surface < groundY && groundY - surface <= GROUND_WINDOW_BELOW;
            if (enteringStep) groundNormal.set(0f, 1f, 0f);
            else groundY = surface;
            groundGap = feet - groundY;
            grounded = supported = true;
            missedSteps = 0;
            if (deckSupport != null && deckSupport.isDynamic()) {
                deckArm.set(center.x, groundY, center.z).subtractLocal(deckSupport.getPhysicsLocation(tmp4));
            }
        } else {
            enteringStep = false;
            grounded = mayHold && velocity.y <= GROUNDED_VERTICAL_SNAP && ++missedSteps <= 2;
            groundGap = Float.NaN;
        }
    }

    /** 圆柱在世界中没有代理体，扫掠需要显式传入目标空间及运动区间。 */
    private void sweep(Vector3f from, Vector3f to) {
        space.sweepTest((ConvexShape) getCollisionShape(),
                new Transform(from, IDENTITY_ROTATION, Vector3f.UNIT_XYZ),
                new Transform(to, IDENTITY_ROTATION, Vector3f.UNIT_XYZ), sweepResults, 0f);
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
            float friction = deckSupport == null ? getEffectiveFriction()
                    : Math.min(10f, getEffectiveFriction() * deckSupport.getFriction() / MechaWalkingAttr.TERRAIN_FRICTION);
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
        float gap = probeForward(motion, groundY, dx, dz, Math.max(STEP_PROBE_FORWARD, advance + STEP_CONTACT_MARGIN));
        if (!Float.isFinite(gap) || gap > advance + STEP_CONTACT_MARGIN) return false;
        boolean active = inputHasMove && inputDirX * dx + inputDirZ * dz > 0f
                && driveInput != null && !driveInput.attrs().isEmpty();
        float probe = Math.max(advance, STEP_STAND_ON + Math.max(0f, gap));
        float top = probeLandingBySweep(motion, groundY, center.x + dx * probe, center.z + dz * probe);
        if (Float.isFinite(top) && (driving || active)) {
            if (driving) {
                groundY = top;
                return true;
            }
            if (gap > advance) return false;
            float rise = top - groundY;
            if (clearToRise(rise, dx * advance, dz * advance, motion)) {
                motion.lift(rise);
                center.y += rise;
                enteringStep = true;
                groundY = top;
                return true;
            }
        }
        // 低墙可能完全落在关闭地形碰撞的小腿区间。只截掉进入立面的速度，保留沿墙滑动。
        if (!driving && gap <= advance && !bodyBlocked(motion, 0f, dx * advance, dz * advance)) {
            float into = velocity.x * faceNormal.x + velocity.z * faceNormal.z;
            if (into < 0f) motion.accelerate(-into * faceNormal.x, 0f, -into * faceNormal.z);
        }
        return false;
    }

    /** 依次检查上抬和前移通道，避免迈步时把身体推入低顶或其他装配体。 */
    private boolean clearToRise(float rise, float dx, float dz, AssemblyMotion motion) {
        Vector3f raised = center.add(0, rise, 0);
        sweep(center, raised);
        if (blocked(motion, 0, 1, 0) || bodyBlocked(motion, rise, dx, dz)) return false;
        sweep(raised, raised.add(dx, 0, dz));
        return !blocked(motion, dx, 0, dz);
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
            var hit = result.getCollisionObject();
            if (hit == null || !hit.isContactResponse() || motion.contains(hit) || ignores(hit)
                    || riding != null && hit.getUserObject() instanceof SubPart part && part.part.assembly == riding) continue;
            Vector3f n = result.getHitNormalLocal(tmp3);
            if (n.x * x + n.y * y + n.z * z < -EPSILON) return true;
        }
        return false;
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
    private float probeLandingBySweep(AssemblyMotion motion, float feet, float probeX, float probeZ) {
        Vector3f from = new Vector3f(probeX,
                feet + stepLandingProbe + bodyHalfTotal, probeZ);
        Vector3f to = new Vector3f(probeX, from.y - stepLandingProbe, probeZ);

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
        float rise = stepLandingProbe - Math.max(bestFraction, 0f) * stepLandingProbe;
        if (rise <= STEP_RISE_MIN || rise > controlAttr.stepHeight() + STEP_RISE_TOLERANCE) return Float.NaN;
        return feet + rise;
    }

    /** 起跳冲量按整机质量分配，平台只承受蹬地反冲。持续助推由角色自身提供。 */
    private void updateJump(float dt, AssemblyMotion motion) {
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
