package io.github.sweetzonzi.arms_core.common.control.presentation;

import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.MotionChannel.Frame;
import io.github.sweetzonzi.machine_max.common.mech.PoseDelayBuffer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;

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

    public void advance(PoseDelayBuffer pose, MechaControl control) {
        long right = pose.isInterpolating() ? pose.cursorIndex() + 1 : pose.newestIndex();
        while (!samples.isEmpty() && samples.getFirst().index() <= right) {
            Sample sample = samples.removeFirst();
            if (sample.index() == right) {
                presentedMotion = sample.motion();
                Frame frame = sample.frame();
                control.presentLogicState(frame.state(), frame.events(), false, frame.walkRate(), frame.phases(), sample.motion());
            }
        }
    }
}
