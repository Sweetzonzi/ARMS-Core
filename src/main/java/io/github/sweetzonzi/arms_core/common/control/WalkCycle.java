package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.util.control.GaitAnalysis.Stance;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2f;

import java.util.List;

/**
 * 一套装配在一个 WALK 动画片段中的原速步态，供相同素体共享。
 *
 * @param period 动画完整循环的时长（s）
 * @param naturalSpeed 各脚支撑期自然速度的算术平均值（m/s），用于估算播放倍率
 * @param feet 参与 WALK 的各脚轨迹，所有脚按同一组相位采样
 */
public record WalkCycle(float period, float naturalSpeed, List<Foot> feet) {
    public WalkCycle {
        feet = List.copyOf(feet);
    }

    private static final float MIN_RATE = 0.35f;
    private static final float MAX_RATE = 2f;
    /** 惯性减速（DRIFT）时开始收缩步幅的速度比阈值（相对自然速度），高于该值保持满步幅平滑衔接。 */
    static final float DRIFT_STRIDE_REFERENCE = 0.75f;
    /** 超速达到步频上限后允许的步幅微扩上限，防止腿链拉直穿帮。 */
    static final float MAX_STRIDE_SCALE = 1.15f;
    /** 单次摆动预测允许外推的最大偏航转角（rad），避免瞬间角冲击外推多圈。 */
    static final float MAX_PREDICT_TURN = (float) (Math.PI * 0.5);

    /**
     * @param groundSpeed 相对支撑面的平滑水平速率（m/s）
     * @return 原片播放倍率。低速顶墙时保持踏步，短步幅片段和外力冲击限制最高步频。
     */
    public float playbackRate(double groundSpeed) {
        return playbackRate(groundSpeed, true);
    }

    /**
     * @param groundSpeed 相对支撑面的平滑水平速率（m/s）
     * @param activeMove  是否有主动移动输入；有输入低速保留 {@link #MIN_RATE} 踏步，
     *                    松键减速（{@code DRIFT}）允许倍率随实速降至 0 定格步相
     */
    public float playbackRate(double groundSpeed, boolean activeMove) {
        if (!Double.isFinite(groundSpeed) || groundSpeed < 0 || !Float.isFinite(naturalSpeed)
                || naturalSpeed <= 0f) return 1f;
        float minRate = activeMove ? MIN_RATE : 0f;
        return (float) Math.clamp(groundSpeed / naturalSpeed, minRate, MAX_RATE);
    }

    /**
     * 与 {@link #playbackRate(double, boolean)} 配套的摆动步幅缩放系数（以静立 {@code restOffset} 为中心）。
     * <ul>
     *   <li>主动移动常规速度段（{@code 0.35 ~ 2.0 × naturalSpeed}）恒为 {@code 1.0}，完整保留美术原片步幅；</li>
     *   <li>主动低速起步或顶墙（{@code < 0.35 × naturalSpeed}）按 {@code ratio / MIN_RATE} 收缩向 0，
     *       满足 {@code walkRate × strideScale = ratio}，消除原地大步空蹬；</li>
     *   <li>松键减速（{@code DRIFT}）随速度低于 {@link #DRIFT_STRIDE_REFERENCE} 平滑收缩向 0，
     *       让半空摆动脚顺势收短落回身下；</li>
     *   <li>超速超过 {@link #MAX_RATE} 时在安全余量内温和微扩至多 {@link #MAX_STRIDE_SCALE}。</li>
     * </ul>
     */
    public float strideScale(double groundSpeed, boolean activeMove) {
        if (!Double.isFinite(groundSpeed) || groundSpeed < 0 || !Float.isFinite(naturalSpeed)
                || naturalSpeed <= 0f) return 1f;
        double ratio = groundSpeed / naturalSpeed;
        if (!activeMove) {
            return (float) Math.clamp(ratio / DRIFT_STRIDE_REFERENCE, 0.0, 1.0);
        }
        if (ratio < MIN_RATE) {
            return (float) Math.clamp(ratio / MIN_RATE, 0.0, 1.0);
        }
        if (ratio > MAX_RATE) {
            return (float) Math.clamp(ratio / MAX_RATE, 1.0, MAX_STRIDE_SCALE);
        }
        return 1f;
    }

    /** 按自然速度前进时，同一脚两次落地之间的行程（m）。 */
    public float stride() { return period * naturalSpeed; }

    /** 按髋部挂点名查单脚轨迹，未匹配时返回空。 */
    public @Nullable Foot foot(String hip) {
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            if (foot.hip().equals(hip)) return foot;
        }
        return null;
    }

    /**
     * 按剩余步相预测直线行走的落点。步频跟随速度时，根的剩余行程约等于整周期行程乘剩余相位。
     * 到达倍率上下限时这个比例失效，按当前速度和剩余时间外推。
     *
     * @param foot 当前片段内的一只脚
     * @param phase 本步动画采样后的归一化相位，范围 {@code [0, 1)}
     * @param rate 该片段实际播放倍率
     * @param yaw 控制器偏航（rad），零时面向世界 +Z
     * @param vx 相对支撑面的世界 X 速度（m/s）
     * @param vz 相对支撑面的世界 Z 速度（m/s）
     * @param offset 输出相对于该步相对应的根质心的世界 X、Z 偏移（m），失败时保持原值
     * @return 预计距落地的秒数。支撑期、静止或输入无效时返回 {@link Float#NaN}
     */
    public float predictLanding(Foot foot, float phase, float rate, float yaw, float vx, float vz, Vector2f offset) {
        return predictLanding(foot, phase, rate, 1f, yaw, vx, vz, offset);
    }

    /**
     * 按剩余步相与沿坡弧长倍率预测直线行走的落点。
     * 在斜坡与楼梯上步频按 3D 沿坡速度推进，水平剩余行程相应除以 {@code pathScale}（即乘 {@code cos θ}）。
     */
    public float predictLanding(Foot foot, float phase, float rate, float pathScale, float yaw,
                                float vx, float vz, Vector2f offset) {
        return predictLanding(foot, phase, rate, pathScale, 1f, 0f, 0f, yaw, vx, vz, offset);
    }

    /**
     * 按剩余步相、沿坡弧长倍率与步幅缩放预测直线行走的落点。
     * 落地局部偏移以静立站位 {@code (restX, restZ)} 为中心按 {@code strideScale} 缩放，
     * 保证步幅缩放时楼梯预测落点与实际脚落点一致。
     */
    public float predictLanding(Foot foot, float phase, float rate, float pathScale,
                                float strideScale, float restX, float restZ,
                                float yaw, float vx, float vz, Vector2f offset) {
        return predictLanding(foot, phase, rate, pathScale, strideScale, restX, restZ,
                yaw, 0f, vx, vz, offset);
    }

    /**
     * 按剩余步相、沿坡弧长倍率、步幅缩放与绕 Y 轴角速度预测平面刚体运动的落点。
     * <p>
     * {@code yawRate}（rad/s，右转为正、左转为负，与 {@code yaw} 增向一致）非零时，
     * 根位移按恒曲率圆弧积分外推，落地局部偏移按预计落地偏航 {@code yaw + yawRate × seconds} 旋转，
     * 使弯道行走时外侧腿自然展长步幅、内侧腿自然收短步幅；{@code yawRate = 0} 时退化为直线预测。
     */
    public float predictLanding(Foot foot, float phase, float rate, float pathScale,
                                float strideScale, float restX, float restZ,
                                float yaw, float yawRate, float vx, float vz, Vector2f offset) {
        if (!(phase >= 0f && phase < 1f && rate > 0f && pathScale >= 1f)
                || !Float.isFinite(rate) || !Float.isFinite(pathScale) || !Float.isFinite(yaw)) {
            return Float.NaN;
        }
        var stance = foot.stance();
        float remaining = stance.landingPhase() - phase;
        if (remaining < 0f) remaining += 1f;
        if (remaining == 0f || remaining > 1f - stance.fraction()) return Float.NaN;
        float speed = (float) Math.hypot(vx, vz);
        float omega = Float.isFinite(yawRate) ? yawRate : 0f;
        boolean hasLinear = speed > 0f && Float.isFinite(speed);
        boolean hasTurn = Math.abs(omega) > 1e-4f;
        if (!hasLinear && !hasTurn) return Float.NaN;

        float seconds = remaining * period / rate;
        float turnAngle = Math.clamp(omega * seconds, -MAX_PREDICT_TURN, MAX_PREDICT_TURN);
        float rootDx = 0f;
        float rootDz = 0f;
        if (hasLinear) {
            float scale = rate <= MIN_RATE || rate >= MAX_RATE ? seconds : remaining * stride() / (speed * pathScale);
            if (Math.abs(turnAngle) < 1e-4f) {
                rootDx = vx * scale;
                rootDz = vz * scale;
            } else {
                float sinc = (float) (Math.sin(turnAngle) / turnAngle);
                float cosc = (float) ((1.0 - Math.cos(turnAngle)) / turnAngle);
                rootDx = scale * (vx * sinc - vz * cosc);
                rootDz = scale * (vx * cosc + vz * sinc);
            }
        }
        var track = foot.samples();
        var landing = track.get(Math.round(stance.landingPhase() * track.size()));
        float s = Float.isFinite(strideScale) ? Math.clamp(strideScale, 0f, MAX_STRIDE_SCALE) : 1f;
        float lx = Float.isFinite(restX) ? restX + s * (landing.x() - restX) : landing.x();
        float lz = Float.isFinite(restZ) ? restZ + s * (landing.z() - restZ) : landing.z();
        // 根目标把模型 -Z 对准控制器前方，样本已包含根动画本身的旋转。
        float futureYaw = yaw + turnAngle;
        float sin = (float) Math.sin(futureYaw), cos = (float) Math.cos(futureYaw);
        offset.set(rootDx - cos * lx + sin * lz,
                rootDz - sin * lx - cos * lz);
        return seconds;
    }

    /**
     * 一只脚的完整轨迹和从中推断的支撑期。
     *
     * @param hip 连接该腿的髋部挂点名，用于匹配装配中的腿
     * @param stance 低位回撤段，提供候选落地、离地相位和这只脚的自然速度
     * @param samples 按时间排列的足端样本，第 i 点相位为 {@code i / samples.size()}，不重复末帧
     */
    public record Foot(String hip, Stance stance, List<Sample> samples) {
        public Foot {
            samples = List.copyOf(samples);
        }
    }

    /**
     * IK 末端位置以根质心为原点，已计入根动画旋转，未计入机体偏航。
     * 普通足跟踪足底参考点，轮足跟踪轮心。
     *
     * @param x 末端横向位置（m），向右为正
     * @param y 末端竖向位置（m），向上为正
     * @param z 末端纵向位置（m），向后为正
     */
    public record Sample(float x, float y, float z) {}
}
