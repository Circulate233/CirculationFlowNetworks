package com.circulation.circulation_networks.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class PocketNodeVerticesTest {
    @Test
    void translatedCopiesKeepTextureAlphaLightAndNormals() {
        var vertices = new PocketNodeVertices();
        vertices.addVertex(1, 2, 3).setColor(12, 34, 56, 128).setUv(0.25F, 0.75F)
            .setUv1(3, 4).setUv2(80, 240).setNormal(0.25F, 0.5F, 1);
        var out = mock(VertexConsumer.class);
        var stack = new PoseStack();
        stack.translate(32, 64, 96); // Origin is already included in the per-host translation.
        stack.mulPose(new Quaternionf(0.5F, 0.5F, 0.5F, 0.5F)); // (x, y, z) -> (z, x, y)
        vertices.prepare(7, stack.last());
        vertices.emit(out, 10, 20, 30);
        vertices.prepare(7, new PoseStack().last());
        vertices.emit(out, -1, 4, 9);
        verify(out).addVertex(13, 21, 32, 0x800C2238, 0.25F, 0.75F, 0x40003, 0xF00050, 1, 0.25F, 0.5F);
        verify(out).addVertex(2, 5, 11, 0x800C2238, 0.25F, 0.75F, 0x40003, 0xF00050, 1, 0.25F, 0.5F);

        vertices.prepare(8, new PoseStack().last());
        vertices.emit(out, -1, 4, 9);
        verify(out).addVertex(0, 6, 12, 0x800C2238, 0.25F, 0.75F, 0x40003, 0xF00050, 0.25F, 0.5F, 1);
        verifyNoMoreInteractions(out);
    }
}
