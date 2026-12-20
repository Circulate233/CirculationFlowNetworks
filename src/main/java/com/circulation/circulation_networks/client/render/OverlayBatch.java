package com.circulation.circulation_networks.client.render;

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
        BOX(box(false)),
        OUTLINE(box(true)),
        CYLINDER(cylinder()),
        SPHERE(sphere());

        final float[] vertices;

        Shape(float[] vertices) {
            this.vertices = vertices;
        }
    }

    private static float[] box(boolean outline) {
        // Bit 0 selects X, bit 1 selects Y and bit 2 selects Z.
        int[] corners = outline
            ? new int[] {0,1, 1,5, 5,4, 4,0, 2,3, 3,7, 7,6, 6,2, 0,2, 1,3, 5,7, 4,6}
            : new int[] {0,1,5,4, 2,6,7,3, 0,2,3,1, 4,5,7,6, 0,4,6,2, 1,3,7,5};
        float[] vertices = new float[corners.length * 3];
        int i = 0;
        for (int corner : corners) {
            for (int axis = 0; axis < 3; axis++) {
                vertices[i++] = (corner & (1 << axis)) == 0 ? -0.5F : 0.5F;
            }
        }
        return vertices;
    }

    private static float[] cylinder() {
        int sides = 8;
        float[] vertices = new float[sides * 12];
        int i = 0;
        for (int side = 0; side < sides; side++) {
            for (int corner = 0; corner < 4; corner++) {
                double angle = (side + (corner >= 2 ? 1 : 0)) * (2 * Math.PI / sides);
                vertices[i++] = (float) Math.cos(angle);
                vertices[i++] = (float) Math.sin(angle);
                vertices[i++] = corner == 1 || corner == 2 ? 1 : 0;
            }
        }
        return vertices;
    }

    private static float[] sphere() {
        int segments = 16;
        float[] vertices = new float[segments * segments * 12];
        int i = 0;
        for (int row = 0; row < segments; row++) {
            for (int column = 0; column < segments; column++) {
                for (int corner = 0; corner < 4; corner++) {
                    double phi = (row + (corner == 1 || corner == 2 ? 1 : 0)) * (Math.PI / segments);
                    double theta = (column + (corner >= 2 ? 1 : 0)) * (2 * Math.PI / segments);
                    vertices[i++] = (float) (Math.sin(phi) * Math.cos(theta));
                    vertices[i++] = (float) Math.cos(phi);
                    vertices[i++] = (float) (Math.sin(phi) * Math.sin(theta));
                }
            }
        }
        return vertices;
    }
}
