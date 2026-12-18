package io.github.sweetzonzi.arms_core.common.control;

import java.util.ArrayList;
import java.util.List;

/** 物理线程与主线程间的单写单读通道。状态取最新，事件保留到同一次取走。 */
public final class MotionChannel {
    public record Frame(MechaControl.LogicStateSnapshot state, List<MotionEvent> events, boolean reset) {
        public Frame {
            events = List.copyOf(events);
        }
    }

    private volatile Frame pending = new Frame(null, List.of(), false);

    public MechaControl.LogicStateSnapshot latest() { return pending.state(); }

    public synchronized void publish(MechaControl.LogicStateSnapshot state, List<MotionEvent> events, boolean reset) {
        if (!reset && events.isEmpty() && state.equals(pending.state())) return;
        if (!reset && !pending.events().isEmpty()) {
            var merged = new ArrayList<>(pending.events());
            merged.addAll(events);
            events = merged;
        }
        pending = new Frame(state, events, reset || pending.reset());
    }

    public synchronized Frame drain() {
        var frame = pending;
        if (frame.reset() || !frame.events().isEmpty()) pending = new Frame(frame.state(), List.of(), false);
        return frame;
    }
}
