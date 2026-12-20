package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import com.circulation.circulation_networks.utils.RenderingUtils;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.Tesselator;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import org.joml.Matrix4fc;

/** One view transform per pass. Both paths use the same unit meshes, UVs and instance colors. */
public final class OverlayRenderer {
    private OverlayRenderer() {}

    public static void drawIcons(Matrix4fc view, OverlayBatch icons, AtlasRegion region) {
        draw(view, icons, null, ComponentAtlas.INSTANCE.guiRenderType(), region);
    }

    public static void drawOverlay(Matrix4fc view, OverlayBatch first, OverlayBatch second) {
        draw(view, first, second, RenderingUtils.OVERLAY_DEBUG_QUADS, null);
    }

    public static void drawRanges(Matrix4fc view, OverlayBatch ranges) {
        draw(view, ranges, null, RenderTypes.debugQuads(), null);
    }

    private static void draw(Matrix4fc view, OverlayBatch first, OverlayBatch second, RenderType type, AtlasRegion region) {
        if (first.isEmpty() && (second == null || second.isEmpty())) return;
        var stack = RenderSystem.getModelViewStack();
        stack.pushMatrix();
        try {
            stack.set(view);
            submit(first, type, region);
            if (second != null) {
                submit(second, second.shape == OverlayBatch.Shape.OUTLINE ? RenderingUtils.OVERLAY_LINES : type, null);
            }
        } finally {
            stack.popMatrix();
        }
    }

    private static void submit(OverlayBatch batch, RenderType type, AtlasRegion region) {
        if (batch.isEmpty() || OverlayInstances.draw(batch, type, region)) return;
        BufferBuilder buffer = Tesselator.getInstance().begin(type.mode(), type.format());
        batch.emit((i, x, y, z, r, g, b, a) -> vertex(buffer, batch.shape, region, i, x, y, z, r, g, b, a));
        type.draw(buffer.buildOrThrow());
    }

    static void vertex(BufferBuilder buffer, OverlayBatch.Shape shape, AtlasRegion region, int index,
                       float x, float y, float z, float r, float g, float b, float a) {
        var vertex = buffer.addVertex(x, y, z);
        if (region != null) {
            vertex.setUv(index == 0 || index == 3 ? region.u0() : region.u1(), index < 2 ? region.v1() : region.v0());
        }
        vertex.setColor(r, g, b, a);
        if (shape == OverlayBatch.Shape.OUTLINE) {
            // Box edges use a uniform positive scale, so their directions are invariant.
            float[] v = shape.vertices;
            int j = (index & ~1) * 3;
            vertex.setNormal(v[j + 3] - v[j], v[j + 4] - v[j + 1], v[j + 5] - v[j + 2]).setLineWidth(2.0F);
        }
    }
}
