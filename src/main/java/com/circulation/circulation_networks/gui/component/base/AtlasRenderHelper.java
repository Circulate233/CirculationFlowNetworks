package com.circulation.circulation_networks.gui.component.base;

import net.minecraft.client.renderer.GameRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

public final class AtlasRenderHelper {

    private static int batchDepth;

    private AtlasRenderHelper() {
    }

    // ── Batch API ─────────────────────────────────────────────────────────────

    public static void beginBatch(ComponentAtlas atlas) {
        if (batchDepth++ > 0) return;
        atlas.bind();

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableDepthTest();
            RenderSystem.disableCull();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setShader(GameRenderer::getPositionTexShader);

            Tesselator.getInstance().getBuilder().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);

    }

    public static void endBatch() {
        if (batchDepth <= 0) return;
        if (--batchDepth > 0) return;

        Tesselator.getInstance().end();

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

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableDepthTest();
            RenderSystem.disableCull();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setShader(GameRenderer::getPositionTexShader);
            Tesselator tess = Tesselator.getInstance();

            BufferBuilder buf = tess.getBuilder();
            buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
            buf.vertex(screenX, screenY + renderH, 0).uv(region.u0(), region.v1()).endVertex();
            buf.vertex(screenX + renderW, screenY + renderH, 0).uv(region.u1(), region.v1()).endVertex();
            buf.vertex(screenX + renderW, screenY, 0).uv(region.u1(), region.v0()).endVertex();
            buf.vertex(screenX, screenY, 0).uv(region.u0(), region.v0()).endVertex();
            tess.end();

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

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableDepthTest();
            RenderSystem.disableCull();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setShader(GameRenderer::getPositionTexShader);
            Tesselator tess = Tesselator.getInstance();

            BufferBuilder buf = tess.getBuilder();
            buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
            buf.vertex(screenX, screenY + renderH, 0).uv(u0, v1).endVertex();
            buf.vertex(screenX + renderW, screenY + renderH, 0).uv(u1, v1).endVertex();
            buf.vertex(screenX + renderW, screenY, 0).uv(u1, v0).endVertex();
            buf.vertex(screenX, screenY, 0).uv(u0, v0).endVertex();
            tess.end();

    }

    // ── Internal ──────────────────────────────────────────────────────────────

    private static void appendQuad(float u0, float v0, float u1, float v1,
                                   int screenX, int screenY, int renderW, int renderH) {

        BufferBuilder buf = Tesselator.getInstance().getBuilder();
        buf.vertex(screenX, screenY + renderH, 0).uv(u0, v1).endVertex();
        buf.vertex(screenX + renderW, screenY + renderH, 0).uv(u1, v1).endVertex();
        buf.vertex(screenX + renderW, screenY, 0).uv(u1, v0).endVertex();
        buf.vertex(screenX, screenY, 0).uv(u0, v0).endVertex();

    }
}
