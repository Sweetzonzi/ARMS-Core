package io.github.sweetzonzi.arms_core.common.control;

/**
 * 单只脚在 WALK 摆动期内的预测落点与越障抬脚规划器。
 * <ul>
 *   <li>平地行走（起落踏面差与中段障碍均在容差内）不干预，保持原动画摆腿；</li>
 *   <li>在完整步时内衔接起落面，跨越中点的障碍只补足原片缺少的净空；</li>
 *   <li>落点换层时从上一时刻的目标高度和速度接续，触地时间仍由调度器决定。</li>
 * </ul>
 */
final class WalkSwingPlanner {
    /** 末端最大伸展比例，给膝关节留出求解余量。 */
    static final float MAX_REACH_RATIO = 0.999f;
    /** 视为平地、无需主动摆动修正的踏面高差阈值（m）。 */
    static final float FLAT_THRESHOLD = 0.03f;
    /** 摆动末段锁定目标踏面高度、不再跨棱换层的进度阈值。 */
    static final float COMMIT_PROGRESS = 0.80f;
    /** 跨越高阶或障碍棱边时在基础抬升外保留的最大额外净空（m）。 */
    static final float STEP_CLEARANCE = 0.08f;
    /** 下阶跨出高棱时保留的小幅脱离净空（m）。 */
    static final float DROP_CLEARANCE = 0.03f;
    /** 摆动规划权重淡入时长（s）。 */
    static final float FADE_IN = 0.06f;
    /** 抬脚目标末端相对髋枢轴保留的最小向下余量（m，基准腿长 1 m，大机体按比例放大），防止高阶将膝盖折入躯干。 */
    static final float MIN_HIP_CLEARANCE = 0.14f;

    /** 腿长大于 1 m 时按链长等比例放大抬脚与髋部净空。 */
    static float scaleForLeg(float chainLength) {
        return Float.isFinite(chainLength) && chainLength > 1f ? chainLength : 1f;
    }

    /**
     * 换层在原轨迹上增加高度 Δh。零端速的三次曲线 3t²−2t³ 峰值加速度是 6|Δh|/T²。
     * 保守地按整条摆动支路都随足端移动估算，附加惯性力超过整机重量时优先保留原踏面。
     * 只判断新增修正，不限制原动画，也不改角色速度。无负载或重力数据时只做几何检查。
     */
    static boolean canChangeLevel(double delta, float seconds, float movingFraction, float gravity) {
        return !(movingFraction > 0 && gravity > 0) || Math.abs(delta) <= FLAT_THRESHOLD
                || 6 * Math.abs(delta) * movingFraction <= gravity * seconds * seconds;
    }

    private float lastY, lastVelocity, lastPhase;
    private float lastEnd, lastObstacle;
    private float splicePhase = Float.NaN, spliceY, tangent;
    private boolean sampled, handoff, settling;

    void clear() {
        sampled = handoff = settling = false;
        splicePhase = Float.NaN;
        lastVelocity = 0;
    }

    /** 从原片切换到收步轨迹。水平路径重新计时，竖直运动保留切换前的速度。 */
    void handoff(boolean stopping) {
        handoff = sampled;
        settling = sampled && stopping;
        lastPhase = 0;
    }

    /**
     * 对足端高度做三次 Hermite 拼接。使用上一物理步实际提交的目标及其世界空间速度，
     * 在剩余摆动时间内接回新的曲线。曲线末端保留原片进入接触窗的切线。
     * 摆动途中允许脚掌边缘短暂穿入地形，只限制腿长。落点可达性和支撑仍由完整足印判定。
     */
    float plan(float start, float end, float obstacle, float phase, float duration, float dt,
               float lift, float tip, double dx, double hipY, double dz, float length) {
        // 收步接在已有的摆动上，不能再生成第二段完整的起落弧。
        float y = settling ? end : evaluateSoleHeight(start, end, obstacle, phase, lift, length);
        if (sampled && (handoff || Math.abs(end - lastEnd) > FLAT_THRESHOLD
                || obstacle - lastObstacle > FLAT_THRESHOLD)) {
            splicePhase = lastPhase;
            spliceY = lastY;
            tangent = lastVelocity * (dt + duration * (1 - phase));
        }
        if (splicePhase < 1 && phase < 1) {
            float t = Math.clamp((phase - splicePhase) / (1 - splicePhase), 0f, 1f);
            float s = 1 - t;
            y = spliceY + (y - spliceY) * t * t * (1 + 2 * s) + tangent * t * s * s;
        }
        y = clampReach(y + tip, dx, hipY, dz, length) - tip;
        lastVelocity = sampled && dt > 0 ? (y - lastY) / dt : 0;
        lastY = y;
        lastPhase = phase;
        lastEnd = end;
        lastObstacle = obstacle;
        sampled = true;
        handoff = false;
        return y;
    }

    static float evaluateSoleHeight(float startY, float endY, float obstacleY, float progress, float animLift) {
        return evaluateSoleHeight(startY, endY, obstacleY, progress, animLift, 1f);
    }

    /**
     * 物理线程统一判定足高规划和摆腿 IK 是否需要地形修正。
     * @param startY 起摆踏面高度（m）
     * @param endY 落脚踏面高度（m）
     * @param obstacleY 摆动中途探测到的最高踏面（m）
     * @return 两端高差和中途凸起均在平地容差内时为真
     */
    static boolean isFlat(float startY, float endY, float obstacleY) {
        return Math.abs(endY - startY) <= FLAT_THRESHOLD
                && obstacleY - (startY + endY) * 0.5f <= FLAT_THRESHOLD;
    }

    /**
     * 用完整摆动时间连接两级踏面。中点射线高于两端连线的部分才是额外障碍。
     * 4s(1−s) 在中点为 1、两端为 0，和基线共用缓入缓出进度，两端均不增加竖直速度。
     */
    static float evaluateSoleHeight(float startY, float endY, float obstacleY,
                                    float progress, float animLift, float chainLength) {
        float s = FootGaitCoordinator.smoothstep(progress);
        float delta = endY - startY;
        float base = startY + delta * s;
        if (isFlat(startY, endY, obstacleY)) return base + animLift;
        float obstacle = Math.max(0, obstacleY - (startY + endY) * .5f);
        float margin = (delta < 0 ? DROP_CLEARANCE : STEP_CLEARANCE) * scaleForLeg(chainLength);
        float arc = (obstacle + margin) * 4 * s * (1 - s);
        return base + Math.max(arc, animLift);
    }

    /** 限制目标末端高度不进入髋上方穿模区，且不超出链长下探极限。 */
    static float clampReach(float tipY, double hipDx, double hipY, double hipDz, float chainLength) {
        float hipClearance = Math.min(MIN_HIP_CLEARANCE * scaleForLeg(chainLength), 0.25f * chainLength);
        float maxY = (float) hipY - hipClearance;
        float clamped = Math.min(tipY, maxY);
        double maxReach = MAX_REACH_RATIO * chainLength;
        double horiz2 = hipDx * hipDx + hipDz * hipDz;
        double avail2 = maxReach * maxReach - horiz2;
        if (avail2 <= 0.0) return maxY;
        float minY = (float) (hipY - Math.sqrt(avail2));
        return Math.max(clamped, Math.min(minY, maxY));
    }
}
