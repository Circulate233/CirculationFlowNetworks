package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;

/** The FastTESR instance stream also serves the world overlays, with affine rows instead of rotations. */
final class OverlayInstances {
    private static final String VERTEX =
        "#version 120\n" +
        "attribute vec3 pos; attribute vec4 rowX, rowY, rowZ, tint;\n" +
        "uniform vec4 region;\n" +
        "void main() {\n" +
        "  vec4 p = vec4(pos, 1.0);\n" +
        "  vec3 world = vec3(dot(rowX, p), dot(rowY, p), dot(rowZ, p));\n" +
        "  vec4 eye = gl_ModelViewMatrix * vec4(world, 1.0);\n" +
        "  gl_Position = gl_ProjectionMatrix * eye; gl_ClipVertex = eye; gl_FogFragCoord = abs(eye.z);\n" +
        "  gl_FrontColor = tint; gl_BackColor = tint;\n" +
        "  vec2 uv = mix(region.xy, region.zw, pos.xy * 0.5 + 0.5);\n" +
        "  gl_TexCoord[0] = gl_TextureMatrix[0] * vec4(uv, 0.0, 1.0);\n" +
        "}";

    private static final int[] vaos = new int[OverlayBatch.Shape.values().length];
    private static final int[] vbos = new int[vaos.length];
    private static NodeInstanceStream stream;
    private static int program, regionUniform;
    private static boolean failed;

    private OverlayInstances() {}

    private static boolean initialize() {
        if (program != 0) return true;
        if (failed) return false;
        boolean lwjgl3 = NodeInstanceBatch.hasLwjgl3Context();
        if (!NodeInstanceBatch.supportsInstancing(lwjgl3)) return false;
        try {
            program = NodeInstanceBatch.createProgram(VERTEX, "pos", "rowX", "rowY", "rowZ", "tint");
            regionUniform = GL20.glGetUniformLocation(program, "region");
            stream = lwjgl3 ? new Lwjgl3NodeInstanceStream() : new Lwjgl2NodeInstanceStream();
            return true;
        } catch (RuntimeException error) {
            clear();
            failed = true;
            CirculationFlowNetworks.LOGGER.warn("Using the CPU vertex batch for world overlays", error);
            return false;
        }
    }

    static boolean draw(OverlayBatch batch, AtlasRegion region) {
        if (batch.isEmpty()) return true;
        if (!initialize() || GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) != 0) return false;
        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int previousBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        try {
            GL20.glUseProgram(program);
            if (region != null) GL20.glUniform4f(regionUniform, region.u0(), region.v0(), region.u1(), region.v1());
            bind(batch.shape);
            int floats = batch.count * OverlayBatch.STRIDE;
            stream.begin(floats).put(batch.poses, 0, floats);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stream.publish());
            for (int i = 0; i < 4; i++) {
                GL20.glVertexAttribPointer(i + 1, 4, GL11.GL_FLOAT, false, OverlayBatch.STRIDE * Float.BYTES,
                    stream.offset + i * 16L);
            }
            int mode = batch.shape == OverlayBatch.Shape.OUTLINE ? GL11.GL_LINES : GL11.GL_QUADS;
            GL31.glDrawArraysInstanced(mode, 0, batch.shape.vertices.length / 3, batch.count);
            stream.submitted();
            return true;
        } finally {
            GL20.glUseProgram(0);
            GL30.glBindVertexArray(previousVao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousBuffer);
        }
    }

    private static void bind(OverlayBatch.Shape shape) {
        int id = shape.ordinal();
        if (vaos[id] != 0) {
            GL30.glBindVertexArray(vaos[id]);
            return;
        }
        vaos[id] = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vaos[id]);
        vbos[id] = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbos[id]);
        var vertices = BufferUtils.createFloatBuffer(shape.vertices.length);
        vertices.put(shape.vertices).flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertices, GL15.GL_STATIC_DRAW);
        GL20.glVertexAttribPointer(0, 3, GL11.GL_FLOAT, false, 0, 0L);
        GL20.glEnableVertexAttribArray(0);
        for (int i = 1; i <= 4; i++) {
            GL20.glEnableVertexAttribArray(i);
            stream.divisor(i, 1);
        }
    }

    static void clear() {
        for (int i = 0; i < vaos.length; i++) {
            if (vaos[i] != 0) GL30.glDeleteVertexArrays(vaos[i]);
            if (vbos[i] != 0) GL15.glDeleteBuffers(vbos[i]);
            vaos[i] = vbos[i] = 0;
        }
        if (program != 0) GL20.glDeleteProgram(program);
        if (stream != null) stream.close();
        program = 0;
        stream = null;
        failed = false;
    }
}
