package io.github.sweetzonzi.arms_core.network;

import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import net.minecraft.network.RegistryFriendlyByteBuf;

import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import java.util.ArrayList;
import java.util.List;

/** 机体同步包中有序动作事件和呈现重置位的编码。 */
public final class SyncedDataCodec {
    private static final MotionEvent.Kind[] KINDS = MotionEvent.Kind.values();

    private SyncedDataCodec() {
    }

    /** 一次增量中携带的运动事件及是否需要重置呈现缓冲。 */
    public record MotionBatch(List<MotionEvent> events, boolean reset, ByteImmutableList phases) {
    }

    /**
     * 服务端编码动作批次。头部最低两位表示重置和有事件，高位是相位表长度。
     * 每个事件占一个变长整数，低三位是类型，高位是足端安装序号加一，零表示无足音。
     *
     * @param buffer 发送缓冲区
     * @param events 按物理步排序的动作
     * @param reset 是否重置呈现历史
     * @param phases 共享及逐腿相位字节
     */
    public static void writeMotionBatch(RegistryFriendlyByteBuf buffer, List<MotionEvent> events, boolean reset,
                                        ByteImmutableList phases) {
        buffer.writeVarInt((phases.size() << 2) | (events.isEmpty() ? 0 : 2) | (reset ? 1 : 0));
        for (int i = 0; i < phases.size(); i++) buffer.writeByte(phases.getByte(i));
        if (!events.isEmpty()) {
            buffer.writeVarInt(events.size());
            for (MotionEvent event : events) buffer.writeVarInt(((event.foot() + 1) << 3) | event.kind().ordinal());
        }
    }

    /**
     * 客户端收包线程解码动作批次。装配就绪后由呈现端核实足端下标。
     *
     * @param buffer 下行缓冲区
     * @return 有序动作、重置标志与步态相位。截断或非法编码抛出异常
     */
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
        for (int i = 0; i < count; i++) {
            int code = buffer.readVarInt();
            int kind = code & 7;
            if (code < 0 || kind >= KINDS.length) throw new IllegalArgumentException("无效的运动事件 " + code);
            events.add(new MotionEvent(KINDS[kind], (code >>> 3) - 1));
        }
        return new MotionBatch(events, (header & 1) != 0, phases);
    }
}
