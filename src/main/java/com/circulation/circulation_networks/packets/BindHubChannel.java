package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.manager.HubChannelManager;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

public final class BindHubChannel implements Packet<BindHubChannel> {

    private long mostSigBits;
    private long leastSigBits;

    public BindHubChannel() {
    }

    public BindHubChannel(UUID channelId) {
        this.mostSigBits = channelId.getMostSignificantBits();
        this.leastSigBits = channelId.getLeastSignificantBits();
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        mostSigBits = buf.readLong();
        leastSigBits = buf.readLong();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeLong(mostSigBits);
        buf.writeLong(leastSigBits);
    }

    @Override
    public @Nullable IMessage onMessage(BindHubChannel message, MessageContext ctx) {
        HubChannelAction.schedule(ctx, (player, hub) -> {
            HubChannelManager.INSTANCE.bindHubToChannel(
                hub,
                player.getUniqueID(),
                new UUID(message.mostSigBits, message.leastSigBits),
                HubChannelManager.hasChannelManagementOverride(player)
            );
        });
        return null;
    }
}
