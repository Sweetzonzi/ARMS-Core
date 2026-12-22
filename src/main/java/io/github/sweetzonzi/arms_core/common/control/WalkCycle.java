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

    /**
     * @param groundSpeed 相对支撑面的平滑水平速率（m/s）
     * @return 原片播放倍率。低速顶墙时保持踏步，短步幅片段和外力冲击限制最高步频。
     */
    public float playbackRate(double groundSpeed) {
        if (!Double.isFinite(groundSpeed) || groundSpeed < 0 || !Float.isFinite(naturalSpeed)
                || naturalSpeed <= 0f) return 1f;
        return (float) Math.clamp(groundSpeed / naturalSpeed, MIN_RATE, MAX_RATE);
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
        if (!(phase >= 0f && phase < 1f && rate > 0f && pathScale >= 1f)
                || !Float.isFinite(rate) || !Float.isFinite(pathScale) || !Float.isFinite(yaw)) {
            return Float.NaN;
        }
        var stance = foot.stance();
        float remaining = stance.landingPhase() - phase;
        if (remaining < 0f) remaining += 1f;
        if (remaining == 0f || remaining > 1f - stance.fraction()) return Float.NaN;
        float speed = (float) Math.hypot(vx, vz);
        if (!(speed > 0f) || !Float.isFinite(speed)) return Float.NaN;

        float seconds = remaining * period / rate;
        float scale = rate <= MIN_RATE || rate >= MAX_RATE ? seconds : remaining * stride() / (speed * pathScale);
        var track = foot.samples();
        var landing = track.get(Math.round(stance.landingPhase() * track.size()));
        // 根目标把模型 -Z 对准控制器前方，样本已包含根动画本身的旋转。
        float sin = (float) Math.sin(yaw), cos = (float) Math.cos(yaw);
        offset.set(vx * scale - cos * landing.x() + sin * landing.z(),
                vz * scale - sin * landing.x() - cos * landing.z());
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
