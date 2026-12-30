package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.container.ContainerHub;
import com.circulation.circulation_networks.network.hub.HubCapabilitys;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import java.util.function.BiConsumer;

final class HubChannelAction {

    private HubChannelAction() {}

    // The channel registry and pending routing changes belong to the server tick thread.
    static void schedule(MessageContext context, BiConsumer<EntityPlayerMP, IHubNode> action) {
        PacketTasks.serverWindow(context, ContainerHub.class, (player, container) -> {
            if (!PacketTasks.canUseHub(player, container)) return;
            IHubNode hub = container.node;
            if (hub.hasPluginCapability(HubCapabilitys.CHANNEL_CAPABILITY)) {
                action.accept(player, hub);
            }
        });
    }
}
