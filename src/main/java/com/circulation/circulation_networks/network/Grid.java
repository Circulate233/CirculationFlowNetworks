package com.circulation.circulation_networks.network;

import com.circulation.circulation_networks.api.IInteraction;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.manager.EnergyMachineManager;
import com.circulation.circulation_networks.manager.GridParticipantIndex;
import com.circulation.circulation_networks.manager.PocketNodeManager;
import com.circulation.circulation_networks.registry.NodeTypes;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMaps;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLong;

import net.minecraftforge.common.util.Constants;

import org.jetbrains.annotations.Nullable;
import java.util.UUID;

public final class Grid implements IGrid {

    private final UUID id;
    private final ReferenceSet<INode> nodes = new ReferenceOpenHashSet<>();
    private final transient EnergyMachineManager.Interaction interaction = new EnergyMachineManager.Interaction();
    private final transient GridParticipantIndex participantIndex = new GridParticipantIndex(this);
    private long snapshotVersion = 1L;
    @Nullable
    private IHubNode hubNode;

    public Grid(UUID id) {
        this.id = id;
    }

    public static Grid deserialize(NBTTagCompound nbt) {
        return deserialize(nbt, Long2ReferenceMaps.emptyMap());
    }

    /** Validate the whole file before a node can publish a binding or a channel membership. */
    public static Grid deserialize(NBTTagCompound nbt, Long2ReferenceMap<INode> occupied) {
        Grid grid = new Grid(nbt.getUniqueId("id"));
        int dimension = nbt.getInteger("dim");
        NBTTagList list = nbt.getTagList("nodes", Constants.NBT.TAG_COMPOUND);
        Long2ReferenceOpenHashMap<INode> positions = new Long2ReferenceOpenHashMap<>(list.tagCount());
        for (int i = 0; i < list.tagCount(); ++i) {
            NBTTagCompound data = list.getCompoundTagAt(i);
            long pos = data.getLong("pos");
            if (!data.hasKey("pos", Constants.NBT.TAG_LONG) || positions.containsKey(pos) || occupied.containsKey(pos)) {
                throw new IllegalArgumentException("Missing or conflicting node position at index " + i);
            }
            INode node = NodeTypes.deserialize(data);
            if (node == null || node.getDimensionId() != dimension || node.getPos().toLong() != pos) {
                throw new IllegalArgumentException("Unknown or inconsistent node at index " + i + " (" + data.getString("type") + ")");
            }
            if (node instanceof IHubNode hub) {
                if (grid.hubNode != null) throw new IllegalArgumentException("More than one hub in a grid");
                grid.setHubNode(hub);
            }
            positions.put(pos, node);
            grid.nodes.add(node);
        }
        try {
            // Keep the original activation order. Links depend on both endpoints being active.
            for (int i = 0; i < list.tagCount(); ++i) {
                INode node = positions.get(list.getCompoundTagAt(i).getLong("pos"));
                node.setGrid(grid);
                node.setActive(true);
            }
            for (int i = 0; i < list.tagCount(); ++i) {
                NBTTagCompound data = list.getCompoundTagAt(i);
                INode node = positions.get(data.getLong("pos"));
                for (var entry : data.getTagList("neighbors", Constants.NBT.TAG_LONG)) {
                    INode neighbor = positions.get(((NBTTagLong) entry).getLong());
                    if (neighbor != null) node.addNeighbor(neighbor);
                }
            }
        } catch (RuntimeException | Error failure) {
            for (INode node : grid.nodes) {
                if (node.getGrid() != grid) continue;
                try {
                    node.setActive(false);
                    node.setGrid(null);
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
        return grid;
    }

    private static boolean shouldSerializeNode(INode node) {
        return node != null
            && !PocketNodeManager.INSTANCE.isActivePocketNode(node.getDimensionId(), node.getPos(), node.getNodeType());
    }

    public UUID getId() {
        return id;
    }

    public ReferenceSet<INode> getNodes() {
        return nodes;
    }

    @Nullable
    public IHubNode getHubNode() {
        return hubNode;
    }

    public void setHubNode(@Nullable IHubNode hubNode) {
        this.hubNode = hubNode;
        markSnapshotDirty();
    }

    @Override
    public long getSnapshotVersion() {
        return snapshotVersion;
    }

    @Override
    public void markSnapshotDirty() {
        snapshotVersion++;
    }

    @Override
    public EnergyMachineManager.Interaction getInteraction() {
        return interaction;
    }

    @Override
    public Long2ObjectMap<IInteraction> getMachineInteractions() {
        return participantIndex.machineInteractions();
    }

    public GridParticipantIndex getParticipantIndex() {
        return participantIndex;
    }

    @Override
    public NBTTagCompound serialize() {
        var nbt = new NBTTagCompound();
        var list = new NBTTagList();
        nbt.setUniqueId("id", id);
        if (!nodes.isEmpty()) {
            for (var node : nodes) {
                nbt.setInteger("dim", (node.getDimensionId()));
                break;
            }
            for (var node : nodes) {
                if (shouldSerializeNode(node)) {
                    list.appendTag(node.serialize());
                }
            }
        }
        nbt.setTag("nodes", list);
        return nbt;
    }

    @Override
    public boolean equals(Object obj) {
        if (obj == null) {
            return false;
        }
        if (getClass() != obj.getClass()) {
            return false;
        }
        final Grid other = (Grid) obj;
        return this.id.equals(other.id);
    }
}
