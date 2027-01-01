package io.github.sweetzonzi.arms_core.common.control;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 跨运动模式记录一次腾空经历。物理支撑和跳跃许可仍由控制器独立裁决。 */
final class AirborneTracker {
    private static final float AIR_CONFIRM_SECONDS = 0.12f;
    private static final float IMPACT_SPEED = 1.5f;
    private float unsupportedSeconds;
    // 有效着地后短暂回弹可能再次超过冲击阈值。重新稳定支撑后才允许单凭冲击判落地。
    private float stableSeconds = AIR_CONFIRM_SECONDS;
    private boolean impactArmed = true;
    private boolean airborne;
    private List<MotionEvent> events = List.of();

    boolean airborne() { return airborne; }
    List<MotionEvent> events() { return events; }

    List<MotionEvent> takeEvents() {
        var pending = events;
        events = List.of();
        return pending;
    }

    void reset() {
        unsupportedSeconds = 0f;
        airborne = false;
        stableSeconds = AIR_CONFIRM_SECONDS;
        impactArmed = true;
        events = List.of();
    }

    void clearEvents() {
        events = List.of();
    }

    /**
     * 物理线程处理没有步行足音的运动模式。
     * @param dt 物理步长（秒）
     * @param grounded 起跳冲量施加前是否接地
     * @param landingSpeed 沿触地法线的相对接近速度（m/s）
     * @param launched 本步是否成功起跳
     */
    void advance(float dt, boolean grounded, float landingSpeed, boolean launched) {
        advance(dt, grounded, landingSpeed, launched, MotionEvent.LAND, List.of());
    }

    /**
     * 物理线程按同一支撑样本裁决动作。整机落地覆盖逐腿脚步，同步起跳排在落地之后。
     * @param dt 物理步长（秒）
     * @param grounded 起跳冲量施加前是否接地
     * @param landingSpeed 沿触地法线的相对接近速度（m/s）
     * @param launched 本步是否成功起跳
     * @param landing 释放支撑前选出的落地动作，无发声腿时仅交付着地动画
     * @param steps 本步已确认的逐腿脚步
     */
    void advance(float dt, boolean grounded, float landingSpeed, boolean launched,
                 MotionEvent landing, List<MotionEvent> steps) {
        boolean landed = grounded && (airborne || impactArmed && unsupportedSeconds > 0f && landingSpeed >= IMPACT_SPEED);
        if (landed) impactArmed = false;
        stableSeconds = grounded && !launched ? stableSeconds + dt : 0f;
        if (stableSeconds + 1e-6f >= AIR_CONFIRM_SECONDS) impactArmed = true;
        unsupportedSeconds = grounded ? 0f : unsupportedSeconds + dt;
        airborne = launched || !grounded && (airborne || unsupportedSeconds + 1e-6f >= AIR_CONFIRM_SECONDS);
        if (landed) {
            events = launched ? List.of(landing, MotionEvent.JUMP) : List.of(landing);
        } else {
            events = launched ? List.of(MotionEvent.JUMP) : grounded ? steps : List.of();
        }
    }

    /**
     * 物理线程按接触前的相对法向速度分档。
     * @param speed 实际落速（m/s）
     * @param heavySpeed 素体重落地阈值（m/s）
     * @return 未达到冲击门槛时静音，达到重落地阈值时取重落地
     */
    static MotionEvent.@Nullable Kind impactKind(float speed, float heavySpeed) {
        if (!(speed >= IMPACT_SPEED)) return null;
        return speed >= heavySpeed ? MotionEvent.Kind.HEAVY_LAND : MotionEvent.Kind.LAND;
    }
}
