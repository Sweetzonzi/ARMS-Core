package io.github.sweetzonzi.arms_core.common.control;

import java.util.ArrayList;
import java.util.List;

/** 物理线程与主线程间的单写单读通道。状态取最新，事件保留到同一次取走。 */
public final class MotionChannel {
    /**
     * @param state 最新逻辑快照，尚未发布时为空
     * @param events 自上次取走后积累的动作事件
     * @param reset 是否清空此前的呈现历史
     * @param walkRate 随位姿呈现的 WALK 播放倍率，同一档位内也会变化
     */
    public record Frame(MechaControl.LogicStateSnapshot state, List<MotionEvent> events, boolean reset, float walkRate) {
        public Frame(MechaControl.LogicStateSnapshot state, List<MotionEvent> events, boolean reset) {
            this(state, events, reset, 1f);
        }

        public Frame {
            events = List.copyOf(events);
        }
    }

    private volatile Frame pending = new Frame(null, List.of(), false);
    // 倍率每个物理子步都可能变化。仅倍率变化时延迟到 drain 再构造帧。
    private float latestRate = 1f;

    public MechaControl.LogicStateSnapshot latest() { return pending.state(); }

    public void publish(MechaControl.LogicStateSnapshot state, List<MotionEvent> events, boolean reset) {
        publish(state, events, reset, 1f);
    }

    public synchronized void publish(MechaControl.LogicStateSnapshot state, List<MotionEvent> events,
                                     boolean reset, float walkRate) {
        latestRate = walkRate;
        if (!reset && events.isEmpty() && state.equals(pending.state())) return;
        if (!reset && !pending.events().isEmpty()) {
            var merged = new ArrayList<>(pending.events());
            merged.addAll(events);
            events = merged;
        }
        pending = new Frame(state, events, reset || pending.reset(), walkRate);
    }

    public synchronized Frame drain() {
        var frame = pending;
        if (frame.walkRate() != latestRate) frame = new Frame(frame.state(), frame.events(), frame.reset(), latestRate);
        if (frame.reset() || !frame.events().isEmpty()) {
            pending = new Frame(frame.state(), List.of(), false, latestRate);
        } else if (frame != pending) {
            pending = frame;
        }
        return frame;
    }
}
