package com.circulation.circulation_networks.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.function.Supplier;

final class ModernNodeInstances {
    private static final HashMap<Mesh, Mesh> templates = new HashMap<>();
    private static final IdentityHashMap<VertexBuffer, Mesh> buffers = new IdentityHashMap<>();
    private static final ArrayList<Mesh> pending = new ArrayList<>();
    private static final Matrix4f worldView = new Matrix4f();
    private static ShaderInstance shader;
    static final int MATRIX_ATTRIBUTE = 8;
    private static int instances;
    private static Lwjgl3NodeInstanceStream stream;
    private static boolean collecting;

    private static final class Mesh {
        final int[] vertices;
        final int hash, indexCount;
        VertexBuffer vbo;
        int references, used;
        float[] poses;

        Mesh(ByteBuffer bytes, int indexCount) {
            this.indexCount = indexCount;
            vertices = new int[bytes.remaining() / Integer.BYTES];
            bytes.asIntBuffer().get(vertices);
            hash = Arrays.hashCode(vertices);
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return this == other || other instanceof Mesh m && indexCount == m.indexCount && Arrays.equals(vertices, m.vertices);
        }
    }

    static VertexBuffer retain(ByteBuffer bytes, int count, Supplier<VertexBuffer> upload, Runnable discard) {
        Mesh mesh = new Mesh(bytes, count);
        Mesh existing = templates.get(mesh);
        if (existing != null) {
            discard.run();
            existing.references++;
            return existing.vbo;
        }
        mesh.vbo = upload.get();
        mesh.references = 1;
        templates.put(mesh, mesh);
        buffers.put(mesh.vbo, mesh);
        return mesh.vbo;
    }

    static void release(VertexBuffer vbo) {
        Mesh mesh = buffers.get(vbo);
        if (mesh == null) {
            vbo.close(); // Empty resource-pack mesh.
        } else if (--mesh.references == 0 && mesh.used == 0) {
            dispose(mesh);
        }
    }

    private static void dispose(Mesh mesh) {
        buffers.remove(mesh.vbo);
        templates.remove(mesh);
        mesh.vbo.close();
    }

    static void setShader(ShaderInstance replacement) {
        shader = replacement;
        if (shader != null && (shader.MODEL_VIEW_MATRIX == null || shader.PROJECTION_MATRIX == null || shader.COLOR_MODULATOR == null ||
            shader.FOG_COLOR == null || shader.FOG_START == null || shader.FOG_END == null || shader.FOG_SHAPE == null)) shader = null;
        if (shader != null && GL20.glGetAttribLocation(shader.getId(), "InstanceMatrix") != MATRIX_ATTRIBUTE) shader = null;
    }

    static void begin() {
        discardPending();
        collecting = shader != null;
        if (collecting) worldView.set(RenderSystem.getModelViewMatrix());
    }

    static boolean collecting() { return collecting; }

    static boolean differentView() { return collecting && !worldView.equals(RenderSystem.getModelViewMatrix()); }

    static void add(VertexBuffer vbo, Matrix4f pose) {
        Mesh mesh = buffers.get(vbo);
        if (mesh == null || mesh.indexCount == 0) return;
        if (mesh.used == 0) pending.add(mesh);
        if (mesh.poses == null) mesh.poses = new float[64];
        if (mesh.used == mesh.poses.length) mesh.poses = Arrays.copyOf(mesh.poses, mesh.used * 2);
        pose.get(mesh.poses, mesh.used);
        mesh.used += 16;
        instances++;
    }

    static void flush() {
        collecting = false;
        if (instances == 0) return;
        ShaderInstance previousShader = RenderSystem.getShader();
        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int previousBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        try {
            RotatingModelVBORenderer.prepareInstanceShader(shader, worldView);
            drawPending();
        } finally {
            shader.clear();
            RenderSystem.setShader(() -> previousShader);
            VertexBuffer.unbind();
            GlStateManager._glBindVertexArray(previousVao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousBuffer);
            RotatingModelVBORenderer.finishInstanceDraw();
            discardPending();
        }
    }

    static void drawPending() {
        if (stream == null) stream = new Lwjgl3NodeInstanceStream();
        FloatBuffer staging = stream.begin(instances * 16);
        for (Mesh mesh : pending) staging.put(mesh.poses, 0, mesh.used);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stream.publish());
        long offset = stream.offset;
        try {
            for (Mesh mesh : pending) {
                drawInstances(mesh.vbo, VertexFormat.Mode.QUADS, mesh.indexCount, mesh.used / 16, offset);
                offset += (long) mesh.used * Float.BYTES;
            }
        } finally {
            stream.submitted();
        }
    }

    static void drawOverlay(VertexBuffer vbo, VertexFormat.Mode mode, OverlayBatch batch) {
        if (stream == null) stream = new Lwjgl3NodeInstanceStream();
        int floats = batch.count * OverlayBatch.STRIDE;
        stream.begin(floats).put(batch.poses, 0, floats);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, stream.publish());
        try {
            int indices = mode.indexCount(batch.shape.vertices.length / 3);
            drawInstances(vbo, mode, indices, batch.count, stream.offset);
        } finally {
            stream.submitted();
        }
    }

    private static void drawInstances(VertexBuffer vbo, VertexFormat.Mode mode, int indexCount, int count, long offset) {
        vbo.bind();
        try {
            for (int column = 0; column < 4; column++) {
                int attr = MATRIX_ATTRIBUTE + column;
                GL20.glEnableVertexAttribArray(attr);
                GL20.glVertexAttribPointer(attr, 4, GL11.GL_FLOAT, false, 64, offset + column * 16L);
                stream.divisor(attr, 1);
            }
            int indexType = RenderSystem.getSequentialBuffer(mode).type().asGLType;
            GL31.glDrawElementsInstanced(mode.asGLMode, indexCount, indexType, 0L, count);
        } finally {
            // The same VAO can next be drawn with the vanilla single-instance shader.
            for (int column = 0; column < 4; column++) {
                stream.divisor(MATRIX_ATTRIBUTE + column, 0);
                GL20.glDisableVertexAttribArray(MATRIX_ATTRIBUTE + column);
            }
        }
    }

    private static void discardPending() {
        collecting = false;
        for (Mesh mesh : pending) {
            mesh.used = 0;
            if (mesh.references == 0) dispose(mesh);
        }
        pending.clear();
        instances = 0;
    }

    static void clear() {
        discardPending();
        if (stream != null) stream.close();
        stream = null;
    }
}
