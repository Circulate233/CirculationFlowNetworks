package com.circulation.circulation_networks.client.render;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.tiles.TileEntityNodePedestal;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

@SideOnly(Side.CLIENT)
public final class NodePedestalRotatingRenderer extends BatchedNodeRenderer<TileEntityNodePedestal> {

    private static final float CENTER = 0.5F;
    private static final ResourceLocation BASE = model("node_pedestal/node_pedestal_base");
    private static final ResourceLocation BASE_EMISSIVE = model("node_pedestal/node_pedestal_base_emissive");
    private static final ResourceLocation CLOCKWISE_FRAME = model("node_pedestal/node_pedestal_frame_clockwise");
    private static final ResourceLocation COUNTER_CLOCKWISE_FRAME = model("node_pedestal/node_pedestal_frame_counter_clockwise");

    private static final float CLOCKWISE_PIVOT_X = 8.0F / 16.0F;
    private static final float CLOCKWISE_PIVOT_Y = 5.0F / 16.0F;
    private static final float CLOCKWISE_PIVOT_Z = 8.0F / 16.0F;

    private static final float COUNTER_CLOCKWISE_PIVOT_X = 8.0F / 16.0F;
    private static final float COUNTER_CLOCKWISE_PIVOT_Y = 5.0F / 16.0F;
    private static final float COUNTER_CLOCKWISE_PIVOT_Z = 8.0F / 16.0F;

    private static ResourceLocation model(String path) {
        return new ResourceLocation(CirculationFlowNetworks.MOD_ID, "block/" + path);
    }

    @Override
    protected boolean visible(TileEntityNodePedestal tile) {
        return tile.hasWorld() && CFNConfig.NODE.rendering.animatedSpecialModels;
    }

    @Override
    protected void drawParts(TileEntityNodePedestal te, float partialTicks, RotatingModelRenderHelper.RenderBatch batch) {
        long clientTicks = ClientAnimationTicker.ticks();
        batch.renderAroundAxis(BASE, 0.0F, CENTER, CENTER, CENTER, 0.0F, 1.0F, 0.0F, false, false);
        batch.renderAroundYAxisFullBright(BASE_EMISSIVE, 0.0F, CENTER, CENTER, CENTER);

        batch.offset(0.0F, NodeRotationAnimation.bobOffset(clientTicks, partialTicks), 0.0F);
        batch.renderAroundAxis(
            CLOCKWISE_FRAME,
            NodeRotationAnimation.pedestalClockwiseFrameAngle(clientTicks, partialTicks),
            CLOCKWISE_PIVOT_X,
            CLOCKWISE_PIVOT_Y,
            CLOCKWISE_PIVOT_Z,
            NodeRotationAnimation.tiltedAxisXForZRotation(-22.5F),
            NodeRotationAnimation.tiltedAxisY(),
            NodeRotationAnimation.tiltedAxisZ(),
            true,
            false
        );
        batch.renderAroundAxis(
            COUNTER_CLOCKWISE_FRAME,
            NodeRotationAnimation.pedestalCounterClockwiseFrameAngle(clientTicks, partialTicks),
            COUNTER_CLOCKWISE_PIVOT_X,
            COUNTER_CLOCKWISE_PIVOT_Y,
            COUNTER_CLOCKWISE_PIVOT_Z,
            NodeRotationAnimation.tiltedAxisXForZRotation(22.5F),
            NodeRotationAnimation.tiltedAxisY(),
            NodeRotationAnimation.tiltedAxisZ(),
            true,
            false
        );
        batch.offset(0, 0, 0);
    }
}
