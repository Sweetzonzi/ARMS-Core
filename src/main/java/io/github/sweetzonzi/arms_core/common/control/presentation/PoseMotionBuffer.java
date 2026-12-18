package io.github.sweetzonzi.arms_core.common.control.presentation;

import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.MotionChannel.Frame;
import io.github.sweetzonzi.machine_max.common.mech.PoseDelayBuffer;

import java.util.ArrayDeque;

/** 仅客户端主线程。以位姿样本下标关联完整快照，共用位姿的停顿、追帧和传送判定。 */
public final class PoseMotionBuffer {
    private record Sample(long index, Frame frame) {}
    private final ArrayDeque<Sample> samples = new ArrayDeque<>();

    public void push(PoseDelayBuffer pose, Frame frame, MechaControl control) {
        control.receiveLogicState(frame.state());
        long index = pose.newestIndex();
        if (frame.reset() || index <= 0) {
            samples.clear();
            control.presentLogicState(frame.state(), frame.events(), true);
            return;
        }
        samples.addLast(new Sample(index, frame));
        // 按 PoseDelayBuffer 的环形容量保留历史，追帧时直接跳过积压。
        while (samples.size() > 16) samples.removeFirst();
    }

    public void advance(PoseDelayBuffer pose, MechaControl control) {
        long right = pose.isInterpolating() ? pose.cursorIndex() + 1 : pose.newestIndex();
        while (!samples.isEmpty() && samples.getFirst().index() <= right) {
            Sample sample = samples.removeFirst();
            if (sample.index() == right) {
                Frame frame = sample.frame();
                control.presentLogicState(frame.state(), frame.events(), false);
            }
        }
    }
}
