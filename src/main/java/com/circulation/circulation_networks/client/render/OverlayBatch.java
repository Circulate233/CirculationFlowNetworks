package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.utils.RenderingGeometryCore;

import java.util.Arrays;

/** Reusable camera-relative transforms for one mesh and render state. */
public final class OverlayBatch {
    // Three affine rows and an RGBA multiplier, also the layout used by the vertex shader.
    static final int STRIDE = 16;
    final Shape shape;
    float[] poses = new float[8 * STRIDE];
    int count;

    public OverlayBatch(Shape shape) {
        this.shape = shape;
    }

    public void reset() {
        count = 0;
    }

    public boolean isEmpty() {
        return count == 0;
    }

    public void addScaled(double x, double y, double z, float scale, float r, float g, float b, float a) {
        add(x, y, z, scale, 0, 0, 0, scale, 0, 0, 0, scale, r, g, b, a);
    }

    public void add(double x, double y, double z,
                    float xx, float xy, float xz, float yx, float yy, float yz, float zx, float zy, float zz,
                    float r, float g, float b, float a) {
        int i = count * STRIDE;
        if (i == poses.length) poses = Arrays.copyOf(poses, i * 2);
        poses[i] = xx;
        poses[i + 1] = xy;
        poses[i + 2] = xz;
        poses[i + 3] = (float) x;
        poses[i + 4] = yx;
        poses[i + 5] = yy;
        poses[i + 6] = yz;
        poses[i + 7] = (float) y;
        poses[i + 8] = zx;
        poses[i + 9] = zy;
        poses[i + 10] = zz;
        poses[i + 11] = (float) z;
        poses[i + 12] = r;
        poses[i + 13] = g;
        poses[i + 14] = b;
        poses[i + 15] = a;
        count++;
    }

    /** Map a unit cylinder along Z onto the segment, sharing its basis between glow and core. */
    public void addLink(double x, double y, double z, double dx, double dy, double dz,
                        float glow, float core, float r, float g, float b) {
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1.0E-6D) return;
        double ax = dx / len, ay = dy / len, az = dz / len;
        double bx, by, bz;
        if (Math.abs(ax) <= Math.abs(ay) && Math.abs(ax) <= Math.abs(az)) {
            bx = 0; by = -az; bz = ay;
        } else if (Math.abs(ay) <= Math.abs(az)) {
            bx = -az; by = 0; bz = ax;
        } else {
            bx = -ay; by = ax; bz = 0;
        }
        double inverseLength = 1.0D / Math.sqrt(bx * bx + by * by + bz * bz);
        bx *= inverseLength;
        by *= inverseLength;
        bz *= inverseLength;
        double cx = ay * bz - az * by;
        double cy = az * bx - ax * bz;
        double cz = ax * by - ay * bx;
        for (int layer = 0; layer < 2; layer++) {
            float radius = layer == 0 ? glow : core;
            add(x, y, z,
                (float) (bx * radius), (float) (cx * radius), (float) dx,
                (float) (by * radius), (float) (cy * radius), (float) dy,
                (float) (bz * radius), (float) (cz * radius), (float) dz,
                r, g, b, layer == 0 ? 0.25F : 1.0F);
        }
    }

    /** Software fallback expands the same transforms into a single vertex buffer. */
    void emit(VertexSink sink) {
        float[] v = shape.vertices;
        float[] p = poses;
        for (int i = 0; i < count * STRIDE; i += STRIDE) {
            for (int j = 0; j < v.length; j += 3) {
                float x = v[j], y = v[j + 1], z = v[j + 2];
                sink.vertex(j / 3,
                    p[i] * x + p[i + 1] * y + p[i + 2] * z + p[i + 3],
                    p[i + 4] * x + p[i + 5] * y + p[i + 6] * z + p[i + 7],
                    p[i + 8] * x + p[i + 9] * y + p[i + 10] * z + p[i + 11],
                    p[i + 12], p[i + 13], p[i + 14], p[i + 15]);
            }
        }
    }

    interface VertexSink {
        void vertex(int index, float x, float y, float z, float r, float g, float b, float a);
    }

    public enum Shape {
        ICON(new float[] {-1, 1, 0, 1, 1, 0, 1, -1, 0, -1, -1, 0}),
        BOX(RenderingGeometryCore.buildFilledBoxVertices(-0.5, -0.5, -0.5, 0.5, 0.5, 0.5)),
        OUTLINE(RenderingGeometryCore.buildBoxEdgeVertices(-0.5, -0.5, -0.5, 0.5, 0.5, 0.5)),
        CYLINDER(RenderingGeometryCore.buildCylinderQuadVertices(0, 0, 0, 0, 0, 1, 1)),
        SPHERE(RenderingGeometryCore.buildUnitSphereQuadVertices(16, 16));

        final float[] vertices;

        Shape(float[] vertices) {
            this.vertices = vertices;
        }
    }
}
