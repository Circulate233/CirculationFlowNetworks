package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.lwjgl.opengl.GL11;

/** One state guard per world pass. All coordinates are already relative to the interpolated camera. */
public final class OverlayRenderer {
    private OverlayRenderer() {}

    public static void drawIcons(OverlayBatch icons, AtlasRegion region) {
        if (icons.isEmpty()) return;
        try (var ignored = LegacyWorldRenderStateGuard.openHudPass("energy warning")) {
            ComponentAtlas.INSTANCE.bind();
            GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            if (OverlayInstances.draw(icons, region)) return;
            var tess = Tessellator.getInstance();
            var buffer = tess.getBuffer();
            buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
            icons.emit((index, x, y, z, r, g, b, a) -> buffer.pos(x, y, z)
                .tex(index == 0 || index == 3 ? region.u0() : region.u1(), index < 2 ? region.v1() : region.v0())
                .endVertex());
            tess.draw();
        }
    }

    public static void drawOverlay(OverlayBatch first, OverlayBatch second) {
        if (first.isEmpty() && second.isEmpty()) return;
        try (var ignored = LegacyWorldRenderStateGuard.openHudPass("configurator overlay")) {
            GlStateManager.disableTexture2D();
            GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
            drawColored(first);
            if (second.shape != OverlayBatch.Shape.OUTLINE) {
                drawColored(second);
                return;
            }
            float width = GL11.glGetFloat(GL11.GL_LINE_WIDTH);
            try {
                GlStateManager.glLineWidth(2.0F);
                drawColored(second);
            } finally {
                GlStateManager.glLineWidth(width);
            }
        }
    }

    public static void drawRanges(OverlayBatch ranges) {
        if (ranges.isEmpty()) return;
        try (var ignored = LegacyWorldRenderStateGuard.openHudPass("shielder range")) {
            GlStateManager.disableTexture2D();
            GlStateManager.enableDepth();
            GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            drawColored(ranges);
        }
    }

    private static void drawColored(OverlayBatch batch) {
        if (OverlayInstances.draw(batch, null)) return;
        var tess = Tessellator.getInstance();
        var buffer = tess.getBuffer();
        int mode = batch.shape == OverlayBatch.Shape.OUTLINE ? GL11.GL_LINES : GL11.GL_QUADS;
        buffer.begin(mode, DefaultVertexFormats.POSITION_COLOR);
        batch.emit((index, x, y, z, r, g, b, a) -> buffer.pos(x, y, z).color(r, g, b, a).endVertex());
        tess.draw();
    }
}
