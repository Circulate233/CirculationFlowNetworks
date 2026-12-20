package com.circulation.circulation_networks.client.render;

import net.minecraft.util.EnumFacing;
import org.junit.jupiter.api.Test;

import javax.vecmath.Matrix4f;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PocketNodeTransformTest {
    @Test
    void frontAndUpMatchAllSixOriginalAttachmentTransforms() {
        for (EnumFacing face : EnumFacing.VALUES) {
            var rotation = PocketNodeTransform.of(face);
            int[] input = new int[14];
            input[2] = Float.floatToRawIntBits(1);
            input[8] = Float.floatToRawIntBits(1);
            int[] out = new int[input.length];
            NodeVertexTransform.copy(input, out, 0, 0, 0, rotation.angle, 0, 0, 0, rotation.ax, rotation.ay, rotation.az);
            assertEquals(face.getXOffset(), Float.intBitsToFloat(out[0]), 1e-6);
            assertEquals(face.getYOffset(), Float.intBitsToFloat(out[1]), 1e-6);
            assertEquals(face.getZOffset(), Float.intBitsToFloat(out[2]), 1e-6);
            boolean vertical = face.getAxis().isVertical();
            assertEquals(0, Float.intBitsToFloat(out[7]), 1e-6);
            assertEquals(vertical ? 0 : 1, Float.intBitsToFloat(out[8]), 1e-6);
            assertEquals(vertical ? -1 : 0, Float.intBitsToFloat(out[9]), 1e-6);
        }
    }

    @Test
    void centersBeforeGuiTransformAndFlattensOnlyDepth() {
        Matrix4f gui = new Matrix4f();
        gui.setIdentity();
        gui.m03 = 0.25F;
        int[] vertex = {Float.floatToRawIntBits(1), 0, Float.floatToRawIntBits(1), 123, 321, 110, -1};
        PocketNodeTransform.bake(vertex, gui, true);
        assertEquals(0.375F, Float.intBitsToFloat(vertex[0]), 1e-6);
        assertEquals(-0.25F, Float.intBitsToFloat(vertex[1]), 1e-6);
        assertEquals(0.0005F, Float.intBitsToFloat(vertex[2]), 1e-6);
        assertEquals(123, vertex[3]);
        assertEquals(321, vertex[4]);
        assertEquals(110, vertex[5]);
        assertEquals(0x00F000F0, vertex[6]);
        assertEquals(0.503D, PocketNodeTransform.FACE_OFFSET, 1e-6);
    }
}
