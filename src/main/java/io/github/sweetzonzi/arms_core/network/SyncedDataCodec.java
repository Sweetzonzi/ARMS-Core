package io.github.sweetzonzi.arms_core.network;

import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import net.minecraft.network.RegistryFriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/** 机体同步包中有序动作事件和呈现重置位的编码。 */
public final class SyncedDataCodec {
    private SyncedDataCodec() {
    }

    /** 一次增量中携带的运动事件及是否需要重置呈现缓冲。 */
    public record MotionBatch(List<MotionEvent> events, boolean reset) {
    }

    /** 低位存重置标识，其余位存事件数量；没有事件时只占一个 varint。 */
    public static void writeMotionBatch(RegistryFriendlyByteBuf buffer, List<MotionEvent> events, boolean reset) {
        buffer.writeVarInt((events.size() << 1) | (reset ? 1 : 0));
        for (MotionEvent event : events) buffer.writeEnum(event);
    }

    public static MotionBatch readMotionBatch(RegistryFriendlyByteBuf buffer) {
        int header = buffer.readVarInt();
        int count = header >>> 1;
        if (count > buffer.readableBytes()) throw new IllegalArgumentException("截断的运动事件列表");
        List<MotionEvent> events = count == 0 ? List.of() : new ArrayList<>(count);
        for (int i = 0; i < count; i++) events.add(buffer.readEnum(MotionEvent.class));
        return new MotionBatch(events, (header & 1) != 0);
    }
}
