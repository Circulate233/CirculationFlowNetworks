package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.container.ContainerCirculationShielder;
import com.circulation.circulation_networks.container.ContainerHub;
import com.circulation.circulation_networks.tiles.nodes.TileEntityHub;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.Container;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.relauncher.Side;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class PacketTasks {

    private PacketTasks() {}

    static void server(MessageContext context, Consumer<EntityPlayerMP> action) {
        if (context.side != Side.SERVER) return;
        NetHandlerPlayServer connection = context.getServerHandler();
        if (connection == null) return;
        EntityPlayerMP player = connection.player;
        if (player == null) return;
        enqueueServer(connection, player, action);
    }

    static <C extends Container> void serverWindow(MessageContext context, Class<C> type,
                                                     BiConsumer<EntityPlayerMP, C> action) {
        if (context.side != Side.SERVER) return;
        NetHandlerPlayServer connection = context.getServerHandler();
        if (connection == null) return;
        EntityPlayerMP player = connection.player;
        if (player == null) return;
        Container window = player.openContainer;
        if (!type.isInstance(window)) return;
        int windowId = window.windowId;
        enqueueServer(connection, player, current -> {
            if (current.openContainer == window && window.windowId == windowId) {
                action.accept(current, type.cast(window));
            }
        });
    }

    private static void enqueueServer(NetHandlerPlayServer connection, EntityPlayerMP player,
                                      Consumer<EntityPlayerMP> action) {
        MinecraftServer server = player.server;
        World world = player.world;
        if (server == null || CirculationFlowNetworks.server != server
            || CirculationFlowNetworks.isStopping() || !(world instanceof WorldServer)) return;
        server.addScheduledTask(() -> {
            if (CirculationFlowNetworks.server != server || CirculationFlowNetworks.isStopping() || !server.isServerRunning()
                || connection.player != player || player.connection != connection
                || !connection.getNetworkManager().isChannelOpen()
                || player.world != world || !player.isEntityAlive()
                || server.getPlayerList().getPlayerByUUID(player.getUniqueID()) != player) {
                return;
            }
            action.accept(player);
        });
    }

    static boolean isLoaded(World world, BlockPos pos) {
        return pos.getY() >= 0 && pos.getY() < world.getHeight() && world.isBlockLoaded(pos);
    }

    static boolean isNear(EntityPlayer player, BlockPos pos, double maxDistanceSquared) {
        return isLoaded(player.world, pos) && player.getDistanceSqToCenter(pos) <= maxDistanceSquared;
    }

    static boolean isCurrentTile(EntityPlayer player, TileEntity tile, double maxDistanceSquared) {
        return tile != null && !tile.isInvalid() && tile.getWorld() == player.world
            && isNear(player, tile.getPos(), maxDistanceSquared)
            && player.world.getTileEntity(tile.getPos()) == tile;
    }

    static boolean canUseHub(EntityPlayerMP player, ContainerHub container) {
        var hub = container.node;
        if (hub == null || !hub.isActive() || hub.getDimensionId() != player.dimension
            || hub.getWorld() != player.world || !container.canInteractWith(player)
            || !isLoaded(player.world, hub.getPos())) {
            return false;
        }
        return player.world.getTileEntity(hub.getPos()) instanceof TileEntityHub tile
            && !tile.isInvalid() && tile.getNode() == hub && API.getNodeAt(player.world, hub.getPos()) == hub;
    }

    static boolean canUseContainer(EntityPlayerMP player, Container window) {
        if (window instanceof ContainerHub hub) return canUseHub(player, hub);
        if (window instanceof ContainerCirculationShielder shielder) {
            return isCurrentTile(player, shielder.te, 64.0D) && window.canInteractWith(player);
        }
        return window.canInteractWith(player);
    }

    static void client(MessageContext context, Consumer<EntityPlayer> action) {
        if (context.side == Side.CLIENT) ClientPacketTasks.enqueue(context, action);
    }
}
