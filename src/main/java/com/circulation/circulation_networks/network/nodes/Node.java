package com.circulation.circulation_networks.network.nodes;

import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.api.node.NodeContext;
import com.circulation.circulation_networks.api.node.NodeType;
import com.circulation.circulation_networks.manager.MachineBindingIndex;
import com.circulation.circulation_networks.math.Vec3d;
import com.circulation.circulation_networks.math.Vec3i;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMap;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import it.unimi.dsi.fastutil.objects.ReferenceSets;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

//import net.minecraftforge.common.DimensionManager;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.NotNull;
import java.lang.ref.WeakReference;
import java.util.Objects;


public class Node implements INode {

    private static final int MAX_CUSTOM_NAME_LENGTH = 32;
    private final NodeType<?> nodeType;
    private final BlockPos pos;
    private final Vec3d vec3d;

    private final WeakReference<Level> world;
    private final boolean clientSide;

    private final int dimensionId;

    private final String dimensionKey;
    private final ReferenceSet<INode> neighbors = new ReferenceOpenHashSet<>();
    private final Reference2DoubleMap<INode> distanceMap = new Reference2DoubleOpenHashMap<>();
    private final double linkScope;
    private final double linkScopeSq;
    private final String visualId;
    @Nullable
    private String customName;
    private boolean active;
    private IGrid grid;

    public Node(CompoundTag nbt) {
        this(resolveNodeType(nbt), nbt);
    }

    public Node(NodeType<?> nodeType, CompoundTag nbt) {
        this.nodeType = nodeType;

        this.clientSide = false;
        this.dimensionKey = nbt.getString("dim");

        this.dimensionId = net.minecraft.resources.ResourceLocation.parse(dimensionKey).hashCode();

        this.world = new WeakReference<>(resolveWorld(dimensionKey));

        this.pos = BlockPos.of(nbt.getLong("pos"));
        this.vec3d = Vec3d.ofCenter(new Vec3i(pos.getX(), pos.getY(), pos.getZ()));
        this.linkScope = nbt.getDouble("linkScope");
        this.linkScopeSq = linkScope * linkScope;
        this.visualId = normalizeVisualId(nbt.contains("visualId") ? nbt.getString("visualId") : null);
        this.customName = normalizeCustomName(nbt.contains("customName") ? nbt.getString("customName") : null);
    }

    public Node(NodeType<?> nodeType, NodeContext context, double linkScope) {
        this.nodeType = nodeType;
        this.dimensionId = context.getWorld().dimension().location().hashCode();

        this.dimensionKey = context.getWorld().dimension().location().toString();
        this.world = new WeakReference<>(context.getWorld());
        this.clientSide = context.getWorld().isClientSide;
        this.pos = context.getPos();
        this.vec3d = Vec3d.ofCenter(new Vec3i(pos.getX(), pos.getY(), pos.getZ()));
        this.linkScope = linkScope;
        this.linkScopeSq = linkScope * linkScope;
        this.visualId = normalizeVisualId(context.getVisualId());
        this.customName = normalizeCustomName(context.getDefaultName());
    }

    private static Level resolveWorld(String dimensionKey) {
        var server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return null;
        return server.getLevel(
            net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.DIMENSION,
                net.minecraft.resources.ResourceLocation.parse(dimensionKey)
            )
        );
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

    private static NodeType<?> resolveNodeType(CompoundTag nbt) {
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
    public CompoundTag serialize() {
        var nbt = new CompoundTag();
        nbt.putString("type", nodeType.id());
        nbt.putLong("pos", pos.asLong());

        nbt.putString("dim", dimensionKey);

        var list = new ListTag();
        neighbors.forEach(neighbor -> list.add(LongTag.valueOf(neighbor.getPos().asLong())));
        nbt.put("neighbors", list);
        nbt.putDouble("linkScope", linkScope);
        if (!visualId.isEmpty()) {
            nbt.putString("visualId", visualId);
        }
        if (customName != null) {
            nbt.putString("customName", customName);
        }
        return nbt;
    }

    public @NotNull Level getWorld() {
        Level level = world.get();
        // The old level can remain reachable while the server already hosts a replacement.
        if (!clientSide) {
            var server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                level = level != null ? server.getLevel(level.dimension())
                    : resolveWorld(dimensionKey);
            }
        }
        if (level != null) {
            return level;
        }
        throw new IllegalStateException("Dimension " + dimensionKey + " is not loaded");
    }

    @Override
    public int getDimensionId() {
        return dimensionId;
    }

    @Override
    public @NotNull String getSerializedDimensionKey() {

        return dimensionKey;

    }

    @Override
    public ReferenceSet<INode> getNeighbors() {
        return ReferenceSets.unmodifiable(neighbors);
    }

    @Override
    public void addNeighbor(INode neighbor) {
        if (neighbor == null || !neighbor.isActive()) return;
        neighbors.add(neighbor);
        distanceMap.put(neighbor, distanceSq(neighbor));
    }

    @Override
    public void removeNeighbor(INode neighbor) {
        if (neighbor == null) return;
        neighbors.remove(neighbor);
        distanceMap.remove(neighbor);
    }

    @Override
    public void clearNeighbors() {
        neighbors.clear();
        distanceMap.clear();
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
        if (grid != null) {
            grid.markSnapshotDirty();
        }
    }

    @Override
    public double distanceSq(INode node) {
        if (distanceMap.containsKey(node)) {
            return distanceMap.get(node);
        }
        return this.distanceSq(node.getVec3d());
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
