package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.manager.HubChannelManager;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import org.jetbrains.annotations.Nullable;

public final class DeleteHubChannel implements Packet<DeleteHubChannel> {

    @Override
    public void fromBytes(ByteBuf buf) {
    }

    @Override
    public void toBytes(ByteBuf buf) {
    }

    @Override
    public @Nullable IMessage onMessage(DeleteHubChannel message, MessageContext ctx) {
        HubChannelAction.schedule(ctx, (player, hub) -> {
            HubChannelManager.INSTANCE.deleteChannel(
                hub,
                player.getUniqueID(),
                HubChannelManager.hasChannelManagementOverride(player)
            );
        });
        return null;
    }
}
