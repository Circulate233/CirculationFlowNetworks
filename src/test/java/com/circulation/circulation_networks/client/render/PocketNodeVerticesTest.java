package com.circulation.circulation_networks.client.render;

import com.mojang.blaze3d.vertex.VertexConsumer;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class PocketNodeVerticesTest {
    @Test
    void translatedCopiesKeepTextureAlphaLightAndNormals() {
        var vertices = new PocketNodeVertices();
        vertices.addVertex(1, 2, 3).setColor(12, 34, 56, 128).setUv(0.25F, 0.75F)
            .setUv1(3, 4).setUv2(80, 240).setNormal(0.25F, 0.5F, 1);
        var out = mock(VertexConsumer.class);
        vertices.emit(out, 10, 20, 30);
        verify(out).addVertex(11, 22, 33, 0x800C2238, 0.25F, 0.75F, 0x40003, 0xF00050, 0.25F, 0.5F, 1);
        vertices.emit(out, -1, 4, 9);
        verify(out).addVertex(0, 6, 12, 0x800C2238, 0.25F, 0.75F, 0x40003, 0xF00050, 0.25F, 0.5F, 1);
        verifyNoMoreInteractions(out);
    }
}
