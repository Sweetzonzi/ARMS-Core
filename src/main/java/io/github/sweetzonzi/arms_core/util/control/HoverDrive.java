package io.github.sweetzonzi.arms_core.util.control;

import io.github.sweetzonzi.arms_core.common.control.attr.HoverDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverHorizontalAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.SkimDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;

import java.util.ArrayList;
import java.util.List;

/**
 * 悬浮驱动（{@code skim} 地效悬浮与 {@code hover} 自由悬浮）的纯数学求解器。
 *
 * <p>全部方法无世界与引擎依赖，输入输出采用机体局部坐标系（前 {@code +fwd}、右 {@code +right}、
 * 竖直向上 {@code +up}），国际单位制（N、m/s、m、kg、s），倾角单位为度：
 * <ul>
 *   <li>{@code tiltPitchDeg}：前倾（机头下压，对应向前推进）为负，后仰抬头为正；</li>
 *   <li>{@code tiltRollDeg}：向右倾（对应向右推进）为正，向左倾为负。</li>
 * </ul>
 *
 * <p>同时提供双端同源的轻量表现推算入口 {@link #estimatePresentation}，供客户端与服务端
 * 在零额外网络带宽下由速度、平滑加速度、离地间隙与部件属性推导整机 {@code arms.hover_*}
 * 与逐件 {@code local.hover_*}。
 */
public final class HoverDrive {

    /** 推力偏角一阶响应时间常数（s），用于解耦“倾角 ↔ 斜距地效”代数环。 */
    public static final double TILT_RESPONSE_SECONDS = 0.12;
    /** 自由悬浮松开升降键后的垂直定高响应时间常数（s）。 */
    public static final double VERTICAL_RESPONSE_SECONDS = 0.15;
    /** 地效悬浮垂向弹簧-阻尼固有响应时间（s）。 */
    public static final double SKIM_RESPONSE_SECONDS = 0.18;
    /** 地效悬浮垂向阻尼比。 */
    public static final double SKIM_DAMPING_RATIO = 0.85;
    /** 蹲伏请求时对标称悬浮高度的缩放比例。 */
    public static final double SKIM_CROUCH_HEIGHT_SCALE = 0.5;
    /** 世界海拔升限（ALTITUDE）下方的平滑衰减带宽度（m）。 */
    public static final double ALTITUDE_CEILING_FADE_BAND = 16.0;
    /** 相对离地高度升限（AGL）的顶部平滑衰减比例。 */
    public static final double AGL_CEILING_FADE_RATIO = 0.25;
    /** 与 {@link GroundDrive} 对齐的标准低速指数制动速率（1/s，μ=1 等效）。 */
    private static final double STANDARD_BRAKE_RATE = -Math.log(0.546) / 0.05;
    private static final float CREATIVE_WALK_SPEED = 4.5f;
    private static final float CREATIVE_CRUISE_SPEED = 9.0f;
    private static final float CREATIVE_SPRINT_SPEED = 18.0f;
    private static final float CREATIVE_CLIMB_SPEED = 6.0f;
    private static final float CREATIVE_HORIZONTAL_ACCEL = 40.0f;
    private static final float CREATIVE_VERTICAL_ACCEL = 32.0f;
    private static final double EPS = 1e-6;

    private HoverDrive() {
        throw new UnsupportedOperationException("公式类，不可实例化");
    }

    /**
     * 构造一份按当前质量与重力定标的创造模式虚拟悬浮源，直接并入 {@link #evaluateHover}。
     *
     * <p>{@code drag_limit = 0} 使创造源在超速时自动退出，与更高速的部件自由悬浮叠加时不拖后腿；
     * 爬升空载速度按当前推重比补偿，确保任意重力下满油门稳态爬升率保持 {@value #CREATIVE_CLIMB_SPEED} m/s。
     */
    public static HoverDriveAttr creativeSource(double mass, double gravity) {
        double safeMass = Math.max(mass, EPS);
        double safeGravity = Math.max(gravity, 0.0);
        float liftForce = (float) (safeMass * (safeGravity + CREATIVE_VERTICAL_ACCEL));
        float downForce = (float) (safeMass * Math.max(0.0, CREATIVE_VERTICAL_ACCEL - safeGravity));
        double twrFactor = CREATIVE_VERTICAL_ACCEL / (safeGravity + CREATIVE_VERTICAL_ACCEL);
        float climbSpeed = (float) (CREATIVE_CLIMB_SPEED / Math.sqrt(twrFactor));
        float horizForce = (float) (safeMass * CREATIVE_HORIZONTAL_ACCEL);
        var horiz = new HoverHorizontalAttr(horizForce, 0f,
                CREATIVE_WALK_SPEED, CREATIVE_CRUISE_SPEED, CREATIVE_SPRINT_SPEED,
                horizForce, 1.0f, 0f);
        return new HoverDriveAttr(liftForce, downForce, climbSpeed, CREATIVE_CLIMB_SPEED,
                Float.POSITIVE_INFINITY, HoverDriveAttr.CeilingMode.ALTITUDE, 0f, 0f, 1.0f, horiz);
    }

    /** 单个部件进入本步前的实际偏角状态（度）与可选实测斜距（m；NaN 表示由平面投影推导）。 */
    public record PartState(double tiltPitchDeg, double tiltRollDeg, double measuredPlumeDistance) {
        public static final PartState ZERO = new PartState(0.0, 0.0, Double.NaN);

        public PartState(double tiltPitchDeg, double tiltRollDeg) {
            this(tiltPitchDeg, tiltRollDeg, Double.NaN);
        }
    }

    /** 单个部件本步的求解产出，既供下一步递推倾角，也供部件级 {@code local.hover_*} 使用。 */
    public record PartOutput(
            double forceFwd,
            double forceRight,
            double forceUp,
            double nextTiltPitchDeg,
            double nextTiltRollDeg,
            double thrustRatio,
            double groundEffectRatio
    ) {
        public static final PartOutput ZERO = new PartOutput(0, 0, 0, 0, 0, 0, 0);
    }

    /** 整机级聚合表现量，供 {@code arms.hover_*} 查询使用。 */
    public record Telemetry(
            double thrustRatio,
            double tiltPitchDeg,
            double tiltRollDeg,
            double groundEffectRatio,
            double groundClearance
    ) {
        public static final Telemetry ZERO = new Telemetry(0, 0, 0, 0, Double.NaN);
    }

    /** 一次完整悬浮步进的产出。 */
    public record Result(
            double forceFwd,
            double forceRight,
            double forceUp,
            boolean supported,
            Telemetry telemetry,
            List<PartOutput> parts
    ) {
        public static Result empty(double clearance) {
            return new Result(0, 0, 0, false, new Telemetry(0, 0, 0, 0, clearance), List.of());
        }
    }

    // ═══════════════════════════════════════════════
    // 基础曲线与几何辅助
    // ═══════════════════════════════════════════════

    /**
     * 地效悬浮（{@code skim}）的承载倍率曲线：
     * <ul>
     *   <li>{@code d = h_0}（标称悬浮高）：恰为 {@code 1.0}，使作者填写的 {@code lift_force} 直接代表标称高处的额定托举力；</li>
     *   <li>{@code 0 ≤ d < h_0}（压低压缩区）：平滑增压至 {@code 1.5}，使适度重载的机体自然下沉到更低平衡高而非直接砸地；</li>
     *   <li>{@code h_0 < d < h_max}（外缘衰减区）：二次平滑衰减至 {@code 0.0}，偏转斜距变长或离地拉高时地效连续减弱。</li>
     * </ul>
     */
    public static double skimLiftScale(double distance, double hoverHeight, double maxHeight) {
        if (!Double.isFinite(distance) || maxHeight <= 0.0 || distance >= maxHeight) {
            return 0.0;
        }
        if (distance <= 0.0) {
            return 1.5;
        }
        if (distance <= hoverHeight) {
            double compress = 1.0 - distance / hoverHeight;
            return 1.0 + 0.5 * compress * compress;
        }
        double span = maxHeight - hoverHeight;
        if (span <= EPS) {
            return 0.0;
        }
        double ratio = 1.0 - (distance - hoverHeight) / span;
        return ratio * ratio;
    }

    /**
     * 二次平滑地效包络 {@code φ(d, h_max) = clamp(1 − d/h_max, 0, 1)²}，用于 {@code hover} 模式的 IGE 增升。
     * 在 {@code d = 0} 处为 1，在 {@code d ≥ h_max} 处值与一阶导数同时归零。
     */
    public static double groundEffectEnvelope(double distance, double maxDistance) {
        if (!Double.isFinite(distance) || maxDistance <= 0.0 || distance >= maxDistance) {
            return 0.0;
        }
        if (distance <= 0.0) {
            return 1.0;
        }
        double ratio = 1.0 - distance / maxDistance;
        return ratio * ratio;
    }

    /**
     * 实用升限衰减因子 {@code [0, 1]}。未设有限升限时恒为 1；到达升限时平滑归零。
     */
    public static double ceilingFactor(double currentHeight, double ceiling, HoverDriveAttr.CeilingMode mode) {
        if (!Double.isFinite(ceiling)) {
            return 1.0;
        }
        if (!Double.isFinite(currentHeight)) {
            // AGL 模式下探空意味着远高于任意有限升限。
            return mode == HoverDriveAttr.CeilingMode.AGL ? 0.0 : 1.0;
        }
        if (currentHeight >= ceiling) {
            return 0.0;
        }
        double band = mode == HoverDriveAttr.CeilingMode.AGL
                ? Math.max(ceiling * AGL_CEILING_FADE_RATIO, 1e-4)
                : ALTITUDE_CEILING_FADE_BAND;
        double start = ceiling - band;
        if (currentHeight <= start) {
            return 1.0;
        }
        double t = (ceiling - currentHeight) / band;
        return t * t * (3.0 - 2.0 * t);
    }

    /**
     * 由竖直离地高度、支撑面局部法线和当前实际偏角计算沿射流方向的平面斜距（m）。
     * 平地法线 {@code (0, 0, 1)} 时等价于 {@code h / cos θ}；射流平行或背离坡面时返回 {@link Double#POSITIVE_INFINITY}。
     */
    public static double obliqueDistance(double verticalClearance,
                                         double normalFwd, double normalRight, double normalUp,
                                         double tiltPitchDeg, double tiltRollDeg) {
        if (!Double.isFinite(verticalClearance)) {
            return Double.POSITIVE_INFINITY;
        }
        if (verticalClearance <= 0.0) {
            return 0.0;
        }
        double thetaDeg = Math.hypot(tiltPitchDeg, tiltRollDeg);
        if (thetaDeg <= 1e-6) {
            return verticalClearance;
        }
        double thetaRad = Math.toRadians(Math.min(thetaDeg, 89.0));
        double sinT = Math.sin(thetaRad);
        double cosT = Math.cos(thetaRad);
        // 射流方向与推力方向相反：前倾（pitch < 0）向前推，射流朝后下（dFwd < 0）；右倾（roll > 0）向右推，射流朝左下（dRight < 0）。
        double dFwd = (tiltPitchDeg / thetaDeg) * sinT;
        double dRight = -(tiltRollDeg / thetaDeg) * sinT;
        double dUp = -cosT;
        double denom = -(dFwd * normalFwd + dRight * normalRight + dUp * normalUp);
        if (denom <= 1e-4 || normalUp <= 1e-4) {
            return Double.POSITIVE_INFINITY;
        }
        return (verticalClearance * normalUp) / denom;
    }

    /** 单个部件在指定档位下的水平有符号力-速曲线求值。 */
    public static double signedHorizontalForce(double alongSpeed, double forceCap, HoverHorizontalAttr spec, Gait gait) {
        return signedHorizontalForce(alongSpeed, forceCap, spec.dragLimit(), spec, gait);
    }

    /** 单个部件在指定档位下的水平有符号力-速曲线求值（支持按水下效率缩放反拖上限）。 */
    public static double signedHorizontalForce(double alongSpeed, double forceCap, double dragLimit,
                                               HoverHorizontalAttr spec, Gait gait) {
        if (forceCap <= 0.0) {
            return 0.0;
        }
        double effective = Math.max(alongSpeed, 0.0);
        double noLoad = spec.noLoadSpeed(gait);
        double ratio = effective / noLoad;
        double raw = forceCap * (1.0 - ratio * ratio);
        return Math.min(Math.max(raw, -Math.max(0.0, dragLimit)), forceCap);
    }

    // ═══════════════════════════════════════════════
    // 地效悬浮（skim）
    // ═══════════════════════════════════════════════

    /**
     * 求解一步地效悬浮（{@code skim}）。
     *
     * @param attrs        完好连通的 {@code skim} 部件列表
     * @param states       各件步初偏角状态（长度与 {@code attrs} 相同；传空或不足时缺省取 {@link PartState#ZERO}）
     * @param weights      三档步态权重
     * @param hasMoveInput 是否有有效水平移动输入
     * @param dirFwd       移动意图局部前向分量（有输入时与 {@code dirRight} 共同构成单位向量）
     * @param dirRight     移动意图局部右向分量
     * @param crouching    是否处于压低悬浮高度请求
     * @param velFwd       相对支撑面的局部前向速度（m/s）
     * @param velRight     相对支撑面的局部右向速度（m/s）
     * @param velUp        相对支撑面的竖直速度（m/s，向上为正）
     * @param clearance    竖直离地间隙 {@code h}（m），无有效支撑面时传 {@link Double#NaN}
     * @param onWater      当前有效支撑面是否为水面
     * @param normalFwd    支撑面局部法线前向分量
     * @param normalRight  支撑面局部法线右向分量
     * @param normalUp     支撑面局部法线竖直分量
     * @param mass         整机连通质量（kg）
     * @param gravity      重力加速度（m/s²）
     * @param dt           物理步长（s）
     */
    public static Result evaluateSkim(
            List<SkimDriveAttr> attrs,
            List<PartState> states,
            double[] weights,
            boolean hasMoveInput,
            double dirFwd,
            double dirRight,
            boolean crouching,
            double velFwd,
            double velRight,
            double velUp,
            double clearance,
            boolean onWater,
            double normalFwd,
            double normalRight,
            double normalUp,
            double mass,
            double gravity,
            double dt
    ) {
        return evaluateSkim(attrs, states, weights, hasMoveInput, dirFwd, dirRight, crouching,
                velFwd, velRight, velUp, clearance, onWater, false,
                normalFwd, normalRight, normalUp, mass, gravity, dt);
    }

    /**
     * 求解一步地效悬浮（{@code skim}），支持浸水效率折减；浸入水中时忽略水面、仅对水底实体地形生效。
     */
    public static Result evaluateSkim(
            List<SkimDriveAttr> attrs,
            List<PartState> states,
            double[] weights,
            boolean hasMoveInput,
            double dirFwd,
            double dirRight,
            boolean crouching,
            double velFwd,
            double velRight,
            double velUp,
            double clearance,
            boolean onWater,
            boolean inWater,
            double normalFwd,
            double normalRight,
            double normalUp,
            double mass,
            double gravity,
            double dt
    ) {
        validateStepParams(mass, gravity, dt, weights);
        int n = attrs.size();
        if (n == 0) {
            return Result.empty(clearance);
        }

        double[] eff = new double[n];
        double[] axialCap = new double[n];
        double[] vertCap = new double[n];
        double[] geRatio = new double[n];
        double[] fUp = new double[n];
        double[] hTiltCap = new double[n];
        double[] indepHorizCap = new double[n];
        double[] dragCap = new double[n];
        double[] hCap = new double[n];
        double[] brakeCap = new double[n];
        HoverHorizontalAttr[] horiz = new HoverHorizontalAttr[n];

        double totalNominalLift = 0.0;
        for (int i = 0; i < n; i++) {
            SkimDriveAttr attr = attrs.get(i);
            horiz[i] = attr.horizontal();
            eff[i] = attr.efficiency(inWater);
            if (attr.providesLift() && eff[i] > 0.0 && (!onWater || (!inWater && attr.overWater()))) {
                totalNominalLift += attr.liftForce() * eff[i];
            }
        }

        double omega = 1.0 / SKIM_RESPONSE_SECONDS;
        double dampingCoeff = 2.0 * SKIM_DAMPING_RATIO * omega;
        boolean supported = false;
        double totalUp = 0.0;

        for (int i = 0; i < n; i++) {
            SkimDriveAttr attr = attrs.get(i);
            double partEff = eff[i];
            PartState state = partState(states, i);
            double pitch = clampAngle(state.tiltPitchDeg(), attr.horizontal().maxTiltAngle());
            double roll = clampAngle(state.tiltRollDeg(), attr.horizontal().maxTiltAngle());
            double thetaDeg = Math.min(Math.hypot(pitch, roll), attr.horizontal().maxTiltAngle());
            double cosT = Math.cos(Math.toRadians(thetaDeg));

            boolean surfaceValid = Double.isFinite(clearance) && (!onWater || (!inWater && attr.overWater()));
            if (attr.providesLift() && partEff > 0.0 && surfaceValid && clearance < attr.maxHeight()) {
                supported = true;
            }

            double dist = Double.isFinite(state.measuredPlumeDistance())
                    ? state.measuredPlumeDistance()
                    : obliqueDistance(clearance, normalFwd, normalRight, normalUp, pitch, roll);

            double liftScale = (attr.providesLift() && partEff > 0.0 && surfaceValid)
                    ? skimLiftScale(dist, attr.hoverHeight(), attr.maxHeight())
                    : 0.0;
            geRatio[i] = Math.clamp(liftScale, 0.0, 1.0);
            axialCap[i] = attr.liftForce() * partEff * liftScale;
            vertCap[i] = axialCap[i] * cosT;

            if (vertCap[i] > 0.0 && totalNominalLift > 0.0) {
                double mShare = mass * ((attr.liftForce() * partEff) / totalNominalLift);
                double targetH = attr.hoverHeight() * (crouching ? SKIM_CROUCH_HEIGHT_SCALE : 1.0);
                double dampingForce = -dampingCoeff * mShare * velUp;
                // 防止极大步长下阻尼项一步把垂速反向拉过零。
                if (velUp < 0.0) {
                    dampingForce = Math.min(dampingForce, mShare * (-velUp) / dt);
                } else if (velUp > 0.0) {
                    dampingForce = Math.max(dampingForce, -mShare * velUp / dt);
                }
                double desired;
                if (clearance <= targetH) {
                    desired = mShare * gravity + mShare * omega * omega * (targetH - clearance) + dampingForce;
                } else if (clearance < attr.maxHeight()) {
                    // 高于标称高度但在最大地效范围内：仅对下坠速度做气垫缓冲，不主动继续抬升。
                    desired = velUp < 0.0 ? Math.max(0.0, dampingForce) : 0.0;
                } else {
                    desired = 0.0;
                }
                fUp[i] = Math.clamp(desired, 0.0, vertCap[i]);
            }
            totalUp += fUp[i];

            hTiltCap[i] = computeTiltHorizontalCap(axialCap[i], fUp[i], attr.horizontal().maxTiltAngle());
            indepHorizCap[i] = attr.horizontal().maxForce() * partEff;
            dragCap[i] = attr.horizontal().dragLimit() * partEff;
            hCap[i] = indepHorizCap[i] + hTiltCap[i];
            brakeCap[i] = attr.horizontal().effectiveBrakeCap(hCap[i], partEff);
        }

        return finishHorizontalAndTelemetry(
                horiz, states, axialCap, fUp, hTiltCap, indepHorizCap, dragCap, hCap, brakeCap, geRatio,
                weights, hasMoveInput, dirFwd, dirRight, velFwd, velRight,
                mass, dt, totalUp, supported, clearance
        );
    }

    // ═══════════════════════════════════════════════
    // 自由悬浮（hover / VTOL）
    // ═══════════════════════════════════════════════

    /**
     * 求解一步自由悬浮（{@code hover}）。
     *
     * @param attrs        完好连通的 {@code hover} 部件列表
     * @param states       各件步初偏角状态
     * @param weights      三档步态权重
     * @param hasMoveInput 是否有有效水平移动输入
     * @param dirFwd       移动意图局部前向分量
     * @param dirRight     移动意图局部右向分量
     * @param liftInput    升降输入 {@code [-1, 1]}（正为爬升、0 为悬停、负为下降）
     * @param velFwd       局部前向速度（m/s）
     * @param velRight     局部右向速度（m/s）
     * @param velUp        竖直速度（m/s，向上为正）
     * @param worldY       当前世界高度 Y（m），供 {@code ALTITUDE} 升限使用
     * @param clearance    竖直离地间隙 {@code h}（m），无地面时传 {@link Double#NaN}；供 {@code AGL} 升限与 IGE 使用
     * @param normalFwd    下方支撑面局部法线前向分量
     * @param normalRight  下方支撑面局部法线右向分量
     * @param normalUp     下方支撑面局部法线竖直分量
     * @param mass         整机连通质量（kg）
     * @param gravity      重力加速度（m/s²）
     * @param dt           物理步长（s）
     */
    public static Result evaluateHover(
            List<HoverDriveAttr> attrs,
            List<PartState> states,
            double[] weights,
            boolean hasMoveInput,
            double dirFwd,
            double dirRight,
            double liftInput,
            double velFwd,
            double velRight,
            double velUp,
            double worldY,
            double clearance,
            double normalFwd,
            double normalRight,
            double normalUp,
            double mass,
            double gravity,
            double dt
    ) {
        return evaluateHover(attrs, states, weights, hasMoveInput, dirFwd, dirRight, liftInput,
                velFwd, velRight, velUp, worldY, clearance, false,
                normalFwd, normalRight, normalUp, mass, gravity, dt);
    }

    /**
     * 求解一步自由悬浮（{@code hover}），支持浸水效率折减（只折减各件出力上限，不改目标速度）。
     */
    public static Result evaluateHover(
            List<HoverDriveAttr> attrs,
            List<PartState> states,
            double[] weights,
            boolean hasMoveInput,
            double dirFwd,
            double dirRight,
            double liftInput,
            double velFwd,
            double velRight,
            double velUp,
            double worldY,
            double clearance,
            boolean inWater,
            double normalFwd,
            double normalRight,
            double normalUp,
            double mass,
            double gravity,
            double dt
    ) {
        validateStepParams(mass, gravity, dt, weights);
        int n = attrs.size();
        if (n == 0) {
            return Result.empty(clearance);
        }

        double clampedLift = Math.clamp(liftInput, -1.0, 1.0);
        double[] eff = new double[n];
        double[] axialCap = new double[n];
        double[] vertCap = new double[n];
        double[] downCap = new double[n];
        double[] geRatio = new double[n];
        double[] fUp = new double[n];
        double[] hTiltCap = new double[n];
        double[] indepHorizCap = new double[n];
        double[] dragCap = new double[n];
        double[] hCap = new double[n];
        double[] brakeCap = new double[n];
        HoverHorizontalAttr[] horiz = new HoverHorizontalAttr[n];

        double totalVertCap = 0.0;
        double totalDownCap = 0.0;
        double weightedDescent = 0.0;
        double descentWeightSum = 0.0;

        for (int i = 0; i < n; i++) {
            HoverDriveAttr attr = attrs.get(i);
            horiz[i] = attr.horizontal();
            double partEff = attr.efficiency(inWater);
            eff[i] = partEff;
            PartState state = partState(states, i);
            double pitch = clampAngle(state.tiltPitchDeg(), attr.horizontal().maxTiltAngle());
            double roll = clampAngle(state.tiltRollDeg(), attr.horizontal().maxTiltAngle());
            double thetaDeg = Math.min(Math.hypot(pitch, roll), attr.horizontal().maxTiltAngle());
            double cosT = Math.cos(Math.toRadians(thetaDeg));

            double refHeight = attr.ceilingMode() == HoverDriveAttr.CeilingMode.AGL ? clearance : worldY;
            double ceilScale = ceilingFactor(refHeight, attr.ceiling(), attr.ceilingMode());
            double freeLift = attr.liftForce() * partEff * ceilScale;

            double phi = 0.0;
            if (partEff > 0.0 && attr.groundEffectForce() > 0f && attr.groundEffectHeight() > 0f) {
                double dist = Double.isFinite(state.measuredPlumeDistance())
                        ? state.measuredPlumeDistance()
                        : obliqueDistance(clearance, normalFwd, normalRight, normalUp, pitch, roll);
                phi = groundEffectEnvelope(dist, attr.groundEffectHeight());
            }
            geRatio[i] = phi;

            axialCap[i] = freeLift + attr.groundEffectForce() * partEff * phi;
            vertCap[i] = axialCap[i] * cosT;
            downCap[i] = attr.downForce() * partEff;
            totalVertCap += vertCap[i];
            totalDownCap += downCap[i];

            double weight = vertCap[i] + downCap[i];
            if (weight > 0.0) {
                weightedDescent += weight * attr.descentSpeed();
                descentWeightSum += weight;
            }
        }

        double totalUp = 0.0;
        double alphaV = GearResponse.alpha(dt, VERTICAL_RESPONSE_SECONDS);

        if (clampedLift > EPS) {
            // 主动爬升：逐件平方力-速曲线求向上力，再与重力在积分中自然平衡。
            for (int i = 0; i < n; i++) {
                HoverDriveAttr attr = attrs.get(i);
                if (vertCap[i] <= 0.0) continue;
                double vTarget = attr.climbSpeed() * clampedLift;
                double vPos = Math.max(velUp, 0.0);
                double ratio = vPos / Math.max(vTarget, EPS);
                double force = Math.clamp(vertCap[i] * (1.0 - ratio * ratio), 0.0, vertCap[i]);
                fUp[i] = force;
                totalUp += force;
            }
        } else {
            // 悬停（liftInput == 0）或受控下降（liftInput < 0）：
            // 由目标垂速求总期望垂向力，再按各件可用垂向推力上限等比例分摊（统一油门比）。
            double targetVy = 0.0;
            if (clampedLift < -EPS && descentWeightSum > 0.0) {
                targetVy = clampedLift * (weightedDescent / descentWeightSum);
            }
            double desiredNetAccel = (targetVy - velUp) * alphaV / dt;
            double reqTotal = mass * (gravity + desiredNetAccel);
            double clampedTotal = Math.clamp(reqTotal, -totalDownCap, totalVertCap);
            totalUp = clampedTotal;
            if (clampedTotal > 0.0 && totalVertCap > 0.0) {
                double ratio = clampedTotal / totalVertCap;
                for (int i = 0; i < n; i++) {
                    fUp[i] = ratio * vertCap[i];
                }
            } else if (clampedTotal < 0.0 && totalDownCap > 0.0) {
                double ratio = (-clampedTotal) / totalDownCap;
                for (int i = 0; i < n; i++) {
                    fUp[i] = -ratio * downCap[i];
                }
            }
        }

        for (int i = 0; i < n; i++) {
            double upwardUsed = Math.max(0.0, fUp[i]);
            hTiltCap[i] = computeTiltHorizontalCap(axialCap[i], upwardUsed, horiz[i].maxTiltAngle());
            indepHorizCap[i] = horiz[i].maxForce() * eff[i];
            dragCap[i] = horiz[i].dragLimit() * eff[i];
            hCap[i] = indepHorizCap[i] + hTiltCap[i];
            brakeCap[i] = horiz[i].effectiveBrakeCap(hCap[i], eff[i]);
        }

        return finishHorizontalAndTelemetry(
                horiz, states, axialCap, fUp, hTiltCap, indepHorizCap, dragCap, hCap, brakeCap, geRatio,
                weights, hasMoveInput, dirFwd, dirRight, velFwd, velRight,
                mass, dt, totalUp, false, clearance
        );
    }

    // ═══════════════════════════════════════════════
    // 双端同源表现推算（零新增同步带宽）
    // ═══════════════════════════════════════════════

    /** 供双端表现层推算的统一部件摘要，避免将 {@code skim} 与 {@code hover} 逻辑复制两份。 */
    public record PresentationSpec(
            double liftForce,
            double hoverHeight,
            double maxGroundEffectDist,
            double groundEffectForce,
            boolean isSkim,
            boolean overWater,
            double underwaterEfficiency,
            double ceiling,
            HoverDriveAttr.CeilingMode ceilingMode,
            HoverHorizontalAttr horizontal
    ) {
        public static PresentationSpec fromSkim(SkimDriveAttr attr) {
            return new PresentationSpec(0.0, attr.hoverHeight(), attr.maxHeight(), attr.liftForce(),
                    true, attr.overWater(), attr.underwaterEfficiency(),
                    Float.POSITIVE_INFINITY, HoverDriveAttr.CeilingMode.ALTITUDE,
                    attr.horizontal());
        }

        public static PresentationSpec fromHover(HoverDriveAttr attr) {
            return new PresentationSpec(attr.liftForce(), 0.0, attr.groundEffectHeight(), attr.groundEffectForce(),
                    false, true, attr.underwaterEfficiency(),
                    attr.ceiling(), attr.ceilingMode(), attr.horizontal());
        }
    }

    /**
     * 双端同源本地推算：由权威速度、平滑净加速度、离地间隙与各完好部件属性推算整机 {@code arms.hover_*}
     * 与逐件 {@code local.hover_*}，不依赖远端按键输入，无需额外网络同步。
     *
     * @param specs        当前激活模式下完好连通的部件列表
     * @param prevStates   各件上一帧倾角状态
     * @param accelFwd     平滑后的局部前向净加速度（m/s²）
     * @param accelRight   平滑后的局部右向净加速度（m/s²）
     * @param accelUp      平滑后的竖直净加速度（m/s²）
     * @param velFwd       当前局部前向速度（m/s）
     * @param velRight     当前局部右向速度（m/s）
     * @param gait         当前步态（用于判定慢速部件是否已超速退出水平推进）
     * @param worldY       当前世界高度 Y（m）
     * @param clearance    当前竖直离地间隙 {@code h}（m），探空传 {@link Double#NaN}
     * @param onWater      下方表面是否为水面
     * @param mass         整机连通质量（kg）
     * @param gravity      重力加速度（m/s²）
     * @param dt           步长（s）
     */
    public static Result estimatePresentation(
            List<PresentationSpec> specs,
            List<PartState> prevStates,
            double accelFwd,
            double accelRight,
            double accelUp,
            double velFwd,
            double velRight,
            Gait gait,
            double worldY,
            double clearance,
            boolean onWater,
            double mass,
            double gravity,
            double dt
    ) {
        return estimatePresentation(specs, prevStates, accelFwd, accelRight, accelUp,
                velFwd, velRight, gait, worldY, clearance, onWater, false, mass, gravity, dt);
    }

    /** 双端同源本地推算（支持浸水效率折减，浸入水中时忽略水面）。 */
    public static Result estimatePresentation(
            List<PresentationSpec> specs,
            List<PartState> prevStates,
            double accelFwd,
            double accelRight,
            double accelUp,
            double velFwd,
            double velRight,
            Gait gait,
            double worldY,
            double clearance,
            boolean onWater,
            boolean inWater,
            double mass,
            double gravity,
            double dt
    ) {
        if (specs.isEmpty() || mass <= 0.0 || dt <= 0.0) {
            return Result.empty(clearance);
        }
        int n = specs.size();
        double[] eff = new double[n];
        double[] axialCap = new double[n];
        double[] vertCap = new double[n];
        double[] geRatio = new double[n];
        double[] fUp = new double[n];
        double[] hTiltCap = new double[n];
        double[] indepHorizCap = new double[n];
        double[] dragCap = new double[n];
        double[] hCap = new double[n];
        double[] hActiveWeight = new double[n];
        HoverHorizontalAttr[] horiz = new HoverHorizontalAttr[n];

        double totalVertCap = 0.0;
        for (int i = 0; i < n; i++) {
            PresentationSpec spec = specs.get(i);
            horiz[i] = spec.horizontal();
            double partEff = inWater ? spec.underwaterEfficiency() : 1.0;
            eff[i] = partEff;
            PartState state = partState(prevStates, i);
            double pitch = clampAngle(state.tiltPitchDeg(), spec.horizontal().maxTiltAngle());
            double roll = clampAngle(state.tiltRollDeg(), spec.horizontal().maxTiltAngle());
            double thetaDeg = Math.min(Math.hypot(pitch, roll), spec.horizontal().maxTiltAngle());
            double cosT = Math.cos(Math.toRadians(thetaDeg));

            double freeLift = 0.0;
            if (!spec.isSkim()) {
                double refH = spec.ceilingMode() == HoverDriveAttr.CeilingMode.AGL ? clearance : worldY;
                freeLift = spec.liftForce() * partEff * ceilingFactor(refH, spec.ceiling(), spec.ceilingMode());
            }
            boolean geValid = partEff > 0.0 && spec.groundEffectForce() > 0.0 && spec.maxGroundEffectDist() > 0.0
                    && Double.isFinite(clearance) && (!onWater || (!inWater && spec.overWater()));
            double liftScale = 0.0;
            if (geValid) {
                double dist = obliqueDistance(clearance, 0.0, 0.0, 1.0, pitch, roll);
                liftScale = spec.isSkim()
                        ? skimLiftScale(dist, spec.hoverHeight(), spec.maxGroundEffectDist())
                        : groundEffectEnvelope(dist, spec.maxGroundEffectDist());
            }
            geRatio[i] = Math.clamp(liftScale, 0.0, 1.0);
            axialCap[i] = freeLift + spec.groundEffectForce() * partEff * liftScale;
            vertCap[i] = axialCap[i] * cosT;
            totalVertCap += vertCap[i];
        }

        // 反推垂向推进力并按整机垂向能力裁剪（抑制碰撞/爆炸尖峰）。
        double estVertTotal = Math.clamp(mass * Math.max(0.0, accelUp + gravity), 0.0, totalVertCap);
        if (estVertTotal > 0.0 && totalVertCap > 0.0) {
            double ratio = estVertTotal / totalVertCap;
            for (int i = 0; i < n; i++) {
                fUp[i] = ratio * vertCap[i];
            }
        }

        double estHorizFwd = mass * accelFwd;
        double estHorizRight = mass * accelRight;
        double estHorizMag = Math.hypot(estHorizFwd, estHorizRight);
        double dirFwd = estHorizMag > EPS ? estHorizFwd / estHorizMag : 0.0;
        double dirRight = estHorizMag > EPS ? estHorizRight / estHorizMag : 0.0;
        double speedAlongAccel = velFwd * dirFwd + velRight * dirRight;
        Gait effectiveGait = (gait == Gait.CREEP || gait == Gait.SPRINT) ? gait : Gait.JOG;

        double totalHorizCap = 0.0;
        double totalActiveWeight = 0.0;
        for (int i = 0; i < n; i++) {
            hTiltCap[i] = computeTiltHorizontalCap(axialCap[i], fUp[i], horiz[i].maxTiltAngle());
            indepHorizCap[i] = horiz[i].maxForce() * eff[i];
            dragCap[i] = horiz[i].dragLimit() * eff[i];
            hCap[i] = indepHorizCap[i] + hTiltCap[i];
            totalHorizCap += hCap[i];
            // 沿加速方向已经超速退出的部件不参与顺向推力分摊，体现快慢混装差异。
            double activeCap = speedAlongAccel > 0.0
                    ? Math.max(0.0, signedHorizontalForce(speedAlongAccel, hCap[i], dragCap[i], horiz[i], effectiveGait))
                    : horiz[i].effectiveBrakeCap(hCap[i], eff[i]);
            hActiveWeight[i] = activeCap;
            totalActiveWeight += activeCap;
        }

        if (estHorizMag > totalHorizCap && estHorizMag > EPS) {
            double scale = totalHorizCap / estHorizMag;
            estHorizFwd *= scale;
            estHorizRight *= scale;
            estHorizMag = totalHorizCap;
        }

        double alphaTilt = GearResponse.alpha(dt, TILT_RESPONSE_SECONDS);
        List<PartOutput> outputs = new ArrayList<>(n);
        double sumThrustNum = 0.0;
        double sumThrustDen = 0.0;
        double sumPitchNum = 0.0;
        double sumRollNum = 0.0;
        double sumTiltWeight = 0.0;
        double sumGeNum = 0.0;
        double sumGeDen = 0.0;

        for (int i = 0; i < n; i++) {
            double share = totalActiveWeight > EPS ? (hActiveWeight[i] / totalActiveWeight)
                    : (totalHorizCap > EPS ? hCap[i] / totalHorizCap : 0.0);
            double pf = estHorizFwd * share;
            double pr = estHorizRight * share;
            double pm = Math.hypot(pf, pr);
            if (pm > hCap[i] && pm > EPS) {
                double s = hCap[i] / pm;
                pf *= s;
                pr *= s;
            }
            PartOutput out = buildPartOutput(
                    horiz[i], partState(prevStates, i), axialCap[i], fUp[i], hTiltCap[i], indepHorizCap[i], hCap[i],
                    pf, pr, geRatio[i], alphaTilt
            );
            outputs.add(out);

            double maxPartTotal = Math.hypot(axialCap[i], indepHorizCap[i]);
            if (maxPartTotal > EPS) {
                sumThrustNum += out.thrustRatio() * maxPartTotal;
                sumThrustDen += maxPartTotal;
            }
            double tw = Math.max(0.0, fUp[i]);
            if (tw > EPS) {
                sumPitchNum += out.nextTiltPitchDeg() * tw;
                sumRollNum += out.nextTiltRollDeg() * tw;
                sumTiltWeight += tw;
            }
            double effGeForce = specs.get(i).groundEffectForce() * eff[i];
            if (effGeForce > 0.0) {
                sumGeNum += geRatio[i] * effGeForce;
                sumGeDen += effGeForce;
            }
        }

        Telemetry telemetry = new Telemetry(
                sumThrustDen > EPS ? Math.clamp(sumThrustNum / sumThrustDen, 0.0, 1.0) : 0.0,
                sumTiltWeight > EPS ? sumPitchNum / sumTiltWeight : 0.0,
                sumTiltWeight > EPS ? sumRollNum / sumTiltWeight : 0.0,
                sumGeDen > EPS ? Math.clamp(sumGeNum / sumGeDen, 0.0, 1.0) : 0.0,
                clearance
        );
        return new Result(estHorizFwd, estHorizRight, estVertTotal, false, telemetry, List.copyOf(outputs));
    }

    // ═══════════════════════════════════════════════
    // 内部共享求解步骤
    // ═══════════════════════════════════════════════

    private static Result finishHorizontalAndTelemetry(
            HoverHorizontalAttr[] horiz,
            List<PartState> states,
            double[] axialCap,
            double[] fUp,
            double[] hTiltCap,
            double[] indepHorizCap,
            double[] dragCap,
            double[] hCap,
            double[] brakeCap,
            double[] geRatio,
            double[] weights,
            boolean hasMoveInput,
            double dirFwd,
            double dirRight,
            double velFwd,
            double velRight,
            double mass,
            double dt,
            double totalUp,
            boolean supported,
            double clearance
    ) {
        int n = horiz.length;
        double totalHorizCap = 0.0;
        double totalBrakeCap = 0.0;
        for (int i = 0; i < n; i++) {
            totalHorizCap += hCap[i];
            totalBrakeCap += brakeCap[i];
        }

        double speedMag = Math.hypot(velFwd, velRight);
        double assistWeight = brakeAssistWeight(horiz, hCap, brakeCap, totalHorizCap, totalBrakeCap,
                speedMag, hasMoveInput);

        double execFwd = 0.0;
        double execRight = 0.0;
        double[] partDriveAlong = new double[n];
        double sumDriveAlong = 0.0;
        double execAlong = 0.0;
        double execSide = 0.0;
        double sideFwd = -dirRight;
        double sideRight = dirFwd;

        if (hasMoveInput && totalHorizCap > EPS) {
            double dirLen = Math.hypot(dirFwd, dirRight);
            double uf = dirLen > EPS ? dirFwd / dirLen : 0.0;
            double ur = dirLen > EPS ? dirRight / dirLen : 0.0;
            sideFwd = -ur;
            sideRight = uf;
            double vAlong = velFwd * uf + velRight * ur;
            double vSide = velFwd * sideFwd + velRight * sideRight;

            for (int i = 0; i < n; i++) {
                if (hCap[i] <= 0.0) continue;
                double partBlended = 0.0;
                for (int g = 0; g < weights.length; g++) {
                    if (weights[g] == 0.0) continue;
                    partBlended += weights[g] * signedHorizontalForce(vAlong, hCap[i], dragCap[i], horiz[i], GearResponse.GEARS.get(g));
                }
                partDriveAlong[i] = partBlended;
                sumDriveAlong += partBlended;
            }

            double baseSide = -Math.copySign(Math.min(totalBrakeCap, mass * Math.abs(vSide) / dt), vSide);
            double reqMag = Math.hypot(sumDriveAlong, baseSide);
            double scale = reqMag > totalHorizCap ? totalHorizCap / reqMag : 1.0;
            execAlong = sumDriveAlong * scale;
            double scaledSide = baseSide * scale;
            // 低速侧向辅助（仅在有制动能力时启用，保持 brake_force=0 可纯侧滑）。
            double assistedSide = totalBrakeCap > EPS
                    ? assistBrake(Math.abs(scaledSide), Math.abs(vSide), assistWeight, mass, dt)
                    : Math.abs(scaledSide);
            execSide = -Math.copySign(assistedSide, vSide);

            execFwd = execAlong * uf + execSide * sideFwd;
            execRight = execAlong * ur + execSide * sideRight;
            dirFwd = uf;
            dirRight = ur;
        } else if (!hasMoveInput && totalBrakeCap > EPS && speedMag > EPS) {
            double baseBrake = Math.min(totalBrakeCap, mass * speedMag / dt);
            double assisted = assistBrake(baseBrake, speedMag, assistWeight, mass, dt);
            execFwd = -(velFwd / speedMag) * assisted;
            execRight = -(velRight / speedMag) * assisted;
        }

        double alphaTilt = GearResponse.alpha(dt, TILT_RESPONSE_SECONDS);
        List<PartOutput> outputs = new ArrayList<>(n);
        double sumThrustNum = 0.0;
        double sumThrustDen = 0.0;
        double sumPitchNum = 0.0;
        double sumRollNum = 0.0;
        double sumTiltWeight = 0.0;
        double sumGeNum = 0.0;
        double sumGeDen = 0.0;

        for (int i = 0; i < n; i++) {
            double pf;
            double pr;
            if (hasMoveInput && totalHorizCap > EPS) {
                double alongShare;
                if (Math.abs(sumDriveAlong) > EPS) {
                    alongShare = execAlong * (partDriveAlong[i] / sumDriveAlong);
                } else {
                    alongShare = partDriveAlong[i];
                }
                double sideShare = totalBrakeCap > EPS ? execSide * (brakeCap[i] / totalBrakeCap) : 0.0;
                pf = alongShare * dirFwd + sideShare * sideFwd;
                pr = alongShare * dirRight + sideShare * sideRight;
            } else if (!hasMoveInput && totalBrakeCap > EPS) {
                double share = brakeCap[i] / totalBrakeCap;
                pf = execFwd * share;
                pr = execRight * share;
            } else {
                pf = 0.0;
                pr = 0.0;
            }
            double pm = Math.hypot(pf, pr);
            if (pm > hCap[i] && pm > EPS) {
                double s = hCap[i] / pm;
                pf *= s;
                pr *= s;
            }

            PartOutput out = buildPartOutput(
                    horiz[i], partState(states, i), axialCap[i], fUp[i], hTiltCap[i], indepHorizCap[i], hCap[i],
                    pf, pr, geRatio[i], alphaTilt
            );
            outputs.add(out);

            double maxPartTotal = Math.hypot(axialCap[i], indepHorizCap[i]);
            if (maxPartTotal > EPS) {
                sumThrustNum += out.thrustRatio() * maxPartTotal;
                sumThrustDen += maxPartTotal;
            }
            double tw = Math.max(0.0, fUp[i]);
            if (tw > EPS) {
                sumPitchNum += out.nextTiltPitchDeg() * tw;
                sumRollNum += out.nextTiltRollDeg() * tw;
                sumTiltWeight += tw;
            }
            if (geRatio[i] > 0.0 || axialCap[i] > 0.0) {
                sumGeNum += geRatio[i] * Math.max(axialCap[i], 1.0);
                sumGeDen += Math.max(axialCap[i], 1.0);
            }
        }

        Telemetry telemetry = new Telemetry(
                sumThrustDen > EPS ? Math.clamp(sumThrustNum / sumThrustDen, 0.0, 1.0) : 0.0,
                sumTiltWeight > EPS ? sumPitchNum / sumTiltWeight : 0.0,
                sumTiltWeight > EPS ? sumRollNum / sumTiltWeight : 0.0,
                sumGeDen > EPS ? Math.clamp(sumGeNum / sumGeDen, 0.0, 1.0) : 0.0,
                clearance
        );
        return new Result(execFwd, execRight, totalUp, supported, telemetry, List.copyOf(outputs));
    }

    private static PartOutput buildPartOutput(
            HoverHorizontalAttr horiz,
            PartState prevState,
            double axialCap,
            double fUp,
            double hTiltCap,
            double indepHorizCap,
            double hCap,
            double partFwd,
            double partRight,
            double geRatio,
            double alphaTilt
    ) {
        double tiltFraction = hCap > EPS ? (hTiltCap / hCap) : 0.0;
        double tiltFwd = partFwd * tiltFraction;
        double tiltRight = partRight * tiltFraction;
        double tiltHorizMag = Math.hypot(tiltFwd, tiltRight);

        double targetPitch = 0.0;
        double targetRoll = 0.0;
        if (horiz.maxTiltAngle() > 0f && fUp > 1e-4 && tiltHorizMag > EPS) {
            double rawDeg = Math.toDegrees(Math.atan2(tiltHorizMag, fUp));
            double clampedDeg = Math.min(rawDeg, horiz.maxTiltAngle());
            // 前向加速对应前倾（pitch < 0），右向加速对应右倾（roll > 0）。
            targetPitch = -(tiltFwd / tiltHorizMag) * clampedDeg;
            targetRoll = (tiltRight / tiltHorizMag) * clampedDeg;
        }

        double prevPitch = clampAngle(prevState.tiltPitchDeg(), horiz.maxTiltAngle());
        double prevRoll = clampAngle(prevState.tiltRollDeg(), horiz.maxTiltAngle());
        double nextPitch = prevPitch + alphaTilt * (targetPitch - prevPitch);
        double nextRoll = prevRoll + alphaTilt * (targetRoll - prevRoll);
        double nextMag = Math.hypot(nextPitch, nextRoll);
        if (nextMag > horiz.maxTiltAngle() && nextMag > EPS) {
            double s = horiz.maxTiltAngle() / nextMag;
            nextPitch *= s;
            nextRoll *= s;
        }

        double actualAxial = Math.hypot(Math.abs(fUp), tiltHorizMag);
        double indepMag = Math.hypot(partFwd - tiltFwd, partRight - tiltRight);
        double maxTotal = Math.hypot(axialCap, indepHorizCap);
        double actualTotal = Math.hypot(actualAxial, indepMag);
        double thrustRatio = maxTotal > EPS ? Math.clamp(actualTotal / maxTotal, 0.0, 1.0) : 0.0;

        return new PartOutput(partFwd, partRight, fUp, nextPitch, nextRoll, thrustRatio, geRatio);
    }

    /** 推力球与最大倾角锥共同导出的可偏转水平推力上限（N）。 */
    public static double computeTiltHorizontalCap(double axialCap, double verticalUsed, double maxTiltAngleDeg) {
        if (maxTiltAngleDeg <= 0.0 || axialCap <= 0.0 || verticalUsed <= 0.0) {
            return 0.0;
        }
        double byBall = Math.sqrt(Math.max(0.0, axialCap * axialCap - verticalUsed * verticalUsed));
        double byCone = verticalUsed * Math.tan(Math.toRadians(maxTiltAngleDeg));
        return Math.min(byBall, byCone);
    }

    private static double brakeAssistWeight(HoverHorizontalAttr[] horiz,
                                            double[] hCap,
                                            double[] brakeCap,
                                            double totalHorizCap,
                                            double totalBrakeCap,
                                            double speed,
                                            boolean hasMoveInput) {
        double denom = hasMoveInput ? totalHorizCap : totalBrakeCap;
        if (denom <= EPS) {
            return 0.0;
        }
        double weighted = 0.0;
        for (int i = 0; i < horiz.length; i++) {
            double w = hasMoveInput ? hCap[i] : brakeCap[i];
            if (w <= 0.0) continue;
            double ratio = speed / horiz[i].jogSpeed();
            double sq = ratio * ratio;
            weighted += w * horiz[i].brakeAssist() * Math.exp(-sq * sq);
        }
        return Math.min(weighted / denom, 1.0);
    }

    private static double assistBrake(double base, double controlledSpeed, double weight, double mass, double dt) {
        if (weight <= 0.0 || controlledSpeed <= 0.0) {
            return base;
        }
        double fraction = -Math.expm1(-STANDARD_BRAKE_RATE * dt);
        double exponential = mass * fraction * controlledSpeed / dt;
        return base + weight * (exponential - base);
    }

    private static PartState partState(List<PartState> states, int index) {
        return states != null && index < states.size() && states.get(index) != null
                ? states.get(index) : PartState.ZERO;
    }

    private static double clampAngle(double deg, double maxDeg) {
        if (!Double.isFinite(deg) || maxDeg <= 0.0) return 0.0;
        return Math.clamp(deg, -maxDeg, maxDeg);
    }

    private static void validateStepParams(double mass, double gravity, double dt, double[] weights) {
        if (!Double.isFinite(mass) || mass <= 0.0) {
            throw new IllegalArgumentException("质量必须为有限正数，实际为 " + mass);
        }
        if (!Double.isFinite(gravity) || gravity < 0.0) {
            throw new IllegalArgumentException("重力必须为有限非负数，实际为 " + gravity);
        }
        if (!Double.isFinite(dt) || dt <= 0.0) {
            throw new IllegalArgumentException("步长必须为有限正数，实际为 " + dt);
        }
        if (weights == null || weights.length != GearResponse.GEARS.size()) {
            throw new IllegalArgumentException("档位权重长度必须是 " + GearResponse.GEARS.size());
        }
    }
}
