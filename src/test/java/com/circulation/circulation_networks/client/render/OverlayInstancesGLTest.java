package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.Pbuffer;
import org.lwjgl.opengl.PixelFormat;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OverlayInstancesGLTest {
    @Test
    void instancedQuadsMatchTheAtlasAndRestoreBindingsAcrossReloads() throws Exception {
        String natives = System.getenv("CFN_LWJGL2_NATIVES");
        assumeTrue(natives != null, "set CFN_LWJGL2_NATIVES to run the offscreen OpenGL fixture");
        System.setProperty("org.lwjgl.librarypath", natives);
        Pbuffer surface = new Pbuffer(64, 64, new PixelFormat(8, 24, 0), null, null);
        try {
            surface.makeCurrent();
            GL11.glViewport(0, 0, 64, 64);
            int vao = GL30.glGenVertexArrays();
            int vbo = GL15.glGenBuffers();
            GL30.glBindVertexArray(vao);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            try {
                OverlayBatch boxes = new OverlayBatch(OverlayBatch.Shape.BOX);
                boxes.addScaled(-0.5, 0, 0, 0.4F, 1, 0, 0, 1);
                boxes.addScaled(0.5, 0, 0, 0.4F, 0, 1, 0, 1);
                for (int frame = 0; frame < 8; frame++) {
                    GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
                    assertTrue(OverlayInstances.draw(boxes, null));
                    assertPixel(16, 32, 255, 0);
                    assertPixel(48, 32, 0, 255);
                    assertPixel(32, 32, 0, 0);
                    assertEquals(vao, GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING));
                    assertEquals(vbo, GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING));
                    assertEquals(0, GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM));
                    if (frame == 3) OverlayInstances.clear();
                }
                checkTexture();
                checkFallback(boxes);
                assertEquals(GL11.GL_NO_ERROR, GL11.glGetError());
            } finally {
                OverlayInstances.clear();
                GL30.glDeleteVertexArrays(vao);
                GL15.glDeleteBuffers(vbo);
            }
        } finally {
            surface.destroy();
        }
    }

    private static void checkTexture() throws Exception {
        var constructor = AtlasRegion.class.getDeclaredConstructor(String.class, int.class, int.class, int.class,
            int.class, int.class, int.class);
        constructor.setAccessible(true);
        AtlasRegion region = constructor.newInstance("test", 1, 0, 2, 2, 4, 2);
        int texture = GL11.glGenTextures();
        try {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            ByteBuffer pixels = BufferUtils.createByteBuffer(32);
            for (int i = 0; i < 8; i++) {
                pixels.put((byte) (i == 1 || i == 6 ? 255 : 0)).put((byte) (i == 2 ? 255 : 0))
                    .put((byte) 0).put((byte) 255);
            }
            pixels.flip();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 4, 2, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
            OverlayBatch icons = new OverlayBatch(OverlayBatch.Shape.ICON);
            icons.add(0, 0, 0, -0.5F, 0, 0, 0, -0.5F, 0, 0, 0, 0, 1, 1, 1, 1);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
            assertTrue(OverlayInstances.draw(icons, region));
            assertPixel(42, 42, 255, 0);
            assertPixel(22, 42, 0, 255);
            assertPixel(42, 22, 0, 0);
            assertPixel(22, 22, 255, 0);
        } finally {
            GL11.glDeleteTextures(texture);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
        }
    }

    private static void checkFallback(OverlayBatch boxes) {
        int other = NodeInstanceBatch.createProgram("void main() { gl_Position = ftransform(); }");
        try {
            GL20.glUseProgram(other);
            assertFalse(OverlayInstances.draw(boxes, null));
            assertEquals(other, GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM));
        } finally {
            GL20.glUseProgram(0);
            GL20.glDeleteProgram(other);
        }
    }

    private static void assertPixel(int x, int y, int red, int green) {
        ByteBuffer pixel = BufferUtils.createByteBuffer(4);
        GL11.glReadPixels(x, y, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
        assertEquals(red, pixel.get(0) & 255);
        assertEquals(green, pixel.get(1) & 255);
    }
}
