package io.github.sweetzonzi.arms_core.common.control;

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

    // grounded 是施加起跳冲量之前的接地结果，允许同一步先触地再起跳。
    void advance(float dt, boolean grounded, float landingSpeed, boolean launched) {
        boolean landed = grounded && (airborne || impactArmed && unsupportedSeconds > 0f && landingSpeed >= IMPACT_SPEED);
        if (landed) impactArmed = false;
        stableSeconds = grounded && !launched ? stableSeconds + dt : 0f;
        if (stableSeconds + 1e-6f >= AIR_CONFIRM_SECONDS) impactArmed = true;
        unsupportedSeconds = grounded ? 0f : unsupportedSeconds + dt;
        airborne = launched || !grounded && (airborne || unsupportedSeconds + 1e-6f >= AIR_CONFIRM_SECONDS);
        if (landed) {
            events = launched ? List.of(MotionEvent.LAND, MotionEvent.JUMP) : List.of(MotionEvent.LAND);
        } else {
            events = launched ? List.of(MotionEvent.JUMP) : List.of();
        }
    }
}
