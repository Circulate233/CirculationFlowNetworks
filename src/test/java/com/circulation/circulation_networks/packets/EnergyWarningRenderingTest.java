package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.CFNConfig;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EnergyWarningRenderingTest {
    private final boolean original = CFNConfig.NODE.rendering.energyWarningIcons;
    private final EnergyWarningRendering codec = new EnergyWarningRendering();
    private final FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

    @AfterEach
    void reset() {
        CFNConfig.NODE.rendering.energyWarningIcons = original;
        buffer.release();
    }

    @Test
    void disabledDecoderConsumesEvenMalformedFramesAndNeverQueuesThemAfterReenable() {
        CFNConfig.NODE.rendering.energyWarningIcons = false;
        buffer.writeInt(-1).writeLong(17);
        var ignored = codec.decode(buffer);
        assertFalse(buffer.isReadable());

        CFNConfig.NODE.rendering.energyWarningIcons = true;
        assertNotScheduled(ignored);
        buffer.clear().writeInt(-1).writeLong(17);
        assertThrows(IllegalArgumentException.class, () -> codec.decode(buffer));
    }

    @Test
    void enabledPayloadKeepsItsWireFormatAndChecksTheOptionAgainAtDispatch() {
        CFNConfig.NODE.rendering.energyWarningIcons = true;
        var packet = new EnergyWarningRendering("test:dim", 42, 7, new LongArrayList(new long[]{12, -99}));
        packet.encode(buffer);
        assertEquals(8, buffer.readInt());
        buffer.skipBytes(8);
        assertEquals(42, buffer.readLong());
        assertEquals(7, buffer.readLong());
        assertEquals(2, buffer.readInt());
        assertEquals(12, buffer.readLong());
        assertEquals(-99, buffer.readLong());
        assertFalse(buffer.isReadable());
        buffer.readerIndex(0);
        var decoded = codec.decode(buffer);
        assertFalse(buffer.isReadable());

        CFNConfig.NODE.rendering.energyWarningIcons = false;
        assertNotScheduled(decoded);
    }

    private void assertNotScheduled(EnergyWarningRendering message) {
        var context = mock(NetworkEvent.Context.class);
        codec.handle(message, () -> context);
        verify(context).setPacketHandled(true);
        verifyNoMoreInteractions(context);
    }
}
