package com.circulation.circulation_networks.client.render;

import net.minecraft.util.EnumFacing;

import javax.vecmath.Matrix4f;
import javax.vecmath.Point3f;

/** The local +Z face points away from the host after attachment. */
enum PocketNodeTransform {
    UP(-90, 1, 0, 0),
    // Rx(90) Rz(180) is one half turn around the diagonal in the YZ plane.
    DOWN(180, 0, 0.70710677F, -0.70710677F),
    NORTH(180, 0, 1, 0),
    SOUTH(0, 0, 1, 0),
    WEST(-90, 0, 1, 0),
    EAST(90, 0, 1, 0);

    static final double FACE_OFFSET = 0.503D;
    final float angle, ax, ay, az;

    PocketNodeTransform(float angle, float ax, float ay, float az) {
        this.angle = angle;
        this.ax = ax;
        this.ay = ay;
        this.az = az;
    }

    static PocketNodeTransform of(EnumFacing face) {
        return switch (face) {
            case DOWN -> DOWN;
            case NORTH -> NORTH;
            case SOUTH -> SOUTH;
            case WEST -> WEST;
            case EAST -> EAST;
            default -> UP;
        };
    }

    static void bake(int[] vertices, Matrix4f gui, boolean gui3d) {
        Point3f point = new Point3f();
        for (int i = 0; i < vertices.length; i += 7) {
            point.set(Float.intBitsToFloat(vertices[i]) - 0.5F, Float.intBitsToFloat(vertices[i + 1]) - 0.5F,
                Float.intBitsToFloat(vertices[i + 2]) - 0.5F);
            if (gui != null) gui.transform(point);
            vertices[i] = Float.floatToRawIntBits(point.x * 0.5F);
            vertices[i + 1] = Float.floatToRawIntBits(point.y * 0.5F);
            vertices[i + 2] = Float.floatToRawIntBits(point.z * (gui3d ? 0.001F : 0.5F));
            // ITEM's normal slot becomes BLOCK's packed full-bright lightmap coordinates.
            vertices[i + 6] = 0x00F000F0;
        }
    }
}
