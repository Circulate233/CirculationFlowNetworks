package com.circulation.circulation_networks.client.render;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.ARBInstancedArrays;
import org.lwjgl.opengl.GL33;

import java.nio.ByteBuffer;

final class Lwjgl3NodeInstanceStream extends NodeInstanceStream {
    private final long[] fences = new long[3];

    private final boolean dsa = GL.getCapabilities().OpenGL45 || GL.getCapabilities().GL_ARB_direct_state_access;

    Lwjgl3NodeInstanceStream() {
        super(GL.getCapabilities().OpenGL44 || GL.getCapabilities().GL_ARB_buffer_storage);
    }

    static boolean hasContext() { return GL.getCapabilities() != null; }

    static boolean supportsInstancing() {
        var caps = GL.getCapabilities();
        return caps.OpenGL33 || (caps.OpenGL32 && caps.GL_ARB_instanced_arrays);
    }

    @Override void divisor(int attribute, int value) {
        if (GL.getCapabilities().OpenGL33) GL33.glVertexAttribDivisor(attribute, value);
        else ARBInstancedArrays.glVertexAttribDivisorARB(attribute, value);
    }

    @Override ByteBuffer allocate(long bytes) {
        if (!dsa) {
            storage = GL15.glGenBuffers();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, storage);
            GL44C.glBufferStorage(GL15.GL_ARRAY_BUFFER, bytes, MAP_FLAGS);
            return GL30C.glMapBufferRange(GL15.GL_ARRAY_BUFFER, 0, bytes, MAP_FLAGS);
        }
        storage = GL45C.glCreateBuffers();
        GL45C.glNamedBufferStorage(storage, bytes, MAP_FLAGS);
        return GL45C.glMapNamedBufferRange(storage, 0, bytes, MAP_FLAGS);
    }

    @Override boolean reclaim(int slot) {
        if (fences[slot] == 0) return true;
        int result = GL32C.glClientWaitSync(fences[slot], 0, 0L);
        if (result != GL32C.GL_ALREADY_SIGNALED && result != GL32C.GL_CONDITION_SATISFIED) return false;
        GL32C.glDeleteSync(fences[slot]);
        fences[slot] = 0;
        return true;
    }

    @Override void fence(int slot) {
        fences[slot] = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    @Override void releaseStorage() {
        for (int i = 0; i < fences.length; i++) {
            if (fences[i] != 0) GL32C.glDeleteSync(fences[i]);
            fences[i] = 0;
        }
        GL15.glDeleteBuffers(storage);
        storage = 0;
    }
}
