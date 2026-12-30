package com.circulation.circulation_networks.handlers;

/** Up to three concentric shells. Every instance rotates the surface and its edge field together. */
final class ScopeBatch {
    private final float[] radii = new float[3];
    // Columns 0..2 are (animated radius, palette index, spin direction, reserved).
    // Column 3 holds the shared cosine/sine pairs for the Y and X rotations.
    final float[] uniforms = new float[16];
    int count;

    void set(float link, float energy, float charging) {
        radii[0] = link;
        radii[1] = energy;
        radii[2] = charging;
        count = 0;
        for (int i = 0; i < radii.length; i++) {
            if (!(radii[i] > 0) || !Float.isFinite(radii[i])) continue;
            // Keep the original stable descending rank for counter-rotation, and the original draw order.
            int rank = 0;
            for (int j = 0; j < radii.length; j++) {
                if (!Float.isFinite(radii[j])) continue;
                if (radii[j] > radii[i] || (radii[j] == radii[i] && j < i)) rank++;
            }
            int base = count++ * 4;
            uniforms[base + 1] = i;
            uniforms[base + 2] = rank == 1 ? -1 : 1;
        }
    }

    boolean prepare(float progress, float angleDegrees) {
        if (count == 0 || !(progress > 0) || !Float.isFinite(progress)) return false;
        for (int i = 0; i < count; i++) {
            uniforms[i * 4] = radii[kind(i)] * progress;
        }
        double half = Math.toRadians(angleDegrees) * 0.5;
        double c = Math.cos(half), s = Math.sin(half);
        uniforms[12] = (float) (c * c - s * s);
        uniforms[13] = (float) (2 * s * c);
        uniforms[14] = (float) c;
        uniforms[15] = (float) s;
        return true;
    }

    int kind(int instance) {
        return (int) uniforms[instance * 4 + 1];
    }
}
