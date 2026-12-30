package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.manager.HubChannelManager;

import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.container.ContainerHub;
import com.circulation.circulation_networks.manager.NetworkManager;
import com.circulation.circulation_networks.manager.PocketNodeManager;
import com.circulation.circulation_networks.network.nodes.Node;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public final class UpdateNodeCustomName implements Packet<UpdateNodeCustomName> {

    private long posLong;
    private String customName;

    public UpdateNodeCustomName() {
    }

    public UpdateNodeCustomName(BlockPos pos, String customName) {
        this.posLong = pos.toLong();
        this.customName = customName == null ? "" : customName;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        posLong = buf.readLong();
        customName = ByteBufUtils.readUTF8String(buf);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeLong(posLong);
        ByteBufUtils.writeUTF8String(buf, customName == null ? "" : customName);
    }

    @Override
    public @Nullable IMessage onMessage(UpdateNodeCustomName message, MessageContext ctx) {
        PacketTasks.serverWindow(ctx, ContainerHub.class, (player, containerHub) -> {
            if (!PacketTasks.canUseHub(player, containerHub)) return;
            IHubNode hubNode = containerHub.node;
            if (hubNode.getGrid() == null || !hubNode.canEditPermissions(player.getUniqueID())
                && !HubChannelManager.hasChannelManagementOverride(player)) {
                return;
            }

            BlockPos pos = BlockPos.fromLong(message.posLong);
            // Grid membership authorizes renaming the listed nodes, including unloaded nodes.
            INode node = API.getNodeAt(player.world, pos);
            if (node == null || node.getGrid() == null || node.getDimensionId() != player.dimension
                || !Objects.equals(node.getGrid().getId(), hubNode.getGrid().getId())) {
                return;
            }

            node.setCustomName(message.customName);
            if (!(node instanceof Node)) {
                if (PocketNodeManager.INSTANCE.isActivePocketNode(player.world, pos, node.getNodeType())) {
                    PocketNodeManager.INSTANCE.markDirty();
                } else {
                    NetworkManager.INSTANCE.markGridDirty(node.getGrid());
                }
            }
        });
        return null;
    }
}
