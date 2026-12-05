package com.circulation.circulation_networks.gui.component.base;

import net.minecraft.client.renderer.GameRenderer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

public final class AtlasRenderHelper {

    private static int batchDepth;

    private static BufferBuilder batchBuffer;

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

            batchBuffer = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);

    }

    public static void endBatch() {
        if (batchDepth <= 0) return;
        if (--batchDepth > 0) return;

        if (batchBuffer != null) {
            com.mojang.blaze3d.vertex.MeshData mesh = batchBuffer.build();
            if (mesh != null) {
                com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(mesh);
            }
            batchBuffer = null;
        }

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

            BufferBuilder buf = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
            buf.addVertex(screenX, screenY + renderH, 0).setUv(region.u0(), region.v1());
            buf.addVertex(screenX + renderW, screenY + renderH, 0).setUv(region.u1(), region.v1());
            buf.addVertex(screenX + renderW, screenY, 0).setUv(region.u1(), region.v0());
            buf.addVertex(screenX, screenY, 0).setUv(region.u0(), region.v0());
            com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(buf.buildOrThrow());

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

            BufferBuilder buf = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
            buf.addVertex(screenX, screenY + renderH, 0).setUv(u0, v1);
            buf.addVertex(screenX + renderW, screenY + renderH, 0).setUv(u1, v1);
            buf.addVertex(screenX + renderW, screenY, 0).setUv(u1, v0);
            buf.addVertex(screenX, screenY, 0).setUv(u0, v0);
            com.mojang.blaze3d.vertex.BufferUploader.drawWithShader(buf.buildOrThrow());

    }

    // ── Internal ──────────────────────────────────────────────────────────────

    private static void appendQuad(float u0, float v0, float u1, float v1,
                                   int screenX, int screenY, int renderW, int renderH) {

        if (batchBuffer != null) {
            batchBuffer.addVertex(screenX, screenY + renderH, 0).setUv(u0, v1);
            batchBuffer.addVertex(screenX + renderW, screenY + renderH, 0).setUv(u1, v1);
            batchBuffer.addVertex(screenX + renderW, screenY, 0).setUv(u1, v0);
            batchBuffer.addVertex(screenX, screenY, 0).setUv(u0, v0);
        }

    }
}
