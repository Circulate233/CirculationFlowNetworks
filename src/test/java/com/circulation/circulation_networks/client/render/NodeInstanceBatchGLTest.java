package com.circulation.circulation_networks.client.render;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.Pbuffer;
import org.lwjgl.opengl.PixelFormat;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class NodeInstanceBatchGLTest {
    @Test
    void retainedMeshesRenderAcrossFramesOnTheCompatibilityContext() throws Exception {
        String natives = System.getenv("CFN_LWJGL2_NATIVES");
        assumeTrue(natives != null, "set CFN_LWJGL2_NATIVES to run the real OpenGL fixture");
        System.setProperty("org.lwjgl.librarypath", natives);
        Pbuffer surface = new Pbuffer(64, 64, new PixelFormat(8, 24, 0), null, null);
        try {
            surface.makeCurrent();
            verify(new BufferBuilder(256));
        } finally {
            surface.destroy();
        }
    }

    static void verify(BufferBuilder target) {
        System.out.println("Node instancing: " + GL11.glGetString(GL11.GL_RENDERER) + " " + GL11.glGetString(GL11.GL_VERSION));
        int[] quad = new int[28];
        float[] corners = {-.2f, -.2f, .2f, -.2f, .2f, .2f, -.2f, .2f};
        for (int i = 0; i < 4; i++) {
            quad[i*7] = Float.floatToRawIntBits(corners[i*2]);
            quad[i*7+1] = Float.floatToRawIntBits(corners[i*2+1]);
            quad[i*7+3] = 0xff0000ff;
        }
        NodeInstanceBatch.Mesh red = NodeInstanceBatch.retain(quad);
        assertSame(red, NodeInstanceBatch.retain(quad.clone()));
        NodeInstanceBatch.release(red);
        int[] other = quad.clone();
        for (int i = 0; i < 4; i++) other[i*7+3] = 0xff00ff00;
        NodeInstanceBatch.Mesh green = NodeInstanceBatch.retain(other);
        GL11.glViewport(0, 0, 64, 64);
        int previousVao = GL30.glGenVertexArrays(), previousBuffer = GL15.glGenBuffers();
        GL30.glBindVertexArray(previousVao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousBuffer);
        try {
            for (int frame = 0; frame < 7; frame++) {
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                NodeInstanceBatch.begin(target);
                assertTrue(NodeInstanceBatch.submit(target, red, -.5, 0, 0, 90, 0, 0, 0, 0, 0, 1));
                assertTrue(NodeInstanceBatch.submit(target, red, .5, 0, 0, 0, 0, 0, 0, 0, 1, 0));
                assertTrue(NodeInstanceBatch.submit(target, green, 0, .5, 0, 0, 0, 0, 0, 0, 1, 0));
                NodeInstanceBatch.flush();
                assertEquals(previousVao, GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING));
                assertEquals(previousBuffer, GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING));
                assertPixel(16, 32, 255, 0);
                assertPixel(48, 32, 255, 0);
                assertPixel(32, 48, 0, 255);
                assertPixel(32, 32, 0, 0);
                assertEquals(GL11.GL_NO_ERROR, GL11.glGetError());
            }
            verifyShaderFallback(target, red);
            if (System.getenv("CFN_NODE_BENCH") != null) measureSubmissions(target, quad);
        } finally {
            NodeInstanceBatch.release(red);
            NodeInstanceBatch.release(green);
            NodeInstanceBatch.clear();
            GL30.glDeleteVertexArrays(previousVao);
            GL15.glDeleteBuffers(previousBuffer);
        }
    }

    private static void verifyShaderFallback(BufferBuilder target, NodeInstanceBatch.Mesh mesh) {
        int vs = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
        int other = GL20.glCreateProgram();
        try {
            GL20.glShaderSource(vs, "void main(){gl_Position=ftransform();}");
            GL20.glCompileShader(vs);
            GL20.glAttachShader(other, vs);
            GL20.glLinkProgram(other);
            assertEquals(GL11.GL_TRUE, GL20.glGetProgrami(other, GL20.GL_LINK_STATUS));
            target.begin(GL11.GL_QUADS, DefaultVertexFormats.BLOCK);
            NodeInstanceBatch.begin(target);
            assertTrue(NodeInstanceBatch.submit(target, mesh, 1, 0, 0, 0, 0, 0, 0, 0, 1, 0));
            GL20.glUseProgram(other);
            NodeInstanceBatch.flush();
            assertEquals(4, target.getVertexCount());
            assertEquals(other, GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM));
            target.finishDrawing();
            NodeInstanceBatch.begin(target);
            assertFalse(NodeInstanceBatch.submit(target, mesh, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0));
            NodeInstanceBatch.flush();
        } finally {
            GL20.glUseProgram(0);
            GL20.glDeleteProgram(other);
            GL20.glDeleteShader(vs);
        }
    }

    // Measures CPU submission only, after baking. The generated mesh matches a relay spiral's 400 vertices.
    private static void measureSubmissions(BufferBuilder target, int[] quad) {
        int[] geometry = new int[100 * quad.length];
        for (int i = 0; i < geometry.length; i += quad.length) System.arraycopy(quad, 0, geometry, i, quad.length);
        NodeInstanceBatch.Mesh mesh = NodeInstanceBatch.retain(geometry);
        int[] copy = geometry.clone();
        try {
            for (int instances : new int[]{16, 64, 256}) {
                long[] software = new long[31], instanced = new long[31];
                for (int frame = -12; frame < software.length; frame++) {
                    target.begin(GL11.GL_QUADS, DefaultVertexFormats.BLOCK);
                    long start = System.nanoTime();
                    for (int i = 0; i < instances; i++) {
                        NodeVertexTransform.copy(geometry, copy, i, 0, 0, frame, .5f, .5f, .5f, 0, 1, 0);
                        target.addVertexData(copy);
                    }
                    long cpu = System.nanoTime() - start;
                    target.finishDrawing();
                    NodeInstanceBatch.begin(target);
                    start = System.nanoTime();
                    for (int i = 0; i < instances; i++)
                        NodeInstanceBatch.submit(target, mesh, i, 0, 0, frame, .5f, .5f, .5f, 0, 1, 0);
                    NodeInstanceBatch.flush();
                    long gpuSubmit = System.nanoTime() - start;
                    GL11.glFinish();
                    if (frame >= 0) {
                        software[frame] = cpu;
                        instanced[frame] = gpuSubmit;
                    }
                }
                Arrays.sort(software);
                Arrays.sort(instanced);
                System.out.printf("400 vertices x %d instances: CPU expand %.1f us; instanced submit+flush %.1f us%n",
                    instances, software[15] / 1000.0, instanced[15] / 1000.0);
            }
        } finally {
            NodeInstanceBatch.release(mesh);
        }
    }

    private static void assertPixel(int x, int y, int red, int green) {
        ByteBuffer pixel = BufferUtils.createByteBuffer(4);
        GL11.glReadPixels(x, y, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
        assertEquals(red, pixel.get(0) & 255);
        assertEquals(green, pixel.get(1) & 255);
    }
}
