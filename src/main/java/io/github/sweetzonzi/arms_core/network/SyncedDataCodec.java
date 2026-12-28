package io.github.sweetzonzi.arms_core.network;

import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import net.minecraft.network.RegistryFriendlyByteBuf;

import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import java.util.ArrayList;
import java.util.List;

/** 机体同步包中有序动作事件和呈现重置位的编码。 */
public final class SyncedDataCodec {
    private SyncedDataCodec() {
    }

    /** 一次增量中携带的运动事件及是否需要重置呈现缓冲。 */
    public record MotionBatch(List<MotionEvent> events, boolean reset, ByteImmutableList phases) {
    }

    /** 最低位表示重置，次低位表示有事件，其余位存相位字节数。普通步态与空闲帧共用一个字节的头。 */
    public static void writeMotionBatch(RegistryFriendlyByteBuf buffer, List<MotionEvent> events, boolean reset,
                                        ByteImmutableList phases) {
        buffer.writeVarInt((phases.size() << 2) | (events.isEmpty() ? 0 : 2) | (reset ? 1 : 0));
        for (int i = 0; i < phases.size(); i++) buffer.writeByte(phases.getByte(i));
        if (!events.isEmpty()) {
            buffer.writeVarInt(events.size());
            for (MotionEvent event : events) buffer.writeEnum(event);
        }
    }

    public static MotionBatch readMotionBatch(RegistryFriendlyByteBuf buffer) {
        int header = buffer.readVarInt();
        int size = header >>> 2;
        if (size > buffer.readableBytes()) throw new IllegalArgumentException("截断的步态相位表");
        var phases = ByteImmutableList.of();
        if (size > 0) {
            var bytes = new byte[size];
            buffer.readBytes(bytes);
            phases = ByteImmutableList.of(bytes);
        }
        int count = (header & 2) == 0 ? 0 : buffer.readVarInt();
        if (count < 0 || count > buffer.readableBytes()) throw new IllegalArgumentException("无效的运动事件数量");
        List<MotionEvent> events = count == 0 ? List.of() : new ArrayList<>(count);
        for (int i = 0; i < count; i++) events.add(buffer.readEnum(MotionEvent.class));
        return new MotionBatch(events, (header & 1) != 0, phases);
    }
}
