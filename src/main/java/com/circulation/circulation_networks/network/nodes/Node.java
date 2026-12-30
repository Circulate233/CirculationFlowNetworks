package com.circulation.circulation_networks.network.nodes;

import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.api.node.NodeContext;
import com.circulation.circulation_networks.api.node.NodeType;
import com.circulation.circulation_networks.manager.MachineBindingIndex;
import com.circulation.circulation_networks.manager.NetworkManager;
import com.circulation.circulation_networks.manager.PocketNodeManager;
import com.circulation.circulation_networks.math.Vec3d;
import com.circulation.circulation_networks.math.Vec3i;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMap;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import it.unimi.dsi.fastutil.objects.ReferenceSets;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagLong;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraftforge.common.DimensionManager;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.NotNull;
import java.lang.ref.WeakReference;
import java.util.Objects;

public class Node implements INode {

    private static final int MAX_CUSTOM_NAME_LENGTH = 32;
    private final NodeType<?> nodeType;
    private final BlockPos pos;
    private final Vec3d vec3d;

    private final WeakReference<World> world;
    private final boolean clientSide;

    private final int dimensionId;

    // One identity index owns both adjacency and the distance captured when a link was formed.
    private final Reference2DoubleMap<INode> distances = new Reference2DoubleOpenHashMap<>(4);
    private final ReferenceSet<INode> neighbors = ReferenceSets.unmodifiable(distances.keySet());
    private final double linkScope;
    private final double linkScopeSq;
    private final String visualId;
    @Nullable
    private String customName;
    private boolean active;
    private IGrid grid;

    public Node(NBTTagCompound nbt) {
        this(resolveNodeType(nbt), nbt);
    }

    public Node(NodeType<?> nodeType, NBTTagCompound nbt) {
        this.nodeType = nodeType;

        this.dimensionId = nbt.getInteger("dim");
        // Saved server topology may be restored before Forge loads this dimension.
        this.world = new WeakReference<>(null);
        this.clientSide = false;

        this.pos = BlockPos.fromLong(nbt.getLong("pos"));
        this.vec3d = Vec3d.ofCenter(new Vec3i(pos.getX(), pos.getY(), pos.getZ()));
        this.linkScope = nbt.getDouble("linkScope");
        this.linkScopeSq = linkScope * linkScope;
        this.visualId = normalizeVisualId(nbt.hasKey("visualId") ? nbt.getString("visualId") : null);
        this.customName = normalizeCustomName(nbt.hasKey("customName") ? nbt.getString("customName") : null);
    }

    public Node(NodeType<?> nodeType, NodeContext context, double linkScope) {
        this.nodeType = nodeType;
        this.dimensionId = (context.getWorld().provider.getDimension());

        //this.dimensionKey = context.getWorld().dimension().location().toString();
        this.world = new WeakReference<>(context.getWorld());
        this.clientSide = context.getWorld().isRemote;
        this.pos = context.getPos();
        this.vec3d = Vec3d.ofCenter(new Vec3i(pos.getX(), pos.getY(), pos.getZ()));
        this.linkScope = linkScope;
        this.linkScopeSq = linkScope * linkScope;
        this.visualId = normalizeVisualId(context.getVisualId());
        this.customName = normalizeCustomName(context.getDefaultName());
    }

    @Nullable
    private static String normalizeCustomName(@Nullable String customName) {
        if (customName == null) {
            return null;
        }

        String trimmedName = customName.trim();
        if (trimmedName.length() > MAX_CUSTOM_NAME_LENGTH) {
            trimmedName = trimmedName.substring(0, MAX_CUSTOM_NAME_LENGTH);
        }
        return trimmedName.isEmpty() ? null : trimmedName;
    }

    @NotNull
    private static String normalizeVisualId(@Nullable String visualId) {
        if (visualId == null) {
            return "";
        }
        String trimmedId = visualId.trim();
        return trimmedId.isEmpty() ? "" : trimmedId;
    }

    private static NodeType<?> resolveNodeType(NBTTagCompound nbt) {
        NodeType<?> resolved = com.circulation.circulation_networks.registry.NodeTypes.getById(nbt.getString("type"));
        return resolved != null ? resolved : com.circulation.circulation_networks.registry.NodeTypes.RELAY_NODE;
    }

    public @NotNull BlockPos getPos() {
        return pos;
    }

    public @NotNull Vec3d getVec3d() {
        return vec3d;
    }

    @Override
    public @NotNull NodeType<?> getNodeType() {
        return nodeType;
    }

    @Override
    public @NotNull String getVisualId() {
        return visualId;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        if (this.active == active) {
            return;
        }
        boolean oldActive = this.active;
        IGrid oldGrid = grid;
        if (!clientSide) {
            MachineBindingIndex.INSTANCE.onNodeActiveChanged(this, oldActive, active, oldGrid);
        }
        this.active = active;
        if (!active) {
            setGrid(null);
            clearNeighbors();
        }
    }

    @Override
    public NBTTagCompound serialize() {
        var nbt = new NBTTagCompound();
        nbt.setString("type", nodeType.id());
        nbt.setLong("pos", pos.toLong());

        nbt.setInteger("dim", dimensionId);

        var list = new NBTTagList();
        neighbors.forEach(neighbor -> list.appendTag(new NBTTagLong(neighbor.getPos().toLong())));
        nbt.setTag("neighbors", list);
        nbt.setDouble("linkScope", linkScope);
        if (!visualId.isEmpty()) {
            nbt.setString("visualId", visualId);
        }
        if (customName != null) {
            nbt.setString("customName", customName);
        }
        return nbt;
    }

    public @NotNull World getWorld() {
        // A server world can be replaced while a weak reference to the old one is still live.
        World resolvedWorld = clientSide ? world.get() : DimensionManager.getWorld(dimensionId);
        if (resolvedWorld == null && !clientSide && !NetworkManager.isServerAvailable()) {
            resolvedWorld = world.get();
        }
        if (resolvedWorld != null) {
            return resolvedWorld;
        }
        throw new IllegalStateException("Dimension " + dimensionId + " is not loaded");
    }

    @Override
    public int getDimensionId() {
        return dimensionId;
    }

    @Override
    public @NotNull String getSerializedDimensionKey() {

        return Integer.toString(dimensionId);

    }

    @Override
    public ReferenceSet<INode> getNeighbors() {
        return neighbors;
    }

    @Override
    public void addNeighbor(INode neighbor) {
        if (neighbor == null || !neighbor.isActive()) return;
        distances.put(neighbor, distanceSq(neighbor));
    }

    @Override
    public void removeNeighbor(INode neighbor) {
        if (neighbor == null) return;
        distances.removeDouble(neighbor);
    }

    @Override
    public void clearNeighbors() {
        distances.clear();
    }

    @Override
    public IGrid getGrid() {
        return grid;
    }

    @Override
    public void setGrid(IGrid grid) {
        IGrid oldGrid = this.grid;
        if (oldGrid == grid) {
            return;
        }
        if (!clientSide) {
            MachineBindingIndex.INSTANCE.onNodeGridChanged(this, oldGrid, grid);
        }
        this.grid = grid;
    }

    @Override
    public @Nullable String getCustomName() {
        return customName;
    }

    @Override
    public void setCustomName(@Nullable String customName) {
        String normalizedName = normalizeCustomName(customName);
        if (Objects.equals(this.customName, normalizedName)) {
            return;
        }
        this.customName = normalizedName;
        markNodeDataDirty();
    }

    /** A displayed change may occur after an older copy of this grid has already been queued. */
    protected final void markNodeDataDirty() {
        if (grid == null) return;
        grid.markSnapshotDirty();
        if (clientSide || !active) return;
        if (PocketNodeManager.INSTANCE.isActivePocketNode(dimensionId, pos, nodeType)) {
            PocketNodeManager.INSTANCE.markDirty();
        } else {
            NetworkManager.INSTANCE.markGridDirty(grid);
        }
    }

    @Override
    public double distanceSq(INode node) {
        if (distances.containsKey(node)) return distances.getDouble(node);
        return distanceSq(node.getVec3d());
    }

    @Override
    public double getLinkScope() {
        return linkScope;
    }

    @Override
    public double getLinkScopeSq() {
        return linkScopeSq;
    }

    @Override
    public double distanceSq(BlockPos node) {
        return this.vec3d.squareDistanceTo(node.getX() + 0.5d, node.getY() + 0.5d, node.getZ() + 0.5d);
    }

    @Override
    public double distanceSq(Vec3d pos) {
        return this.vec3d.squareDistanceTo(pos);
    }

    @Override
    public final LinkType linkScopeCheck(INode node) {
        boolean canConnectAtoB = this.canLinkTo(node);
        boolean canConnectBtoA = node.canLinkTo(this);

        if (canConnectAtoB && canConnectBtoA) {
            return LinkType.DOUBLY;
        } else if (canConnectAtoB) {
            return LinkType.A_TO_B;
        } else if (canConnectBtoA) {
            return LinkType.B_TO_A;
        }
        return LinkType.DISCONNECT;
    }
}
