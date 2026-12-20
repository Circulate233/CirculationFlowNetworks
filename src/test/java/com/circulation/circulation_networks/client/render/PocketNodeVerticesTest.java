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
        vertices.vertex(1, 2, 3).color(12, 34, 56, 128).uv(0.25F, 0.75F)
            .overlayCoords(3, 4).uv2(80, 240).normal(0.25F, 0.5F, 1).endVertex();
        var out = mock(VertexConsumer.class);
        var stack = new PoseStack();
        stack.translate(32, 64, 96); // Origin is already included in the per-host translation.
        stack.mulPose(new Quaternionf(0.5F, 0.5F, 0.5F, 0.5F)); // (x, y, z) -> (z, x, y)
        vertices.prepare(7, stack.last());
        vertices.emit(out, 10, 20, 30);
        vertices.prepare(7, new PoseStack().last());
        vertices.emit(out, -1, 4, 9);
        verify(out).vertex(13, 21, 32, 12 / 255F, 34 / 255F, 56 / 255F, 128 / 255F,
            0.25F, 0.75F, 0x40003, 0xF00050, 1, 0.25F, 0.5F);
        verify(out).vertex(2, 5, 11, 12 / 255F, 34 / 255F, 56 / 255F, 128 / 255F,
            0.25F, 0.75F, 0x40003, 0xF00050, 1, 0.25F, 0.5F);

        vertices.prepare(8, new PoseStack().last());
        vertices.emit(out, -1, 4, 9);
        verify(out).vertex(0, 6, 12, 12 / 255F, 34 / 255F, 56 / 255F, 128 / 255F,
            0.25F, 0.75F, 0x40003, 0xF00050, 0.25F, 0.5F, 1);
        verifyNoMoreInteractions(out);
    }
}
