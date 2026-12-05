package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.tiles.nodes.TileEntityRelayNode;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

@SideOnly(Side.CLIENT)
public final class RelayNodeRotatingRenderer extends BatchedNodeRenderer<TileEntityRelayNode> {

    private static final float CENTER = 0.5F;

    private static final ResourceLocation TOP_SPIRAL_BASE = model("relay_node/relay_node_top_spiral_base");
    private static final ResourceLocation TOP_SPIRAL_EMISSIVE = model("relay_node/relay_node_top_spiral_emissive");
    private static final ResourceLocation CRYSTAL = model("node_crystal");
    private static final ResourceLocation BOTTOM_SPIRAL_BASE = model("relay_node/relay_node_bottom_spiral_base");
    private static final ResourceLocation BOTTOM_SPIRAL_EMISSIVE = model("relay_node/relay_node_bottom_spiral_emissive");

    private static ResourceLocation model(String path) {
        return new ResourceLocation(CirculationFlowNetworks.MOD_ID, "block/" + path);
    }

    @Override
    protected boolean visible(TileEntityRelayNode tile) {
        return tile.hasWorld() && CFNConfig.NODE.rendering.animatedSpecialModels;
    }

    @Override
    protected void drawParts(TileEntityRelayNode te, float partialTicks, RotatingModelRenderHelper.RenderBatch batch) {
        long clientTicks = ClientAnimationTicker.ticks();
        float topAngle = NodeRotationAnimation.relayTopSpiralAngle(clientTicks, partialTicks);
        float crystalAngle = NodeRotationAnimation.relayCrystalAngle(clientTicks, partialTicks);
        float bottomAngle = NodeRotationAnimation.relayBottomSpiralAngle(clientTicks, partialTicks);
        batch.renderAroundAxis(TOP_SPIRAL_BASE, topAngle, CENTER, CENTER, CENTER, 0.0F, 1.0F, 0.0F, false, false);
        batch.renderAroundYAxisFullBright(TOP_SPIRAL_EMISSIVE, topAngle, CENTER, CENTER, CENTER);

        batch.offset(0.0F, NodeRotationAnimation.bobOffset(clientTicks, partialTicks), 0.0F);
        batch.renderAroundYAxisFullBright(CRYSTAL, crystalAngle, CENTER, CENTER, CENTER);
        batch.offset(0, 0, 0);
        batch.renderAroundAxis(BOTTOM_SPIRAL_BASE, bottomAngle, CENTER, CENTER, CENTER, 0.0F, 1.0F, 0.0F, false, false);
        batch.renderAroundYAxisFullBright(BOTTOM_SPIRAL_EMISSIVE, bottomAngle, CENTER, CENTER, CENTER);
    }
}
