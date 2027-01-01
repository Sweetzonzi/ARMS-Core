package io.github.sweetzonzi.arms_core.common.control.presentation;

import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.MotionChannel.Frame;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.machine_max.common.mech.PoseDelayBuffer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.List;

/** 仅客户端主线程。以位姿样本下标关联完整快照，共用位姿的停顿、追帧和传送判定。 */
public final class PoseMotionBuffer {
    private record Sample(long index, Frame frame, MechaMotionInputs.Sample motion) {}
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private volatile @Nullable MechaMotionInputs.Sample presentedMotion;

    public @Nullable MechaMotionInputs.Sample presentedMotion() { return presentedMotion; }

    public void push(PoseDelayBuffer pose, Frame frame, MechaControl control, MechaMotionInputs.Sample motion) {
        control.receiveLogicState(frame.state());
        long index = pose.newestIndex();
        if (frame.reset() || index <= 0) {
            samples.clear();
            presentedMotion = motion;
            control.presentLogicState(frame.state(), frame.events(), true, frame.walkRate(), frame.phases(), motion);
            return;
        }
        samples.addLast(new Sample(index, frame, motion));
        // 按 PoseDelayBuffer 的环形容量保留历史，追帧时直接跳过积压。
        while (samples.size() > 16) samples.removeFirst();
    }

    /**
     * 客户端主线程在推进位姿后交付对应动作，追帧时丢弃跳过的样本。
     * @param pose 已推进的位姿缓冲
     * @param control 接收动画状态的机体控制器
     * @return 本次首次呈现的动作，停帧或没有对应样本时返回空列表
     */
    public List<MotionEvent> advance(PoseDelayBuffer pose, MechaControl control) {
        long right = pose.isInterpolating() ? pose.cursorIndex() + 1 : pose.newestIndex();
        List<MotionEvent> events = List.of();
        while (!samples.isEmpty() && samples.getFirst().index() <= right) {
            Sample sample = samples.removeFirst();
            if (sample.index() == right) {
                presentedMotion = sample.motion();
                Frame frame = sample.frame();
                events = frame.events();
                control.presentLogicState(frame.state(), frame.events(), false, frame.walkRate(), frame.phases(), sample.motion());
            }
        }
        return events;
    }
}
