package com.circulation.circulation_networks.client.render;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class OverlayBatchTest {
    @Test
    void billboardsUseCameraRelativePositionsAndKeepCornerOrderAcrossBufferGrowth() {
        OverlayBatch batch = new OverlayBatch(OverlayBatch.Shape.ICON);
        assertTrue(batch.isEmpty());
        double camera = 29_999_999.375;
        for (int i = 0; i < 257; i++) {
            batch.add(29_999_999.5 - camera, i, -2, 0, 0, 0, 0, -0.375F, 0, -0.375F, 0, 0, 1, 1, 1, 1);
        }
        int[] emitted = {0};
        batch.emit((corner, x, y, z, r, g, b, a) -> {
            assertEquals(emitted[0] % 4, corner);
            assertEquals(0.125F, x);
            assertEquals(emitted[0] / 4 + (corner < 2 ? -0.375F : 0.375F), y);
            assertEquals(-2 + (corner == 0 || corner == 3 ? 0.375F : -0.375F), z);
            assertEquals(1.0F, a);
            emitted[0]++;
        });
        assertEquals(257 * 4, emitted[0]);
        batch.reset();
        assertTrue(batch.isEmpty());
        batch.emit((index, x, y, z, r, g, b, a) -> fail("stale instance"));
    }

    @Test
    void uniformPagesKeepEveryTransformAndColorAtPageBoundaries() {
        OverlayBatch batch = new OverlayBatch(OverlayBatch.Shape.ICON);
        for (int size : new int[] {0, 1, 127, 128, 129, 256, 257}) {
            batch.reset();
            for (int i = 0; i < size; i++) {
                batch.add(i, -i, i + 0.5, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0.25F, 0.5F, 1, 0.75F);
            }
            var pages = OverlayInstances.pages(batch);
            assertEquals((size + 127) / 128, pages.length);
            int next = 0;
            for (var page : pages) {
                assertEquals(Math.min(size - next, 128), page.count());
                var bytes = ByteBuffer.allocate(page.count() * 64).order(ByteOrder.nativeOrder());
                page.write(bytes);
                var floats = bytes.asFloatBuffer();
                for (int i = 0; i < page.count(); i++, next++) {
                    float[] actual = new float[16];
                    floats.get(actual);
                    assertArrayEquals(new float[] {1, 2, 3, next, 4, 5, 6, -next, 7, 8, 9, next + 0.5F,
                        0.25F, 0.5F, 1, 0.75F}, actual);
                }
            }
            assertEquals(size, next);
        }
    }

    @Test
    void beamsStayPerpendicularToAxialAndDiagonalLinksAndSkipZeroLength() {
        OverlayBatch batch = new OverlayBatch(OverlayBatch.Shape.CYLINDER);
        batch.addLink(0, 0, 0, 0, 0, 0, 0.1F, 0.04F, 1, 1, 1);
        assertTrue(batch.isEmpty());
        for (int[] d : new int[][] {{4, 0, 0}, {0, -8, 0}, {0, 0, 7}, {5, -7, 2}, {-3, -3, -3}}) {
            batch.reset();
            batch.addLink(1, -2, 3, d[0], d[1], d[2], 0.1F, 0.04F, 1, 0.3F, 0.3F);
            assertEquals(2, batch.count);
            int[] emitted = {0};
            batch.emit((index, x, y, z, r, g, b, a) -> {
                boolean end = index % 4 == 1 || index % 4 == 2;
                double dx = x - 1 - (end ? d[0] : 0);
                double dy = y + 2 - (end ? d[1] : 0);
                double dz = z - 3 - (end ? d[2] : 0);
                assertEquals(0, dx * d[0] + dy * d[1] + dz * d[2], 1e-5);
                assertEquals(emitted[0] < 32 ? 0.1 : 0.04, Math.sqrt(dx * dx + dy * dy + dz * dz), 1e-6);
                assertEquals(emitted[0] < 32 ? 0.25F : 1.0F, a);
                emitted[0]++;
            });
            assertEquals(64, emitted[0]);
        }
    }

    @Test
    void centeredBoxesShareBoundsWithTheirOutlinesAndSpheresKeepTheirRadius() {
        for (OverlayBatch.Shape shape : new OverlayBatch.Shape[] {OverlayBatch.Shape.BOX, OverlayBatch.Shape.OUTLINE,
            OverlayBatch.Shape.SPHERE}) {
            OverlayBatch batch = new OverlayBatch(shape);
            batch.addScaled(3, 5, 7, 2, 0.2F, 0.4F, 1, 0.15F);
            int[] emitted = {0};
            batch.emit((index, x, y, z, r, g, b, a) -> {
                if (shape == OverlayBatch.Shape.SPHERE) {
                    assertEquals(4, (x - 3) * (x - 3) + (y - 5) * (y - 5) + (z - 7) * (z - 7), 1e-5);
                } else {
                    assertEquals(1, Math.abs(x - 3));
                    assertEquals(1, Math.abs(y - 5));
                    assertEquals(1, Math.abs(z - 7));
                }
                assertEquals(0.2F, r);
                assertEquals(0.4F, g);
                assertEquals(1, b);
                assertEquals(0.15F, a);
                emitted[0]++;
            });
            assertEquals(shape == OverlayBatch.Shape.SPHERE ? 1024 : 24, emitted[0]);
        }
    }
}
