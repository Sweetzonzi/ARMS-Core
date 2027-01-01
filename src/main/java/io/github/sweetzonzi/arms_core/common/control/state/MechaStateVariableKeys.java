package io.github.sweetzonzi.arms_core.common.control.state;

import cn.solarmoon.spark_core.state_machine.graph.StateVariableKey;
import net.minecraft.core.Rotations;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import kotlin.jvm.JvmClassMappingKt;
import kotlin.reflect.KClass;
import net.minecraft.resources.ResourceLocation;

/**
 * ARMS-Core 逻辑层状态变量键定义。
 *
 * <p>
 * 与 Spark-Core 内置的 {@link cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys}
 * 互补——Spark-Core 提供 ON_GROUND、SPEED 等通用物理键，
 * 本类提供机娘运动系统专属的逻辑层产出变量。
 *
 * <p>
 * POSTURE / GAIT / VERTICAL 三大核心键使用枚举类型（{@link Posture} / {@link Gait} / {@link Vertical}），
 * 提供编译期类型安全。同时输出对应的一组 one-hot 布尔键，
 * 表现层动画条件直接查询布尔值，无需与枚举比较。
 *
 * <h3>变量类别</h3>
 * <ul>
 *   <li><b>逻辑层产出（枚举）</b> — POSTURE / GAIT / VERTICAL，由状态机 onEntry 写入</li>
 *   <li><b>运动模式</b> — 逻辑层从装配提供的 LOCOMOTION_MODES 中选择 LOCOMOTION_MODE</li>
 *   <li><b>表现层便利布尔</b> — IS_CREEPING / IS_FALLING 等，与枚举同时写入</li>
 *   <li><b>输入许可</b> — gait / vertical 分别产出许可，MechaControl 合并为 CAN_MOVE / CAN_JUMP</li>
 *   <li><b>浮点</b> — MOVE_SPEED_MODIFIER，KCC 直接读取</li>
 *   <li><b>快照写入</b> — HAS_INPUT / TRY_SPRINT / TRY_WALK / TRY_CROUCH 等</li>
 *   <li><b>事件 latch</b> — EVENT_* 系列</li>
 * </ul>
 *
 * @author Sweetzonzi
 */
public final class MechaStateVariableKeys {

    private MechaStateVariableKeys() {}

    // ═══════════════════════════════════════════════
    // 逻辑层产出 — 枚举（由状态机 onEntry 动作写入）
    // ═══════════════════════════════════════════════

    /** 当前姿态 */
    public static final StateVariableKey<Posture> POSTURE =
            key("arms_core:posture", Posture.STAND);

    /** 当前水平移动模式（所有姿态共用同一词表） */
    public static final StateVariableKey<Gait> GAIT =
            key("arms_core:gait", Gait.IDLE);

    /** 仅在获准的闪避期间保存相对机体的选片方向。 */
    public static final StateVariableKey<DodgeDirection> DODGE_DIRECTION =
            key("arms_core:dodge_direction", DodgeDirection.NONE);

    /** 当前垂直模式（仅 stand 和 air 拥有子机） */
    public static final StateVariableKey<Vertical> VERTICAL =
            key("arms_core:vertical", Vertical.GROUND);

    /** 当前运动模式和整机可用模式位。物理线程一次写入，表现图只读。 */
    public static final StateVariableKey<LocomotionMode> LOCOMOTION_MODE =
            key("arms_core:locomotion_mode", LocomotionMode.WALK);
    /** 上一次地面模式。悬浮期间沿用其支撑几何，退出时优先恢复。 */
    public static final StateVariableKey<LocomotionMode> RETURN_MODE =
            key("arms_core:return_mode", LocomotionMode.WALK);
    public static final StateVariableKey<Boolean> HOVER_LANDED =
            key("arms_core:hover_landed", false);
    public static final StateVariableKey<Integer> LOCOMOTION_MODES =
            key("arms_core:locomotion_modes", LocomotionMode.WALK.bit());
    /** 连通驱动腿各自支持的档位交集。独立控制器默认支持全部档位。 */
    public static final StateVariableKey<Integer> WALK_GEARS =
            key("arms_core:walk_gears", Gait.ALL_GEARS);
    /** 表现层按装配声明区分常速跑和冲刺，双端共用相同的步行动画选档规则。 */
    public static final StateVariableKey<Integer> WALK_ANIMATION_GEARS =
            key("arms_core:walk_animation_gears", Gait.ALL_GEARS);
    /** 物理步的实速超出步行片段能覆盖的范围。只在地面步行姿态参与步态选择。 */
    public static final StateVariableKey<Boolean> WALK_OVERSPEED =
            key("arms_core:walk_overspeed", false);
    public static final StateVariableKey<Integer> DRIVE_GEARS =
            key("arms_core:drive_gears", Gait.ALL_GEARS);

    /** 操作模式：一般 / 战斗。与运动状态正交，由逻辑层写入并随快照同步。 */
    public static final StateVariableKey<OperatorMode> OPERATOR_MODE =
            key("arms_core:operator_mode", OperatorMode.EXPLORE);
    public static final StateVariableKey<CombatPose> COMBAT_POSE =
            key("arms_core:combat_pose", CombatPose.READY);

    // ═══════════════════════════════════════════════
    // 浮点 — KCC 直接读取
    // ═══════════════════════════════════════════════

    /**
     * 自主移动使用姿态控制力修正，闪避保留原值，其余状态为零。
     */
    public static final StateVariableKey<Float> MOVE_SPEED_MODIFIER =
            key("arms_core:move_speed_modifier", 0f);

    /** 悬浮机构展开量，0 为收拢到位，1 为展开到位。 */
    public static final StateVariableKey<Float> HOVER_DEPLOYMENT = key("arms_core:hover_deployment", 0f);
    /** 飞行作动器归一化输入，依次是抬头、右偏航、右滚，范围均为 [-1,1]。 */
    public static final StateVariableKey<Rotations> FLIGHT_INPUT =
            key("arms_core:flight_input", new Rotations(0, 0, 0));

    /** 当前能量值（用于 sprint 消耗和 dodge 消耗） */
    public static final StateVariableKey<Float> ENERGY =
            key("arms_core:energy", 0f);

    // ═══════════════════════════════════════════════
    // 表现层便利布尔 — posture（one-hot）
    // ═══════════════════════════════════════════════

    public static final StateVariableKey<Boolean> IS_STANDING =
            key("arms_core:is_standing", true);
    public static final StateVariableKey<Boolean> IS_AIRBORNE =
            key("arms_core:is_airborne", false);

    /** 权威腾空确认，短暂失地时可与姿态 AIR 不同。 */
    public static final StateVariableKey<Boolean> AIR_CONFIRMED = key("arms_core:air_confirmed", false);

    /** 本地表现过渡，随当前姿态和本地片段时长退出。 */
    public static final StateVariableKey<Boolean> PLAY_TAKEOFF = key("arms_core:play_takeoff", false);
    public static final StateVariableKey<Boolean> PLAY_LANDING = key("arms_core:play_landing", false);

    public static final StateVariableKey<Boolean> IN_WATER_POSTURE =
            key("arms_core:in_water_posture", false);
    public static final StateVariableKey<Boolean> IS_CROUCHING =
            key("arms_core:is_crouching", false);
    public static final StateVariableKey<Boolean> IS_PRONE =
            key("arms_core:is_prone", false);
    public static final StateVariableKey<Boolean> IS_RAGDOLLED =
            key("arms_core:is_ragdolled", false);

    /** 骑乘 — 作为乘客乘坐载具中 */
    public static final StateVariableKey<Boolean> IS_RIDING =
            key("arms_core:is_riding", false);

    // ═══════════════════════════════════════════════
    // 表现层便利布尔 — gait（one-hot）
    // ═══════════════════════════════════════════════

    /** 静止 — 无自主水平移动 */
    public static final StateVariableKey<Boolean> IS_IDLE =
            key("arms_core:is_idle", true);

    /** 低速移动 — 蹲走、匍匐、慢游、空中微调 */
    public static final StateVariableKey<Boolean> IS_CREEPING =
            key("arms_core:is_creeping", false);

    /** 常速移动 — 慢跑、游泳、空中转向 */
    public static final StateVariableKey<Boolean> IS_JOGGING =
            key("arms_core:is_jogging", false);

    /** 高速移动 — 冲刺 */
    public static final StateVariableKey<Boolean> IS_SPRINTING_G =
            key("arms_core:is_sprinting_gait", false);

    /** 惯性滑行或步行超速，允许保留驱动输入。 */
    public static final StateVariableKey<Boolean> IS_DRIFTING =
            key("arms_core:is_drifting", false);

    /** 闪避/翻滚/空中 dash/推进器冲量 */
    public static final StateVariableKey<Boolean> IS_DODGING =
            key("arms_core:is_dodging", false);

    /** 硬直（禁止水平输入） */
    public static final StateVariableKey<Boolean> IS_STUNNED =
            key("arms_core:is_stunned", false);

    /** 重落地恢复中 */
    public static final StateVariableKey<Boolean> IS_HARD_LANDING =
            key("arms_core:is_hard_landing", false);

    // ═══════════════════════════════════════════════
    // 表现层便利布尔 — vertical（one-hot）
    // ═══════════════════════════════════════════════

    /** 着地 */
    public static final StateVariableKey<Boolean> IS_GROUNDED =
            key("arms_core:is_grounded", true);

    /** 空中蹬伸助推窗口活跃（表现层 one-hot） */
    public static final StateVariableKey<Boolean> IS_JUMP_BOOSTING =
            key("arms_core:is_jump_boosting", false);

    /** 空中持续推进，独立于离地时的蹬伸窗口。 */
    public static final StateVariableKey<Boolean> IS_AIR_BOOSTING =
            key("arms_core:is_air_boosting", false);

    /** 垂直状态为受控缓降。 */
    public static final StateVariableKey<Boolean> IS_DESCENT_ASSISTING =
            key("arms_core:is_descent_assisting", false);

    /** 自然摔落 — 空中无推力阶段（上升与下落统一） */
    public static final StateVariableKey<Boolean> IS_FALLING =
            key("arms_core:is_falling", false);

    /** 鞘翅滑翔 */
    public static final StateVariableKey<Boolean> IS_GLIDING =
            key("arms_core:is_gliding", false);

    /** 推进悬浮 */
    public static final StateVariableKey<Boolean> IS_HOVERING =
            key("arms_core:is_hovering", false);

    /** 保留的飞行表现标记，创造悬浮使用 IS_HOVERING。 */
    public static final StateVariableKey<Boolean> IS_FLYING =
            key("arms_core:is_flying", false);

    // ═══════════════════════════════════════════════
    // 表现层便利布尔 — 派生
    // ═══════════════════════════════════════════════

    /** 正在自主移动（gait 非 idle / stun / hard_land） */
    public static final StateVariableKey<Boolean> IS_MOVING =
            key("arms_core:is_moving", false);

    // ═══════════════════════════════════════════════
    // 派生 — 输入 gating（MechaControl 查询用）
    // ═══════════════════════════════════════════════

    /** gait 子机是否允许水平移动输入 */
    public static final StateVariableKey<Boolean> GAIT_CAN_MOVE =
            key("arms_core:gait_can_move", true);

    /** gait 子机是否允许开始跳跃 */
    public static final StateVariableKey<Boolean> GAIT_CAN_JUMP =
            key("arms_core:gait_can_jump", true);

    /** vertical 子机是否允许水平移动输入 */
    public static final StateVariableKey<Boolean> VERTICAL_CAN_MOVE =
            key("arms_core:vertical_can_move", true);

    /** vertical 子机是否允许开始跳跃 */
    public static final StateVariableKey<Boolean> VERTICAL_CAN_JUMP =
            key("arms_core:vertical_can_jump", true);

    /** 是否允许水平移动输入（综合：非 stun、非硬直、非 ragdoll、非击倒起身） */
    public static final StateVariableKey<Boolean> CAN_MOVE =
            key("arms_core:can_move", true);

    /** 是否允许开始跳跃输入（综合：stand posture，或 air 姿态且仍在土狼宽限内，且未被 stun 等禁用） */
    public static final StateVariableKey<Boolean> CAN_JUMP =
            key("arms_core:can_jump", true);

    /** 被击倒（强制 prone + 起身动画） */
    public static final StateVariableKey<Boolean> IS_KNOCKED_DOWN =
            key("arms_core:is_knocked_down", false);

    // ═══════════════════════════════════════════════
    // 快照写入（由 MechaControl 从 MechaConditionSnapshot 汇入）
    // ═══════════════════════════════════════════════

    /** 是否有移动输入（前进/侧移任一非零） */
    public static final StateVariableKey<Boolean> HAS_INPUT =
            key("arms_core:has_input", false);

    /** 同一份横向输入在手动行驶时只转向，在步行时可侧移。 */
    public static final StateVariableKey<Boolean> DRIVE_STEERING_ONLY =
            key("arms_core:drive_steering_only", false);

    /** 冲刺请求（连续量）：输入源想要冲刺；能否真的进入 sprint 由步态图判定 */
    public static final StateVariableKey<Boolean> TRY_SPRINT =
            key("arms_core:try_sprint", false);

    /** 慢走请求（连续量）：精细移动，触发 creep gait；只在地面上成立 */
    public static final StateVariableKey<Boolean> TRY_WALK =
            key("arms_core:try_walk", false);

    /** 地面模式的蹲伏请求。下降键持续按到落地时，松开后才能蹲伏。 */
    public static final StateVariableKey<Boolean> TRY_CROUCH =
            key("arms_core:try_crouch", false);

    /** 是否在水中（眼部位置浸水检测，快照字段） */
    public static final StateVariableKey<Boolean> IN_WATER =
            key("arms_core:in_water", false);

    /** KCC 是否处于跳跃助推窗口；作为 vertical 子机的权威输入，不是表现层产出 */
    public static final StateVariableKey<Boolean> KCC_JUMP_BOOSTING =
            key("arms_core:kcc_jump_boosting", false);

    /** 本步按住跳跃且有可用空中推进喷口的运动模式位集。 */
    public static final StateVariableKey<Integer> AIR_BOOST_REQUEST =
            key("arms_core:air_boost_request", 0);

    /** 本步按住下降且有可用缓降喷口的地面模式位集。 */
    public static final StateVariableKey<Integer> DESCENT_ASSIST_REQUEST =
            key("arms_core:descent_assist_request", 0);

    /** 升力机构的动画目标。起跳、持续爬升和缓降共用向下喷射的姿态。 */
    public static final StateVariableKey<Boolean> JUMP_DRIVE =
            key("arms_core:jump_drive", false);

    /** 承重腿或起跳宽限内的有效腿能提供竖直冲量。 */
    public static final StateVariableKey<Boolean> HAS_JUMP_IMPULSE =
            key("arms_core:has_jump_impulse", false);

    /** 物理控制器离地后是否仍处在土狼起跳宽限内；由控制器计时器写入 */
    public static final StateVariableKey<Boolean> COYOTE_JUMP_AVAILABLE =
            key("arms_core:coyote_jump_available", false);

    // ═══════════════════════════════════════════════
    // 事件 latch（由 MechaControl 从 pendingEvents 汇入）
    // ═══════════════════════════════════════════════

    /** 本帧是否有闪避事件 */
    public static final StateVariableKey<Boolean> EVENT_DODGE =
            key("arms_core:event_dodge", false);

    /** 本帧是否有卧倒切换事件 */
    public static final StateVariableKey<Boolean> EVENT_TOGGLE_PRONE =
            key("arms_core:event_toggle_prone", false);

    /** 本帧是否有驾驶模式切换事件 */
    public static final StateVariableKey<Boolean> EVENT_TOGGLE_DRIVE =
            key("arms_core:event_toggle_drive", false);

    /** 本步切换航迹跟随飞行。 */
    public static final StateVariableKey<Boolean> EVENT_TOGGLE_FLIGHT =
            key("arms_core:event_toggle_flight", false);

    /** 本帧是否有悬浮切换事件 */
    public static final StateVariableKey<Boolean> EVENT_TOGGLE_FLY =
            key("arms_core:event_toggle_fly", false);

    /** 本帧是否有击倒事件 */
    public static final StateVariableKey<Boolean> EVENT_KNOCKDOWN =
            key("arms_core:event_knockdown", false);

    // ═══════════════════════════════════════════════
    // 工厂方法
    // ═══════════════════════════════════════════════

    /**
     * 便捷构造工厂。
     * @param id   ResourceLocation 格式的唯一标识
     * @param defaultValue 未写入时的默认返回值
     */
    @SuppressWarnings("unchecked")
    private static <T> StateVariableKey<T> key(String id, T defaultValue) {
        KClass<T> kClass = JvmClassMappingKt.getKotlinClass((Class<T>) defaultValue.getClass());
        return new StateVariableKey<>(
                ResourceLocation.parse(id),
                kClass,
                defaultValue
        );
    }
}
