package io.github.sweetzonzi.arms_core.network;

import io.github.sweetzonzi.arms_core.common.control.WalkFootprint;
import io.github.sweetzonzi.arms_core.network.payload.WalkDebugPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WalkDebugPayloadTest {
    @Test
    void roundTripKeepsAssemblyTimeOrderAndWorldPrecision() {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            var toggle = new WalkDebugPayload.Toggle(UUID.randomUUID(), true);
            var packet = new WalkDebugPayload(toggle.coreId(), List.of(
                    new WalkFootprint(2, WalkFootprint.Kind.ACTIVE, 16_000_000.012, 0.5, -1, -2f, 0.1f, 1f),
                    new WalkFootprint(4, WalkFootprint.Kind.FORECAST, 16_000_000.123, 1, 1, 1f, 0.6f, 1f)));
            WalkDebugPayload.Toggle.CODEC.encode(buf, toggle);
            WalkDebugPayload.CODEC.encode(buf, packet);
            assertEquals(toggle, WalkDebugPayload.Toggle.CODEC.decode(buf));
            assertEquals(packet, WalkDebugPayload.CODEC.decode(buf));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }
}
