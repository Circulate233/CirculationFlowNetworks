package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import net.minecraft.client.renderer.BufferBuilder;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Opaque FastTESR pass. Each equal BLOCK mesh has one static VBO, including its baked AO and light. */
public final class NodeInstanceBatch {
    private static final int POSE_FLOATS = 10;
    private static final int POSE_BYTES = POSE_FLOATS * Float.BYTES;
    private static final int BLOCK_BYTES = 7 * Integer.BYTES;
    private static final Map<Mesh, Mesh> meshes = new HashMap<>();
    private static final ArrayList<Mesh> pending = new ArrayList<>();
    private static BufferBuilder target;
    private static boolean checked, available, failed, lwjgl3;
    private static int program, count;
    private static NodeInstanceStream stream;
    private static IntBuffer geometryUpload;

    // A vertex-only compatibility program keeps the engine's fragment pipeline (atlas,
    // lightmap, texture combiners, alpha test, blending and fog).
    private static final String VERTEX =
        "#version 120\n" +
        "attribute vec3 pos, origin, pivot; attribute vec4 colour, rotation; attribute vec2 uv, light;\n" +
        "void main() {\n" +
        "  vec3 v = pos - pivot; vec3 t = 2.0 * cross(rotation.xyz, v);\n" +
        "  vec4 eye = gl_ModelViewMatrix * vec4(origin + pos + rotation.w * t + cross(rotation.xyz, t), 1.0);\n" +
        "  gl_Position = gl_ProjectionMatrix * eye; gl_ClipVertex = eye; gl_FogFragCoord = abs(eye.z);\n" +
        "  gl_FrontColor = colour; gl_BackColor = colour;\n" +
        "  gl_TexCoord[0] = gl_TextureMatrix[0] * vec4(uv, 0.0, 1.0);\n" +
        "  gl_TexCoord[1] = gl_TextureMatrix[1] * vec4(light, 0.0, 1.0);\n" +
        "}";

    private NodeInstanceBatch() {}

    public static boolean hasLwjgl3Context() {
        try {
            return Lwjgl3NodeInstanceStream.hasContext();
        } catch (LinkageError | IllegalStateException absent) {
            return false;
        }
    }

    static final class Mesh {
        final int[] vertices;
        private final int hash;
        private int references, vao, vbo, used;
        private float[] poses;

        private Mesh(int[] vertices) {
            this.vertices = vertices;
            hash = Arrays.hashCode(vertices);
        }

        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return this == other || other instanceof Mesh && Arrays.equals(vertices, ((Mesh) other).vertices);
        }
    }

    static Mesh retain(int[] vertices) {
        Mesh candidate = new Mesh(vertices);
        Mesh existing = meshes.putIfAbsent(candidate, candidate);
        Mesh mesh = existing == null ? candidate : existing;
        mesh.references++;
        return mesh;
    }

    static void release(Mesh mesh) {
        if (--mesh.references == 0 && mesh.used == 0) dispose(mesh);
    }

    private static void dispose(Mesh mesh) {
        meshes.remove(mesh);
        if (mesh.vao != 0) GL30.glDeleteVertexArrays(mesh.vao);
        if (mesh.vbo != 0) GL15.glDeleteBuffers(mesh.vbo);
    }

    public static void begin(BufferBuilder buffer) {
        discardPending();
        target = buffer;
        checked = false;
    }

    static boolean submit(BufferBuilder buffer, Mesh mesh, double x, double y, double z,
                          float angle, float px, float py, float pz, float ax, float ay, float az) {
        if (target == null || target != buffer || failed) return false;
        if (!checked) {
            checked = true;
            if (stream == null) lwjgl3 = hasLwjgl3Context();
            available = supportsInstancing(lwjgl3)
                && GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) == 0 && initialize();
        }
        if (!available) return false;
        if (mesh.vertices.length == 0) return true;
        if (mesh.used == 0) pending.add(mesh);
        if (mesh.poses == null) mesh.poses = new float[4 * POSE_FLOATS];
        if (mesh.used == mesh.poses.length) mesh.poses = Arrays.copyOf(mesh.poses, mesh.used * 2);
        int i = mesh.used;
        float[] p = mesh.poses;
        p[i] = (float)x; p[i+1] = (float)y; p[i+2] = (float)z;
        p[i+3] = px; p[i+4] = py; p[i+5] = pz;
        p[i+6] = ax; p[i+7] = ay; p[i+8] = az; p[i+9] = angle;
        mesh.used += POSE_FLOATS;
        count++;
        return true;
    }

    static boolean supportsInstancing(boolean lwjgl3) {
        return (lwjgl3 ? Lwjgl3NodeInstanceStream.supportsInstancing() : Lwjgl2NodeInstanceStream.supportsInstancing())
            && (GL11.glGetInteger(GL32.GL_CONTEXT_PROFILE_MASK) & GL32.GL_CONTEXT_CORE_PROFILE_BIT) == 0;
    }

    static int createProgram(String source, String... names) {
        int shader = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
        int linked = 0;
        try {
            GL20.glShaderSource(shader, source);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE)
                throw new IllegalStateException(GL20.glGetShaderInfoLog(shader, 2048));
            linked = GL20.glCreateProgram();
            GL20.glAttachShader(linked, shader);
            for (int i = 0; i < names.length; i++) GL20.glBindAttribLocation(linked, i, names[i]);
            GL20.glLinkProgram(linked);
            if (GL20.glGetProgrami(linked, GL20.GL_LINK_STATUS) == GL11.GL_FALSE)
                throw new IllegalStateException(GL20.glGetProgramInfoLog(linked, 2048));
            return linked;
        } catch (RuntimeException error) {
            if (linked != 0) GL20.glDeleteProgram(linked);
            throw error;
        } finally {
            GL20.glDeleteShader(shader);
        }
    }

    private static boolean initialize() {
        if (program != 0) return true;
        try {
            program = createProgram(VERTEX, "pos", "colour", "uv", "light", "origin", "pivot", "rotation");
            stream = lwjgl3 ? new Lwjgl3NodeInstanceStream() : new Lwjgl2NodeInstanceStream();
            return true;
        } catch (RuntimeException error) {
            if (program != 0) GL20.glDeleteProgram(program);
            program = 0;
            failed = true;
            CirculationFlowNetworks.LOGGER.warn("Node instancing unavailable, using Forge's vertex batch", error);
            return false;
        }
    }

    /** Called with the atlas and world state established, before Forge consumes its buffer. */
    public static void flush() {
        try {
            if (count == 0) return;
            if (GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) != 0) {
                replayToForge();
                return;
            }
            int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            int previousBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            try {
                int instanceVbo = uploadPoses();
                GL20.glUseProgram(program);
                long offset = stream.offset;
                for (Mesh mesh : pending) {
                    bindMesh(mesh);
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, instanceVbo);
                    pointer(4, 3, GL11.GL_FLOAT, false, POSE_BYTES, offset);
                    pointer(5, 3, GL11.GL_FLOAT, false, POSE_BYTES, offset + 12);
                    pointer(6, 4, GL11.GL_FLOAT, false, POSE_BYTES, offset + 24);
                    GL31.glDrawArraysInstanced(GL11.GL_QUADS, 0, mesh.vertices.length / 7, mesh.used / POSE_FLOATS);
                    offset += (long)mesh.used * Float.BYTES;
                }
            } finally {
                stream.submitted();
                GL20.glUseProgram(0);
                GL30.glBindVertexArray(previousVao);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousBuffer);
            }
        } finally {
            discardPending();
        }
    }

    private static int uploadPoses() {
        FloatBuffer upload = stream.begin(count * POSE_FLOATS);
        for (Mesh mesh : pending) {
            float[] p = mesh.poses;
            for (int i = 0; i < mesh.used; i += POSE_FLOATS) {
                upload.put(p, i, 6);
                double halfAngle = Math.toRadians(p[i+9]) * 0.5;
                float sin = (float)Math.sin(halfAngle);
                upload.put(p[i+6] * sin).put(p[i+7] * sin).put(p[i+8] * sin).put((float)Math.cos(halfAngle));
            }
        }
        return stream.publish();
    }

    private static void bindMesh(Mesh mesh) {
        if (mesh.vao != 0) {
            GL30.glBindVertexArray(mesh.vao);
            return;
        }
        mesh.vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(mesh.vao);
        mesh.vbo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mesh.vbo);
        if (geometryUpload == null || geometryUpload.capacity() < mesh.vertices.length)
            geometryUpload = BufferUtils.createIntBuffer(mesh.vertices.length);
        geometryUpload.clear();
        geometryUpload.put(mesh.vertices).flip();
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, geometryUpload, GL15.GL_STATIC_DRAW);
        pointer(0, 3, GL11.GL_FLOAT, false, BLOCK_BYTES, 0);
        pointer(1, 4, GL11.GL_UNSIGNED_BYTE, true, BLOCK_BYTES, 12);
        pointer(2, 2, GL11.GL_FLOAT, false, BLOCK_BYTES, 16);
        pointer(3, 2, GL11.GL_SHORT, false, BLOCK_BYTES, 24);
        for (int i = 0; i < 7; i++) GL20.glEnableVertexAttribArray(i);
        for (int i = 4; i < 7; i++) stream.divisor(i, 1);
    }

    private static void pointer(int index, int size, int type, boolean normalized, int stride, long offset) {
        GL20.glVertexAttribPointer(index, size, type, normalized, stride, offset);
    }

    private static void replayToForge() {
        for (Mesh mesh : pending) {
            int[] dst = new int[mesh.vertices.length];
            float[] p = mesh.poses;
            for (int i = 0; i < mesh.used; i += POSE_FLOATS) {
                NodeVertexTransform.copy(mesh.vertices, dst, p[i], p[i+1], p[i+2], p[i+9],
                    p[i+3], p[i+4], p[i+5], p[i+6], p[i+7], p[i+8]);
                target.addVertexData(dst);
            }
        }
    }

    private static void discardPending() {
        for (Mesh mesh : pending) {
            mesh.used = 0;
            if (mesh.references == 0) dispose(mesh);
        }
        pending.clear();
        count = 0;
        target = null;
    }

    static void clear() {
        discardPending();
        for (Mesh mesh : meshes.values()) {
            if (mesh.vao != 0) GL30.glDeleteVertexArrays(mesh.vao);
            if (mesh.vbo != 0) GL15.glDeleteBuffers(mesh.vbo);
        }
        meshes.clear();
        if (program != 0) GL20.glDeleteProgram(program);
        if (stream != null) stream.close();
        stream = null;
        program = 0;
        failed = false;
        geometryUpload = null;
    }
}
