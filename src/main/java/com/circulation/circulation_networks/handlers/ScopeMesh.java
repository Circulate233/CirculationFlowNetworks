package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.math.Vec3d;
import com.circulation.circulation_networks.utils.BuckyBallGeometry;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** A closed unit sphere with the wire pattern built into its shared triangle edges. */
final class ScopeMesh {
    private static final int SUBDIVISIONS = 2;
    // Each of the 90 edges belongs to two face fans. Every split gives four triangles.
    static final int INDEX_COUNT = 90 * 2 * 3 * (1 << (2 * SUBDIVISIONS));
    // Euler's formula for a closed triangle mesh on a sphere gives V = F / 2 + 2.
    static final int VERTEX_COUNT = INDEX_COUNT / 6 + 2;
    static final int STRIDE = 4 * Float.BYTES;
    static final ScopeMesh UNIT = new ScopeMesh();

    final float[] positions = new float[VERTEX_COUNT * 3];
    final float[] distance = new float[VERTEX_COUNT];
    final short[] triangles = new short[INDEX_COUNT];

    private ScopeMesh() {
        new Builder().build();
    }

    ByteBuffer vertices() {
        ByteBuffer data = ByteBuffer.allocateDirect(VERTEX_COUNT * STRIDE).order(ByteOrder.nativeOrder());
        for (int i = 0; i < VERTEX_COUNT; i++) {
            data.putFloat(positions[3 * i]).putFloat(positions[3 * i + 1]).putFloat(positions[3 * i + 2]);
            // POSITION_COLOR supplies a normalized byte. Only the red channel is needed.
            data.put((byte) Math.round(distance[i] * 255)).put((byte) 0).put((byte) 0).put((byte) 255);
        }
        data.flip();
        return data;
    }

    ByteBuffer indices() {
        ByteBuffer data = ByteBuffer.allocateDirect(INDEX_COUNT * Short.BYTES).order(ByteOrder.nativeOrder());
        data.asShortBuffer().put(triangles);
        return data;
    }

    private final class Builder {
        private final Int2IntOpenHashMap midpoints = new Int2IntOpenHashMap();
        private int size, cursor;

        void build() {
            midpoints.defaultReturnValue(-1);
            for (Vec3d v : BuckyBallGeometry.vertices) add(v.x, v.y, v.z, 0);
            for (int[] edge : BuckyBallGeometry.edges) {
                int a = edge[0], b = edge[1];
                // At a trivalent vertex the two other edges identify the two adjacent faces.
                for (int[] other : BuckyBallGeometry.edges) {
                    if (other == edge) continue;
                    int c;
                    if (other[0] == a) c = other[1];
                    else if (other[1] == a) c = other[0];
                    else continue;
                    fan(a, b, c);
                }
            }
            if (size != VERTEX_COUNT || cursor != INDEX_COUNT) throw new IllegalStateException("Incomplete range sphere");
        }

        private int add(double x, double y, double z, float d) {
            positions[3 * size] = (float) x;
            positions[3 * size + 1] = (float) y;
            positions[3 * size + 2] = (float) z;
            distance[size] = d;
            return size++;
        }

        private void fan(int ia, int ib, int ic) {
            Vec3d a = BuckyBallGeometry.vertices.get(ia);
            Vec3d b = BuckyBallGeometry.vertices.get(ib);
            Vec3d c = BuckyBallGeometry.vertices.get(ic);
            double ux = b.x - a.x, uy = b.y - a.y, uz = b.z - a.z;
            double vx = c.x - a.x, vy = c.y - a.y, vz = c.z - a.z;
            double x = uy * vz - uz * vy, y = uz * vx - ux * vz, z = ux * vy - uy * vx;
            double orientation = a.x * x + a.y * y + a.z * z;
            double scale = Math.copySign(1.0 / Math.sqrt(x * x + y * y + z * z), orientation);
            int center = faceCenter(x * scale, y * scale, z * scale);
            if (orientation < 0) split(ia, ib, center, SUBDIVISIONS);
            else split(ib, ia, center, SUBDIVISIONS);
        }

        private int faceCenter(double x, double y, double z) {
            for (int i = BuckyBallGeometry.vertices.size(); i < size; i++) {
                if (distance[i] == 1 && positions[3 * i] * x + positions[3 * i + 1] * y + positions[3 * i + 2] * z > 0.999999) {
                    return i;
                }
            }
            return add(x, y, z, 1);
        }

        private int midpoint(int a, int b) {
            int key = Math.min(a, b) << 16 | Math.max(a, b);
            int index = midpoints.get(key);
            if (index >= 0) return index;
            float x = positions[3 * a] + positions[3 * b];
            float y = positions[3 * a + 1] + positions[3 * b + 1];
            float z = positions[3 * a + 2] + positions[3 * b + 2];
            // Project every midpoint, including the shared seams, onto the same unit sphere.
            // The edge distance is a linear plane equation, so it uses the same normalization.
            float scale = (float) (1.0 / Math.sqrt(x * x + y * y + z * z));
            index = add(x * scale, y * scale, z * scale, (distance[a] + distance[b]) * scale);
            midpoints.put(key, index);
            return index;
        }

        private void split(int a, int b, int c, int level) {
            if (level == 0) {
                triangles[cursor++] = (short) a;
                triangles[cursor++] = (short) b;
                triangles[cursor++] = (short) c;
                return;
            }
            int ab = midpoint(a, b), bc = midpoint(b, c), ca = midpoint(c, a);
            split(a, ab, ca, level - 1);
            split(ab, b, bc, level - 1);
            split(ca, bc, c, level - 1);
            split(ab, bc, ca, level - 1);
        }
    }
}
