package com.circulation.circulation_networks.client.render;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** Three mapped regions. A busy region spills to an orphaned buffer without waiting for the GPU. */
abstract class NodeInstanceStream {
    private static final int SLOTS = 3;
    static final int MAP_FLAGS = 0x0002 | 0x0040 | 0x0080; // WRITE | PERSISTENT | COHERENT
    private int regionFloats, region, orphan;
    int storage;
    private boolean persistent, mappedWrite, reported;
    private FloatBuffer staging, mapped;
    long offset;

    NodeInstanceStream(boolean persistent) { this.persistent = persistent; }

    abstract void divisor(int attribute, int value);
    abstract ByteBuffer allocate(long bytes);
    abstract boolean reclaim(int slot);
    abstract void fence(int slot);
    abstract void releaseStorage();

    FloatBuffer begin(int floats) {
        region = (region + 1) % SLOTS;
        if (persistent && regionFloats < floats) {
            if (storage != 0) releaseStorage();
            regionFloats = Math.max(floats, Math.max(1024, regionFloats * 2));
            ByteBuffer bytes = allocate((long)regionFloats * Float.BYTES * SLOTS);
            if (bytes == null) {
                releaseStorage();
                persistent = false;
            } else {
                mapped = bytes.order(ByteOrder.nativeOrder()).asFloatBuffer();
            }
        }
        mappedWrite = persistent && reclaim(region);
        if (mappedWrite) {
            int start = region * regionFloats;
            offset = (long)start * Float.BYTES;
            mapped.clear();
            mapped.position(start);
            mapped.limit(start + floats);
            return mapped;
        }
        offset = 0;
        if (staging == null || staging.capacity() < floats)
            staging = BufferUtils.createFloatBuffer(Math.max(floats, staging == null ? 256 : staging.capacity() * 2));
        staging.clear();
        return staging;
    }

    int publish() {
        if (!reported) {
            org.apache.logging.log4j.LogManager.getLogger("Circulation Flow Networks").info(
                "Node instancing active: {}, {}", getClass().getSimpleName(),
                persistent ? "persistent mapped ring" : "orphaned instance buffer");
            reported = true;
        }
        if (mappedWrite) return storage;
        if (orphan == 0) orphan = GL15.glGenBuffers();
        staging.flip();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, orphan);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, staging, GL15.GL_STREAM_DRAW);
        return orphan;
    }

    void submitted() {
        if (mappedWrite) fence(region);
    }

    void close() {
        if (storage != 0) releaseStorage();
        if (orphan != 0) GL15.glDeleteBuffers(orphan);
    }
}
