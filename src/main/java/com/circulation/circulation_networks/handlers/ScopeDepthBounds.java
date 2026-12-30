package com.circulation.circulation_networks.handlers;

import java.nio.FloatBuffer;

/** Screen bounds of the outermost sphere for the legacy renderbuffer depth copy. */
final class ScopeDepthBounds {
    private final double[] clip = new double[16];
    int x, y, width, height;

    boolean project(FloatBuffer projection, FloatBuffer view, float radius, int screenWidth, int screenHeight) {
        // Only X, Y and W are needed. Include the view transform so camera bobbing and scaling are safe.
        for (int col = 0; col < 16; col += 4) {
            for (int row = 0; row < 4; row++) {
                if (row == 2) continue;
                clip[col + row] = (double) projection.get(row) * view.get(col)
                    + (double) projection.get(4 + row) * view.get(col + 1)
                    + (double) projection.get(8 + row) * view.get(col + 2)
                    + (double) projection.get(12 + row) * view.get(col + 3);
            }
        }
        double w = clip[15];
        double r2 = (double) radius * radius;
        double extent = Math.sqrt(r2 * dot(3, 3));
        if (w + extent <= 0) return false;
        x = y = 0;
        width = screenWidth;
        height = screenHeight;
        // A sphere crossing the eye plane has no finite perspective bounds.
        if (w <= extent + 1e-6) return true;
        double a = w * w - r2 * dot(3, 3);
        for (int axis = 0; axis < 2; axis++) {
            // At a projected extremum t, the plane clip[axis] - t * clip.w is tangent to the sphere.
            double center = clip[12 + axis];
            double b = center * w - r2 * dot(axis, 3);
            double c = center * center - r2 * dot(axis, axis);
            double root = Math.sqrt(Math.max(0, b * b - a * c));
            double lo = (b - root) / a;
            double hi = (b + root) / a;
            if (hi < -1 || lo > 1) return false;
            int size = axis == 0 ? screenWidth : screenHeight;
            // Expand by a pixel to cover float rounding at the rasterizer.
            int start = Math.max(0, (int) Math.floor((Math.max(-1, lo) + 1) * 0.5 * size) - 1);
            int end = Math.min(size, (int) Math.ceil((Math.min(1, hi) + 1) * 0.5 * size) + 1);
            if (axis == 0) {
                x = start;
                width = end - start;
            } else {
                y = start;
                height = end - start;
            }
        }
        return true;
    }

    private double dot(int a, int b) {
        return clip[a] * clip[b] + clip[4 + a] * clip[4 + b] + clip[8 + a] * clip[8 + b];
    }
}
