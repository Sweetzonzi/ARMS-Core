package io.github.sweetzonzi.arms_core.network;

import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.syncher.SynchedEntityData;

import java.util.ArrayList;
import java.util.List;

/** 装配体同步字段与运动事件的公共线上格式，供创建、增量、生成数据共用。 */
public final class SyncedDataCodec {
    private static final int TERMINATOR = 255;

    private SyncedDataCodec() {
    }

    /** 一次增量中携带的运动事件及是否需要重置呈现缓冲。 */
    public record MotionBatch(List<MotionEvent> events, boolean reset) {
    }

    /** 逐条写入同步字段，并以终结符结束。 */
    public static void writeValues(RegistryFriendlyByteBuf buffer,
                                   List<SynchedEntityData.DataValue<?>> values) {
        for (SynchedEntityData.DataValue<?> value : values) value.write(buffer);
        buffer.writeByte(TERMINATOR);
    }

    /** 读取到终结符为止的同步字段。 */
    public static List<SynchedEntityData.DataValue<?>> readValues(RegistryFriendlyByteBuf buffer) {
        List<SynchedEntityData.DataValue<?>> values = new ArrayList<>();
        int id;
        while ((id = buffer.readUnsignedByte()) != TERMINATOR) {
            values.add(SynchedEntityData.DataValue.read(buffer, id));
        }
        return values;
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
