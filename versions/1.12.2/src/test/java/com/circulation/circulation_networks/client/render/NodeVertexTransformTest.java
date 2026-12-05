package com.circulation.circulation_networks.client.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class NodeVertexTransformTest {
    @Test
    void rotatedInstancesKeepBakedLightingAndDoNotMutateTheSharedMesh() {
        int[] source = {bits(1.5f), bits(.5f), bits(.5f), 0x98765432, bits(.25f), bits(.75f), 0x00d00040};
        int[] original = source.clone();
        int[] first = new int[7], second = new int[7];

        NodeVertexTransform.copy(source, first, 10, 2.25, -3, 90, .5f, .5f, .5f, 0, 1, 0);
        NodeVertexTransform.copy(source, second, 0, 0, 0, -90, .5f, .5f, .5f, 0, 1, 0);

        assertArrayEquals(original, source);
        assertEquals(10.5f, Float.intBitsToFloat(first[0]), 1e-6f);
        assertEquals(2.75f, Float.intBitsToFloat(first[1]), 1e-6f);
        assertEquals(-3.5f, Float.intBitsToFloat(first[2]), 1e-6f);
        assertEquals(1.5f, Float.intBitsToFloat(second[2]), 1e-6f);
        for (int i = 3; i < 7; i++) {
            assertEquals(original[i], first[i]);
            assertEquals(original[i], second[i]);
        }
    }

    @Test
    void translationAndTiltedRotationApplyToEveryVertex() {
        int[] source = {bits(1), bits(0), bits(0), 1, 2, 3, 4, bits(0), bits(1), bits(0), 5, 6, 7, 8};
        int[] out = new int[source.length];
        NodeVertexTransform.copy(source, out, -1, 3, 2, 0, .5f, 2, 4, 0, 1, 0);
        assertArrayEquals(new int[]{bits(0), bits(3), bits(2), 1, 2, 3, 4,
            bits(-1), bits(4), bits(2), 5, 6, 7, 8}, out);

        float diagonal = (float) Math.sqrt(0.5);
        NodeVertexTransform.copy(source, out, 0, 0, 0, 180, 0, 0, 0, diagonal, diagonal, 0);
        assertEquals(0f, Float.intBitsToFloat(out[0]), 1e-6f);
        assertEquals(1f, Float.intBitsToFloat(out[1]), 1e-6f);
        assertEquals(1f, Float.intBitsToFloat(out[7]), 1e-6f);
        assertEquals(0f, Float.intBitsToFloat(out[8]), 1e-6f);
    }

    private static int bits(float value) {
        return Float.floatToRawIntBits(value);
    }
}
