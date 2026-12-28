package io.github.sweetzonzi.arms_core.common.control;

import io.github.sweetzonzi.arms_core.common.control.presentation.MechaAnimPresenter;
import io.github.sweetzonzi.arms_core.common.control.presentation.MechaMotionInputs;
import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** 物理线程与主线程间的单写单读通道。状态取最新，事件保留到同一次取走。 */
public final class MotionChannel {
    /**
     * @param state 最新逻辑快照，尚未发布时为空
     * @param events 自上次取走后积累的动作事件
     * @param reset 是否清空此前的呈现历史
     * @param phases 共享轨道在首字节，其余为安装序的逐腿相位。空表使用常规动画播放
     * @param motion 客户端呈现的位姿、速度和意图，与同帧逻辑状态一起交给物理线程
     * @param walkRate 随位姿呈现的 WALK 播放倍率，同一档位内也会变化
     */
    public record Frame(MechaControl.LogicStateSnapshot state, List<MotionEvent> events, boolean reset,
                        float walkRate, ByteImmutableList phases, @Nullable MechaMotionInputs.Sample motion) {
        public Frame(MechaControl.LogicStateSnapshot state, List<MotionEvent> events, boolean reset, float walkRate) {
            this(state, events, reset, walkRate, ByteImmutableList.of(), null);
        }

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
    // 服务端物理步只覆盖私有缓冲。主线程取走时才复制成可跨线程交付的相位表。
    private byte[] writing;
    private ByteImmutableList latestPhases = ByteImmutableList.of();

    public synchronized void publishPhysics(MechaControl.LogicStateSnapshot state, List<MotionEvent> events,
                                            boolean reset, MechaAnimPresenter presenter) {
        writing = presenter.packWalkPhases(writing);
        publish(state, events, reset, presenter.getWalkRate(), latestPhases, null);
    }

    public MechaControl.LogicStateSnapshot latest() { return pending.state(); }

    public void publish(MechaControl.LogicStateSnapshot state, List<MotionEvent> events, boolean reset) {
        publish(state, events, reset, 1f);
    }

    public void publish(MechaControl.LogicStateSnapshot state, List<MotionEvent> events,
                        boolean reset, float walkRate) {
        publish(state, events, reset, walkRate, ByteImmutableList.of(), null);
    }

    synchronized void publish(MechaControl.LogicStateSnapshot state, List<MotionEvent> events,
                              boolean reset, float walkRate, ByteImmutableList phases, @Nullable MechaMotionInputs.Sample motion) {
        latestRate = walkRate;
        latestPhases = phases;
        if (!reset && events.isEmpty() && motion == pending.motion() && state.equals(pending.state())) return;
        if (!reset && !pending.events().isEmpty()) {
            var merged = new ArrayList<>(pending.events());
            merged.addAll(events);
            events = merged;
        }
        pending = new Frame(state, events, reset || pending.reset(), walkRate, phases, motion);
    }

    public synchronized Frame drain() {
        var frame = pending;
        if (writing != null) {
            latestPhases = writing.length == 0 ? ByteImmutableList.of() : ByteImmutableList.of(writing.clone());
        }
        if (frame.walkRate() != latestRate || frame.phases() != latestPhases) {
            frame = new Frame(frame.state(), frame.events(), frame.reset(), latestRate, latestPhases, frame.motion());
        }
        if (frame.reset() || !frame.events().isEmpty()) {
            pending = new Frame(frame.state(), List.of(), false, latestRate, latestPhases, frame.motion());
        } else if (frame != pending) {
            pending = frame;
        }
        return frame;
    }
}
