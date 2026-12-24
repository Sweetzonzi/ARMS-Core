package io.github.sweetzonzi.arms_core.common.control;

import org.jetbrains.annotations.Nullable;

/**
 * 单只脚在 WALK 摆动期内的预测落点与越障抬脚规划器。
 * <ul>
 *   <li>平地行走（起落踏面差与中段障碍均在容差内）不干预，保持原动画摆腿；</li>
 *   <li>上阶采用前凸爬升基线与跨棱净空拱起，先抬高越过立面再压落到预测踏面；</li>
 *   <li>下阶采用延迟下降基线，先平伸出高阶棱边再顺滑下探；</li>
 *   <li>摆动前中段动态重预测并带多步滞回与竖直限速，进入末段后锁层定标，避免临落地跨棱跳变。</li>
 * </ul>
 */
final class WalkSwingPlanner {
    /** 视为平地、无需主动摆动修正的踏面高差阈值（m）。 */
    static final float FLAT_THRESHOLD = 0.03f;
    /** 区分不同踏面高度的滞回容差（m）。 */
    static final float TREAD_TOLERANCE = 0.03f;
    /** 摆动前中段切换目标踏面所需的连续确认步数。 */
    static final int CONFIRM_STEPS = 3;
    /** 摆动末段锁定目标踏面高度、不再跨棱换层的进度阈值。 */
    static final float COMMIT_PROGRESS = 0.80f;
    /** 目标踏面高度切换时的最大竖直跟进速率（m/s）。 */
    static final float TREAD_SPEED = 3.5f;
    /** 跨越高阶或障碍棱边时在基础抬升外保留的最大额外净空（m）。 */
    static final float STEP_CLEARANCE = 0.08f;
    /** 下阶跨出高棱时保留的小幅脱离净空（m）。 */
    static final float DROP_CLEARANCE = 0.03f;
    /** 摆动规划权重淡入时长（s）。 */
    static final float FADE_IN = 0.06f;
    /** 摆动规划异常中断时的淡出时长（s）。 */
    static final float FADE_OUT = 0.07f;
    /** 支撑锁脚转入摆动时水平锚点平滑归还给动画的时长（s）。 */
    static final float HORIZONTAL_RELEASE = 0.05f;
    /** 抬脚目标末端相对髋枢轴保留的最小向下余量（m，基准腿长 1 m，大机体按比例放大），防止高阶将膝盖折入躯干。 */
    static final float MIN_HIP_CLEARANCE = 0.14f;

    /** 腿长大于 1 m 的大机体按链长等比例放大抬脚净空、换层限速与髋部净空，常规机体保持原标定基准。 */
    static float scaleForLeg(float chainLength) {
        return Float.isFinite(chainLength) && chainLength > 1f ? chainLength : 1f;
    }

    private @Nullable WalkCycle activeCycle;
    private boolean initialized;
    private boolean active;
    private boolean hasTarget;
    private float startGroundY = Float.NaN;
    private float committedGroundY = Float.NaN;
    private float smoothedGroundY = Float.NaN;
    private float candidateGroundY = Float.NaN;
    private int candidateStreak;
    private boolean treadLocked;
    private float obstacleGroundY = Float.NaN;
    private float lastProgress = Float.NaN;
    private float plannedTipY = Float.NaN;

    boolean isActive() { return active; }

    boolean hasTarget() { return hasTarget; }

    float plannedTipY() { return plannedTipY; }

    float targetGroundY() { return smoothedGroundY; }

    void clear() {
        activeCycle = null;
        initialized = false;
        active = false;
        hasTarget = false;
        startGroundY = Float.NaN;
        committedGroundY = Float.NaN;
        smoothedGroundY = Float.NaN;
        candidateGroundY = Float.NaN;
        candidateStreak = 0;
        treadLocked = false;
        obstacleGroundY = Float.NaN;
        lastProgress = Float.NaN;
        plannedTipY = Float.NaN;
    }

    /** 摆动权重淡出归零后清理残留目标，等待下一次起摆。 */
    void clearTarget() {
        hasTarget = false;
        active = false;
        plannedTipY = Float.NaN;
    }

    /** 支撑锁脚期间持续同步当前踩实的踏面高度，供下一次起摆作为精确的起始高度。 */
    void onStance(WalkCycle cycle, float groundY) {
        activeCycle = cycle;
        initialized = false;
        active = false;
        hasTarget = false;
        candidateGroundY = Float.NaN;
        candidateStreak = 0;
        treadLocked = false;
        obstacleGroundY = Float.NaN;
        lastProgress = Float.NaN;
        if (Float.isFinite(groundY)) startGroundY = groundY;
    }

    /**
     * 在摆动期根据本步进度、预测落点踏面、中段障碍高度与髋部几何计算目标末端高度。
     *
     * @param cycle 本步活跃 WALK 片段，非稳定播放时传 null
     * @param progress 归一化摆动进度 {@code [0, 1]}，非摆动期传 NaN
     * @param dt 物理步长（s）
     * @param groundY 中央控制器平滑参考面高度（m）
     * @param predictedGroundY 预测落点经足底覆盖采得的静态踏面高度（m），无预测或无命中时为 NaN
     * @param midGroundY 当前脚位与预测落点中点的静态地面高度（m），无命中时为 NaN
     * @param animY 本步基础动画末端世界 Y（m）
     * @param tipAboveSole 本步末端参考点高于支撑形状最低点的偏移（m）
     * @param hipDx 末端相对髋枢轴的水平 X 偏移（m）
     * @param hipY 髋枢轴世界 Y（m）
     * @param hipDz 末端相对髋枢轴的水平 Z 偏移（m）
     * @param chainLength 腿链总长（m）
     * @return 本步是否应主动应用摆动高度修正；false 表示平地无需干预或预测失效
     */
    boolean update(@Nullable WalkCycle cycle, float progress, float dt, float groundY,
                   float predictedGroundY, float midGroundY, double animY, float tipAboveSole,
                   double hipDx, double hipY, double hipDz, float chainLength) {
        return update(cycle, progress, dt, groundY, predictedGroundY, midGroundY, Float.NaN,
                animY, tipAboveSole, hipDx, hipY, hipDz, chainLength);
    }

    /**
     * 在摆动期根据本步进度、预测落点踏面、中段障碍、当前脚下地形包络与髋部几何计算目标末端高度。
     *
     * @param currentFloorY 当前摆动脚正下方（含脚尖微前探）的静态地形高度（m），无命中时为 NaN
     */
    boolean update(@Nullable WalkCycle cycle, float progress, float dt, float groundY,
                   float predictedGroundY, float midGroundY, float currentFloorY,
                   double animY, float tipAboveSole,
                   double hipDx, double hipY, double hipDz, float chainLength) {
        if (cycle == null || !(progress >= 0f && progress <= 1f) || !Float.isFinite(groundY)
                || !(chainLength > 0f) || !Float.isFinite(tipAboveSole) || tipAboveSole < 0f) {
            active = false;
            initialized = false;
            return false;
        }
        if (activeCycle != cycle || (Float.isFinite(lastProgress) && progress + 0.25f < lastProgress)) {
            activeCycle = cycle;
            initialized = false;
            candidateGroundY = Float.NaN;
            candidateStreak = 0;
            treadLocked = false;
            obstacleGroundY = Float.NaN;
            if (!Float.isFinite(startGroundY)) startGroundY = groundY;
        }
        lastProgress = progress;
        float legScale = scaleForLeg(chainLength);
        if (!initialized) {
            if (!Float.isFinite(startGroundY)) startGroundY = groundY;
            if (!Float.isFinite(predictedGroundY)) {
                active = false;
                return false;
            }
            committedGroundY = predictedGroundY;
            smoothedGroundY = predictedGroundY;
            obstacleGroundY = Float.isFinite(midGroundY)
                    ? Math.max(Math.max(startGroundY, predictedGroundY), midGroundY)
                    : Math.max(startGroundY, predictedGroundY);
            initialized = true;
            treadLocked = progress >= COMMIT_PROGRESS;
        } else {
            if (progress >= COMMIT_PROGRESS) {
                treadLocked = true;
            } else if (!treadLocked && Float.isFinite(predictedGroundY)) {
                updateCandidate(predictedGroundY);
            }
            if (Float.isFinite(midGroundY) && midGroundY > obstacleGroundY) {
                obstacleGroundY = midGroundY;
            }
            float step = TREAD_SPEED * legScale * Math.max(0f, dt);
            smoothedGroundY = Math.clamp(committedGroundY, smoothedGroundY - step, smoothedGroundY + step);
            obstacleGroundY = Math.max(obstacleGroundY, Math.max(startGroundY, smoothedGroundY));
        }

        float delta = smoothedGroundY - startGroundY;
        float topEndpoint = Math.max(startGroundY, smoothedGroundY);
        float extraObstacle = Math.max(0f, obstacleGroundY - topEndpoint);
        boolean localObstacle = Float.isFinite(currentFloorY) && currentFloorY > topEndpoint + FLAT_THRESHOLD;
        if (Math.abs(delta) <= FLAT_THRESHOLD && extraObstacle <= FLAT_THRESHOLD && !localObstacle) {
            active = false;
            return false;
        }

        float animSoleY = (float) animY - tipAboveSole;
        float animLift = Math.max(0f, animSoleY - groundY);
        float targetSoleY = evaluateSoleHeight(startGroundY, smoothedGroundY, obstacleGroundY,
                currentFloorY, progress, animLift, chainLength);
        float targetTipY = clampReach(targetSoleY + tipAboveSole, hipDx, hipY, hipDz, chainLength);
        if (!Float.isFinite(targetTipY)) {
            active = false;
            return false;
        }
        plannedTipY = targetTipY;
        active = true;
        hasTarget = true;
        return true;
    }

    private void updateCandidate(float measured) {
        if (Math.abs(measured - committedGroundY) <= TREAD_TOLERANCE) {
            committedGroundY = measured;
            candidateGroundY = Float.NaN;
            candidateStreak = 0;
            return;
        }
        if (Float.isFinite(candidateGroundY) && Math.abs(measured - candidateGroundY) <= TREAD_TOLERANCE) {
            candidateStreak++;
        } else {
            candidateGroundY = measured;
            candidateStreak = 1;
        }
        if (candidateStreak >= CONFIRM_STEPS) {
            committedGroundY = measured;
            candidateGroundY = Float.NaN;
            candidateStreak = 0;
        }
    }

    /**
     * 计算摆动期目标脚底高度：
     * 上阶采用前凸基线提前越棱，下阶采用延迟基线先跨出高棱再下探，
     * 并与原动画抬脚量取包络上限，确保起止点平滑贴合起落踏面。
     */
    static float evaluateSoleHeight(float startY, float endY, float obstacleY, float progress, float animLift) {
        return evaluateSoleHeight(startY, endY, obstacleY, Float.NaN, progress, animLift, 1f);
    }

    /**
     * 计算摆动期目标脚底高度：
     * 单级台阶上阶采用前凸基线提前越棱、下阶延迟下降；
     * 奔跑或大机体单步跨多级（{@code |Δy| > 0.55 L}）时平滑过渡向斜坡弦线，
     * 并叠加脚下局部地形 {@code currentFloorY} 包络，防止中段踢穿中间台阶棱角或前半程顶髋。
     */
    static float evaluateSoleHeight(float startY, float endY, float obstacleY, float currentFloorY,
                                    float progress, float animLift, float chainLength) {
        float u = Math.clamp(progress, 0f, 1f);
        float legScale = scaleForLeg(chainLength);
        float stepClearance = STEP_CLEARANCE * legScale;
        float dropClearance = DROP_CLEARANCE * legScale;
        float delta = endY - startY;
        float top = Math.max(startY, endY);
        float extraObstacle = Math.max(0f, obstacleY - top);
        float base;
        float clearance;
        if (delta > FLAT_THRESHOLD) {
            float multi = chainLength > 0f
                    ? Math.clamp((delta / chainLength - 0.55f) / 0.65f, 0f, 1f) : 0f;
            float climbEnd = 0.45f + 0.40f * multi;
            base = startY + delta * smoothstep(0f, climbEnd, u);
            float scale = Math.min(1f, delta / (0.25f * legScale));
            clearance = stepClearance * scale + extraObstacle;
        } else if (delta < -FLAT_THRESHOLD) {
            float multi = chainLength > 0f
                    ? Math.clamp((-delta / chainLength - 0.55f) / 0.65f, 0f, 1f) : 0f;
            float dropStart = 0.35f - 0.20f * multi;
            base = startY + delta * smoothstep(dropStart, 1f, u);
            clearance = dropClearance + extraObstacle;
        } else {
            base = startY + delta * u;
            clearance = extraObstacle > FLAT_THRESHOLD ? stepClearance + extraObstacle : 0f;
        }
        float arc = (float) Math.sin(Math.PI * Math.pow(u, 0.85));
        float envelope = Math.max(base + clearance * arc, base + animLift);
        if (Float.isFinite(currentFloorY)) {
            // 末段平滑收敛回预测落点踏面，避免临落地时脚尖擦到更前方高阶而被顶起。
            float guardFloor = u <= COMMIT_PROGRESS
                    ? currentFloorY
                    : currentFloorY + (endY - currentFloorY) * ((u - COMMIT_PROGRESS) / (1f - COMMIT_PROGRESS));
            // 仅在上下阶或存在凸起障碍时叠加高净空；纯平地小步摆动只保底不穿地，由调用方 animLift/minLift 控制柔和抬脚高度。
            boolean flatPlane = Math.abs(delta) <= FLAT_THRESHOLD
                    && extraObstacle <= FLAT_THRESHOLD
                    && guardFloor <= top + FLAT_THRESHOLD;
            envelope = Math.max(envelope, flatPlane ? guardFloor : guardFloor + stepClearance * arc);
        }
        return envelope;
    }

    /** 限制目标末端高度不进入髋上方穿模区，且不超出链长下探极限。 */
    static float clampReach(float tipY, double hipDx, double hipY, double hipDz, float chainLength) {
        float hipClearance = Math.min(MIN_HIP_CLEARANCE * scaleForLeg(chainLength), 0.25f * chainLength);
        float maxY = (float) hipY - hipClearance;
        float clamped = Math.min(tipY, maxY);
        double maxReach = WalkFootLock.MAX_REACH_RATIO * chainLength;
        double horiz2 = hipDx * hipDx + hipDz * hipDz;
        double avail2 = maxReach * maxReach - horiz2;
        if (avail2 <= 0.0) return maxY;
        float minY = (float) (hipY - Math.sqrt(avail2));
        return Math.max(clamped, Math.min(minY, maxY));
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.clamp((x - edge0) / (edge1 - edge0), 0f, 1f);
        return t * t * (3f - 2f * t);
    }
}
