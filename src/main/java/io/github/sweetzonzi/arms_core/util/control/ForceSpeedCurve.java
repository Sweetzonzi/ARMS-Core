package io.github.sweetzonzi.arms_core.util.control;

import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;

import java.util.List;

/**
 * 有符号力速曲线与逐件合成。
 *
 * <p>全部方法无世界依赖：生产物理步与静态标定调用同一份求值，测试也直接调它。
 * 曲线取平方形式 {@code f = F·(1 − (v/V)²)}，先处理逆向速度、再限幅，最后才参与求和。
 * 把顺序倒过来（先求和再限幅）会改变快慢源混装的平衡点。
 *
 * <p>速度一律是沿移动意图方向的带符号投影 {@code s = dot(v_t, u)}，不是水平速率。
 *
 * @author Sweetzonzi
 */
public final class ForceSpeedCurve {

    private ForceSpeedCurve() {
        throw new UnsupportedOperationException("公式类，不可实例化");
    }

    /**
     * 单个驱动源、单个档位的带符号出力。
     *
     * <pre>
     * s_eff = max(s, 0)
     * raw   = F·(1 − (s_eff/V)²)
     * f     = clamp(raw, −B, +F)
     * </pre>
     *
     * <p>逆向速度按 {@code s_eff = 0} 处理：沿意图方向给出最多 {@code F} 的正向力，先消除逆向运动。
     * 超速段原始值为负，逐件限幅到 {@code −B}，因此反拖不会随速率无限增长。
     *
     * @param alongSpeed 沿意图方向的带符号速度（m/s）
     * @param spec       该源的力速参数
     * @param gait       档位
     * @return 出力（N），落于 {@code [−B, +F]}。本件未声明的档位不产生推力或反拖
     */
    public static double signedForce(double alongSpeed, LegDriveAttr spec, Gait gait) {
        if ((spec.gaitMask() & gait.bit()) == 0) return 0.0;
        double effective = Math.max(alongSpeed, 0.0);
        double noLoad = spec.noLoadSpeed(gait);
        double ratio = effective / noLoad;
        double raw = spec.maxForce() * (1.0 - ratio * ratio);
        return Math.min(Math.max(raw, -spec.dragLimit()), spec.maxForce());
    }

    /**
     * 同一档位下逐件求值后求和：{@code F_legs,g(s) = Σ_i f_i,g(s)}。
     *
     * <p>不能先用平均速度配合总力求值，那个结果一般不等于逐件相加。
     *
     * @param specs      有效驱动源
     * @param gait       档位
     * @param alongSpeed 沿意图方向的带符号速度（m/s）
     * @return 该档位的合力（N）
     */
    public static double gearForce(List<LegDriveAttr> specs, Gait gait, double alongSpeed) {
        double total = 0.0;
        for (LegDriveAttr spec : specs) {
            total += signedForce(alongSpeed, spec, gait);
        }
        return total;
    }
}
