package com.circulation.circulation_networks.handlers;

import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class ScopeDepthBoundsTest {
    private static final int WIDTH = 1920, HEIGHT = 1080;
    private static final FloatBuffer PROJECTION = FloatBuffer.wrap(new float[] {
        0.8F, 0, 0, 0, 0, 1.4F, 0, 0, 0, 0, -1, -1, 0, 0, -0.1F, 0
    });

    private static FloatBuffer view(float x, float y, float z) {
        return FloatBuffer.wrap(new float[] {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, y, z, 1});
    }

    @Test
    void clipsOffscreenSpheresAndExpandsToTheViewportAtTheEyePlane() {
        var bounds = new ScopeDepthBounds();
        assertFalse(bounds.project(PROJECTION, view(0, 0, 7), 3, WIDTH, HEIGHT));
        assertFalse(bounds.project(PROJECTION, view(-30, 0, -10), 3, WIDTH, HEIGHT));
        assertFalse(bounds.project(PROJECTION, view(0, 30, -10), 3, WIDTH, HEIGHT));
        assertTrue(bounds.project(PROJECTION, view(0, 0, -43), 18, WIDTH, HEIGHT));
        assertTrue(bounds.width * bounds.height < 0.25 * WIDTH * HEIGHT);
        assertTrue(bounds.project(PROJECTION, view(0, 0, -2), 3, 800, 600));
        assertEquals(0, bounds.x);
        assertEquals(0, bounds.y);
        assertEquals(800, bounds.width);
        assertEquals(600, bounds.height);
    }

    @Test
    void projectedMeshStaysInsideTheCopiedRectangle() {
        var bounds = new ScopeDepthBounds();
        var random = new Random(900);
        float[] p = ScopeMesh.UNIT.positions;
        int checked = 0;
        for (int i = 0; i < 80; i++) {
            float x = random.nextFloat() * 80 - 40;
            float y = random.nextFloat() * 60 - 30;
            float z = -random.nextFloat() * 45;
            float r = random.nextFloat() * 20 + 0.1F;
            var model = view(x, y, z);
            model.put(0, 1.2F).put(4, -0.12F).put(6, 0.1F);
            boolean visible = bounds.project(PROJECTION, model, r, WIDTH, HEIGHT);
            for (int j = 0; j < p.length; j += 3) {
                double w = -(z + (p[j + 2] + p[j + 1] * 0.1) * r);
                if (w <= 0) continue;
                double u = (1 + 0.8 * (x + (p[j] * 1.2 - p[j + 1] * 0.12) * r) / w) * WIDTH / 2;
                double v = (1 + 1.4 * (y + p[j + 1] * r) / w) * HEIGHT / 2;
                if (u < 0 || u >= WIDTH || v < 0 || v >= HEIGHT) continue;
                assertTrue(visible);
                assertTrue(u >= bounds.x && u < bounds.x + bounds.width);
                assertTrue(v >= bounds.y && v < bounds.y + bounds.height);
                checked++;
            }
        }
        assertTrue(checked > 10000);
    }
}
