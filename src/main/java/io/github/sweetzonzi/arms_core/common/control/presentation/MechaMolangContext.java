package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.molang.runtime.binding.QueryBinding;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableKey;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.preset.GaitSubGraphs;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.Nullable;

/**
 * 机娘的 MoLang 求值上下文 —— 把内容包用到的 {@code query.*} 落到 ARMS-Core 的真实数据上。
 * <p>
 * 继承 Machine-Max 的 {@link MechMolangContext} 零件上下文，提供机娘运动与姿态查询。
 * 中央素体动画与每个 Part 共用这些值，但仍各自保留动画体绑定。
 *
 * <h3>绑定对象</h3>
 * Part 上下文绑定当前 {@link AbstractPart}，中央素体上下文绑定 {@link ArmsCore}；
 * Machine-Max 的 {@code local.*} 查询只对 Part 生效，ARMS 的姿态与运动查询则对两者一致。
 *
 * <h3>值的来源与线程约定</h3>
 * 每个量都是「一个 volatile 字段 + 一个发布方法 + 一个只读 {@link QueryBinding}」：
 * <ul>
 *   <li><b>客户端主线程写、物理线程读</b>：{@link MechaMotionInputs#updateClientInputs}
 *       每 tick 发布运动、朝向、寿命和每 tick 位移。头部两项从宿主渲染路径发布
 *       （{@code client/MechaPlayerRenderer.java#onRenderPlayerPre}）。</li>
 *   <li><b>服务端物理线程写和读</b>：{@link MechaMotionInputs#updateServerInputs} 从控制器及其输入取值。</li>
 *   <li><b>物理线程独占</b>：{@link #attachVariables(StateVariableContainer)} 注入的逻辑层变量容器，
 *       读写都在物理线程，因此不加同步。</li>
 * </ul>
 * 求值本身发生在物理线程（表现层在 {@code MechaAnimPresenter#progress} 里推进），
 * 所以绑定方法只读字段、不读 {@code SynchedEntityData}（那个容器只在主线程读）。
 *
 * <h3>类可见性与构造</h3>
 * 类与它的无参构造都必须是 {@code public}：引擎按上下文类缓存，并用无参构造造一个原型实例来扫
 * {@code @QueryBinding} 方法（{@code ../Spark-Core/src/main/java/cn/solarmoon/spark_core/molang/MolangContextRegistry.java#getOrCreateEngine}）。
 *
 * @author Sweetzonzi
 */
public class MechaMolangContext extends MechMolangContext {

    /** 水平速度 (m/s)，恒非负 */
    private volatile float groundSpeed;

    /** 垂直速度 (m/s，正为上升) */
    private volatile float verticalSpeed;

    /** 实速与移动意图使用同一次根朝向投影。MoLang 的速度查询只读前三个分量。 */
    record LocalVelocity(float x, float y, float z, float intentLeft, float intentForward) {}
    private volatile LocalVelocity localVelocity = new LocalVelocity(0, 0, 0, 0, 0);
    LocalVelocity localVelocity() { return localVelocity; }

    /** 身体偏航角（度，KCC 绝对朝向） */
    private volatile float bodyYRotation;

    /** 运动参考根的平滑偏航角速度（度/秒，右转为正） */
    private volatile float yawSpeed;
    private volatile float driveLean;

    /** 整机级悬浮表现量（arms.hover_*），由核心上下文经 copyCoreValuesFrom 分发。 */
    private volatile float hoverThrust;
    private volatile float hoverTiltPitch;
    private volatile float hoverTiltRoll;
    private volatile float groundEffect;
    private volatile float groundClearance = Float.NaN;

    /** 部件级悬浮表现量（local.hover_*），仅归属当前 BodyPart，不被 copyCoreValuesFrom 覆盖。 */
    private volatile float localHoverThrust;
    private volatile float localHoverTiltPitch;
    private volatile float localHoverTiltRoll;
    private volatile float localGroundEffect;

    /** 头部俯仰（度） */
    private volatile float headXRotation;

    /** 头部相对身体的偏航（度） */
    private volatile float headYRotation;

    /** 观察目标相对机体的原始偏航（度，向左为正，未做 ±85° 限幅） */
    private volatile float lookYaw;

    /** 观察目标相对水平面的原始俯仰（度，向上为正） */
    private volatile float lookPitch;

    private volatile float aimYaw;
    private volatile float aimPitch;

    /** 每 tick 位移的世界系 X 分量 (m/tick) */
    private volatile float positionDeltaX;

    /** 每 tick 位移的世界系 Y 分量 (m/tick) */
    private volatile float positionDeltaY;

    /** 每 tick 位移的世界系 Z 分量 (m/tick) */
    private volatile float positionDeltaZ;

    /** 动画体存在时长（秒） */
    private volatile float lifeTime;

    /** 逻辑层与表现层共用的变量容器；只在物理线程读写，故只保证引用可见 */
    private volatile StateVariableContainer variables;

    /**
     * 无参构造：引擎建原型实例扫 {@code @QueryBinding} 用，必须是 {@code public}。
     */
    public MechaMolangContext() {
        super();
    }

    /**
     * @param animatable 本上下文服务的动画体
     */
    @SuppressWarnings("unchecked")
    public MechaMolangContext(@Nullable IAnimatable<?> animatable) {
        super((IAnimatable<AbstractPart<?>>) animatable);
    }

    public void copyCoreValuesFrom(MechaMolangContext source) {
        if (source == this) return;
        groundSpeed = source.groundSpeed;
        verticalSpeed = source.verticalSpeed;
        localVelocity = source.localVelocity;
        bodyYRotation = source.bodyYRotation;
        yawSpeed = source.yawSpeed;
        driveLean = source.driveLean;
        hoverThrust = source.hoverThrust;
        hoverTiltPitch = source.hoverTiltPitch;
        hoverTiltRoll = source.hoverTiltRoll;
        groundEffect = source.groundEffect;
        groundClearance = source.groundClearance;
        headXRotation = source.headXRotation;
        headYRotation = source.headYRotation;
        lookYaw = source.lookYaw;
        lookPitch = source.lookPitch;
        aimYaw = source.aimYaw;
        aimPitch = source.aimPitch;
        positionDeltaX = source.positionDeltaX;
        positionDeltaY = source.positionDeltaY;
        positionDeltaZ = source.positionDeltaZ;
        lifeTime = source.lifeTime;
        variables = source.variables;
    }

    // ==========================================
    // 发布（客户端主线程 / 渲染路径）
    // ==========================================

    /**
     * 发布速度。客户端主线程每 tick 从同步的 {@code DATA_VEL} 采样一次。
     *
     * @param groundSpeed   平滑后的水平速度模长 (m/s)
     * @param verticalSpeed 垂直速度 (m/s，正为上升)
     */
    public void setMotion(float groundSpeed, float verticalSpeed) {
        this.groundSpeed = groundSpeed;
        this.verticalSpeed = verticalSpeed;
    }

    /**
     * 把整机世界线速度（m/s，含支撑面运动）投影到控制器的水平朝向。
     * Minecraft 偏航向右为正，机体左为 (cos, 0, sin)，前为 (-sin, 0, cos)。
     * 只用采样时的偏航角（度），头部观察、坡度和动画侧倾都不参与投影。
     */
    public void setWorldVelocity(float vx, float vy, float vz, float yawDegrees) {
        setWorldVelocity(vx, vy, vz, yawDegrees, WorldDirection.NONE);
    }

    void setWorldVelocity(float vx, float vy, float vz, float yawDegrees, WorldDirection intent) {
        double yaw = Math.toRadians(yawDegrees);
        double sin = Math.sin(yaw), cos = Math.cos(yaw);
        localVelocity = new LocalVelocity((float) (vx * cos + vz * sin), vy, (float) (vz * cos - vx * sin),
                (float) (intent.x() * cos + intent.z() * sin), (float) (intent.z() * cos - intent.x() * sin));
    }

    /**
     * 控制器提供目标朝向，运动参考根提供实际转速。转向伺服追赶固定目标时仍有角速度。
     *
     * @param bodyYRotation KCC 绝对偏航（度）
     * @param yawSpeed      根刚体绕世界 Y 的平滑角速度，已换算为 Minecraft 右转为正的度/秒
     */
    public void setFacing(float bodyYRotation, float yawSpeed) {
        this.bodyYRotation = bodyYRotation;
        this.yawSpeed = yawSpeed;
    }

    /** 发布整机级悬浮表现量（arms.hover_*）。 */
    public void setHoverTelemetry(float thrust, float tiltPitchDeg, float tiltRollDeg,
                                  float groundEffect, float groundClearance) {
        this.hoverThrust = thrust;
        this.hoverTiltPitch = tiltPitchDeg;
        this.hoverTiltRoll = tiltRollDeg;
        this.groundEffect = groundEffect;
        this.groundClearance = groundClearance;
    }

    /** 发布部件级悬浮表现量（local.hover_*），仅写入本部件上下文。 */
    public void setLocalHover(float thrust, float tiltPitchDeg, float tiltRollDeg, float groundEffect) {
        this.localHoverThrust = thrust;
        this.localHoverTiltPitch = tiltPitchDeg;
        this.localHoverTiltRoll = tiltRollDeg;
        this.localGroundEffect = groundEffect;
    }

    void setDriveLean(float degrees) {
        driveLean = degrees;
    }

    /**
     * 发布头部朝向。由渲染路径每帧调用一次：只有那里拿得到宿主实体。
     *
     * @param headXRotation 头部俯仰（度）
     * @param headYRotation 头部相对身体偏航（度）
     */
    public void setHeadRotation(float headXRotation, float headYRotation) {
        this.headXRotation = headXRotation;
        this.headYRotation = headYRotation;
    }

    /**
     * 发布相对机体的原始观察目标角。由物理线程每步写入，供内容包自行决定如何限幅与分配转角；
     * YSM 兼容查询在读取时另做限幅。
     *
     * @param lookPitch 观察目标俯仰（度，向上为正）
     * @param lookYaw   观察目标相对机体偏航（度，向左为正，未做 ±85° 限幅）
     */
    public void setLookRotation(float lookPitch, float lookYaw) {
        this.lookPitch = lookPitch;
        this.lookYaw = lookYaw;
    }

    /**
     * 双端物理线程在持枪混合前发布本步瞄准角。
     * @param pitch 俯仰角，度，向上为正
     * @param yaw 相对机体的水平角，度，向左为正
     */
    public void setAimRotation(float pitch, float yaw) {
        aimPitch = pitch;
        aimYaw = yaw;
    }

    /**
     * 发布每 tick 位移。客户端主线程每 tick 从同步的 {@code DATA_VEL} 除以 tick 率得到。
     *
     * @param x X 分量 (m/tick)
     * @param y Y 分量 (m/tick)
     * @param z Z 分量 (m/tick)
     */
    public void setPositionDelta(float x, float y, float z) {
        this.positionDeltaX = x;
        this.positionDeltaY = y;
        this.positionDeltaZ = z;
    }

    /**
     * 发布动画体存在时长。客户端主线程每 tick 累加一个 tick 的长度。
     *
     * @param seconds 秒
     */
    public void setLifeTime(float seconds) {
        this.lifeTime = seconds;
    }

    /**
     * 表现层编排器先注入逻辑层与表现层共用的变量容器，再建立四台姿态机。
     * <p>
     * 注入的容器只在物理线程读写（逻辑层写、本类的绑定方法读），因此这里只发布引用本身。
     *
     * @param variables 变量容器
     */
    public void attachVariables(StateVariableContainer variables) {
        this.variables = variables;
    }

    // ==========================================
    // 运动与朝向
    // ==========================================

    /** 平滑水平速率（m/s），可直接控制转身和摆臂强度。 */
    @QueryBinding("ground_speed")
    public double queryGroundSpeed() {
        return groundSpeed;
    }

    /** 垂直速度 (m/s，正为上升)。内容包用它的符号区分上升与下落。 */
    @QueryBinding("vertical_speed")
    public double queryVerticalSpeed() {
        return verticalSpeed;
    }

    /** 局部 X 速度（m/s），向左为正，向右为负。 */
    @QueryBinding("local_speed_x")
    public double queryLocalSpeedX() {
        return localVelocity.x();
    }

    /** 局部 Y 速度（m/s），向上为正，含升降平台的竖直速度。 */
    @QueryBinding("local_speed_y")
    public double queryLocalSpeedY() {
        return localVelocity.y();
    }

    /** 局部 Z 速度（m/s），向前为正，倒退为负。 */
    @QueryBinding("local_speed_z")
    public double queryLocalSpeedZ() {
        return localVelocity.z();
    }

    /** 水平移动相对机头的夹角（度），前 0、左 +90、右 -90、后 180。低于停步阈值时方向归零。 */
    @QueryBinding("local_move_yaw")
    public double queryLocalMoveYaw() {
        var v = localVelocity;
        float stop = GaitSubGraphs.STOP_SPEED_THRESHOLD;
        if (v.x() * v.x() + v.z() * v.z() < stop * stop) return 0;
        float angle = (float) Math.toDegrees(Math.atan2(v.x(), v.z()));
        return angle == -180f ? 180f : angle;
    }

    /** 身体偏航角（度）。 */
    @QueryBinding("body_y_rotation")
    public double queryBodyYRotation() {
        return bodyYRotation;
    }

    /** YSM 偏航角速度（度/秒），右转为正，左转为负。根刚体转速已平滑，可直接用于动画。 */
    @QueryBinding("yaw_speed")
    public double queryYawSpeed() {
        return yawSpeed;
    }

    /** 轮足压弯量（度），右倾为正，2g 对应 45°，变化速率上限 150°/s。 */
    @QueryBinding(value = "drive_lean", namespace = "arms")
    public double queryDriveLean() {
        return driveLean;
    }

    /** 整机当前悬浮出力占总可用推力上限的比例 [0, 1]；非悬浮模式为 0。 */
    @QueryBinding(value = "hover_thrust", namespace = "arms")
    public double queryHoverThrust() {
        return hoverThrust;
    }

    /** 整机等效推力局部俯仰倾角（度），前倾（机头下压）为负、后仰抬头为正。 */
    @QueryBinding(value = "hover_tilt_pitch", namespace = "arms")
    public double queryHoverTiltPitch() {
        return hoverTiltPitch;
    }

    /** 整机等效推力局部横滚倾角（度），向右倾为正。 */
    @QueryBinding(value = "hover_tilt_roll", namespace = "arms")
    public double queryHoverTiltRoll() {
        return hoverTiltRoll;
    }

    /** 整机当前地效占比 [0, 1]；不在地效区为 0。 */
    @QueryBinding(value = "ground_effect", namespace = "arms")
    public double queryGroundEffect() {
        return groundEffect;
    }

    /** 整机当前有效竖直离地间隙（m）；探空或未探测时返回 -1。 */
    @QueryBinding(value = "ground_clearance", namespace = "arms")
    public double queryGroundClearance() {
        return Float.isFinite(groundClearance) ? groundClearance : -1.0;
    }

    /** 本部件当前悬浮出力占本件可用推力上限的比例 [0, 1]；未激活或受损时为 0。 */
    @QueryBinding(value = "hover_thrust", namespace = "local")
    public double queryLocalHoverThrust() {
        return localHoverThrust;
    }

    /** 本部件等效推力局部俯仰倾角（度），前倾（机头下压）为负、后仰抬头为正。 */
    @QueryBinding(value = "hover_tilt_pitch", namespace = "local")
    public double queryLocalHoverTiltPitch() {
        return localHoverTiltPitch;
    }

    /** 本部件等效推力局部横滚倾角（度），向右倾为正。 */
    @QueryBinding(value = "hover_tilt_roll", namespace = "local")
    public double queryLocalHoverTiltRoll() {
        return localHoverTiltRoll;
    }

    /** 本部件当前地效占比 [0, 1]。 */
    @QueryBinding(value = "ground_effect", namespace = "local")
    public double queryLocalGroundEffect() {
        return localGroundEffect;
    }

    // ==========================================
    // 头部
    // ==========================================

    /**
     * 观察目标相对机体的原始偏航（度）。偏航沿最短路径相对机体求解并向左为正，不做 ±85° 截断；
     * 竖直观察时水平投影为零，返回 0。Spark 读取 Bedrock 动画的 Y 旋转通道时取反，
     * 因此直接在 JSON 旋转通道中驱动向左转应写 {@code -arms.look_yaw}。
     */
    @QueryBinding(value = "look_yaw", namespace = "arms")
    public double queryLookYaw() {
        return lookYaw;
    }

    /**
     * 观察目标相对水平面的原始俯仰（度），向上为正，不叠加只转头时的回退衰减。
     * Spark 读取 Bedrock 动画的 X 旋转通道时取反，因此直接在 JSON 旋转通道中驱动抬头应写 {@code -arms.look_pitch}。
     */
    @QueryBinding(value = "look_pitch", namespace = "arms")
    public double queryLookPitch() {
        return lookPitch;
    }

    /** @return 持枪目标相对机体的偏航角（度，向左为正，范围 ±180°）。 */
    @QueryBinding(value = "aim_yaw", namespace = "arms")
    public double queryAimYaw() {
        return aimYaw;
    }

    /** @return 持枪目标相对水平面的俯仰角（度，向上为正，范围 ±90°）。 */
    @QueryBinding(value = "aim_pitch", namespace = "arms")
    public double queryAimPitch() {
        return aimPitch;
    }

    /** 头部俯仰（度）。 */
    @QueryBinding("head_x_rotation")
    public double queryHeadXRotation() {
        return headXRotation;
    }

    /** 头部相对身体偏航（度）。 */
    @QueryBinding("head_y_rotation")
    public double queryHeadYRotation() {
        return headYRotation;
    }

    /**
     * YSM 兼容的头部目标偏航（度）。由原始观察偏航派生，向左为正，量程限制在 ±85°；
     * 与基岩版 {@code query.head_x_rotation} / {@code query.head_y_rotation} 的原义分开。
     */
    @QueryBinding(value = "head_yaw", namespace = "ysm")
    public double queryYsmHeadYaw() {
        return Mth.clamp(lookYaw, -85f, 85f);
    }

    /** YSM 兼容的头部目标俯仰（度）。由原始观察俯仰派生，向上为正，量程限制在 ±90°。 */
    @QueryBinding(value = "head_pitch", namespace = "ysm")
    public double queryYsmHeadPitch() {
        return Mth.clamp(lookPitch, -90f, 90f);
    }

    // ==========================================
    // 位移与寿命
    // ==========================================

    /**
     * 每 tick 位移的分量 (m/tick)，世界系。
     * <p>
     * 内容是 {@code q.position_delta(0)}（X）与 {@code q.position_delta(2)}（Z）；越界轴返回 0。
     * 取 m/tick 而不是 m/s 的依据是用法的量纲：内容包把它与 {@code bone_pivot_abs('Root')/16}
     * 这类「格」量相加减（{@code bmpt_main.animation.json} 里 {@code v.head_forward_delta} 那一行），
     * 乘上内容侧系数 2.2 之后必须仍在格的量级上。
     *
     * @param axis 0=X、1=Y、2=Z
     * @return 该轴每 tick 位移 (m/tick)
     */
    @QueryBinding("position_delta")
    public double queryPositionDelta(int axis) {
        return switch (axis) {
            case 0 -> positionDeltaX;
            case 1 -> positionDeltaY;
            case 2 -> positionDeltaZ;
            default -> 0.0;
        };
    }

    /** 动画体存在时长（秒）。 */
    @QueryBinding("life_time")
    public double queryLifeTime() {
        return lifeTime;
    }

    // ==========================================
    // 逻辑状态（变量容器）
    // ==========================================

    /** 呈现线程读取飞行俯仰输入。
     * @return 归一化值 [-1,1]，抬头为正，飞行外为零
     */
    @QueryBinding("pitch_input")
    public double pitchInput() {
        return variables == null ? 0 : variables.get(MechaStateVariableKeys.FLIGHT_INPUT).getX();
    }

    /** 呈现线程读取飞行偏航输入。
     * @return 归一化值 [-1,1]，右转为正，飞行外为零
     */
    @QueryBinding("yaw_input")
    public double yawInput() {
        return variables == null ? 0 : variables.get(MechaStateVariableKeys.FLIGHT_INPUT).getY();
    }

    /** 呈现线程读取飞行滚转输入。
     * @return 归一化值 [-1,1]，右滚为正，飞行外为零
     */
    @QueryBinding("roll_input")
    public double rollInput() {
        return variables == null ? 0 : variables.get(MechaStateVariableKeys.FLIGHT_INPUT).getZ();
    }

    /** 与权威侧喷口授权共用的机构进度，未绑定时保持收拢。 */
    @QueryBinding("hover_deployment")
    public double hoverDeployment() {
        return variables == null ? 0 : variables.get(MechaStateVariableKeys.HOVER_DEPLOYMENT);
    }

    /** 已提交的整机运动模式，装配能力和输入意图各自独立。 */
    @QueryBinding("is_locomotion_mode")
    public double queryIsLocomotionMode(String name) {
        var vars = variables;
        return vars != null && vars.get(MechaStateVariableKeys.LOCOMOTION_MODE).molangName().equals(name) ? 1 : 0;
    }

    /** 当前是否处于探索模式。未注入变量时返回 0。 */
    @QueryBinding("is_explore_mode")
    public double queryIsExploreMode() {
        var vars = variables;
        return vars != null && vars.get(MechaStateVariableKeys.OPERATOR_MODE) == OperatorMode.EXPLORE ? 1 : 0;
    }

    /** 当前是否处于战斗模式。未注入变量时返回 0。 */
    @QueryBinding("is_combat_mode")
    public double queryIsCombatMode() {
        var vars = variables;
        return vars != null && vars.get(MechaStateVariableKeys.OPERATOR_MODE) == OperatorMode.COMBAT ? 1 : 0;
    }

    /** 按整机能力位查询。失去所有能力时返回零，即使最后的模式仍在用于选片。 */
    @QueryBinding("has_locomotion_mode")
    public double queryHasLocomotionMode(String name) {
        var vars = variables;
        var mode = LocomotionMode.fromMolangName(name);
        return vars != null && mode != null && mode.availableIn(vars.get(MechaStateVariableKeys.LOCOMOTION_MODES)) ? 1 : 0;
    }

    @QueryBinding("is_posture")
    public double queryIsPosture(String name) {
        var vars = variables;
        return vars != null && vars.get(MechaStateVariableKeys.POSTURE).molangName().equals(name) ? 1 : 0;
    }

    @QueryBinding("is_gait")
    public double queryIsGait(String name) {
        var vars = variables;
        return vars != null && vars.get(MechaStateVariableKeys.GAIT).molangName().equals(name) ? 1 : 0;
    }

    @QueryBinding("is_vertical")
    public double queryIsVertical(String name) {
        var vars = variables;
        return vars != null && vars.get(MechaStateVariableKeys.VERTICAL).molangName().equals(name) ? 1 : 0;
    }

    /**
     * 物理线程查询起跳、空中助推或缓降是否要求升力机构偏转。
     * @return 需要升力姿态时为 1，未绑定或未请求时为 0
     */
    @QueryBinding("is_jump_drive")
    public double queryIsJumpDrive() {
        return flag(MechaStateVariableKeys.JUMP_DRIVE);
    }

    /** 水中姿态。 */
    @QueryBinding("is_in_water")
    public double queryIsInWater() {
        return flag(MechaStateVariableKeys.IN_WATER_POSTURE);
    }

    /**
     * 蹲伏姿态。
     * <p>
     * 取逻辑层的姿态 one-hot（{@code IS_CROUCHING}）而不是快照里的蹲伏请求
     * （{@code TRY_CROUCH}）：内容包用这个名字问「机体是不是蹲着」，
     * 决定蹲姿的那条链是「按键 → posture」，重定向或强制姿态时两者会分叉。
     */
    @QueryBinding("is_sneaking")
    public double queryIsSneaking() {
        return flag(MechaStateVariableKeys.IS_CROUCHING);
    }

    /** 读一个布尔键：容器未注入或键为 false 时返回 0。 */
    private double flag(StateVariableKey<Boolean> key) {
        StateVariableContainer container = variables;
        if (container == null) return 0.0;
        return Boolean.TRUE.equals(container.get(key)) ? 1.0 : 0.0;
    }
}
