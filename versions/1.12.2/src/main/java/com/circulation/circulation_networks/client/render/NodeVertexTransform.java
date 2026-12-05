package com.circulation.circulation_networks.client.render;

final class NodeVertexTransform {
    private NodeVertexTransform() {}

    static void copy(int[] source, int[] out, double x, double y, double z, float degrees,
                     float px, float py, float pz, float ax, float ay, float az) {
        // Forge copies this array immediately. UV, vertex colour/AO and packed light stay baked.
        System.arraycopy(source, 0, out, 0, source.length);
        if (degrees == 0) {
            for (int i = 0; i < source.length; i += 7) {
                out[i] = bits(x + Float.intBitsToFloat(source[i]));
                out[i + 1] = bits(y + Float.intBitsToFloat(source[i + 1]));
                out[i + 2] = bits(z + Float.intBitsToFloat(source[i + 2]));
            }
            return;
        }
        double radians = Math.toRadians(degrees);
        double c = Math.cos(radians), sin = Math.sin(radians), t = 1 - c;
        if (ax == 0 && ay == 1 && az == 0) {
            double tx = x + px - c * px - sin * pz;
            double tz = z + pz + sin * px - c * pz;
            for (int i = 0; i < source.length; i += 7) {
                float vx = Float.intBitsToFloat(source[i]);
                float vz = Float.intBitsToFloat(source[i + 2]);
                out[i] = bits(tx + c * vx + sin * vz);
                out[i + 1] = bits(y + Float.intBitsToFloat(source[i + 1]));
                out[i + 2] = bits(tz - sin * vx + c * vz);
            }
            return;
        }
        double xx = c + ax * ax * t, xy = ax * ay * t - az * sin, xz = ax * az * t + ay * sin;
        double yx = ay * ax * t + az * sin, yy = c + ay * ay * t, yz = ay * az * t - ax * sin;
        double zx = az * ax * t - ay * sin, zy = az * ay * t + ax * sin, zz = c + az * az * t;
        double tx = x + px, ty = y + py, tz = z + pz;
        for (int i = 0; i < source.length; i += 7) {
            float vx = Float.intBitsToFloat(source[i]) - px;
            float vy = Float.intBitsToFloat(source[i + 1]) - py;
            float vz = Float.intBitsToFloat(source[i + 2]) - pz;
            out[i] = bits(tx + xx * vx + xy * vy + xz * vz);
            out[i + 1] = bits(ty + yx * vx + yy * vy + yz * vz);
            out[i + 2] = bits(tz + zx * vx + zy * vy + zz * vz);
        }
    }

    private static int bits(double coordinate) {
        return Float.floatToRawIntBits((float) coordinate);
    }
}
