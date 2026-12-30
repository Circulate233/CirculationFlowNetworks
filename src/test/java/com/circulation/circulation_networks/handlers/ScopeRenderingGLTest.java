package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.utils.ShaderHelper;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.Pbuffer;
import org.lwjgl.opengl.PixelFormat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ScopeRenderingGLTest {
    private static String source(String extension) throws IOException {
        var stream = ScopeRenderingGLTest.class.getResourceAsStream("/assets/circulation_networks/shaders/sphere_depth." + extension);
        assertNotNull(stream);
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            return reader.lines().collect(Collectors.joining("\n"));
        }
    }

    @Test
    void realShaderDrawsSharedSeamsAndRestoresStateAcrossReloads() throws Exception {
        String natives = System.getenv("CFN_LWJGL2_NATIVES");
        assumeTrue(natives != null, "set CFN_LWJGL2_NATIVES to run the offscreen OpenGL fixture");
        System.setProperty("org.lwjgl.librarypath", natives);
        String vertex = source("vsh"), fragment = source("fsh");
        Pbuffer surface = new Pbuffer(129, 129, new PixelFormat(8, 24, 0), null, null);
        try {
            surface.makeCurrent();
            SpoceRenderingHandlerGL32L2 renderer = new SpoceRenderingHandlerGL32L2() {
                @Override
                protected int loadProgram() {
                    return ShaderHelper.compileInline(vertex, fragment, "inPosition", "Color");
                }
            };
            verify(renderer);
        } finally {
            surface.destroy();
        }
    }

    private static void verify(SpoceRenderingHandler renderer) {
        int vao = GL30.glGenVertexArrays(), buffer = GL15.glGenBuffers(), texture = GL11.glGenTextures();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_GREATER);
        GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO);
        GL20.glBlendEquationSeparate(GL14.GL_FUNC_REVERSE_SUBTRACT, GL14.GL_FUNC_ADD);
        GL11.glViewport(0, 0, 129, 129);
        var batch = new ScopeBatch();
        batch.set(0.8F, 0, 0);
        ByteBuffer pixel = BufferUtils.createByteBuffer(4);
        try {
            for (int frame = 0; frame < 5; frame++) {
                GL11.glClearDepth(frame == 2 ? 0 : 1);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
                // At zero rotation the Z axis passes through the midpoint of a seam on each side.
                assertTrue(batch.prepare(1, frame == 1 ? 20 : 0));
                assertTrue(renderer.drawInstanced(batch, 129, 129, 0, 0, 0));
                GL11.glReadPixels(64, 64, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
                int blue = pixel.get(2) & 255;
                if (frame == 2) assertEquals(0, blue);
                else if (frame == 1) assertEquals(74, blue, 2); // Two layers of blue at 20% opacity.
                else assertTrue(blue >= 200);
                GL11.glReadPixels(1, 1, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
                assertEquals(0, pixel.get(2));
                assertEquals(vao, GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING));
                assertEquals(buffer, GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING));
                assertEquals(0, GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM));
                assertEquals(GL13.GL_TEXTURE1, GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE));
                GL13.glActiveTexture(GL13.GL_TEXTURE2);
                assertEquals(texture, GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D));
                GL13.glActiveTexture(GL13.GL_TEXTURE1);
                assertTrue(GL11.glIsEnabled(GL11.GL_CULL_FACE));
                assertFalse(GL11.glIsEnabled(GL11.GL_BLEND));
                assertEquals(GL11.GL_SRC_ALPHA, GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB));
                assertEquals(GL11.GL_ONE, GL11.glGetInteger(GL14.GL_BLEND_DST_RGB));
                assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB));
                assertFalse(GL11.glIsEnabled(GL11.GL_DEPTH_TEST));
                assertEquals(GL11.GL_GREATER, GL11.glGetInteger(GL11.GL_DEPTH_FUNC));
                assertTrue(GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK));
                assertEquals(GL11.GL_NO_ERROR, GL11.glGetError());
                if (frame == 2) renderer.releaseResources();
            }

            // From this angle the old chord would land four pixels left of the spherical midpoint.
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glLoadIdentity();
            GL11.glOrtho(-0.2, 0.2, -0.2, 0.2, -4, 4);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glLoadIdentity();
            GL11.glRotatef(45, 0, 1, 0);
            float radius = batch.uniforms[0];
            GL11.glClearDepth(0.52);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            assertTrue(renderer.drawInstanced(batch, 129, 129, 0, 0, -radius));
            GL11.glReadPixels(64, 64, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
            assertTrue((pixel.get(2) & 255) >= 200);
            GL11.glReadPixels(60, 64, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
            assertEquals(41, pixel.get(2) & 255, 2);
            assertEquals(GL11.GL_NO_ERROR, GL11.glGetError());
        } finally {
            renderer.releaseResources();
            GL30.glDeleteVertexArrays(vao);
            GL15.glDeleteBuffers(buffer);
            GL11.glDeleteTextures(texture);
        }
    }
}
