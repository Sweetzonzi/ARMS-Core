package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKTarget;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPreset;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.machine_max.common.entity.MMProjectileEntity;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AssemblyIK;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** 主线程采集手瞄点，物理线程按本臂主武器的执行指向和当前胸部位姿生成手部目标。 */
public final class ArmAim {
    /** 观察射线范围（格），与物品交互距离分开。 */
    public static final double VIEW_RANGE = 64;
    private final ArmsFrame.AimArm config;

    // null 表示失效并立即释放。正常退出战斗保留最后一个瞄准意图点，供物理线程渐出。
    private record Aim(Vec3 point, boolean active, int generation) {}
    private volatile Aim aim;
    private int generation;

    private final Vec3d position = new Vec3d();
    private final Quaternion rotation = new Quaternion();
    private final Vector3f target = new Vector3f();
    private final IKTarget fullWeight = new IKTarget(target, null, 1f, 0f);
    private ArmAimPose pose;
    private AssemblyIK.Chain chain;
    private SubPart base;
    private SubPart hand;
    private Vec3 aimPoint;
    private float weight;
    private boolean reported;
    private Aim skipped;
    private int boundGeneration;

    public ArmAim(ArmsFrame.AimArm config) {
        this.config = config;
    }

    /** 手臂跟瞄与武器输入在两端共用战斗射线。 */
    public static HitResult trace(Player player, Vec3 start, Vec3 end) {
        return trace(player, start, end, OperatorMode.COMBAT);
    }

    /** 探索按交互轮廓选取，战斗按碰撞形状遮挡。两种模式都优先取遮挡前最近的可选实体。 */
    public static HitResult trace(Player player, Vec3 start, Vec3 end, OperatorMode mode) {
        var shape = mode == OperatorMode.COMBAT ? ClipContext.Block.COLLIDER : ClipContext.Block.OUTLINE;
        var block = player.level().clip(new ClipContext(start, end, shape, ClipContext.Fluid.NONE, player));
        Vec3 stop = block.getLocation();
        // 刚出膛的可拦截弹丸可能包住射手眼位，选中它会把跟瞄距离瞬间压到零。
        var entity = ProjectileUtil.getEntityHitResult(player, start, stop,
                new AABB(start, stop).inflate(1), e -> !e.isSpectator() && e.isPickable()
                        && !(e instanceof MMProjectileEntity round && round.getOwner() == player),
                start.distanceToSqr(stop));
        return entity == null ? block : entity;
    }

    /** 从玩家眼位沿单位观察方向求瞄准意图点；有限射程内无命中时取远端点。 */
    public static Vec3 aimPoint(Player player, Vec3 lookWorld) {
        var eye = player.getEyePosition();
        return trace(player, eye, eye.add(lookWorld.scale(VIEW_RANGE))).getLocation();
    }

    /**
     * 主线程每游戏刻在战斗模式下从有效控制者的眼位查询一次瞄准意图点。
     * 视线不动时也能跟踪经过准星的实体；退出战斗后保留最后一点供物理线程渐出。
     */
    public void tick(ArmsCore core) {
        var host = core.getHost();
        var input = core.getMechaControl().getConditionSnapshot();
        if (host == null || host.getControlledArmsCore() != core || !(host.getHostEntity() instanceof Player player)
                || player.level() != core.getLevel() || !player.isAlive() || player.isSpectator()
                || input.isDead() || input.lookWorld().lengthSqr() == 0 || !core.getControllerSubsystem().isActive()) {
            invalidate();
        } else if (core.getOperatorMode() == OperatorMode.COMBAT) {
            aim = new Aim(aimPoint(player, input.lookWorld()), true, generation);
        } else {
            var last = aim;
            if (last != null && last.active) aim = new Aim(last.point, false, generation);
        }
    }

    /** 主线程收回控制权。即使两次主线程发布之间没有物理步，也不能沿用前一位玩家的修正。 */
    public void invalidate() {
        if (aim == null) return;
        generation++;
        aim = null;
    }

    /** 物理线程在混合前固定本步瞄准意图点并请求瞄准臂姿态。传送或失控时丢弃目标。 */
    public void requestPose(ArmsCore core, float dt, boolean reset) {
        var intent = aim;
        var control = core.getMechaControl();
        if (reset || intent == null || intent == skipped || control.getCurrentPosture() == Posture.RAGDOLL
                || control.getCurrentPosture() == Posture.RIDING || control.getCurrentGait() == Gait.DODGE) {
            skipped = intent;
            release();
            return;
        }
        if (chain != null && (boundGeneration != intent.generation || !chain.isValid())) release();
        // 主线程可在低持枪时预采样。只有本步进入腰射或精瞄才接管肩肘，退回时沿最后一点渐出。
        boolean tracking = intent.active && control.getCurrentCombatPose() != CombatPose.READY;
        if (!tracking && weight == 0f) return;
        weight = Math.clamp(weight + (tracking ? dt : -dt) / MechaAnimPreset.HOLD_BLEND_SECONDS, 0f, 1f);
        if (weight == 0f) {
            release();
            return;
        }
        if (chain == null) {
            chain = bind(core);
            if (chain == null) {
                // 对同一份输入最多尝试一次，避免断臂时每个物理子步都查找路径。
                skipped = intent;
                if (!reported) ARMS.LOGGER.warn("无法绑定瞄准手臂 {} / {} → {}，炮口 {}，检查连接、驱动与挂点归属",
                        config.subPart(), config.connector(), config.handBone(), config.muzzleLocator().orElse("无"));
                reported = true;
                release();
                return;
            }
            boundGeneration = intent.generation;
            reported = false;
        }
        if (tracking) aimPoint = weaponAimPoint(core, intent.point);
        chain.requestPose();
    }

    /**
     * 本步 MM 已完成输入仲裁、锁定跟踪和火控解算。只采用安装在这条臂上的主武器指令，
     * 避免其它武器控制器带偏手臂。无可用指令时保留主线程采集的视线点。
     */
    private Vec3 weaponAimPoint(ArmsCore core, Vec3 manual) {
        for (var weapon : core.getControllerSubsystem().getMainWeapons()) {
            var controller = weapon.controller();
            var point = controller.getExecutionTarget();
            if (point == null || !Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)) {
                continue;
            }
            for (var launcher : controller.getLaunchers().keySet()) {
                if (launcher.getSubPart() == hand && launcher.isActive() && !launcher.isDestroyed()) return point;
            }
        }
        return manual;
    }

    public void submitTarget(SkeletonInstance rig) {
        var binding = chain == null ? null : chain.binding();
        if (binding == null) return;
        base.body.getPhysicsLocationDp(position);
        base.body.getPhysicsRotation(rotation);
        var point = aimPoint;
        // 大世界坐标先求双精度相对量，再转入以胸部质心为原点的骨架空间。
        target.set((float) (point.x - position.x), (float) (point.y - position.y), (float) (point.z - position.z));
        SparkMathKt.toQuaternionf(rotation).transformInverse(target);
        if (pose != null) {
            var goal = pose.aim(rig, binding, target, weight);
            if (goal == null) release();
            else rig.submit(binding, goal);
            return;
        }
        if (!limitReach(target, chain.origin(), chain.length() * config.reach())) {
            release();
            return;
        }
        rig.submit(binding, weight == 1f ? fullWeight : new IKTarget(target, null, weight, 0f));
    }

    /** 近处保留目标深度，远处按肩到命中点的方向限制伸臂距离。 */
    static boolean limitReach(Vector3f point, Vector3fc pivot, float reach) {
        point.sub(pivot);
        float distance = point.length();
        if (!Float.isFinite(distance) || distance < 1e-6f || !Float.isFinite(reach) || reach <= 0) return false;
        if (distance > reach) point.mul(reach / distance);
        point.add(pivot);
        return true;
    }

    private void release() {
        if (chain != null) chain.clearHistory();
        chain = null;
        pose = null;
        base = null;
        hand = null;
        aimPoint = null;
        weight = 0;
    }

    @Nullable
    private AssemblyIK.Chain bind(ArmsCore core) {
        base = core.getCorePart().subParts.get(config.subPart());
        if (base == null || !(base.connectors.get(config.connector()) instanceof AdvancedConnector socket)) return null;
        var peer = socket.attachedConnector;
        if (peer == null || peer.subPart.part.assembly != core) return null;
        SubPart end = null;
        for (var body : peer.subPart.part.subParts.values()) {
            if (!body.getBones().containsKey(config.handBone())) continue;
            if (end != null) return null;
            end = body;
        }
        if (end == null) return null;
        hand = end;
        // 内容包声明的是骨枢轴。只沿前臂负责的父链取绑定变换，倍率只应用一次。
        var bone = end.getBones().get(config.handBone());
        Vector3f local = bone.getPivot().toVector3f();
        // OBone 的临时矩阵由模型共享，物理线程在这里使用自己的局部向量。
        while (!bone.getName().equals(end.attr.startBone) && (bone = bone.getParent()) != null) {
            var angles = bone.getRotation();
            var pivot = bone.getPivot().toVector3f();
            local.sub(pivot).rotateX((float) angles.x).rotateY((float) angles.y).rotateZ((float) angles.z).add(pivot);
        }
        local.mul(end.attr.getScale());
        end.attr.getInverseMassCenterMatrix().transformPosition(local);
        var ik = core.getSubsystemController().ik();
        if (config.muzzleLocator().isEmpty()) return ik.bindPosition(socket, end, local);
        var locator = config.muzzleLocator().get();
        if (!end.hasLocator(locator)) return null;
        var muzzle = end.getLocatorLocalTransform(locator);
        var orientation = SparkMathKt.toQuaternionf(muzzle.getRotation());
        // 让位置约束落在肘枢轴，前臂可以原地校正炮轴而不牵动位置目标。
        var bound = ik.bindPose(socket, end, null, orientation);
        if (bound == null || !bound.driven(1)) return null;
        pose = new ArmAimPose(bound, config.reach(), local, SparkMathKt.toVector3f(muzzle.getTranslation()));
        return bound;
    }
}
