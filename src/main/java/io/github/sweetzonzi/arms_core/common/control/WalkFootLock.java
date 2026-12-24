package io.github.sweetzonzi.arms_core.common.control;

import org.jetbrains.annotations.Nullable;

/**
 * 单只脚在平地与斜坡 WALK 支撑期内的世界坐标锁脚状态。
 * 仅在动画接近地面时锚定世界落点，离地、抬脚、急转或超行程时平滑释放，
 * 并在同一支撑期内锁存释放结果，防止边界抖动反复重锁。
 */
final class WalkFootLock {
    /** 支撑期锁脚淡入时长（s），短于常跑与冲刺支撑段。 */
    static final float FADE_IN = 0.04f;
    /** 解锁或离地淡出时长（s），平滑交还给摆动动画。 */
    static final float FADE_OUT = 0.07f;
    /** 触发锁脚的最大名义离地高度（m），避免冲刺候选段首端凌空硬锁。 */
    static final float TOUCH_CLEARANCE = 0.06f;
    /** 支撑期内提前解锁的抬脚高度（m），适应冲刺末段提前离地。 */
    static final float LIFT_CLEARANCE = 0.08f;
    /** 髋到世界锁点的最大允许伸展比例，与站立伸直判据（0.999 L）对齐，达行程极限时立刻解锁防拖腿。 */
    static final float MAX_REACH_RATIO = 0.999f;
    /** 世界锁点相对基础动画末端的最大允许水平偏离（相对链长）。 */
    static final float MAX_DRIFT_RATIO = 0.45f;
    /** 锁脚期间允许的最大机体偏航变化（rad），急转弯时及时抬脚。 */
    static final float MAX_YAW_CHANGE = (float) Math.toRadians(60);
    /** 候选支撑期尾段提前触发平滑离地的进度阈值。 */
    static final float RELEASE_PROGRESS = 0.95f;
    /** 锁点下方地形发生突变时放弃原锚点的容差（m）。 */
    static final float MAX_SURFACE_JUMP = 0.05f;

    @FunctionalInterface
    interface SurfaceSampler {
        /** 返回该水平点对应的静态地形表面高度 Y（不含鞋底厚度或轮半径），无有效面时返回 NaN。 */
        float sample(double x, double z);
    }

    private @Nullable WalkCycle activeCycle;
    private boolean locked;
    private boolean releasedInStance;
    private boolean hasAnchor;
    private double lockX, lockGroundY, lockZ;
    private float lockYaw;

    boolean isLocked() { return locked; }

    boolean hasAnchor() { return hasAnchor; }

    double lockX() { return lockX; }

    double lockGroundY() { return lockGroundY; }

    double lockZ() { return lockZ; }

    float lockYaw() { return lockYaw; }

    void clear() {
        activeCycle = null;
        locked = false;
        releasedInStance = false;
        hasAnchor = false;
    }

    /** 权重已完全淡出回基础动画时丢弃旧锚点，保留同支撑期的防重锁锁存。 */
    void clearAnchor() {
        hasAnchor = false;
    }

    /**
     * 按本步步态、相位、基础动画末端与实测静态地形更新单脚锁脚状态。
     * 脚底最低点与地面接触高度比较，IK 末端目标再抬高 {@code tipAboveSole}，避免倾斜脚掌把脚尖压入地面。
     *
     * @param tipAboveSole 本步末端参考点高于支撑形状最低点的竖直偏移（m，轮足即轮半径）
     * @return 本步是否应维持/淡入世界锁点；false 表示摆动期或已释放，应淡出回基础动画
     */
    boolean update(@Nullable WalkCycle cycle, @Nullable WalkCycle.Foot foot, float phase,
                   float yaw, double animX, double animY, double animZ,
                   double hipX, double hipY, double hipZ, float chainLength,
                   float tipAboveSole, float groundY, SurfaceSampler sampler) {
        if (cycle == null || foot == null || !(chainLength > 0f) || !Float.isFinite(yaw)
                || !Float.isFinite(tipAboveSole) || tipAboveSole < 0f) {
            activeCycle = null;
            locked = false;
            releasedInStance = false;
            return false;
        }
        if (activeCycle != cycle) {
            activeCycle = cycle;
            locked = false;
            releasedInStance = false;
        }
        float progress = foot.stance().progress(phase);
        if (!Float.isFinite(progress)) {
            locked = false;
            releasedInStance = false;
            return false;
        }
        double animSoleY = animY - tipAboveSole;
        if (locked) {
            if (progress >= RELEASE_PROGRESS
                    || lifted(animSoleY, groundY, lockGroundY)
                    || yawExceeded(yaw, lockYaw)
                    || driftExceeded(lockX - animX, lockZ - animZ, chainLength)) {
                unlock();
                return false;
            }
            float surfaceY = sampler.sample(lockX, lockZ);
            if (!Float.isFinite(surfaceY) || Math.abs(surfaceY - lockGroundY) > MAX_SURFACE_JUMP) {
                unlock();
                return false;
            }
            lockGroundY = surfaceY;
            if (reachExceeded(lockX - hipX, lockGroundY + tipAboveSole - hipY, lockZ - hipZ, chainLength)) {
                unlock();
                return false;
            }
            return true;
        }
        if (releasedInStance || progress >= RELEASE_PROGRESS) return false;
        float surfaceY = sampler.sample(animX, animZ);
        if (!Float.isFinite(surfaceY) || !touched(animSoleY, groundY, surfaceY)) return false;
        if (reachExceeded(animX - hipX, surfaceY + tipAboveSole - hipY, animZ - hipZ, chainLength)) return false;
        lockX = animX;
        lockGroundY = surfaceY;
        lockZ = animZ;
        lockYaw = yaw;
        locked = true;
        hasAnchor = true;
        return true;
    }

    private void unlock() {
        locked = false;
        releasedInStance = true;
    }

    private static boolean touched(double animSoleY, float groundY, float surfaceY) {
        return Math.min(animSoleY - groundY, animSoleY - surfaceY) <= TOUCH_CLEARANCE;
    }

    private static boolean lifted(double animSoleY, float groundY, double lockGroundY) {
        return Math.min(animSoleY - groundY, animSoleY - lockGroundY) > LIFT_CLEARANCE;
    }

    private static boolean reachExceeded(double dx, double dy, double dz, float chainLength) {
        double max = MAX_REACH_RATIO * chainLength;
        return dx * dx + dy * dy + dz * dz > max * max;
    }

    private static boolean driftExceeded(double dx, double dz, float chainLength) {
        double max = MAX_DRIFT_RATIO * chainLength;
        return dx * dx + dz * dz > max * max;
    }

    private static boolean yawExceeded(float yaw, float lockYaw) {
        float diff = yaw - lockYaw;
        while (diff > Math.PI) diff -= (float) (2.0 * Math.PI);
        while (diff < -Math.PI) diff += (float) (2.0 * Math.PI);
        return Math.abs(diff) > MAX_YAW_CHANGE;
    }
}
