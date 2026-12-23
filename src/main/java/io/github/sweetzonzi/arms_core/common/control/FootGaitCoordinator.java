package io.github.sweetzonzi.arms_core.common.control;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 整机足端协调器（服务端物理线程）：统一管理 WALK 站立期间每条腿的 {@link Mode#PLANTED} 与 {@link Mode#SWINGING} 状态。
 * <p>
 * <ul>
 *   <li>停步时保留承重腿的世界坐标锚点，不强行把双脚拖回 {@code idle} 位置；</li>
 *   <li>悬空腿或偏离理想站位超过无量纲死区的腿按“每次至多抬一只脚”的支撑门控顺序执行抬脚收步，
 *       复用 {@link WalkSwingPlanner#evaluateSoleHeight} 的越障包络；</li>
 *   <li>所有几何阈值与补步时长均按腿链长 {@code L} 无量纲或按 {@code √L} 缩放，无需内容包额外填参。</li>
 * </ul>
 */
final class FootGaitCoordinator {
    /** 停步收步死区（相对链长 L）：落在死区内不再多迈一步。 */
    static final float SETTLE_DEADZONE_RATIO = 0.16f;
    /** 支撑脚相对髋部水平投影的最大允许伸展比例（相对链长 L），超限必须收步；竖直行程交由 LegHeight 协调骨盆高度。 */
    static final float MAX_STAND_HORIZ_REACH_RATIO = 0.70f;
    /** 停步交接时判定“脚已在地面”的最大离地高度（m，基准腿长 1 m，大机体等比例放大）。 */
    static final float TOUCH_CLEARANCE = WalkFootLock.TOUCH_CLEARANCE;
    /** 停步后单脚平地收步时的最小额外抬脚高度（m，基准腿长 1 m，大机体等比例放大），避免擦地平移。 */
    static final float SETTLE_MIN_LIFT = 0.06f;
    /** 支撑点地面发生突变时的失效容差（m）。 */
    static final float MAX_SURFACE_JUMP = 0.06f;
    /** 寻找可用落脚面时的回退插值比例，避免理想站位落悬崖时悬空。 */
    private static final float[] FALLBACK_FRACTIONS = {1.0f, 0.7f, 0.4f, 0.0f};

    enum Mode {
        INACTIVE,
        PLANTED,
        SWINGING
    }

    @FunctionalInterface
    interface SurfaceSampler {
        /** 探测水平坐标 (x, z) 对应的静态踏面高度 Y（不含轮半径与倾角补偿），无有效踏面返回 NaN。 */
        float sample(double x, double z);
    }

    @FunctionalInterface
    interface FloorSampler {
        /** 探测摆动脚正下方（含微前探）的局部地形高度 Y，无命中返回 NaN。 */
        float sample(double x, double z);
    }

    /** 单条腿在本物理步送入协调器的快照。 */
    static final class FootInput {
        boolean available;
        float chainLength;
        float tipAboveSole;
        double hipX, hipY, hipZ;
        double animX, animY, animZ;
        double restX, restZ;
        boolean hasWalkAnchor;
        double walkAnchorX, walkAnchorGroundY, walkAnchorZ;
        boolean hadWalkSwing;
        double walkSwingTipY;
        SurfaceSampler surfaceSampler;
        FloorSampler floorSampler;
    }

    /** 协调器对单条腿的本步输出。 */
    static final class FootState {
        Mode mode = Mode.INACTIVE;
        double targetX, targetGroundY, targetTipY, targetZ;
        boolean needsSettle;
        // 摆动段内部状态
        double startX, startGroundY, startZ;
        double endX, endGroundY, endZ;
        float obstacleGroundY = Float.NaN;
        float progress;
        float duration;

        void reset() {
            mode = Mode.INACTIVE;
            needsSettle = false;
            obstacleGroundY = Float.NaN;
            progress = 0f;
            duration = 0f;
        }
    }

    private final List<FootState> states = new ArrayList<>();
    private boolean standingActive;
    private boolean movedSinceStand;
    private int lastSwungIndex = -1;

    void clear() {
        for (int i = 0; i < states.size(); i++) states.get(i).reset();
        standingActive = false;
        movedSinceStand = false;
        lastSwungIndex = -1;
    }

    /** 最近一次在停步收步中摆动落稳的腿下标，无记录时返回 -1。 */
    int lastSwungIndex() {
        return lastSwungIndex;
    }

    /** 行走或制动期间记录已经移动，供下一次停步进入站立时触发承重交接与收步。 */
    void onMoving() {
        if (standingActive) {
            for (int i = 0; i < states.size(); i++) states.get(i).reset();
            standingActive = false;
        }
        movedSinceStand = true;
    }

    /** 按单摆固有周期 √L 缩放基础补步时长，短腿轻快、长腿沉稳。 */
    static float stepDuration(float chainLength) {
        return stepDuration(chainLength, 0.5 * (Float.isFinite(chainLength) && chainLength > 0f ? chainLength : 1f));
    }

    /** 按腿长自然摆频 √L 与步距比例共同决定收步时长：小幅收步轻快，大跨步与长腿更沉稳。 */
    static float stepDuration(float chainLength, double stepDistance) {
        float l = Float.isFinite(chainLength) && chainLength > 0f ? chainLength : 1f;
        float base = Math.clamp((float) (0.20 * Math.sqrt(l)), 0.16f, 0.40f);
        float distScale = Double.isFinite(stepDistance)
                ? Math.clamp((float) (0.55 + 0.9 * (stepDistance / l)), 0.65f, 1.15f) : 1f;
        return base * distScale;
    }

    FootState state(int index) {
        ensureCapacity(index + 1);
        return states.get(index);
    }

    private void ensureCapacity(int size) {
        while (states.size() < size) states.add(new FootState());
    }

    /**
     * 在 WALK 站立期间推进全部腿的 {@code PLANTED / SWINGING} 状态。
     *
     * @param inputs 与装配腿列表一一对应的本步几何快照
     * @param dt 物理步长（s）
     * @param groundY 中央控制器平滑参考地面高度（m）
     */
    void advanceStanding(List<FootInput> inputs, float dt, float groundY) {
        int count = inputs.size();
        ensureCapacity(count);
        if (count == 0 || !Float.isFinite(groundY)) {
            clear();
            return;
        }
        float safeDt = Float.isFinite(dt) && dt > 0f ? dt : 0f;

        if (!standingActive) {
            initializeStanding(inputs, groundY);
            standingActive = true;
            movedSinceStand = false;
        }

        // 1. 先检查并推进每条腿的既有状态（无效腿释放，摆动腿推进至落地，支撑腿复核踏面）。
        for (int i = 0; i < count; i++) {
            var in = inputs.get(i);
            var st = states.get(i);
            if (!in.available || !(in.chainLength > 0f)) {
                st.reset();
                continue;
            }
            if (st.mode == Mode.PLANTED) {
                float surf = in.surfaceSampler.sample(st.targetX, st.targetZ);
                if (!Float.isFinite(surf) || Math.abs(surf - st.targetGroundY) > MAX_SURFACE_JUMP) {
                    st.mode = Mode.INACTIVE;
                    st.needsSettle = true;
                } else {
                    st.targetGroundY = surf;
                    st.targetTipY = surf + in.tipAboveSole;
                }
            } else if (st.mode == Mode.SWINGING) {
                advanceSwing(in, st, safeDt);
                if (st.mode == Mode.PLANTED) lastSwungIndex = i;
            }
        }

        // 2. 统计支撑与摆动数量；若整机尚无任何支撑腿，优先立刻把最贴近理想站位的可用腿落稳。
        int plantedCount = 0;
        int swingingCount = 0;
        for (int i = 0; i < count; i++) {
            var mode = states.get(i).mode;
            if (mode == Mode.PLANTED) plantedCount++;
            else if (mode == Mode.SWINGING) swingingCount++;
        }
        if (plantedCount == 0 && swingingCount == 0) {
            int anchor = pickBestImmediatePlant(inputs);
            if (anchor >= 0 && plantAtRestOrAnim(inputs.get(anchor), states.get(anchor))) {
                plantedCount = 1;
            }
        }

        // 3. 若当前没有摆动腿，挑选最需要收步或尚未着地的单条腿发起一次抬脚收步。
        if (swingingCount == 0) {
            int candidate = pickNextSettleFoot(inputs, plantedCount);
            if (candidate >= 0) {
                var in = inputs.get(candidate);
                var st = states.get(candidate);
                boolean launched = startSettleSwing(in, st, groundY);
                if (!launched && st.mode == Mode.INACTIVE) {
                    // 无法起摆时退回直接贴地，避免永久悬空。
                    plantAtRestOrAnim(in, st);
                }
            }
        }
    }

    /** 首次切入站立：静态出生直接贴合理想站位，行走停步则保留承重锚点并标记收步。 */
    private void initializeStanding(List<FootInput> inputs, float groundY) {
        int count = inputs.size();
        for (int i = 0; i < count; i++) states.get(i).reset();
        if (!movedSinceStand) {
            for (int i = 0; i < count; i++) {
                var in = inputs.get(i);
                if (!in.available || !(in.chainLength > 0f)) continue;
                plantAtRestOrAnim(in, states.get(i));
            }
            return;
        }
        for (int i = 0; i < count; i++) {
            var in = inputs.get(i);
            var st = states.get(i);
            if (!in.available || !(in.chainLength > 0f)) continue;
            if (in.hasWalkAnchor) {
                float surf = in.surfaceSampler.sample(in.walkAnchorX, in.walkAnchorZ);
                if (Float.isFinite(surf) && Math.abs(surf - in.walkAnchorGroundY) <= MAX_SURFACE_JUMP
                        && isHorizontallyReachable(in, in.walkAnchorX, in.walkAnchorZ, WalkFootLock.MAX_REACH_RATIO)) {
                    plantAt(st, in.walkAnchorX, surf, in.walkAnchorZ, in.tipAboveSole);
                    st.needsSettle = horizontalError(st.targetX, st.targetZ, in.restX, in.restZ)
                            > SETTLE_DEADZONE_RATIO * in.chainLength
                            || !isHorizontallyReachable(in, st.targetX, st.targetZ, MAX_STAND_HORIZ_REACH_RATIO);
                    continue;
                }
            }
            if (in.hadWalkSwing) {
                // 停步瞬间正处于摆动期：保持 INACTIVE 并记录当前位置，等协调器优先给它接续收步落地。
                st.mode = Mode.INACTIVE;
                st.targetX = in.animX;
                st.targetGroundY = in.walkSwingTipY - in.tipAboveSole;
                st.targetTipY = in.walkSwingTipY;
                st.targetZ = in.animZ;
                st.needsSettle = true;
                continue;
            }
            float animSurf = in.surfaceSampler.sample(in.animX, in.animZ);
            double animSoleY = in.animY - in.tipAboveSole;
            float touch = TOUCH_CLEARANCE * WalkSwingPlanner.scaleForLeg(in.chainLength);
            if (Float.isFinite(animSurf) && animSoleY - animSurf <= touch
                    && isHorizontallyReachable(in, in.animX, in.animZ, WalkFootLock.MAX_REACH_RATIO)) {
                plantAt(st, in.animX, animSurf, in.animZ, in.tipAboveSole);
                st.needsSettle = horizontalError(st.targetX, st.targetZ, in.restX, in.restZ)
                        > SETTLE_DEADZONE_RATIO * in.chainLength
                        || !isHorizontallyReachable(in, st.targetX, st.targetZ, MAX_STAND_HORIZ_REACH_RATIO);
            } else {
                st.mode = Mode.INACTIVE;
                st.targetX = in.animX;
                st.targetGroundY = Float.isFinite(animSurf) ? Math.max(animSurf, animSoleY) : groundY;
                st.targetTipY = st.targetGroundY + in.tipAboveSole;
                st.targetZ = in.animZ;
                st.needsSettle = true;
            }
        }
    }

    private int pickBestImmediatePlant(List<FootInput> inputs) {
        int best = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int i = 0; i < inputs.size(); i++) {
            var in = inputs.get(i);
            if (!in.available || !(in.chainLength > 0f)) continue;
            double d = horizontalError(in.animX, in.animZ, in.restX, in.restZ);
            if (d < bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best;
    }

    /** 选出最需要收步的腿：未着地腿优先于已着地腿，其次选偏离理想站位或超行程最大的腿。 */
    private int pickNextSettleFoot(List<FootInput> inputs, int plantedCount) {
        int best = -1;
        double bestScore = -1.0;
        int availableCount = 0;
        for (int i = 0; i < inputs.size(); i++) {
            if (inputs.get(i).available && inputs.get(i).chainLength > 0f) availableCount++;
        }
        for (int i = 0; i < inputs.size(); i++) {
            var in = inputs.get(i);
            var st = states.get(i);
            if (!in.available || !(in.chainLength > 0f)) continue;
            if (st.mode == Mode.INACTIVE) {
                // 未着地腿优先落地；多腿时需至少 1 腿撑地（已在步骤 2 保障）。
                double err = horizontalError(st.targetX, st.targetZ, in.restX, in.restZ);
                double score = 1000.0 + err;
                if (score > bestScore) {
                    bestScore = score;
                    best = i;
                }
                continue;
            }
            if (st.mode != Mode.PLANTED) continue;
            // 双足及以上至少保留一条支撑腿；仅单腿可用时只在水平超限时允许自救。
            boolean overReach = !isHorizontallyReachable(in, st.targetX, st.targetZ, MAX_STAND_HORIZ_REACH_RATIO);
            if (availableCount >= 2 && plantedCount < 2) continue;
            if (!st.needsSettle && !overReach) continue;
            double err = horizontalError(st.targetX, st.targetZ, in.restX, in.restZ);
            double deadzone = SETTLE_DEADZONE_RATIO * in.chainLength;
            if (!overReach && err <= deadzone) {
                st.needsSettle = false;
                continue;
            }
            double score = err + (overReach ? 100.0 : 0.0);
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        return best;
    }

    private boolean startSettleSwing(FootInput in, FootState st, float groundY) {
        double startX = st.mode == Mode.INACTIVE && Double.isFinite(st.targetX) ? st.targetX : (st.mode == Mode.PLANTED ? st.targetX : in.animX);
        double startZ = st.mode == Mode.INACTIVE && Double.isFinite(st.targetZ) ? st.targetZ : (st.mode == Mode.PLANTED ? st.targetZ : in.animZ);
        double startY = Double.isFinite(st.targetGroundY) ? st.targetGroundY : groundY;
        double goalX = in.restX;
        double goalZ = in.restZ;
        float goalSurf = Float.NaN;
        for (float frac : FALLBACK_FRACTIONS) {
            double cx = startX + (in.restX - startX) * frac;
            double cz = startZ + (in.restZ - startZ) * frac;
            float s = in.surfaceSampler.sample(cx, cz);
            if (Float.isFinite(s) && isHorizontallyReachable(in, cx, cz, WalkFootLock.MAX_REACH_RATIO)) {
                goalX = cx;
                goalZ = cz;
                goalSurf = s;
                break;
            }
        }
        if (!Float.isFinite(goalSurf)) return false;

        double dist = horizontalError(startX, startZ, goalX, goalZ);
        double dy = Math.abs(goalSurf - startY);
        // 已经在目标附近且无显著高差时直接锁定，避免无意义原地颤动。
        if (st.mode == Mode.PLANTED && dist <= 0.02f * in.chainLength && dy <= WalkSwingPlanner.FLAT_THRESHOLD) {
            st.needsSettle = false;
            return false;
        }

        st.mode = Mode.SWINGING;
        st.startX = startX;
        st.startGroundY = startY;
        st.startZ = startZ;
        st.endX = goalX;
        st.endGroundY = goalSurf;
        st.endZ = goalZ;
        float midSurf = in.surfaceSampler.sample(0.5 * (startX + goalX), 0.5 * (startZ + goalZ));
        float top = (float) Math.max(startY, goalSurf);
        st.obstacleGroundY = Float.isFinite(midSurf) ? Math.max(top, midSurf) : top;
        st.progress = 0f;
        st.duration = stepDuration(in.chainLength, dist);
        st.needsSettle = false;
        evaluateSwing(in, st, 0f);
        return true;
    }

    private void advanceSwing(FootInput in, FootState st, float dt) {
        if (!(st.duration > 0f)) {
            plantAt(st, st.endX, st.endGroundY, st.endZ, in.tipAboveSole);
            return;
        }
        st.progress = Math.min(1f, st.progress + dt / st.duration);
        if (st.progress >= 1f) {
            float finalSurf = in.surfaceSampler.sample(st.endX, st.endZ);
            double landingY = Float.isFinite(finalSurf) ? finalSurf : st.endGroundY;
            plantAt(st, st.endX, landingY, st.endZ, in.tipAboveSole);
            return;
        }
        // 中段允许刷新障碍高度，末段锁死踏面防止临落地跳变。
        if (st.progress < WalkSwingPlanner.COMMIT_PROGRESS) {
            float updatedEnd = in.surfaceSampler.sample(st.endX, st.endZ);
            if (Float.isFinite(updatedEnd)) st.endGroundY = updatedEnd;
            float midSurf = in.surfaceSampler.sample(0.5 * (st.startX + st.endX), 0.5 * (st.startZ + st.endZ));
            if (Float.isFinite(midSurf) && midSurf > st.obstacleGroundY) st.obstacleGroundY = midSurf;
        }
        evaluateSwing(in, st, st.progress);
    }

    private void evaluateSwing(FootInput in, FootState st, float u) {
        float h = smoothstep(u);
        double x = st.startX + (st.endX - st.startX) * h;
        double z = st.startZ + (st.endZ - st.startZ) * h;
        float currentFloor = in.floorSampler != null ? in.floorSampler.sample(x, z) : Float.NaN;
        float legScale = WalkSwingPlanner.scaleForLeg(in.chainLength);
        float minLift = SETTLE_MIN_LIFT * legScale * (float) Math.sin(Math.PI * u);
        float soleY = WalkSwingPlanner.evaluateSoleHeight(
                (float) st.startGroundY, (float) st.endGroundY, st.obstacleGroundY,
                currentFloor, u, minLift, in.chainLength);
        float tipY = WalkSwingPlanner.clampReach(
                soleY + in.tipAboveSole, x - in.hipX, in.hipY, z - in.hipZ, in.chainLength);
        st.targetX = x;
        st.targetZ = z;
        st.targetGroundY = soleY;
        st.targetTipY = Float.isFinite(tipY) ? tipY : soleY + in.tipAboveSole;
    }

    private boolean plantAtRestOrAnim(FootInput in, FootState st) {
        // 站立贴地允许竖直目标暂时超过当前腿长，使 LegIk#evaluate 观察到伸直残差并驱动 LegHeight 降低骨盆。
        float restSurf = in.surfaceSampler.sample(in.restX, in.restZ);
        if (Float.isFinite(restSurf) && isHorizontallyReachable(in, in.restX, in.restZ, WalkFootLock.MAX_REACH_RATIO)) {
            plantAt(st, in.restX, restSurf, in.restZ, in.tipAboveSole);
            return true;
        }
        float animSurf = in.surfaceSampler.sample(in.animX, in.animZ);
        if (Float.isFinite(animSurf) && isHorizontallyReachable(in, in.animX, in.animZ, WalkFootLock.MAX_REACH_RATIO)) {
            plantAt(st, in.animX, animSurf, in.animZ, in.tipAboveSole);
            return true;
        }
        st.reset();
        return false;
    }

    private static void plantAt(FootState st, double x, double groundY, double z, float tipAboveSole) {
        st.mode = Mode.PLANTED;
        st.targetX = x;
        st.targetGroundY = groundY;
        st.targetTipY = groundY + tipAboveSole;
        st.targetZ = z;
        st.obstacleGroundY = Float.NaN;
        st.progress = 0f;
        st.duration = 0f;
    }

    private static double horizontalError(double x1, double z1, double x2, double z2) {
        return Math.hypot(x1 - x2, z1 - z2);
    }

    private static boolean isHorizontallyReachable(FootInput in, double x, double z, float ratio) {
        double dx = x - in.hipX;
        double dz = z - in.hipZ;
        double max = ratio * in.chainLength;
        return dx * dx + dz * dz <= max * max;
    }

    private static float smoothstep(float x) {
        float t = Math.clamp(x, 0f, 1f);
        return t * t * (3f - 2f * t);
    }
}
