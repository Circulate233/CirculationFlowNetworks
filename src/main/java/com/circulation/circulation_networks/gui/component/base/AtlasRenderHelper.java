package com.circulation.circulation_networks.gui.component.base;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import org.lwjgl.opengl.GL11;

public final class AtlasRenderHelper {

    private static int batchDepth;

    private AtlasRenderHelper() {
    }

    // ── Batch API ─────────────────────────────────────────────────────────────

    public static void beginBatch(ComponentAtlas atlas) {
        if (batchDepth++ > 0) return;
        atlas.bind();

        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        Tessellator.getInstance().getBuffer().begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);

    }

    public static void endBatch() {
        if (batchDepth <= 0) return;
        if (--batchDepth > 0) return;

        Tessellator.getInstance().draw();

    }

    public static void flushBatch(ComponentAtlas atlas) {
        if (batchDepth <= 0) return;
        int saved = batchDepth;
        batchDepth = 1;
        endBatch();
        batchDepth = 0;
        beginBatch(atlas);
        batchDepth = saved;
    }

    public static boolean isBatching() {
        return batchDepth > 0;
    }

    // ── Draw API ──────────────────────────────────────────────────────────────

    public static void drawRegion(ComponentAtlas atlas, AtlasRegion region, int screenX, int screenY, int renderW, int renderH) {
        if (batchDepth > 0) {
            appendQuad(region.u0(), region.v0(), region.u1(), region.v1(), screenX, screenY, renderW, renderH);
            return;
        }
        atlas.bind();

        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buf.pos(screenX, screenY + renderH, 0).tex(region.u0(), region.v1()).endVertex();
        buf.pos(screenX + renderW, screenY + renderH, 0).tex(region.u1(), region.v1()).endVertex();
        buf.pos(screenX + renderW, screenY, 0).tex(region.u1(), region.v0()).endVertex();
        buf.pos(screenX, screenY, 0).tex(region.u0(), region.v0()).endVertex();
        tess.draw();

    }

    public static void drawSubRegion(ComponentAtlas atlas,
                                     AtlasRegion region,
                                     int srcX,
                                     int srcY,
                                     int srcW,
                                     int srcH,
                                     int screenX,
                                     int screenY,
                                     int renderW,
                                     int renderH) {
        if (srcW <= 0 || srcH <= 0 || renderW <= 0 || renderH <= 0) {
            return;
        }
        if (srcX < 0 || srcY < 0 || srcX + srcW > region.width || srcY + srcH > region.height) {
            return;
        }

        float u0 = (float) (region.x + srcX) / region.atlasWidth;
        float v0 = (float) (region.y + srcY) / region.atlasHeight;
        float u1 = (float) (region.x + srcX + srcW) / region.atlasWidth;
        float v1 = (float) (region.y + srcY + srcH) / region.atlasHeight;

        if (batchDepth > 0) {
            appendQuad(u0, v0, u1, v1, screenX, screenY, renderW, renderH);
            return;
        }

        atlas.bind();

        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.getBuffer();
        buf.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buf.pos(screenX, screenY + renderH, 0).tex(u0, v1).endVertex();
        buf.pos(screenX + renderW, screenY + renderH, 0).tex(u1, v1).endVertex();
        buf.pos(screenX + renderW, screenY, 0).tex(u1, v0).endVertex();
        buf.pos(screenX, screenY, 0).tex(u0, v0).endVertex();
        tess.draw();

    }

    // ── Internal ──────────────────────────────────────────────────────────────

    private static void appendQuad(float u0, float v0, float u1, float v1,
                                   int screenX, int screenY, int renderW, int renderH) {

        BufferBuilder buf = Tessellator.getInstance().getBuffer();
        buf.pos(screenX, screenY + renderH, 0).tex(u0, v1).endVertex();
        buf.pos(screenX + renderW, screenY + renderH, 0).tex(u1, v1).endVertex();
        buf.pos(screenX + renderW, screenY, 0).tex(u1, v0).endVertex();
        buf.pos(screenX, screenY, 0).tex(u0, v0).endVertex();

    }
}
