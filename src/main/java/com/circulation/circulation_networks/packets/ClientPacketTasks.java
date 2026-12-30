package com.circulation.circulation_networks.packets;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import java.util.function.Consumer;

final class ClientPacketTasks {

    private ClientPacketTasks() {}

    static void enqueue(MessageContext context, Consumer<EntityPlayer> action) {
        var connection = context.getClientHandler();
        if (connection == null) return;
        Minecraft minecraft = Minecraft.getMinecraft();
        minecraft.addScheduledTask(() -> {
            // Vanilla join, respawn, and open-window handlers share this queue. Resolve the
            // world and window here so packets immediately following those messages still apply.
            EntityPlayer player = minecraft.player;
            if (minecraft.getConnection() != connection || !connection.getNetworkManager().isChannelOpen()
                || player == null || minecraft.world == null || player.world != minecraft.world) {
                return;
            }
            action.accept(player);
        });
    }
}
