package com.circulation.circulation_networks.tiles.nodes;

import com.circulation.circulation_networks.client.render.RotatingModelRenderHelper;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import com.circulation.circulation_networks.api.node.NodeType;
import com.circulation.circulation_networks.network.nodes.ChargingNode;
import com.circulation.circulation_networks.registry.NodeTypes;
import org.jetbrains.annotations.NotNull;

public final class TileEntityChargingNode extends BaseNodeTileEntity<ChargingNode> {

    @SideOnly(Side.CLIENT)
    @Override
    public boolean hasFastRenderer() {
        return RotatingModelRenderHelper.supportsFastBatch();
    }

    @Override
    public @NotNull NodeType<? extends ChargingNode> getNodeType() {
        return NodeTypes.CHARGING_NODE;
    }
}
