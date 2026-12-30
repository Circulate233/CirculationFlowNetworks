package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.IMachineNodeBlockEntity;
import com.circulation.circulation_networks.api.node.IEnergySupplyNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.handlers.NodeNetworkRenderingHandler;
import com.circulation.circulation_networks.manager.EnergyMachineManager;
import com.circulation.circulation_networks.manager.NetworkManager;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.Object2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Object2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

public final class NodeNetworkRendering implements Packet<NodeNetworkRendering> {

    public static final int SET = 0;
    public static final int NODE_ADD = 1;
    public static final int NODE_REMOVE = 2;
    public static final int MACHINE_ADD = 3;
    public static final int MACHINE_REMOVE = 4;

    private static final Object2ReferenceMap<IGrid, ReferenceOpenHashSet<EntityPlayerMP>> gridPlayers = new Object2ReferenceOpenHashMap<>();
    private static final Reference2ReferenceMap<EntityPlayerMP, IGrid> playerGrid = new Reference2ReferenceOpenHashMap<>();
    private int mode;
    private long[] nodeLinks;
    private long[] removedMachineLinks;
    private long[] machineLinks;

    public NodeNetworkRendering() {
    }

    /** Capture live links on the server. Encoding never touches a world, tile, grid or manager. */
    public NodeNetworkRendering(EntityPlayer player, IGrid grid) {
        mode = SET;
        int dimension = player.dimension;
        LongArrayList nodes = new LongArrayList();
        LongArrayList machines = new LongArrayList();
        ReferenceOpenHashSet<INode> visited = new ReferenceOpenHashSet<>();
        for (INode node : grid.getNodes()) {
            long position = node.getPos().toLong();
            if (dimension == node.getDimensionId()) {
                for (INode neighbor : node.getNeighbors()) {
                    // A reverse edge suppresses a duplicate only if that edge was actually sent.
                    if (visited.contains(neighbor) && neighbor.getNeighbors().contains(node)) continue;
                    add(nodes, position, neighbor.getPos().toLong());
                }
                visited.add(node);
            }
            if (node instanceof IEnergySupplyNode supply && node.getGrid() == grid) {
                for (CFNBlockEntityEx machine : EnergyMachineManager.INSTANCE.getMachinesSuppliedBy(supply)) {
                    if (!(machine instanceof IMachineNodeBlockEntity) && dimension == machine.cfn_getDimensionId()) {
                        add(machines, machine.cfn_getBlockPos().toLong(), position);
                    }
                }
            }
        }
        nodeLinks = nodes.toLongArray();
        machineLinks = machines.toLongArray();
    }

    public NodeNetworkRendering(EntityPlayer player, INode node, int mode) {
        this.mode = mode;
        ReferenceSet<INode> relevant = new ReferenceOpenHashSet<>(node.getNeighbors());
        for (INode other : NetworkManager.INSTANCE.getNodesCoveringPosition(node.getWorld(), node.getPos())) {
            if (node.linkScopeCheck(other) != INode.LinkType.DISCONNECT) relevant.add(other);
        }
        long position = node.getPos().toLong();
        LongArrayList links = new LongArrayList(relevant.size() * 2);
        for (INode other : relevant) add(links, other.getPos().toLong(), position);
        nodeLinks = links.toLongArray();
        if (mode == NODE_REMOVE) {
            links.clear();
            if (node instanceof IEnergySupplyNode supply) {
                for (CFNBlockEntityEx machine : EnergyMachineManager.INSTANCE.getMachinesSuppliedBy(supply)) {
                    add(links, machine.cfn_getBlockPos().toLong(), position);
                }
            }
            removedMachineLinks = links.toLongArray();
        }
    }

    public NodeNetworkRendering(EntityPlayer player, CFNBlockEntityEx te, INode node, int mode) {
        this.mode = mode;
        machineLinks = player.dimension == te.cfn_getDimensionId()
            ? new long[]{te.cfn_getBlockPos().toLong(), node.getPos().toLong()} : new long[0];
    }

    private static void add(LongArrayList pairs, long first, long second) {
        pairs.add(first);
        pairs.add(second);
    }

    public static void addPlayer(IGrid grid, EntityPlayerMP player) {
        removePlayer(player);
        gridPlayers.computeIfAbsent(grid, k -> new ReferenceOpenHashSet<>()).add(player);
        playerGrid.put(player, grid);
    }

    public static void removePlayer(EntityPlayerMP player) {
        var g = playerGrid.remove(player);
        if (g != null) {
            var s = gridPlayers.get(g);
            if (s == null) return;
            s.remove(player);
            if (s.isEmpty()) {
                gridPlayers.remove(g);
            }
        }
    }

    public static void clearPlayers() {
        gridPlayers.clear();
        playerGrid.clear();
    }

    public static ReferenceSet<EntityPlayerMP> getPlayers(IGrid grid) {
        return gridPlayers.get(grid);
    }

    private static void writeLinks(ByteBuf buf, long[] pairs) {
        buf.writeInt(pairs.length / 2);
        for (long position : pairs) buf.writeLong(position);
    }

    private static long[] readLongPairs(ByteBuf buf) {
        int count = PacketPayloads.readCount(buf, Long.BYTES * 2, "network links");
        long[] data = new long[count * 2];
        for (int i = 0; i < count * 2; i++) {
            data[i] = buf.readLong();
        }
        return data;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        mode = buf.readByte();
        nodeLinks = removedMachineLinks = machineLinks = null;
        if (mode < SET || mode > MACHINE_REMOVE) throw new IllegalArgumentException("Invalid link mode");

        if (mode == SET || mode == NODE_ADD || mode == NODE_REMOVE) {
            nodeLinks = readLongPairs(buf);
        }
        if (mode == NODE_REMOVE) {
            removedMachineLinks = readLongPairs(buf);
        }
        if (mode == SET || mode == MACHINE_ADD || mode == MACHINE_REMOVE) {
            machineLinks = readLongPairs(buf);
        }
    }

    @Override
    public IMessage onMessage(NodeNetworkRendering message, MessageContext ctx) {
        PacketTasks.client(ctx, player -> Client.apply(message));
        return null;
    }

    private static final class Client {
        static void apply(NodeNetworkRendering message) {
            var handler = NodeNetworkRenderingHandler.INSTANCE;

            if (message.mode == SET) {
                handler.clearLinks();
            }

            if (message.nodeLinks != null) {
                boolean remove = message.mode == NODE_REMOVE;
                for (int i = 0; i < message.nodeLinks.length; i += 2) {
                    if (remove) {
                        handler.removeNodeLink(message.nodeLinks[i], message.nodeLinks[i + 1]);
                    } else {
                        handler.addNodeLink(message.nodeLinks[i], message.nodeLinks[i + 1]);
                    }
                }
            }

            if (message.removedMachineLinks != null) {
                for (int i = 0; i < message.removedMachineLinks.length; i += 2) {
                    handler.removeMachineLink(message.removedMachineLinks[i], message.removedMachineLinks[i + 1]);
                }
            }

            if (message.machineLinks != null) {
                boolean remove = message.mode == MACHINE_REMOVE;
                for (int i = 0; i < message.machineLinks.length; i += 2) {
                    if (remove) {
                        handler.removeMachineLink(message.machineLinks[i], message.machineLinks[i + 1]);
                    } else {
                        handler.addMachineLink(message.machineLinks[i], message.machineLinks[i + 1]);
                    }
                }
            }
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeByte(mode);
        if (nodeLinks != null) writeLinks(buf, nodeLinks);
        if (removedMachineLinks != null) writeLinks(buf, removedMachineLinks);
        if (machineLinks != null) writeLinks(buf, machineLinks);
    }
}
