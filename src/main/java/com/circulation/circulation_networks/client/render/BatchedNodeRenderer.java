package com.circulation.circulation_networks.client.render;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.tileentity.TileEntity;
import org.jetbrains.annotations.NotNull;

/** Emits the same animated parts into Forge's world batch or the standalone TESR pass. */
abstract class BatchedNodeRenderer<T extends TileEntity> extends TileEntitySpecialRenderer<T> {
    protected boolean visible(T tile) {
        return tile.hasWorld();
    }

    protected String guardedPass() {
        return null;
    }

    protected abstract void drawParts(T tile, float partialTicks, RotatingModelRenderHelper.RenderBatch batch);

    @Override
    public final void renderTileEntityFast(@NotNull T tile, double x, double y, double z, float partialTicks,
                                           int destroyStage, float alpha, @NotNull BufferBuilder target) {
        if (!visible(tile)) return;
        if (destroyStage >= 0) {
            render(tile, x, y, z, partialTicks, destroyStage, alpha);
            return;
        }
        drawParts(tile, partialTicks, new RotatingModelRenderHelper.RenderBatch(tile, x, y, z, -1, target));
    }

    @Override
    public final void render(@NotNull T tile, double x, double y, double z, float partialTicks,
                             int destroyStage, float alpha) {
        if (!visible(tile)) return;
        String pass = guardedPass();
        try (LegacyWorldRenderStateGuard guard = pass == null ? null : LegacyWorldRenderStateGuard.openHubPass(pass)) {
            if (guard != null) {
                Minecraft.getMinecraft().entityRenderer.enableLightmap();
                guard.establishHubLightmapProfile();
            }
            RotatingModelRenderHelper.RenderBatch batch = new RotatingModelRenderHelper.RenderBatch(tile, x, y, z, destroyStage, null);
            try {
                drawParts(tile, partialTicks, batch);
            } finally {
                batch.end();
            }
        }
        super.render(tile, x, y, z, partialTicks, destroyStage, alpha);
    }
}
