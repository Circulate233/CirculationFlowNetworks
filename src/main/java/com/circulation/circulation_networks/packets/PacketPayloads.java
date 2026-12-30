package com.circulation.circulation_networks.packets;

import io.netty.buffer.ByteBuf;

final class PacketPayloads {

    private PacketPayloads() {}

    static int readCount(ByteBuf buffer, int minimumEntryBytes, String field) {
        int count = buffer.readInt();
        if (count < 0 || count > buffer.readableBytes() / minimumEntryBytes) {
            throw new IllegalArgumentException("Invalid " + field + " count: " + count);
        }
        return count;
    }

    static boolean validOrdinal(int ordinal, int count) {
        return ordinal >= 0 && ordinal < count;
    }
}
