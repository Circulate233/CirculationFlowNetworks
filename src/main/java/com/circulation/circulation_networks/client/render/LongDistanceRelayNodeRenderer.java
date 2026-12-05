package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.tiles.nodes.TileEntityLongDistanceRelayNode;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import static com.circulation.circulation_networks.client.render.RotatingBlockModelCache.HUB_CRYSTAL;
import static com.circulation.circulation_networks.client.render.RotatingBlockModelCache.HUB_RING_DOWN_BASE;
import static com.circulation.circulation_networks.client.render.RotatingBlockModelCache.HUB_RING_DOWN_EMISSIVE;
import static com.circulation.circulation_networks.client.render.RotatingBlockModelCache.HUB_RING_UP_BASE;
import static com.circulation.circulation_networks.client.render.RotatingBlockModelCache.HUB_RING_UP_EMISSIVE;

@SideOnly(Side.CLIENT)
public final class LongDistanceRelayNodeRenderer extends BatchedNodeRenderer<TileEntityLongDistanceRelayNode> {
    private static final float CENTER = 0.5F;

    @Override
    protected String guardedPass() {
        return "long-distance relay TESR";
    }

    @Override
    protected void drawParts(TileEntityLongDistanceRelayNode te, float partialTicks, RotatingModelRenderHelper.RenderBatch batch) {
        boolean animated = CFNConfig.NODE.rendering.animatedSpecialModels;
        long ticks = animated ? ClientAnimationTicker.ticks() : 0;
        float partial = animated ? partialTicks : 0;
        float upperAngle = NodeRotationAnimation.hubUpperRingAngle(ticks, partial);
        float lowerAngle = NodeRotationAnimation.hubLowerRingAngle(ticks, partial);
        float ringTravel = LongDistanceRelayLayout.ringTravel(ticks, partial);

        renderRing(batch, LongDistanceRelayLayout.MIDDLE_RING_Y_OFFSET + ringTravel,
            HUB_RING_UP_BASE, HUB_RING_UP_EMISSIVE, upperAngle);
        renderRing(batch, LongDistanceRelayLayout.MIDDLE_RING_Y_OFFSET - ringTravel,
            HUB_RING_DOWN_BASE, HUB_RING_DOWN_EMISSIVE, lowerAngle);

        try {
            batch.offset(0, LongDistanceRelayLayout.CRYSTAL_Y_OFFSET, 0);
            batch.renderAroundYAxisFullBright(HUB_CRYSTAL, NodeRotationAnimation.hubCrystalAngle(ticks, partial),
                CENTER, CENTER, CENTER, te.getPos().up(1));
        } finally {
            batch.offset(0, 0, 0);
        }
    }

    private static void renderRing(RotatingModelRenderHelper.RenderBatch batch, float yOffset,
                                   ResourceLocation baseModel, ResourceLocation emissiveModel, float angle) {
        var lightSamplePos = batch.getTileEntity().getPos().up(LongDistanceRelayLayout.ringLightSampleY(yOffset));

        try {
            batch.offset(0, yOffset, 0);
            batch.renderAroundAxis(baseModel, angle, CENTER, CENTER, CENTER, 0, 1, 0, false, false, lightSamplePos);
            batch.renderAroundYAxisFullBright(emissiveModel, angle, CENTER, CENTER, CENTER, lightSamplePos);
        } finally {
            batch.offset(0, 0, 0);
        }
    }
}
