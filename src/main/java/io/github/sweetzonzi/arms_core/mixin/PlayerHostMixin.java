package io.github.sweetzonzi.arms_core.mixin;

import cn.solarmoon.spark_core.physics.body.CollisionFuncApplier;
import io.github.sweetzonzi.ballistics_framework.api.ArmorLevel;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolveResult;
import io.github.sweetzonzi.ballistics_framework.api.BFHitResolver;
import io.github.sweetzonzi.ballistics_framework.api.BFHurtTarget;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.ArmsGameRules;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForgeMod;
import net.neoforged.neoforge.common.extensions.IPlayerExtension;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * 玩家宿主的 {@link IArmsHost} 与 {@link BFHitResolver} 实现。
 * <p>
 * 一个实体要成为机娘宿主，只需要实现该接口的五个方法；玩家经本 Mixin 获得这一身份，其它宿主
 * 形态（Doll 实体、AI 敌人）在自己的类定义上直接实现即可，不经 Mixin。
 * <p>
 * 命中解析只对服务端上承载着可路由核心的玩家生效：带来源位置的 incoming 伤害先按机体零件的真实
 * 几何解析并交给零件结算，同 tick 结算后的汇总再由 {@code ArmsCore#deliverPendingDamage} 投递回
 * 玩家自己的原版 {@code hurt}。未承载机体或核心尚未就绪时返回原版直通目标，不能返回 {@code null}。
 * <p>
 * <b>两端都存在。</b> {@link Player} 在客户端同样存在，因此客户端玩家也实现本接口，其绑定字段
 * 填的是客户端 {@link ArmsCore} 实例。区别在 {@code ArmsCore.java#authoritative}：客户端实例不持有
 * 控制器刚体，因此 {@link #applyPose} / {@link #applyVelocity} 在客户端永远不会被调用。
 * <p>
 * <b>方法名不加 {@code @Unique}。</b> 这五个方法必须是目标类上真实可调用的接口实现——调用方会写
 * {@code ((IArmsHost) player).applyPose(...)}，方法被重命名或移除会让该调用点失去目标。只有
 * 字段用 {@code armsCore$} 前缀（同时配 {@code @Unique}）避免与其它模组的注入成员撞名。
 *
 * @author Sweetzonzi
 */
@Mixin(Player.class)
public class PlayerHostMixin implements IArmsHost, BFHitResolver {

    /** 本宿主当前承载的装配体；{@code null} 表示人类形态 */

    @Unique
    private volatile ArmsCore armsCore$controlledCore;

    /**
     * 飞行许可修饰符的 id。
     * <p>
     * 用固定 id 而不是每次新建：{@code AttributeInstance} 按 id 去重，因此重复绑定不会叠加多个修饰符，
     * 解绑时也只需要移除这一个。id 落在本模组命名空间下，不会与别的模组撞名。
     */
    @Unique
    private static final ResourceLocation ARMS_FLIGHT_MODIFIER_ID =
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "mecha_flight");

    // ==========================================
    // IArmsHost
    // ==========================================

    @Override
    public Player getHostEntity() {
        return (Player) (Object) this;
    }

    @Override
    public ArmsCore getControlledArmsCore() {
        return this.armsCore$controlledCore;
    }

    public boolean shouldCreateDefaultPhysicsBody() {
        return this.armsCore$controlledCore == null;
    }

    /**
     * 把带命中几何的 incoming 伤害解析到本机当前存在的 SubPart。
     * <p>
     * 只在服务端、已承载且核心可路由时委托给 {@code ArmsCore#resolveHitFor}；此时返回
     * {@code null} 表示射线没有命中任何零件，协议据此按假阳性取消这次伤害。人类形态、客户端或
     * 核心尚未入世时返回原版直通目标：协议拦截器把纯解析器的 {@code null} 当成假阳性并直接取消
     * 原版 {@code hurt}，若这些情形也返回 {@code null}，所有玩家都会免疫带来源位置的伤害。
     * <p>
     * 玩家只实现解析接口，不实现协议伤害目标：第一趟只把伤害交给命中的 SubPart，不在这里扣血。
     *
     * @param hitPoint 世界坐标射线起点
     * @param delta    搜索矢量，{@code hitPoint.add(delta)} 为终点
     * @return 命中零件及修正几何；核心可路由但未命中零件时为 {@code null}
     */
    @Override
    public @Nullable BFHitResolveResult resolveHit(Vec3 hitPoint, Vec3 delta) {
        Player self = getHostEntity();
        ArmsCore core = this.armsCore$controlledCore;
        if (core == null || core.getHost() != self || !core.isHitRoutingActive()) {
            return new BFHitResolveResult(new VanillaHitTarget(self), hitPoint, Vec3.ZERO);
        }
        return core.resolveHitFor(hitPoint, delta);
    }

    /**
     * 未承载可用机体时的原版直通目标。
     * <p>
     * {@code createContextFromVanilla} 返回 {@code null} 让协议外伤害退回玩家原版流程；协议内直接
     * 发起的伤害则按原伤害量转交玩家自己的 {@code hurt}，并在其调用期内沿用玩家身份作为上下文栈顶，
     * 使拦截器放行原版护甲、附魔与事件。这个包装只负责放行原版语义，不是玩家的装甲目标。
     */
    private static final class VanillaHitTarget implements BFHurtTarget {
        private final Player player;

        private VanillaHitTarget(Player player) {
            this.player = player;
        }

        @Override
        public ArmorLevel getArmorLevel(BFDamageContext ctx) {
            return ArmorLevel.UNARMORED_1;
        }

        @Override
        public PenetrationResult resolvePenetration(BFDamageContext ctx) {
            return PenetrationResult.PENETRATED;
        }

        @Override
        public float calculateFinalDamage(BFDamageContext ctx, PenetrationResult result) {
            return ctx.baseDamage();
        }

        @Override
        public boolean hurt(DamageSource source, float amount) {
            return this.player.hurt(source, amount);
        }

        @Override
        public @Nullable BFDamageContext createContextFromVanilla(DamageSource source, float amount) {
            return null;
        }

        @Override
        public Player getBFEntity() {
            return this.player;
        }
    }

    /**
     * 建立 / 解除绑定。
     * <p>
     * <b>一个宿主实体至多绑定一个装配体。</b> 为了维持这条不变量，本方法覆盖了三条换绑路径：
     * 旧装配体（本宿主此前承载的那个）与新装配体（此前承载于别的宿主）都要先解除对方的绑定，
     * 再写入新值。调用方只需说「这个宿主现在承载谁」，两个方向的一致性由本方法负责。
     * <p>
     * 绑定确实变化时重置输入状态，否则状态机会卡在上一帧（例如 {@code jumpHeld} 保持按住不放）。
     * 同一装配体重复绑定直接返回，连输入都不重置——重置会让正在进行的跳跃助推窗口凭空终止。
     */
    @Override
    public void setControlledArmsCore(ArmsCore core) {
        ArmsCore previous = this.armsCore$controlledCore;
        if (!IArmsHost.rebind(this, previous, core,
                value -> this.armsCore$controlledCore = value)) return;
        Player player = getHostEntity();
        // 自身传感器随实际归属交接。座位占用、镜头模式与玩家手持物都不写这一绑定。
        if (!player.level().isClientSide()) {
            boolean wasFlying = player.getAbilities().flying;
            if (previous != null) {
                previous.getControllerSubsystem().targetLock().clear();
                previous.getControllerSubsystem().setWeaponTrackingEnabled(true);
                previous.getMechaControl().setCreativeFlight(false);
                previous.postEvent(MechaEvent.EXIT_OPERATOR_MODE);
                var state = previous.getLogicState();
                wasFlying = state != null && state.locomotionMode() == LocomotionMode.HOVER;
            }
            if (core != null) {
                core.postEvent(MechaEvent.EXIT_OPERATOR_MODE);
                core.getMechaControl().setCreativeFlight(ArmsGameRules.grantsCreativeFlightAssist(player));
                if (player.isCreative() && wasFlying) core.postEvent(MechaEvent.TOGGLE_FLY);
            }
            if (player.isCreative()) player.getAbilities().flying = core == null && wasFlying;
        } else if (player.isLocalPlayer() && player instanceof IEntityMixin binding) {
            if (previous != null) binding.machine_Max$unbindIntrinsicLockHost(previous.getControllerSubsystem());
            if (core != null && core.getControllerSubsystem().currentTargeting() != null) {
                binding.machine_Max$bindIntrinsicLockHost(core.getControllerSubsystem());
            }
        }
        CollisionFuncApplier.refreshDefaultBody(player, player.level());
        armsCore$syncFlightAbility(core != null);
    }

    /**
     * 落地 KCC 的位置。
     * <p>
     * 参数是<b>控制器碰撞体中心</b>，而实体位置字段的语义是包围盒底面，因此这里先减
     * {@link MechaBodyPreset#HALF_TOTAL}。直接写控制器碰撞体中心会把宿主整体抬高
     * {@code HALF_TOTAL}（当前素体取值下为 {@code 1.2 m}）。
     * <p>
     * 玩家逻辑观察角由眼位指向目标。身体偏航与头部目标角只参与机体姿态，
     * 回写到玩家会使自由环视和交互方向相互干扰。
     * <p>
     * 位置回写后重置坠落距离：实体被外部搬动时原版会按位置差累计坠落距离，不重置会让玩家持续
     * 受到坠落伤害（与兄弟仓库 Machine-Max 的 {@code SeatSubsystem#onTick} 对乘客所做的处理同形）。
     */
    @Override
    public void applyPose(Vec3 controllerCenter, float yRot, float yHeadRot) {
        Player self = (Player) (Object) this;
        self.setPos(controllerCenter.x, MechaBodyPreset.feetYFromControllerCenter(controllerCenter.y),
                controllerCenter.z);
        self.resetFallDistance();
    }

    /**
     * 落地控制器刚体的线速度，并把三个轴从 m/s 换算到实体单位。
     * <p>
     * 入参三个轴统一是 m/s，而 {@code deltaMovement} 三个分量统一是每 tick 位移，因此换算是同一个
     * 因子，不需要再区分轴：
     *
     * <pre>
     * m/s → 每 tick 位移：÷ 20    （1 tick = 1/20 s，1 m/s 即每 tick 走 1/20 格）
     * </pre>
     *
     * {@code noPhysics} 为真时该值不产生实际位移，写入的作用只是让外部查询看到控制器的真实速度。
     */
    @Override
    public void applyVelocity(Vec3 velocity) {
        ((Player) (Object) this).setDeltaMovement(
                velocity.x / 20f,
                velocity.y / 20f,
                velocity.z / 20f);
    }

    // ==========================================
    // 内部
    // ==========================================

    /**
     * 绑定期间授予飞行许可，解除时收回。
     * <p>
     * 原版「飞行过久」检测的判据之一是 {@code Entity#move} 在 {@code noPhysics} 为真时不再设置
     * {@code verticalCollisionBelow}；该标志连续为真超过
     * {@code ServerGamePacketListenerImpl#getMaximumFlyingTicks}（玩家重力 {@code 0.08} 时为 80 tick）
     * 就会以 {@code multiplayer.disconnect.flying} 断开连接。悬停、滑翔、喷气以及被外力顶在空中
     * 这类「高度不掉且周围无方块」的形态都会触发它。
     * <p>
     * <b>用属性而不用 {@code Abilities#mayfly}。</b> 该字段已被 NeoForge 标记为
     * {@code @Deprecated}（"Modders are discouraged from setting {@link Abilities#mayfly} directly"），
     * 许可的正确判据是 {@code IPlayerExtension#mayFly}，它为真有两种来源：游戏模式，或
     * {@code NeoForgeMod#CREATIVE_FLIGHT} 属性的值大于 0。这里添加 / 移除一个
     * {@code neoforge:creative_flight} 上的 {@code ADD_VALUE} 修饰符（{@code +1}，
     * {@code BooleanAttribute} 的基准值为 {@code false}），因此不会覆盖别的模组或游戏模式给出的飞行许可，
     * 收回时也只撤掉自己那一个修饰符——这正是 {@code mayfly} 直写做不到的。
     */
    @Unique
    private void armsCore$syncFlightAbility(boolean bound) {
        if (!(((Object) this) instanceof ServerPlayer serverPlayer)) return;
        AttributeInstance flight = serverPlayer.getAttribute(NeoForgeMod.CREATIVE_FLIGHT);
        if (flight == null) return;
        if (bound) {
            flight.addOrUpdateTransientModifier(new AttributeModifier(
                    ARMS_FLIGHT_MODIFIER_ID, 1.0, AttributeModifier.Operation.ADD_VALUE));
        } else {
            flight.removeModifier(ARMS_FLIGHT_MODIFIER_ID);
        }
        // 许可被收回而玩家仍在飞：停掉飞行，否则客户端会保持一个服务端不允许的状态
        if (!((IPlayerExtension) serverPlayer).mayFly() && serverPlayer.getAbilities().flying) {
            serverPlayer.getAbilities().flying = false;
        }
        serverPlayer.onUpdateAbilities();
    }
}
