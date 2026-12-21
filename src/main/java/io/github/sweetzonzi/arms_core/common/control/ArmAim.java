package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKTarget;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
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

/** 服务端主线程采集瞄准点，物理线程按当前胸部位姿生成手部目标。 */
public final class ArmAim {
    /** 观察射线范围（格），与物品交互距离分开。 */
    public static final double VIEW_RANGE = 64;
    /** 手臂在基础动画和精瞄 IK 之间渐入、渐出的时长（秒）。 */
    private static final float BLEND_SECONDS = .25f;
    private final ArmsFrame.AimArm config;

    // null 表示失效并立即释放。正常退出保留最后一个命中点，供物理线程渐出。
    private record Aim(Vec3 point, boolean active, int generation) {}
    private volatile Aim aim;
    private int generation;

    private final Vec3d position = new Vec3d();
    private final Quaternion rotation = new Quaternion();
    private final Vector3f target = new Vector3f();
    private final IKTarget fullWeight = new IKTarget(target, null, 1f, 0f);
    private AssemblyIK.Chain chain;
    private SubPart base;
    private Vec3 aimPoint;
    private float weight;
    private boolean reported;
    private Aim skipped;
    private int boundGeneration;

    public ArmAim(ArmsFrame.AimArm config) {
        this.config = config;
    }

    /** 两端用相同的观察规则。先以方块轮廓截断，再取截断段内最近的可选实体。 */
    public static HitResult trace(Player player, Vec3 start, Vec3 end) {
        var block = player.level().clip(new ClipContext(start, end, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, player));
        Vec3 stop = block.getLocation();
        var entity = ProjectileUtil.getEntityHitResult(player, start, stop,
                new AABB(start, stop).inflate(1), e -> !e.isSpectator() && e.isPickable(), start.distanceToSqr(stop));
        return entity == null ? block : entity;
    }

    /** 主线程每游戏刻从有效控制者的眼位查询一次。视线不动时也能跟踪经过准星的实体。 */
    public void tick(ArmsCore core) {
        var host = core.getHost();
        var input = core.getMechaControl().getConditionSnapshot();
        if (host == null || host.getControlledArmsCore() != core || !(host.getHostEntity() instanceof Player player)
                || player.level() != core.getLevel() || !player.isAlive() || player.isSpectator()
                || input.isDead() || input.lookWorld().lengthSqr() == 0 || !core.getControllerSubsystem().isActive()) {
            invalidate();
        } else if (input.aiming()) {
            var eye = player.getEyePosition();
            var point = trace(player, eye, eye.add(input.lookWorld().scale(VIEW_RANGE))).getLocation();
            aim = new Aim(point, true, generation);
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

    /** 物理线程在混合前固定本步观察点并请求手臂姿态。传送或失控时丢弃目标。 */
    public void requestPose(ArmsCore core, float dt, boolean reset) {
        var intent = aim;
        if (reset || intent == null || intent == skipped) {
            skipped = intent;
            release();
            return;
        }
        if (chain != null && (boundGeneration != intent.generation || !chain.isValid())) release();
        if (!intent.active && weight == 0f) return;
        weight = Math.clamp(weight + (intent.active ? dt : -dt) / BLEND_SECONDS, 0f, 1f);
        if (weight == 0f) {
            release();
            return;
        }
        if (chain == null) {
            chain = bind(core);
            if (chain == null) {
                // 对同一份输入最多尝试一次，避免断臂时每个物理子步都查找路径。
                skipped = intent;
                if (!reported) ARMS.LOGGER.warn("无法绑定精瞄手臂 {} / {} → {}，检查连接、驱动与骨骼归属",
                        config.subPart(), config.connector(), config.handBone());
                reported = true;
                release();
                return;
            }
            boundGeneration = intent.generation;
            reported = false;
        }
        aimPoint = intent.point;
        chain.requestPose();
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
        base = null;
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
        return core.getSubsystemController().ik().bindPosition(socket, end, local);
    }
}
