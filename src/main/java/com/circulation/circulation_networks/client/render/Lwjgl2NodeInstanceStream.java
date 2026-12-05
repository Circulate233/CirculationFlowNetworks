package com.circulation.circulation_networks.client.render;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.ARBInstancedArrays;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.opengl.GLSync;

import java.nio.ByteBuffer;

final class Lwjgl2NodeInstanceStream extends NodeInstanceStream {
    private final GLSync[] fences = new GLSync[3];

    Lwjgl2NodeInstanceStream() { super(GLContext.getCapabilities().OpenGL44 || GLContext.getCapabilities().GL_ARB_buffer_storage); }

    static boolean supportsInstancing() {
        var caps = GLContext.getCapabilities();
        return caps.OpenGL33 || (caps.OpenGL32 && caps.GL_ARB_instanced_arrays);
    }

    @Override void divisor(int attribute, int value) {
        if (GLContext.getCapabilities().OpenGL33) GL33.glVertexAttribDivisor(attribute, value);
        else ARBInstancedArrays.glVertexAttribDivisorARB(attribute, value);
    }

    @Override ByteBuffer allocate(long bytes) {
        storage = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, storage);
        if (GLContext.getCapabilities().OpenGL44) GL44.glBufferStorage(GL15.GL_ARRAY_BUFFER, bytes, MAP_FLAGS);
        else ARBBufferStorage.glBufferStorage(GL15.GL_ARRAY_BUFFER, bytes, MAP_FLAGS);
        return GL30.glMapBufferRange(GL15.GL_ARRAY_BUFFER, 0, bytes, MAP_FLAGS, null);
    }

    @Override boolean reclaim(int slot) {
        if (fences[slot] == null) return true;
        int result = GL32.glClientWaitSync(fences[slot], 0, 0L);
        if (result != GL32.GL_ALREADY_SIGNALED && result != GL32.GL_CONDITION_SATISFIED) return false;
        GL32.glDeleteSync(fences[slot]);
        fences[slot] = null;
        return true;
    }

    @Override void fence(int slot) {
        fences[slot] = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    @Override void releaseStorage() {
        for (int i = 0; i < fences.length; i++) {
            if (fences[i] != null) GL32.glDeleteSync(fences[i]);
            fences[i] = null;
        }
        GL15.glDeleteBuffers(storage);
        storage = 0;
    }
}
