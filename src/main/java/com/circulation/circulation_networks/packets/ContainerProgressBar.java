package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.container.CFNBaseContainer;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

public class ContainerProgressBar implements Packet<ContainerProgressBar> {
    private short id;
    private long value;

    public ContainerProgressBar() {

    }

    public ContainerProgressBar(short channel, long val) {
        this.id = channel;
        this.value = val;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.id = buf.readShort();
        this.value = buf.readLong();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeShort(this.id);
        buf.writeLong(this.value);
    }

    @Override
    public IMessage onMessage(ContainerProgressBar message, MessageContext ctx) {
        switch (ctx.side) {
            case SERVER -> PacketTasks.serverWindow(ctx, CFNBaseContainer.class, (player, container) -> {
                if (PacketTasks.canUseContainer(player, container)) container.init();
            });
            case CLIENT -> PacketTasks.client(ctx, player -> {
                if (player.openContainer instanceof CFNBaseContainer container) {
                    container.updateFullProgressBar(message.id, message.value);
                }
            });
        }
        return null;
    }
}
