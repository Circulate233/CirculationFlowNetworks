package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.tiles.nodes.TileEntityPortNode;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

@SideOnly(Side.CLIENT)
public final class PortNodeRotatingRenderer extends BatchedNodeRenderer<TileEntityPortNode> {

    private static final float CENTER = 0.5F;

    private static final ResourceLocation IN_BASE = model("port_node/port_node_in_base");
    private static final ResourceLocation IN_EMISSIVE = model("port_node/port_node_in_emissive");
    private static final ResourceLocation CRYSTAL = model("node_crystal");
    private static final ResourceLocation OUT_BASE = model("port_node/port_node_out_base");
    private static final ResourceLocation OUT_EMISSIVE = model("port_node/port_node_out_emissive");

    private static ResourceLocation model(String path) {
        return new ResourceLocation(CirculationFlowNetworks.MOD_ID, "block/" + path);
    }

    @Override
    protected boolean visible(TileEntityPortNode tile) {
        return tile.hasWorld() && CFNConfig.NODE.rendering.animatedSpecialModels;
    }

    @Override
    protected void drawParts(TileEntityPortNode te, float partialTicks, RotatingModelRenderHelper.RenderBatch batch) {
        long clientTicks = ClientAnimationTicker.ticks();
        float topAngle = NodeRotationAnimation.relayBottomSpiralAngle(clientTicks, partialTicks);
        float crystalAngle = NodeRotationAnimation.relayCrystalAngle(clientTicks, partialTicks);
        float bottomAngle = NodeRotationAnimation.relayTopSpiralAngle(clientTicks, partialTicks);
        batch.renderAroundAxis(IN_BASE, topAngle, CENTER, CENTER, CENTER, 0.0F, 1.0F, 0.0F, false, false);
        batch.renderAroundYAxisFullBright(IN_EMISSIVE, topAngle, CENTER, CENTER, CENTER);

        batch.offset(0.0F, NodeRotationAnimation.bobOffset(clientTicks, partialTicks), 0.0F);
        batch.renderAroundYAxisFullBright(CRYSTAL, crystalAngle, CENTER, CENTER, CENTER);
        batch.offset(0, 0, 0);
        batch.renderAroundAxis(OUT_BASE, bottomAngle, CENTER, CENTER, CENTER, 0.0F, 1.0F, 0.0F, false, false);
        batch.renderAroundYAxisFullBright(OUT_EMISSIVE, bottomAngle, CENTER, CENTER, CENTER);
    }
}
