package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.utils.BuckyBallGeometry;
import org.junit.jupiter.api.Test;

import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScopeBatchTest {
    @Test
    void compactsOnlyVisibleShellsAndKeepsTheMiddleRadiusCounterRotating() {
        var batch = new ScopeBatch();
        assertFalse(batch.prepare(1, 0));
        batch.set(12, 24, 6);
        assertFalse(batch.prepare(0, 0));
        assertTrue(batch.prepare(0.5F, 90));
        assertEquals(3, batch.count);
        float h = (float) Math.sqrt(0.5);
        assertArrayEquals(new float[] {
            6, 0, -1, 0,
            12, 1, 1, 0,
            3, 2, 1, 0,
            0, 1, h, h
        }, batch.uniforms, 1e-6F);

        batch.set(0, 12, 12);
        assertTrue(batch.prepare(1, 0));
        assertEquals(2, batch.count);
        assertEquals(1, batch.kind(0));
        assertEquals(2, batch.kind(1));
        assertEquals(1, batch.uniforms[2]);
        assertEquals(-1, batch.uniforms[6]);
        batch.set(0, 0, 7.5F);
        assertTrue(batch.prepare(1, 0));
        assertEquals(1, batch.count);
        assertEquals(2, batch.kind(0));
        assertEquals(7.5F, batch.uniforms[0]);
        batch.set(Float.POSITIVE_INFINITY, 8, 24);
        assertFalse(batch.prepare(Float.NaN, 0));
        assertTrue(batch.prepare(1, 0));
        assertEquals(2, batch.count);
        assertEquals(-1, batch.uniforms[2]);
        assertEquals(1, batch.uniforms[6]);
        batch.set(-1, Float.NaN, Float.POSITIVE_INFINITY);
        assertFalse(batch.prepare(1, 0));
    }

    @Test
    void bothSpinDirectionsFollowTheOriginalYawAndPitchOrder() {
        var batch = new ScopeBatch();
        batch.set(18, 12, 0);
        for (float angle : new float[] {0, 17.5F, 90, 180, 335, 360, 719.9F, 720}) {
            assertTrue(batch.prepare(1, angle));
            for (int i = 0; i < batch.count; i++) {
                double yaw = Math.toRadians(i == 0 ? angle : -angle);
                double pitch = yaw / 2;
                double x = 0.3, y = -0.5, z = Math.sqrt(0.66);
                double vy = Math.cos(pitch) * y - Math.sin(pitch) * z;
                double vz = Math.sin(pitch) * y + Math.cos(pitch) * z;
                double wx = Math.cos(yaw) * x + Math.sin(yaw) * vz;
                double wz = Math.cos(yaw) * vz - Math.sin(yaw) * x;
                float[] u = batch.uniforms;
                float sign = u[4 * i + 2];
                double rotatedZ = u[14] * z + sign * u[15] * y;
                assertEquals(wx, u[12] * x + sign * u[13] * rotatedZ, 1e-6);
                assertEquals(vy, u[14] * y - sign * u[15] * z, 1e-6);
                assertEquals(wz, u[12] * rotatedZ - sign * u[13] * x, 1e-6);
            }
        }
    }

    @Test
    void unitSphereIsClosedAndSharesEverySeamVertex() {
        var positions = ScopeMesh.UNIT.vertices();
        var indices = ScopeMesh.UNIT.indices();
        assertTrue(positions.isDirect() && indices.isDirect());
        assertEquals(ByteOrder.nativeOrder(), positions.order());
        assertEquals(ByteOrder.nativeOrder(), indices.order());
        assertEquals(ScopeMesh.VERTEX_COUNT * ScopeMesh.STRIDE, positions.remaining());
        assertEquals(ScopeMesh.INDEX_COUNT * 2, indices.remaining());
        for (int i = 0; i < ScopeMesh.VERTEX_COUNT; i++) {
            float x = positions.getFloat(), y = positions.getFloat(), z = positions.getFloat();
            assertEquals(1, x * x + y * y + z * z, 1e-6F);
            assertEquals(ScopeMesh.UNIT.distance[i], Byte.toUnsignedInt(positions.get()) / 255F, 0.002F);
            positions.position(positions.position() + 3);
        }
        var edges = new HashMap<Integer, Integer>();
        while (indices.hasRemaining()) {
            int a = indices.getShort(), b = indices.getShort(), c = indices.getShort();
            edge(edges, a, b);
            edge(edges, b, c);
            edge(edges, c, a);
        }
        assertEquals(ScopeMesh.INDEX_COUNT / 2, edges.size());
        // Every edge has two triangles with opposite winding, including all 90 spherical seams.
        int wires = 0;
        for (var entry : edges.entrySet()) {
            assertEquals(3, entry.getValue().intValue());
            int a = entry.getKey() / ScopeMesh.VERTEX_COUNT, b = entry.getKey() % ScopeMesh.VERTEX_COUNT;
            if (ScopeMesh.UNIT.distance[a] == 0 && ScopeMesh.UNIT.distance[b] == 0) wires++;
        }
        assertEquals(90 * 4, wires);
        assertEquals(2, ScopeMesh.VERTEX_COUNT - edges.size() + ScopeMesh.INDEX_COUNT / 3);
    }

    @Test
    void allNinetySeamsFollowGreatCircleArcsBetweenTheOriginalCorners() {
        var mesh = ScopeMesh.UNIT;
        int original = BuckyBallGeometry.vertices.size();
        assertEquals(90, BuckyBallGeometry.edges.size());
        for (int[] e : BuckyBallGeometry.edges) {
            var a = BuckyBallGeometry.vertices.get(e[0]);
            var b = BuckyBallGeometry.vertices.get(e[1]);
            double arc = Math.acos(a.x * b.x + a.y * b.y + a.z * b.z);
            double sinArc = Math.sin(arc);
            int previous = e[0];
            for (int step = 1; step <= 4; step++) {
                // Compare against spherical interpolation independently of the midpoint builder.
                double t = step / 4.0;
                double left = Math.sin((1 - t) * arc) / sinArc;
                double right = Math.sin(t * arc) / sinArc;
                int next = step == 4 ? e[1] : original;
                for (; next < ScopeMesh.VERTEX_COUNT; next++) {
                    if (mesh.distance[next] != 0) continue;
                    if (Math.abs(mesh.positions[3 * next] - (left * a.x + right * b.x)) < 1e-6
                        && Math.abs(mesh.positions[3 * next + 1] - (left * a.y + right * b.y)) < 1e-6
                        && Math.abs(mesh.positions[3 * next + 2] - (left * a.z + right * b.z)) < 1e-6) break;
                }
                assertTrue(next < ScopeMesh.VERTEX_COUNT, "Missing spherical seam vertex");
                assertTrue(connected(mesh.triangles, previous, next), "Seam must be a surface edge");
                previous = next;
            }
            assertEquals(e[1], previous);
        }
    }

    private static boolean connected(short[] triangles, int a, int b) {
        for (int i = 0; i < triangles.length; i++) {
            if (triangles[i] == a && triangles[i % 3 == 2 ? i - 2 : i + 1] == b) return true;
        }
        return false;
    }

    private static void edge(Map<Integer, Integer> edges, int a, int b) {
        assertNotEquals(a, b);
        assertTrue(a >= 0 && a < ScopeMesh.VERTEX_COUNT);
        int key = Math.min(a, b) * ScopeMesh.VERTEX_COUNT + Math.max(a, b);
        int direction = a < b ? 1 : 2;
        assertEquals(0, edges.getOrDefault(key, 0) & direction);
        edges.merge(key, direction, Integer::sum);
    }
}
