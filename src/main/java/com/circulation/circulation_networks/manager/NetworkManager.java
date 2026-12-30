package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.network.nodes.LongDistanceRelayNode;
import com.circulation.circulation_networks.handlers.LongDistanceRelayInteraction;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.INodeBlockEntity;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.items.HubChannelPluginData;
import com.circulation.circulation_networks.api.node.IMachineNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.events.BlockEntityLifeCycleEvent;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;
import com.circulation.circulation_networks.utils.NodeEventHooks;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.UUID;
import java.nio.file.Path;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMaps;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayFIFOQueue;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import it.unimi.dsi.fastutil.objects.ReferenceSets;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import com.circulation.circulation_networks.packets.NodeNetworkRendering;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraftforge.common.util.Constants;
import net.minecraftforge.common.DimensionManager;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collection;
import java.util.List;

@SuppressWarnings("unused")
public final class NetworkManager {

    public static final NetworkManager INSTANCE = new NetworkManager();
    private static File saveFile;
    private final ReferenceSet<INode> activeNodes = new ReferenceOpenHashSet<>();
    private final Object2ObjectMap<UUID, IGrid> grids = new Object2ObjectOpenHashMap<>();
    private final Int2ObjectMap<Long2ReferenceMap<INode>> posNodes = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectMap<Long2ObjectMap<ReferenceSet<INode>>> scopeNode = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectMap<Object2ObjectMap<INode, LongSet>> nodeScope = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectMap<Long2ObjectMap<ReferenceSet<INode>>> nodeLocation = new Int2ObjectOpenHashMap<>();
    private final NodeValidationTracker validationTracker = new NodeValidationTracker();
    private final Reference2LongOpenHashMap<IGrid> dirtyGrids = new Reference2LongOpenHashMap<>();
    private boolean init;
    private final ObjectArrayFIFOQueue<Runnable> deferredMutations = new ObjectArrayFIFOQueue<>();
    private int callbackDepth;
    private boolean draining;

    public boolean deferringMutations() {
        return callbackDepth > 0;
    }

    public void deferMutation(Runnable mutation) {
        if (!deferringMutations()) throw new IllegalStateException("No active topology traversal");
        deferredMutations.enqueue(mutation);
    }

    void beginCallbacks() {
        ++callbackDepth;
    }

    void endCallbacks() {
        if (callbackDepth == 0) throw new IllegalStateException("Unbalanced topology traversal");
        if (--callbackDepth != 0 || draining || deferredMutations.isEmpty()) return;
        draining = true;
        try {
            while (!deferredMutations.isEmpty()) {
                try {
                    deferredMutations.dequeue().run();
                } catch (RuntimeException failure) {
                    CirculationFlowNetworks.LOGGER.error("Deferred topology change failed", failure);
                }
            }
        } finally {
            draining = false;
        }
    }

    {
        posNodes.defaultReturnValue(Long2ReferenceMaps.emptyMap());
        scopeNode.defaultReturnValue(Long2ObjectMaps.emptyMap());
        nodeScope.defaultReturnValue(Object2ObjectMaps.emptyMap());
        nodeLocation.defaultReturnValue(Long2ObjectMaps.emptyMap());
    }

    public static File getSaveFile() {
        if (saveFile == null) {
            var path = getGridSavePath();
            tryCreateDirectories(path);
            saveFile = path.toFile();
            DatFileStore.recoverMissing(saveFile);
        }
        return saveFile;
    }

    public static boolean isServerAvailable() {

        return CirculationFlowNetworks.server != null;

    }

    private static Path getGridSavePath() {

        return DimensionManager.getWorld(0)
                               .getSaveHandler()
                               .getWorldDirectory()
                               .toPath()
                               .resolve("circulation_grids");

    }

    static void tryCreateDirectories(Path path) {
        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            CirculationFlowNetworks.LOGGER.warn("Failed to create grid save directory at {}", path, e);
        }
    }

    public ReferenceSet<INode> getActiveNodes() {
        return activeNodes;
    }

    public boolean isInit() {
        return init;
    }

    private void registerNodeIndices(int dimId, INode node) {
        BlockPos pos = node.getPos();

        long posLong = pos.toLong();

        long ownChunkCoord = ChunkCoordUtils.mergeChunkCoords(pos);
        var locMap = nodeLocation.get(dimId);
        if (locMap == nodeLocation.defaultReturnValue()) {
            locMap = new Long2ObjectOpenHashMap<>();
            locMap.defaultReturnValue(ReferenceSets.emptySet());
            nodeLocation.put(dimId, locMap);
        }
        var locSet = locMap.get(ownChunkCoord);
        if (locSet == locMap.defaultReturnValue()) {
            locMap.put(ownChunkCoord, locSet = new ReferenceOpenHashSet<>());
        }
        locSet.add(node);

        int range = (int) node.getLinkScope();
        int minChunkX = (pos.getX() - range) >> 4, maxChunkX = (pos.getX() + range) >> 4;
        int minChunkZ = (pos.getZ() - range) >> 4, maxChunkZ = (pos.getZ() + range) >> 4;
        LongSet chunksCovered = new LongOpenHashSet();

        var scopeMap = scopeNode.get(dimId);
        if (scopeMap == scopeNode.defaultReturnValue()) {
            scopeMap = new Long2ObjectOpenHashMap<>();
            scopeMap.defaultReturnValue(ReferenceSets.emptySet());
            scopeNode.put(dimId, scopeMap);
        }
        for (int cx = minChunkX; cx <= maxChunkX; ++cx) {
            for (int cz = minChunkZ; cz <= maxChunkZ; ++cz) {
                long chunkCoord = ChunkCoordUtils.mergeChunkCoords(cx, cz);
                chunksCovered.add(chunkCoord);
                var sSet = scopeMap.get(chunkCoord);
                if (sSet == scopeMap.defaultReturnValue()) {
                    scopeMap.put(chunkCoord, sSet = new ReferenceOpenHashSet<>());
                }
                sSet.add(node);
            }
        }
        var nodeScopeMap = nodeScope.get(dimId);
        if (nodeScopeMap == nodeScope.defaultReturnValue()) {
            nodeScopeMap = new Object2ObjectOpenHashMap<>();
            nodeScope.put(dimId, nodeScopeMap);
        }
        nodeScopeMap.put(node, LongSets.unmodifiable(chunksCovered));

        var pMap = posNodes.get(dimId);
        if (pMap == posNodes.defaultReturnValue()) {
            posNodes.put(dimId, pMap = new Long2ReferenceOpenHashMap<>());
        }
        INode indexedNode = pMap.get(posLong);
        if (indexedNode != null && indexedNode != node) {
            throw new IllegalStateException("Node position already indexed at dim=" + dimId + " pos=" + pos);
        }
        pMap.put(posLong, node);
    }

    private void unregisterNodeIndices(int dimId, INode node) {
        var pMap = posNodes.get(dimId);

        long posLong = node.getPos().toLong();
        if (pMap != posNodes.defaultReturnValue() && pMap.get(posLong) == node) {
            pMap.remove(posLong);
        }

        long ownChunkCoord = ChunkCoordUtils.mergeChunkCoords(node.getPos());
        var locMap = nodeLocation.get(dimId);
        if (locMap != nodeLocation.defaultReturnValue()) {
            var locSet = locMap.get(ownChunkCoord);
            if (locSet != locMap.defaultReturnValue()) {
                locSet.remove(node);
                if (locSet.isEmpty()) {
                    locMap.remove(ownChunkCoord);
                }
            }
        }

        var sm = scopeNode.get(dimId);
        var nodeScopeMap = nodeScope.get(dimId);
        LongSet coveredChunks = nodeScopeMap == nodeScope.defaultReturnValue() ? null : nodeScopeMap.remove(node);
        if (coveredChunks != null && sm != scopeNode.defaultReturnValue()) {
            for (long chunk : coveredChunks) {
                var set = sm.get(chunk);
                if (set == sm.defaultReturnValue()) continue;
                if (set.size() == 1) sm.remove(chunk);
                else set.remove(node);
            }
        }
    }

    public @Nullable INode getNodeFromPos(World world, BlockPos pos) {
        return posNodes.get((world.provider.getDimension())).get(pos.toLong());
    }

    public void onBlockEntityValidate(BlockEntityLifeCycleEvent.Validate event) {
        if (event.getWorld().isRemote) return;
        var blockEntity = event.getBlockEntity();
        if (blockEntity instanceof INodeBlockEntity<?> nbe) {
            int dimId = (event.getWorld().provider.getDimension());
            if (!init) {
                validationTracker.markEarly(dimId, event.getPos());
                return;
            }
            INode current = getNodeFromPos(event.getWorld(), event.getPos());
            INode actual = nbe.getNode();
            if (actual == null) {
                return;
            }
            if (current != null && current != actual) {
                removeNode(dimId, event.getPos());
            }
            addNode(actual, blockEntity);
            validationTracker.removeIfRegistered(dimId, event.getPos(), posNodes.get(dimId), actual);
        }
    }

    public Collection<IGrid> getAllGrids() {
        return grids.values();
    }

    public void onBlockEntityInvalidate(BlockEntityLifeCycleEvent.Invalidate event) {
        if (event.getWorld().isRemote) return;
        int dimId = event.getWorld().provider.getDimension();
        INode current = getIndexedNode(dimId, event.getPos());
        if (current != null && event.getBlockEntity() instanceof INodeBlockEntity<?> tile) {
            INode previous = tile.getNode();
            // Some tiles clear their node in nodeInvalidate before this event is dispatched.
            if (previous != null && previous != current) return;
        }
        validationTracker.clearEarly(dimId, event.getPos());
        validationTracker.removePending(dimId, event.getPos());
        removeNode(dimId, event.getPos());
    }

    public void validatePendingNodesInChunk(World world, int x, int z) {
        validatePendingNodesInChunk(world, ChunkCoordUtils.mergeChunkCoords(x, z));
    }

    public void validatePendingNodesInChunk(World world, long chunkCoord) {

        if (world.isRemote) return;

        int dimId = (world.provider.getDimension());
        LongSet pending = validationTracker.getChunkPositions(dimId, chunkCoord);
        if (pending == null || pending.isEmpty()) {
            return;
        }

        LongArrayList pendingSnapshot = new LongArrayList(pending);
        LongArrayList toRemove = new LongArrayList();
        for (int idx = 0; idx < pendingSnapshot.size(); idx++) {
            long posLong = pendingSnapshot.getLong(idx);
            var pos = (BlockPos.fromLong((posLong)));
            INode mapped = posNodes.get(dimId).get(posLong);
            var blockEntity = (world.getTileEntity((pos)));

            if (blockEntity instanceof INodeBlockEntity<?> nbe) {
                nbe.syncNodeAfterNetworkInit();
                INode actual = nbe.getNode();
                if (actual == null) {
                    continue;
                }
                if (mapped != actual) {
                    if (mapped != null) {
                        removeNode(dimId, pos);
                    }
                    addNode(actual, blockEntity);
                    if (actual instanceof IMachineNode machineNode) {
                        EnergyMachineManager.INSTANCE.addMachineNode(CFNBlockEntityEx.cfn_cast(blockEntity));
                    }
                    mapped = posNodes.get(dimId).get(posLong);
                }
            }

            if (mapped != null
                && mapped.isActive()
                && pos.equals(mapped.getPos())
                && blockEntity instanceof INodeBlockEntity<?> nbe
                && nbe.getNode() == mapped) {
                toRemove.add(posLong);
            } else if (mapped != null) {
                removeNode(dimId, pos);
            } else {
                toRemove.add(posLong);
            }
        }
        validationTracker.batchRemovePending(dimId, toRemove);
    }

    public void validatePendingNodesInLoadedWorlds() {
        if (!init || validationTracker.isPendingEmpty()) {
            return;
        }

        for (int dimId : validationTracker.pendingDimensionsSnapshot()) {
            var world = (DimensionManager.getWorld((dimId)));
            if (world == null || world.isRemote) {
                continue;
            }

            LongArrayList loadedChunkCoords = new LongArrayList();
            for (long chunkCoord : validationTracker.pendingChunksSnapshot(dimId)) {
                int chunkX = (int) (chunkCoord >> 32);
                int chunkZ = (int) chunkCoord;
                if ((world.getChunkProvider().getLoadedChunk(chunkX, chunkZ) != null)) {
                    loadedChunkCoords.add(chunkCoord);
                }
            }

            for (int i = 0; i < loadedChunkCoords.size(); i++) {
                long chunkCoord = loadedChunkCoords.getLong(i);
                validatePendingNodesInChunk(world, chunkCoord);
            }
        }
    }

    public @NotNull ReferenceSet<INode> getNodesCoveringPosition(World world, BlockPos pos) {
        return getNodesCoveringPosition(world, pos.getX() >> 4, pos.getZ() >> 4);
    }

    public @NotNull ReferenceSet<INode> getNodesCoveringPosition(World world, int chunkX, int chunkZ) {
        var nodes = scopeNode.get(world.provider.getDimension()).get(ChunkCoordUtils.mergeChunkCoords(chunkX, chunkZ));
        return nodes == null ? ReferenceSets.emptySet() : nodes;
    }

    public @NotNull ReferenceSet<INode> getNodesInChunk(World world, int chunkX, int chunkZ) {
        var nodes = nodeLocation.get(world.provider.getDimension()).get(ChunkCoordUtils.mergeChunkCoords(chunkX, chunkZ));
        return nodes == null ? ReferenceSets.emptySet() : nodes;
    }

    public synchronized void removeNode(int dim, BlockPos pos) {
        INode current = getIndexedNode(dim, pos);
        if (current != null) removeNode(current);
    }

    public synchronized void removeNode(INode expected) {
        if (getIndexedNode(expected.getDimensionId(), expected.getPos()) != expected) return;
        if (deferringMutations()) {
            deferMutation(() -> removeNode(expected));
            return;
        }
        beginCallbacks();
        try {
            MachineBindingIndex.INSTANCE.beginTopologyTransaction();
            try {
                removeNodeInternal(expected);
            } finally {
                MachineBindingIndex.INSTANCE.endTopologyTransaction();
            }
        } finally {
            endCallbacks();
        }
    }

    private void removeNodeInternal(INode removedNode) {
        if (!activeNodes.contains(removedNode)) return;
        NodeEventHooks.postRemoveNodePre(removedNode);
        activeNodes.remove(removedNode);

        if (removedNode instanceof LongDistanceRelayNode relay) {
            for (long peerPos : relay.getPeerPositions().toLongArray()) {
                INode peer = getIndexedNode(relay.getDimensionId(), (BlockPos.fromLong((peerPos))));
                if (peer instanceof LongDistanceRelayNode other && relay.canLinkTo(other)) {
                    other.forgetPeer(relay);
                    relay.forgetPeer(other);
                    persistRelay(other);
                }
            }
        }

        int dimId = removedNode.getDimensionId();
        validationTracker.removePending(dimId, removedNode.getPos());

        var players = NodeNetworkRendering.getPlayers(removedNode.getGrid());
        if (players != null && !players.isEmpty()) {
            for (var player : players) {
                CirculationFlowNetworks.sendToPlayer(
                    new NodeNetworkRendering(player, removedNode, NodeNetworkRendering.NODE_REMOVE), player);
            }
        }

        unregisterNodeIndices(dimId, removedNode);

        IGrid oldGrid = removedNode.getGrid();

        if (removedNode instanceof IHubNode hub) {
            if (oldGrid != null) {
                oldGrid.setHubNode(null);
            }
            HubChannelManager.INSTANCE.unregister(hub);
        }

        if (oldGrid != null) {
            for (INode node : oldGrid.getNodes()) {
                node.removeNeighbor(removedNode);
            }
        }
        removedNode.setActive(false);

        if (oldGrid == null) {
            EnergyMachineManager.INSTANCE.removeNode(removedNode);
            ChargingManager.INSTANCE.removeNode(removedNode);
            NodeEventHooks.postRemoveNodePost(removedNode);
            return;
        }
        oldGrid.getNodes().remove(removedNode);
        oldGrid.markSnapshotDirty();
        markGridDirty(oldGrid);

        if (oldGrid.getNodes().isEmpty()) {
            destroyGrid(oldGrid);
        } else if (splitDisconnectedGrid(oldGrid) && players != null) {
            for (var player : players) {
                CirculationFlowNetworks.sendToPlayer(new NodeNetworkRendering(player, oldGrid), player);
            }
        }

        EnergyMachineManager.INSTANCE.removeNode(removedNode);
        ChargingManager.INSTANCE.removeNode(removedNode);

        NodeEventHooks.postRemoveNodePost(removedNode);
    }

    private boolean splitDisconnectedGrid(IGrid oldGrid) {
        var components = connectedComponents(oldGrid.getNodes());
        if (components != null) {
            components.sort((a, b) -> Integer.compare(b.size(), a.size()));

            oldGrid.getNodes().clear();
            oldGrid.setHubNode(null);
            Object[] partitions = components.elements();
            for (INode n : components.get(0)) {
                oldGrid.getNodes().add(n);
                n.setGrid(oldGrid);
                if (n instanceof IHubNode h) {
                    oldGrid.setHubNode(h);
                }
            }
            oldGrid.markSnapshotDirty();
            markGridDirty(oldGrid);

            for (int i = 1; i < components.size(); i++) {
                IGrid splitGrid = allocGrid();
                @SuppressWarnings("unchecked")
                ReferenceSet<INode> component = (ReferenceSet<INode>) partitions[i];
                for (INode n : component) {
                    assignNodeToGrid(n, splitGrid);
                    if (n instanceof IHubNode h) {
                        splitGrid.setHubNode(h);
                    }
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Directed links contribute weak connectivity. Union their endpoints as we walk the existing
     * edges so the common connected case needs neither a reverse graph nor per-component sets.
     * A null result means the original grid stays intact.
     */
    @Nullable
    static ObjectArrayList<ReferenceSet<INode>> connectedComponents(ReferenceSet<INode> nodes) {
        int count = nodes.size();
        if (count < 2) return null;
        Reference2IntOpenHashMap<INode> ids = new Reference2IntOpenHashMap<>(count);
        ids.defaultReturnValue(-1);
        int[] parent = new int[count];
        int next = 0;
        for (INode node : nodes) {
            ids.put(node, next);
            parent[next++] = -1; // A root stores its negative component size.
        }

        var edges = ids.reference2IntEntrySet().fastIterator();
        while (edges.hasNext()) {
            var entry = edges.next();
            int root = componentRoot(parent, entry.getIntValue());
            for (INode neighbor : entry.getKey().getNeighbors()) {
                int id = ids.getInt(neighbor);
                if (id < 0) continue;
                int other = componentRoot(parent, id);
                if (root == other) continue;
                if (parent[root] > parent[other]) {
                    int swap = root;
                    root = other;
                    other = swap;
                }
                parent[root] += parent[other];
                parent[other] = root;
                if (--count == 1) return null;
            }
        }

        ObjectArrayList<ReferenceSet<INode>> components = new ObjectArrayList<>(count);
        int[] componentIds = new int[parent.length];
        // Keep encounter order as the tie-breaker when components are sorted by size.
        var members = ids.reference2IntEntrySet().fastIterator();
        while (members.hasNext()) {
            var entry = members.next();
            int root = componentRoot(parent, entry.getIntValue());
            if (componentIds[root] == 0) {
                components.add(new ReferenceOpenHashSet<>(-parent[root]));
                componentIds[root] = components.size();
            }
            components.get(componentIds[root] - 1).add(entry.getKey());
        }
        return components;
    }

    private static int componentRoot(int[] parent, int id) {
        while (parent[id] >= 0) {
            int next = parent[id];
            if (parent[next] >= 0) parent[id] = parent[next];
            id = next;
        }
        return id;
    }

    public @NotNull AddNodeResult addNode(INode newNode) {
        return addNode(newNode, null);
    }

    public @NotNull AddNodeResult canAddNode(INode newNode) {
        return canAddNode(newNode, null);
    }

    public @NotNull AddNodeResult canAddNode(INode newNode, @Nullable TileEntity blockEntity) {

        if (newNode == null) {
            return AddNodeResult.failure(AddNodeResult.Status.NULL_NODE);
        }
        if (newNode.getWorld().isRemote) {
            return AddNodeResult.failure(AddNodeResult.Status.CLIENT_WORLD);
        }
        if (!newNode.isActive()) {
            return AddNodeResult.failure(AddNodeResult.Status.NODE_INACTIVE);
        }
        if (activeNodes.contains(newNode)) {
            return AddNodeResult.failure(AddNodeResult.Status.ALREADY_ACTIVE);
        }
        if (hasHubConflict(newNode)) {
            return AddNodeResult.failure(AddNodeResult.Status.HUB_CONFLICT);
        }
        if (NodeEventHooks.postAddNodePre(newNode, blockEntity)) {
            return AddNodeResult.failure(AddNodeResult.Status.EVENT_CANCELED);
        }
        return AddNodeResult.success(null);
    }

    public synchronized @NotNull AddNodeResult addNode(INode newNode, @Nullable TileEntity blockEntity) {

        if (deferringMutations() && newNode != null) {
            if (activeNodes.contains(newNode)) return AddNodeResult.failure(AddNodeResult.Status.ALREADY_ACTIVE);
            deferMutation(() -> {
                if (blockEntity == null || !blockEntity.isInvalid()
                    && (!(blockEntity instanceof INodeBlockEntity<?> tile) || tile.getNode() == newNode)) {
                    addNode(newNode, blockEntity);
                }
            });
            return AddNodeResult.success(null);
        }
        beginCallbacks();
        try {
            AddNodeResult validation = canAddNode(newNode, blockEntity);
            if (!validation.isSuccess()) return validation;
            MachineBindingIndex.INSTANCE.beginTopologyTransaction();
            try {
                return performAddNode(newNode, blockEntity);
            } finally {
                MachineBindingIndex.INSTANCE.endTopologyTransaction();
            }
        } finally {
            endCallbacks();
        }
    }

    private @NotNull AddNodeResult performAddNode(INode newNode, @Nullable TileEntity blockEntity) {

        int dimId = (newNode.getDimensionId());
        INode replacedNode = getIndexedNode(dimId, newNode.getPos());
        if (replacedNode != null && replacedNode != newNode) {
            removeNodeInternal(replacedNode);
        }
        activeNodes.add(newNode);
        try {
            registerNodeIndices(dimId, newNode);
        } catch (RuntimeException e) {
            unregisterNodeIndices(dimId, newNode);
            activeNodes.remove(newNode);
            throw e;
        }

        ReferenceSet<INode> candidates = new ReferenceOpenHashSet<>();
        var scopeMap = scopeNode.get(dimId);
        for (long chunkCoord : nodeScope.get(dimId).get(newNode)) {
            candidates.addAll(scopeMap.get(chunkCoord));
        }
        addExplicitRelayCandidates(newNode, candidates);
        candidates.remove(newNode);

        Reference2ObjectOpenHashMap<INode, INode.LinkType> linkCache = new Reference2ObjectOpenHashMap<>();
        for (INode existing : candidates) {
            if (!existing.isActive()) continue;
            var linkType = newNode.linkScopeCheck(existing);
            if (linkType == INode.LinkType.DISCONNECT) continue;
            linkCache.put(existing, linkType);
        }

        var links = linkCache.reference2ObjectEntrySet().fastIterator();
        while (links.hasNext()) {
            var entry = links.next();
            INode existing = entry.getKey();
            var linkType = entry.getValue();
            switch (linkType) {
                case DOUBLY -> {
                    newNode.addNeighbor(existing);
                    existing.addNeighbor(newNode);
                }
                case A_TO_B -> newNode.addNeighbor(existing);
                case B_TO_A -> existing.addNeighbor(newNode);
            }
            mergeNodeGrids(newNode, existing);
        }

        if (newNode.getGrid() == null) {
            assignNodeToGrid(newNode, allocGrid());
        }

        if (newNode instanceof IHubNode hub) {
            newNode.getGrid().setHubNode(hub);
            // The block entity can restore its plugin before this new node has a grid.
            if (HubChannelPluginData.isComplete(hub.getChannelId(), hub.getChannelName())) {
                HubChannelManager.INSTANCE.bindHub(hub);
            }
        }

        var players = NodeNetworkRendering.getPlayers(newNode.getGrid());
        if (players != null && !players.isEmpty()) {
            for (var player : players) {
                CirculationFlowNetworks.sendToPlayer(
                    new NodeNetworkRendering(player, newNode, NodeNetworkRendering.NODE_ADD), player);
            }
        }
        EnergyMachineManager.INSTANCE.addNode(newNode);
        ChargingManager.INSTANCE.addNode(newNode);

        NodeEventHooks.postAddNodePost(newNode, blockEntity);
        return AddNodeResult.success(newNode.getGrid());
    }

    private boolean hasHubConflict(INode newNode) {
        int hubCount = (newNode instanceof IHubNode) ? 1 : 0;
        INode replacedNode = getIndexedNode((newNode.getDimensionId()), newNode.getPos());
        ReferenceSet<IGrid> countedGrids = new ReferenceOpenHashSet<>();
        for (INode existing : getLinkedNodesForNode(newNode)) {
            if (isSamePositionNode(newNode, existing)) {
                continue;
            }
            IGrid grid = existing.getGrid();
            if (grid == null || !countedGrids.add(grid)) {
                continue;
            }
            var hub = grid.getHubNode();
            if (hub != null && hub != replacedNode && hub.isActive()) {
                hubCount++;
                if (hubCount > 1) {
                    return true;
                }
            }
        }
        return false;
    }

    private void mergeNodeGrids(INode newNode, INode existing) {
        IGrid existingGrid = existing.getGrid();
        IGrid currentGrid = newNode.getGrid();
        if (currentGrid == null) {
            assignNodeToGrid(newNode, existingGrid);
        } else if (existingGrid != null && existingGrid != currentGrid) {
            IGrid dst = currentGrid.getNodes().size() > existingGrid.getNodes().size() ? currentGrid : existingGrid;
            IGrid src = dst == currentGrid ? existingGrid : currentGrid;
            if (src.getHubNode() != null) {
                dst.setHubNode(src.getHubNode());
            }
            for (INode n : src.getNodes()) {
                dst.getNodes().add(n);
                n.setGrid(dst);
            }
            src.getNodes().clear();
            src.setHubNode(null);
            dst.markSnapshotDirty();
            destroyGrid(src);
            markGridDirty(dst);
        }
    }

    public enum RelayLinkResult {
        CONNECTED, ALREADY_CONNECTED, FULL, HUB_CONFLICT, UNAVAILABLE, DIFFERENT_DIMENSION
    }

    public static RelayLinkResult checkRelayConnection(LongDistanceRelayNode first, LongDistanceRelayNode second) {
        if (first == null || second == null || first == second) return RelayLinkResult.UNAVAILABLE;
        if (!first.getSerializedDimensionKey().equals(second.getSerializedDimensionKey())) {
            return RelayLinkResult.DIFFERENT_DIMENSION;
        }
        if (first.canLinkTo(second)) return RelayLinkResult.ALREADY_CONNECTED;
        if (!first.hasFreeConnection() || !second.hasFreeConnection()) return RelayLinkResult.FULL;
        IGrid firstGrid = first.getGrid();
        IGrid secondGrid = second.getGrid();
        if (firstGrid != null && secondGrid != null && firstGrid != secondGrid
            && firstGrid.getHubNode() != null && secondGrid.getHubNode() != null) {
            return RelayLinkResult.HUB_CONFLICT;
        }
        return RelayLinkResult.CONNECTED;
    }

    public synchronized RelayLinkResult connectLongDistanceRelays(LongDistanceRelayNode first, LongDistanceRelayNode second) {
        if (!activeNodes.contains(first) || !activeNodes.contains(second)
            || !first.isActive() || !second.isActive() || first.getGrid() == null || second.getGrid() == null) {
            return RelayLinkResult.UNAVAILABLE;
        }
        RelayLinkResult result = checkRelayConnection(first, second);
        if (result != RelayLinkResult.CONNECTED) return result;
        if (deferringMutations()) {
            deferMutation(() -> connectLongDistanceRelays(first, second));
            return RelayLinkResult.CONNECTED;
        }
        beginCallbacks();
        try {
            MachineBindingIndex.INSTANCE.beginTopologyTransaction();
            try {
                var firstWatchers = NodeNetworkRendering.getPlayers(first.getGrid());
                var secondWatchers = NodeNetworkRendering.getPlayers(second.getGrid());
                var watchers = new ReferenceOpenHashSet<>(firstWatchers == null ? ReferenceSets.emptySet() : firstWatchers);
                if (secondWatchers != null) watchers.addAll(secondWatchers);
                first.rememberPeer(second);
                second.rememberPeer(first);
                first.addNeighbor(second);
                second.addNeighbor(first);
                mergeNodeGrids(first, second);
                persistRelay(first);
                persistRelay(second);
                for (var player : watchers) {
                    NodeNetworkRendering.addPlayer(first.getGrid(), player);
                    CirculationFlowNetworks.sendToPlayer(new NodeNetworkRendering(player, first.getGrid()), player);
                }
                return RelayLinkResult.CONNECTED;
            } finally {
                MachineBindingIndex.INSTANCE.endTopologyTransaction();
            }
        } finally {
            endCallbacks();
        }
    }

    /** Removes manual relay links while preserving ordinary incoming range links. */
    public synchronized int clearLongDistanceRelayLinks(LongDistanceRelayNode relay) {
        if (relay == null || !activeNodes.contains(relay) || !relay.isActive() || relay.getGrid() == null) {
            return -1;
        }
        if (relay.getPeerPositions().isEmpty()) return 0;
        if (deferringMutations()) {
            deferMutation(() -> clearLongDistanceRelayLinks(relay));
            return relay.getPeerPositions().size();
        }
        beginCallbacks();
        try {
            MachineBindingIndex.INSTANCE.beginTopologyTransaction();
            try {
                IGrid oldGrid = relay.getGrid();
                var watchingPlayers = NodeNetworkRendering.getPlayers(oldGrid);
                var watchers = new ReferenceOpenHashSet<>(watchingPlayers == null
                    ? ReferenceSets.emptySet() : watchingPlayers);
                int removed = relay.getPeerPositions().size();
                for (long peerPos : relay.getPeerPositions().toLongArray()) {
                    INode peer = getIndexedNode(relay.getDimensionId(), BlockPos.fromLong(peerPos));
                    if (peer instanceof LongDistanceRelayNode other
                        && relay.getSerializedDimensionKey().equals(other.getSerializedDimensionKey())) {
                        other.forgetPeer(relay);
                        other.removeNeighbor(relay);
                        relay.removeNeighbor(other);
                        persistRelay(other);
                    }
                }
                relay.clearPeers();
                persistRelay(relay);
                splitDisconnectedGrid(oldGrid);
                for (var player : watchers) {
                    NodeNetworkRendering.addPlayer(relay.getGrid(), player);
                    CirculationFlowNetworks.sendToPlayer(new NodeNetworkRendering(player, relay.getGrid()), player);
                }
                return removed;
            } finally {
                MachineBindingIndex.INSTANCE.endTopologyTransaction();
            }
        } finally {
            endCallbacks();
        }
    }

    private void persistRelay(LongDistanceRelayNode relay) {
        if (relay.getGrid() != null) {
            relay.getGrid().markSnapshotDirty();
            markGridDirty(relay.getGrid());
        }
        // The peer can still be indexed while its chunk or dimension is unloaded.
        World world = DimensionManager.getWorld(relay.getDimensionId());
        if (world == null) return;
        BlockPos pos = relay.getPos();
        if (world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) != null) {
            TileEntity blockEntity = world.getTileEntity(pos);
            if (blockEntity != null) blockEntity.markDirty();
        }
    }

    private void addExplicitRelayCandidates(INode node, ReferenceSet<INode> candidates) {
        if (node instanceof LongDistanceRelayNode relay) {
            for (long peerPos : relay.getPeerPositions()) {
                INode peer = getIndexedNode(relay.getDimensionId(), (BlockPos.fromLong((peerPos))));
                if (peer != null && peer.isActive() && relay.canLinkTo(peer)) candidates.add(peer);
            }
        }
    }

    @Nullable
    private INode getIndexedNode(int dimId, BlockPos pos) {
        var pMap = posNodes.get(dimId);
        if (pMap == posNodes.defaultReturnValue()) {
            return null;
        }

        return pMap.get(pos.toLong());

    }

    private static boolean isSamePositionNode(INode a, INode b) {
        return a != null && b != null && a.getDimensionId() == b.getDimensionId() && a.getPos().equals(b.getPos());
    }

    private @NotNull ReferenceSet<INode> getLinkedNodesForNode(INode newNode) {
        int dimId = (newNode.getDimensionId());
        ReferenceSet<INode> linkedNodes = new ReferenceOpenHashSet<>();
        addExplicitRelayCandidates(newNode, linkedNodes);
        var scopeMap = scopeNode.get(dimId);
        if (scopeMap == scopeNode.defaultReturnValue()) {
            return linkedNodes;
        }
        for (long chunkCoord : getCoveredChunks(newNode)) {
            ReferenceSet<INode> nodes = scopeMap.get(chunkCoord);
            for (INode existing : nodes) {
                if (existing.isActive() && newNode.linkScopeCheck(existing) != INode.LinkType.DISCONNECT) {
                    linkedNodes.add(existing);
                }
            }
        }
        return linkedNodes;
    }

    private @NotNull LongSet getCoveredChunks(INode node) {
        BlockPos pos = node.getPos();
        int range = (int) node.getLinkScope();
        int minChunkX = (pos.getX() - range) >> 4;
        int maxChunkX = (pos.getX() + range) >> 4;
        int minChunkZ = (pos.getZ() - range) >> 4;
        int maxChunkZ = (pos.getZ() + range) >> 4;
        LongSet chunksCovered = new LongOpenHashSet();
        for (int cx = minChunkX; cx <= maxChunkX; ++cx) {
            for (int cz = minChunkZ; cz <= maxChunkZ; ++cz) {
                chunksCovered.add(ChunkCoordUtils.mergeChunkCoords(cx, cz));
            }
        }
        return chunksCovered;
    }

    private void assignNodeToGrid(INode node, IGrid grid) {
        markGridDirty(grid);
        grid.getNodes().add(node);
        node.setGrid(grid);
        grid.markSnapshotDirty();
    }

    private IGrid allocGrid() {
        IGrid grid = new Grid(UUID.randomUUID());
        grids.put(grid.getId(), grid);
        markGridDirty(grid);
        return grid;
    }

    private void destroyGrid(IGrid grid) {
        grids.remove(grid.getId());
        dirtyGrids.removeLong(grid);
        DatPersistenceScheduler.INSTANCE.retireGrid(new File(getSaveFile(), grid.getId() + ".dat"));
    }

    public void onServerStop() {
        DatPersistenceScheduler.INSTANCE.finishWrites();
        LongDistanceRelayInteraction.reset();
        NodeNetworkRendering.clearPlayers();
        deferredMutations.clear();
        draining = false;
        callbackDepth = 0;
        dirtyGrids.clear();
        scopeNode.clear();
        nodeScope.clear();
        nodeLocation.clear();
        activeNodes.clear();
        grids.clear();
        posNodes.clear();
        validationTracker.clear();
        saveFile = null;
        init = false;
    }

    public void markGridDirty(@Nullable IGrid grid) {
        if (grid != null) {
            DatPersistenceScheduler saves = DatPersistenceScheduler.INSTANCE;
            saves.markDirty(DatPersistenceScheduler.Target.NETWORK_GRID);
            dirtyGrids.put(grid, saves.revision(DatPersistenceScheduler.Target.NETWORK_GRID));
        }
    }

    void confirmGridSaved(UUID id, long revision) {
        IGrid grid = grids.get(id);
        if (grid != null && dirtyGrids.getLong(grid) == revision) dirtyGrids.removeLong(grid);
    }

    public boolean saveGrid() {
        if (dirtyGrids.isEmpty()) return true;
        File saveDir = getSaveFile();
        DatPersistenceScheduler saves = DatPersistenceScheduler.INSTANCE;
        boolean success = true;
        // A node's serialize hook may dirty or retire grids. Never retain a fast iterator across it.
        Object[] snapshot = dirtyGrids.keySet().toArray();
        for (Object value : snapshot) {
            IGrid grid = (IGrid) value;
            long revision = dirtyGrids.getLong(grid);
            if (revision == 0) continue;
            File file = new File(saveDir, grid.getId() + ".dat");
            if (saves.scheduled(file, revision)) continue;
            try {
                NBTTagCompound nbt = grid.serialize();
                if (dirtyGrids.getLong(grid) == revision) saves.saveGrid(grid.getId(), revision, file, nbt);
            } catch (RuntimeException exception) {
                success = false;
                CirculationFlowNetworks.LOGGER.error("Failed to serialize grid {}", grid.getId(), exception);
            }
        }
        return success;
    }

    public void initGrid() {
        var f = getSaveFile();
        ObjectArrayList<IGrid> loaded = new ObjectArrayList<>();
        File[] files = f.listFiles(file -> file.isFile() && file.getName().endsWith(".dat"));
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                if (name.equals("HubChannels.dat") || name.equals("PocketNodes.dat")
                    || name.equals("EnergyTypeOverride.dat")) continue;
                NBTTagCompound nbt = DatFileStore.read(file, "grid file " + name);
                if (nbt == null || !nbt.hasKey("dim", Constants.NBT.TAG_INT)
                    || !nbt.hasUniqueId("id") || !nbt.hasKey("nodes", Constants.NBT.TAG_LIST)) continue;
                int dimension = nbt.getInteger("dim");
                if (!DimensionManager.isDimensionRegistered(dimension) || grids.containsKey(nbt.getUniqueId("id"))) continue;
                Grid grid;
                try {
                    grid = Grid.deserialize(nbt, posNodes.get(dimension));
                } catch (RuntimeException invalid) {
                    CirculationFlowNetworks.LOGGER.warn("Leaving unavailable or inconsistent grid {} untouched", name, invalid);
                    continue;
                }
                if (grid.getNodes().isEmpty()) {
                    // A nonempty list with an unsupported tag type must never be mistaken for an empty grid.
                    if (((NBTTagList) nbt.getTag("nodes")).tagCount() == 0) DatPersistenceScheduler.INSTANCE.retireGrid(file);
                    continue;
                }
                grids.put(grid.getId(), grid);
                for (INode node : grid.getNodes()) {
                    activeNodes.add(node);
                    registerNodeIndices(dimension, node);
                    validationTracker.markPending(dimension, node.getPos());
                }
                loaded.add(grid);
            }
        }
        EnergyMachineManager.INSTANCE.initGrid(loaded);
        ChargingManager.INSTANCE.initGrid(loaded);
        validationTracker.mergeEarlyIntoPending();
        init = true;
        validatePendingNodesInLoadedWorlds();
    }

    static final class NodeValidationTracker {
        private final Int2ObjectMap<Long2ObjectMap<LongSet>> pending = new Int2ObjectOpenHashMap<>();
        private final Int2ObjectMap<LongOpenHashSet> early = new Int2ObjectOpenHashMap<>();

        {
            pending.defaultReturnValue(Long2ObjectMaps.emptyMap());
        }

        void markEarly(int dimId, BlockPos pos) {
            var positions = early.get(dimId);
            if (positions == null) {
                early.put(dimId, positions = new LongOpenHashSet());
            }

            positions.add(pos.toLong());

        }

        void clearEarly(int dimId, BlockPos pos) {
            var positions = early.get(dimId);
            if (positions != null) {

                positions.remove(pos.toLong());

                if (positions.isEmpty()) {
                    early.remove(dimId);
                }
            }
        }

        void mergeEarlyIntoPending() {
            for (var entry : early.int2ObjectEntrySet()) {
                int dimId = entry.getIntKey();
                for (long posLong : entry.getValue()) {

                    markPending(dimId, BlockPos.fromLong(posLong));

                }
            }
            early.clear();
        }

        void markPending(int dimId, BlockPos pos) {
            long chunkCoord = ChunkCoordUtils.mergeChunkCoords(pos);
            var dimMap = pending.get(dimId);
            if (dimMap == pending.defaultReturnValue()) {
                dimMap = new Long2ObjectOpenHashMap<>();
                dimMap.defaultReturnValue(LongSets.EMPTY_SET);
                pending.put(dimId, dimMap);
            }
            var positions = dimMap.get(chunkCoord);
            if (positions == dimMap.defaultReturnValue()) {
                dimMap.put(chunkCoord, positions = new LongOpenHashSet());
            }

            positions.add(pos.toLong());

        }

        void removePending(int dimId, BlockPos pos) {

            long posLong = pos.toLong();

            long chunkCoord = ChunkCoordUtils.mergeChunkCoords(pos);
            removePendingInternal(dimId, posLong, chunkCoord);
        }

        void removePending(int dimId, long posLong) {

            long chunkCoord = ChunkCoordUtils.mergeChunkCoords(BlockPos.fromLong(posLong));

            removePendingInternal(dimId, posLong, chunkCoord);
        }

        private void removePendingInternal(int dimId, long posLong, long chunkCoord) {
            var dimMap = pending.get(dimId);
            if (dimMap == pending.defaultReturnValue()) return;
            var positions = dimMap.get(chunkCoord);
            if (positions == dimMap.defaultReturnValue()) return;
            positions.remove(posLong);
            if (positions.isEmpty()) dimMap.remove(chunkCoord);
            if (dimMap.isEmpty()) pending.remove(dimId);
        }

        void removeIfRegistered(int dimId, BlockPos pos, Long2ReferenceMap<INode> posNodesForDim, INode node) {

            if (node != null && posNodesForDim.get(pos.toLong()) == node) {

                removePending(dimId, pos);
            }
        }

        @Nullable LongSet getChunkPositions(int dimId, long chunkCoord) {
            var dimMap = pending.get(dimId);
            if (dimMap == pending.defaultReturnValue()) return null;
            var positions = dimMap.get(chunkCoord);
            return positions == dimMap.defaultReturnValue() ? null : positions;
        }

        boolean isPendingEmpty() {
            return pending.isEmpty();
        }

        int[] pendingDimensionsSnapshot() {
            // Fastutil entries retain table indices that validation may invalidate by removing dimensions.
            return pending.keySet().toIntArray();
        }

        LongArrayList pendingChunksSnapshot(int dimId) {
            return new LongArrayList(pending.get(dimId).keySet());
        }

        void batchRemovePending(int dimId, LongArrayList positions) {
            for (int i = 0; i < positions.size(); i++) {
                removePending(dimId, positions.getLong(i));
            }
        }

        void clear() {
            pending.clear();
            early.clear();
        }
    }

    public static final class AddNodeResult {

        private final Status status;
        @Nullable
        private final IGrid grid;
        private AddNodeResult(Status status, @Nullable IGrid grid) {
            this.status = status;
            this.grid = grid;
        }

        private static AddNodeResult success(@Nullable IGrid grid) {
            return new AddNodeResult(Status.SUCCESS, grid);
        }

        private static AddNodeResult failure(Status status) {
            return new AddNodeResult(status, null);
        }

        public boolean isSuccess() {
            return status == Status.SUCCESS;
        }

        public @NotNull Status getStatus() {
            return status;
        }

        public @Nullable IGrid getGrid() {
            return grid;
        }

        public enum Status {
            SUCCESS,
            NULL_NODE,
            CLIENT_WORLD,
            NODE_INACTIVE,
            ALREADY_ACTIVE,
            EVENT_CANCELED,
            HUB_CONFLICT
        }
    }
}
