package com.circulation.circulation_networks.packets;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PacketPayloadsTest {

    private final ByteBuf buffer = Unpooled.buffer();

    @AfterEach
    void release() {
        buffer.release();
    }

    @Test
    void aNetworkLinkCountMustFitTheRemainingPayloadBeforeAllocation() {
        buffer.writeByte(NodeNetworkRendering.NODE_ADD).writeInt(Integer.MAX_VALUE).writeLong(12L);
        assertThrows(IllegalArgumentException.class, () -> new NodeNetworkRendering().fromBytes(buffer));
    }

    @Test
    void aConfigOverrideCountCannotBeNegative() {
        buffer.writeByte(ConfigOverrideRendering.SET).writeInt(-1);
        assertThrows(IllegalArgumentException.class, () -> new ConfigOverrideRendering().fromBytes(buffer));
    }

    @Test
    void aContainerValueLengthCannotExceedItsFrame() {
        buffer.writeShort(3).writeByte(1).writeBoolean(false).writeInt(10).writeByte(7);
        assertThrows(IllegalArgumentException.class, () -> new ContainerValueConfig().fromBytes(buffer));
    }

    @Test
    void validCountKeepsTheFollowingPayloadUntouched() {
        buffer.writeInt(2).writeLong(12L).writeLong(-1L);
        assertEquals(2, PacketPayloads.readCount(buffer, Long.BYTES, "test"));
        assertEquals(12L, buffer.readLong());
        assertEquals(-1L, buffer.readLong());
        assertFalse(buffer.isReadable());
    }

    @Test
    void enumIdsMustBeWithinTheirDeclaredRange() {
        assertFalse(PacketPayloads.validOrdinal(-1, 3));
        assertFalse(PacketPayloads.validOrdinal(3, 3));
        assertTrue(PacketPayloads.validOrdinal(0, 3));
        assertTrue(PacketPayloads.validOrdinal(2, 3));
    }
}
