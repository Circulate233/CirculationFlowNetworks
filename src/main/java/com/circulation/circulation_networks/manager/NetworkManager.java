package com.circulation.circulation_networks.manager;

import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.storage.LevelResource;
import java.util.Objects;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.network.nodes.LongDistanceRelayNode;
import com.circulation.circulation_networks.handlers.LongDistanceRelayInteraction;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.INodeBlockEntity;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.items.HubChannelPluginData;
import com.circulation.circulation_networks.api.node.IMachineNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.events.BlockEntityLifeCycleEvent;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.packets.NodeNetworkRendering;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtAccounter;
import com.circulation.circulation_networks.utils.Functions;
import com.circulation.circulation_networks.utils.NodeEventHooks;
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
import it.unimi.dsi.fastutil.objects.ObjectArrayFIFOQueue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import it.unimi.dsi.fastutil.objects.ReferenceSets;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


@SuppressWarnings("unused")
public final class NetworkManager {

    public static final NetworkManager INSTANCE = new NetworkManager();
    private static final Object FILE_IO_LOCK = new Object();
    private static final ExecutorService FILE_IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "cfn-file-io");
        thread.setDaemon(true);
        return thread;
    });
    private static File saveFile;
    private final ReferenceSet<INode> activeNodes = new ReferenceOpenHashSet<>();
    private final Object2ObjectMap<UUID, IGrid> grids = new Object2ObjectOpenHashMap<>();
    private final Object2ObjectMap<String, Long2ReferenceMap<INode>> posNodes = new Object2ObjectOpenHashMap<>();
    private final Object2ObjectMap<String, Long2ObjectMap<ReferenceSet<INode>>> scopeNode = new Object2ObjectOpenHashMap<>();
    private final Object2ObjectMap<String, Object2ObjectMap<INode, LongSet>> nodeScope = new Object2ObjectOpenHashMap<>();
    private final Object2ObjectMap<String, Long2ObjectMap<ReferenceSet<INode>>> nodeLocation = new Object2ObjectOpenHashMap<>();
    private final NodeValidationTracker validationTracker = new NodeValidationTracker();
    private final ObjectSet<IGrid> dirtyGrids = new ObjectOpenHashSet<>();
    private boolean init;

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
        }
        return saveFile;
    }

    public static boolean isServerAvailable() {
        return ServerLifecycleHooks.getCurrentServer() != null;
    }

    static void runFileIoAsync(Runnable task) {
        FILE_IO_EXECUTOR.execute(() -> {
            try {
                task.run();
            } catch (Exception e) {
                CirculationFlowNetworks.LOGGER.warn("Asynchronous file task failed", e);
            }
        });
    }

    static void deleteFileAsync(File file) {
        runFileIoAsync(() -> deleteFile(file));
    }

    static boolean deleteFile(File file) {
        synchronized (FILE_IO_LOCK) {
            try {
                return !file.exists() || Files.deleteIfExists(file.toPath());
            } catch (IOException e) {
                CirculationFlowNetworks.LOGGER.warn("Failed to delete file {}", file.getAbsolutePath(), e);
                return false;
            }
        }
    }

    private static Path getGridSavePath() {
        return Objects.requireNonNull(ServerLifecycleHooks.getCurrentServer()).getWorldPath(LevelResource.ROOT).resolve("circulation_grids");
    }

    static void tryCreateDirectories(Path path) {
        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            CirculationFlowNetworks.LOGGER.warn("Failed to create grid save directory at {}", path, e);
        }
    }

    static @Nullable CompoundTag tryReadCompressedNbt(File file, String context) {
        try {
            return readCompressedNbt(file);
        } catch (IOException e) {
            CirculationFlowNetworks.LOGGER.warn("Failed to read {} from {}", context, file.getAbsolutePath(), e);
            return null;
        }
    }

    static boolean tryWriteCompressedNbt(CompoundTag nbt, File file, String context) {
        try {
            writeCompressedNbt(nbt, file);
            return true;
        } catch (IOException e) {
            CirculationFlowNetworks.LOGGER.warn("Failed to write {} to {}", context, file.getAbsolutePath(), e);
            file.delete();
            return false;
        }
    }

    static CompoundTag readCompressedNbt(File file) throws IOException {
        return NbtIo.readCompressed(file.toPath(), NbtAccounter.unlimitedHeap());
    }

    static void writeCompressedNbt(CompoundTag nbt, File file) throws IOException {
        synchronized (FILE_IO_LOCK) {
            NbtIo.writeCompressed(nbt, file.toPath());
        }
    }

    private static boolean isRegisteredDimension(String dimId) {
        var server = ServerLifecycleHooks.getCurrentServer();
        return server != null && dimId != null && !dimId.isEmpty()
            && server.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.parse(dimId))) != null;
    }

    @Nullable
    private static String resolveGridDimension(IGrid grid) {
        if (grid == null || grid.getNodes().isEmpty()) {
            return null;
        }

        String dimId = null;
        for (INode node : grid.getNodes()) {
            if (node == null) {
                continue;
            }
            String nodeDimId = node.getDimensionId();
            if (dimId == null) {
                dimId = nodeDimId;
                continue;
            }
            if (!dimId.equals(nodeDimId)) {
                return null;
            }
        }
        return dimId;
    }

    private static void enqueueComponentNeighbor(
        INode candidate,
        ReferenceSet<INode> remaining,
        ReferenceSet<INode> component,
        ObjectArrayFIFOQueue<INode> queue
    ) {
        if (candidate != null && remaining.remove(candidate)) {
            component.add(candidate);
            queue.enqueue(candidate);
        }
    }

    private static Object2ObjectMap<INode, ReferenceSet<INode>> buildIncomingNeighborMap(ReferenceSet<INode> nodes) {
        Object2ObjectMap<INode, ReferenceSet<INode>> incomingNeighbors = new Object2ObjectOpenHashMap<>();
        for (INode node : nodes) {
            for (INode neighbor : node.getNeighbors()) {
                if (neighbor == null || !nodes.contains(neighbor)) {
                    continue;
                }

                ReferenceSet<INode> incoming = incomingNeighbors.get(neighbor);
                if (incoming == null) {
                    incoming = new ReferenceOpenHashSet<>();
                    incomingNeighbors.put(neighbor, incoming);
                }
                incoming.add(node);
            }
        }
        return incomingNeighbors;
    }

    private @Nullable Level resolveWorld(String dimId) {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null || dimId == null || dimId.isEmpty()) {
            return null;
        }
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.parse(dimId)));
    }

    public ReferenceSet<INode> getActiveNodes() {
        return activeNodes;
    }

    public boolean isInit() {
        return init;
    }

    private void registerNodeIndices(String dimId, INode node) {
        BlockPos pos = node.getPos();
        long posLong = pos.asLong();

        long ownChunkCoord = Functions.mergeChunkCoords(pos);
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
                long chunkCoord = Functions.mergeChunkCoords(cx, cz);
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

    private void unregisterNodeIndices(String dimId, INode node) {
        var pMap = posNodes.get(dimId);
        long posLong = node.getPos().asLong();
        if (pMap != posNodes.defaultReturnValue() && pMap.get(posLong) == node) {
            pMap.remove(posLong);
        }

        long ownChunkCoord = Functions.mergeChunkCoords(node.getPos());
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

    public @Nullable INode getNodeFromPos(Level world, BlockPos pos) {
        return posNodes.get(world.dimension().identifier().toString()).get(pos.asLong());
    }

    public void onBlockEntityValidate(BlockEntityLifeCycleEvent.Validate event) {
        if (event.getWorld().isClientSide()) return;
        var blockEntity = event.getBlockEntity();
        if (blockEntity instanceof INodeBlockEntity nbe) {
            String dimId = event.getWorld().dimension().identifier().toString();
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
        if (event.getWorld().isClientSide()) return;
        String dimId = event.getWorld().dimension().identifier().toString();
        validationTracker.clearEarly(dimId, event.getPos());
        validationTracker.removePending(dimId, event.getPos());
        removeNode(dimId, event.getPos());
    }

    public void validatePendingNodesInChunk(Level world, int x, int z) {
        validatePendingNodesInChunk(world, Functions.mergeChunkCoords(x, z));
    }

    public void validatePendingNodesInChunk(Level world, long chunkCoord) {
        if (world.isClientSide()) return;

        String dimId = world.dimension().identifier().toString();
        LongSet pending = validationTracker.getChunkPositions(dimId, chunkCoord);
        if (pending == null || pending.isEmpty()) {
            return;
        }

        LongArrayList pendingSnapshot = new LongArrayList(pending);
        LongArrayList toRemove = new LongArrayList();
        for (int idx = 0; idx < pendingSnapshot.size(); idx++) {
            long posLong = pendingSnapshot.getLong(idx);
            var pos = BlockPos.of(posLong);
            INode mapped = posNodes.get(dimId).get(posLong);
            var blockEntity = world.getBlockEntity(pos);

            if (blockEntity instanceof INodeBlockEntity nbe) {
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
                        EnergyMachineManager.INSTANCE.addMachineNode(
                            CFNBlockEntityEx.cfn_cast(blockEntity)
                        );
                    }
                    mapped = posNodes.get(dimId).get(posLong);
                }
            }

            if (mapped != null
                && mapped.isActive()
                && pos.equals(mapped.getPos())
                && blockEntity instanceof INodeBlockEntity nbe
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

        for (String dimId : validationTracker.pendingDimensionsSnapshot()) {
            var world = resolveWorld(dimId);
            if (world == null || world.isClientSide()) {
                continue;
            }

            LongArrayList loadedChunkCoords = new LongArrayList();
            for (long chunkCoord : validationTracker.pendingChunksSnapshot(dimId)) {
                int chunkX = (int) (chunkCoord >> 32);
                int chunkZ = (int) chunkCoord;
                if (Functions.isChunkLoaded(world, chunkX, chunkZ)) {
                    loadedChunkCoords.add(chunkCoord);
                }
            }

            for (int i = 0; i < loadedChunkCoords.size(); i++) {
                long chunkCoord = loadedChunkCoords.getLong(i);
                validatePendingNodesInChunk(world, chunkCoord);
            }
        }
    }

    public @NotNull ReferenceSet<INode> getNodesCoveringPosition(Level world, BlockPos pos) {
        return scopeNode.get(world.dimension().identifier().toString()).get(Functions.mergeChunkCoords(pos));
    }

    public @NotNull ReferenceSet<INode> getNodesCoveringPosition(Level world, int chunkX, int chunkY) {
        return scopeNode.get(world.dimension().identifier().toString()).get(Functions.mergeChunkCoords(chunkX, chunkY));
    }

    public @NotNull ReferenceSet<INode> getNodesInChunk(Level world, int chunkX, int chunkZ) {
        var map = nodeLocation.get(world.dimension().identifier().toString());
        return map.get(Functions.mergeChunkCoords(chunkX, chunkZ));
    }

    public void removeNode(String dim, BlockPos pos) {
        MachineBindingIndex.INSTANCE.beginTopologyTransaction();
        try {
            var pMap = posNodes.get(dim);
            if (pMap != null && pMap != posNodes.defaultReturnValue()) {
                INode removedNode = pMap.get(pos.asLong());
                if (removedNode != null) {
                    removeNodeInternal(removedNode);
                }
            }
        } finally {
            MachineBindingIndex.INSTANCE.endTopologyTransaction();
        }
    }

    private void removeNodeInternal(INode removedNode) {
        if (!activeNodes.remove(removedNode)) return;

        if (removedNode instanceof LongDistanceRelayNode relay) {
            for (long peerPos : relay.getPeerPositions().toLongArray()) {
                INode peer = getIndexedNode(relay.getDimensionId(), BlockPos.of(peerPos));
                if (peer instanceof LongDistanceRelayNode other && relay.canLinkTo(other)) {
                    other.forgetPeer(relay);
                    relay.forgetPeer(other);
                    persistRelay(other);
                }
            }
        }

        NodeEventHooks.postRemoveNodePre(removedNode);
        String dimId = removedNode.getDimensionId();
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

    public @NotNull AddNodeResult addNode(INode newNode) {
        return addNode(newNode, null);
    }

    public @NotNull AddNodeResult canAddNode(INode newNode) {
        return canAddNode(newNode, null);
    }

    public @NotNull AddNodeResult canAddNode(INode newNode, @Nullable BlockEntity blockEntity) {
        if (newNode == null) {
            return AddNodeResult.failure(AddNodeResult.Status.NULL_NODE);
        }
        if (newNode.getWorld().isClientSide()) {
            return AddNodeResult.failure(AddNodeResult.Status.CLIENT_WORLD);
        }
        if (!newNode.isActive()) {
            return AddNodeResult.failure(AddNodeResult.Status.NODE_INACTIVE);
        }
        if (activeNodes.contains(newNode)) {
            return AddNodeResult.failure(AddNodeResult.Status.ALREADY_ACTIVE);
        }
        if (NodeEventHooks.postAddNodePre(newNode, blockEntity)) {
            return AddNodeResult.failure(AddNodeResult.Status.EVENT_CANCELED);
        }
        if (hasHubConflict(newNode)) {
            return AddNodeResult.failure(AddNodeResult.Status.HUB_CONFLICT);
        }
        return AddNodeResult.success(null);
    }

    public @NotNull AddNodeResult addNode(INode newNode, BlockEntity blockEntity) {
        AddNodeResult validation = canAddNode(newNode, blockEntity);
        if (!validation.isSuccess()) {
            if (validation.getStatus() == AddNodeResult.Status.HUB_CONFLICT && blockEntity != null) {
                var world = newNode.getWorld();
                var pos = newNode.getPos();
                for (var player : world.players()) {
                    if (player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) < 36) {
                        player.sendSystemMessage(Component.translatable("message.circulation_networks.hub_conflict"));
                    }
                }
                world.destroyBlock(pos, true, null);
            }
            return validation;
        }

        MachineBindingIndex.INSTANCE.beginTopologyTransaction();
        try {
            return addNodeValidated(newNode, blockEntity);
        } finally {
            MachineBindingIndex.INSTANCE.endTopologyTransaction();
        }
    }

    private @NotNull AddNodeResult addNodeValidated(INode newNode, @Nullable BlockEntity blockEntity) {
        String dimId = newNode.getDimensionId();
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

        Reference2ObjectMap<INode, INode.LinkType> linkCache = new Reference2ObjectOpenHashMap<>();
        for (INode existing : candidates) {
            if (!existing.isActive()) continue;
            var linkType = newNode.linkScopeCheck(existing);
            if (linkType == INode.LinkType.DISCONNECT) continue;
            linkCache.put(existing, linkType);
        }

        for (var entry : linkCache.reference2ObjectEntrySet()) {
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
        INode replacedNode = getIndexedNode(newNode.getDimensionId(), newNode.getPos());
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

    public enum RelayLinkResult {
        CONNECTED, ALREADY_CONNECTED, FULL, HUB_CONFLICT, UNAVAILABLE, DIFFERENT_DIMENSION
    }

    private boolean splitDisconnectedGrid(IGrid oldGrid) {
        ReferenceSet<INode> remaining = new ReferenceOpenHashSet<>(oldGrid.getNodes());
        Object2ObjectMap<INode, ReferenceSet<INode>> incomingNeighbors = buildIncomingNeighborMap(oldGrid.getNodes());
        List<ReferenceSet<INode>> components = new ObjectArrayList<>();

        while (!remaining.isEmpty()) {
            ReferenceSet<INode> component = new ReferenceOpenHashSet<>();
            ObjectArrayFIFOQueue<INode> queue = new ObjectArrayFIFOQueue<>();
            INode seed = remaining.iterator().next();
            queue.enqueue(seed);
            component.add(seed);
            remaining.remove(seed);

            while (!queue.isEmpty()) {
                INode curr = queue.dequeue();
                for (INode nb : curr.getNeighbors()) {
                    enqueueComponentNeighbor(nb, remaining, component, queue);
                }

                ReferenceSet<INode> incoming = incomingNeighbors.get(curr);
                if (incoming != null) {
                    for (INode nb : incoming) {
                        enqueueComponentNeighbor(nb, remaining, component, queue);
                    }
                }
            }
            components.add(component);
        }

        if (components.size() > 1) {
            components.sort((a, b) -> Integer.compare(b.size(), a.size()));

            oldGrid.getNodes().clear();
            oldGrid.setHubNode(null);
            for (INode n : components.getFirst()) {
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
                for (INode n : components.get(i)) {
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

    public static RelayLinkResult checkRelayConnection(LongDistanceRelayNode first, LongDistanceRelayNode second) {
        if (first == null || second == null || first == second) return RelayLinkResult.UNAVAILABLE;
        if (!first.getDimensionId().equals(second.getDimensionId())) {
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
        MachineBindingIndex.INSTANCE.beginTopologyTransaction();
        try {
            var firstWatchers = NodeNetworkRendering.getPlayers(first.getGrid());
            var secondWatchers = NodeNetworkRendering.getPlayers(second.getGrid());
            var watchers = new ReferenceOpenHashSet<>(firstWatchers == null ? Collections.emptySet() : firstWatchers);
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
    }

    public synchronized int clearLongDistanceRelayLinks(LongDistanceRelayNode relay) {
        if (relay == null || !activeNodes.contains(relay) || !relay.isActive() || relay.getGrid() == null) {
            return -1;
        }
        if (relay.getPeerPositions().isEmpty()) return 0;
        MachineBindingIndex.INSTANCE.beginTopologyTransaction();
        try {
            IGrid oldGrid = relay.getGrid();
            var watchingPlayers = NodeNetworkRendering.getPlayers(oldGrid);
            var watchers = new ReferenceOpenHashSet<>(watchingPlayers == null
                ? Collections.emptySet() : watchingPlayers);
            int removed = relay.getPeerPositions().size();
            for (long peerPos : relay.getPeerPositions().toLongArray()) {
                INode peer = getIndexedNode(relay.getDimensionId(), BlockPos.of(peerPos));
                if (peer instanceof LongDistanceRelayNode other
                    && relay.getDimensionId().equals(other.getDimensionId())) {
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
    }

    private void persistRelay(LongDistanceRelayNode relay) {
        if (relay.getGrid() != null) {
            relay.getGrid().markSnapshotDirty();
            markGridDirty(relay.getGrid());
        }
        var world = relay.getWorld();
        if (Functions.isChunkLoaded(world, relay.getPos())) {
            var blockEntity = world.getBlockEntity(relay.getPos());
            if (blockEntity != null) {
                blockEntity.setChanged();
            }
        }
    }

    private void addExplicitRelayCandidates(INode node, ReferenceSet<INode> candidates) {
        if (node instanceof LongDistanceRelayNode relay) {
            for (long peerPos : relay.getPeerPositions()) {
                INode peer = getIndexedNode(relay.getDimensionId(), BlockPos.of(peerPos));
                if (peer != null && peer.isActive() && relay.canLinkTo(peer)) candidates.add(peer);
            }
        }
    }

    @Nullable
    private INode getIndexedNode(String dimId, BlockPos pos) {
        var pMap = posNodes.get(dimId);
        if (pMap == posNodes.defaultReturnValue()) {
            return null;
        }
        return pMap.get(pos.asLong());
    }

    private static boolean isSamePositionNode(INode a, INode b) {
        return a != null && b != null && a.getDimensionId().equals(b.getDimensionId()) && a.getPos().equals(b.getPos());
    }

    private @NotNull ReferenceSet<INode> getLinkedNodesForNode(INode newNode) {
        String dimId = newNode.getDimensionId();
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
                chunksCovered.add(Functions.mergeChunkCoords(cx, cz));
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
        dirtyGrids.remove(grid);
        deleteFileAsync(new File(getSaveFile(), grid.getId().toString() + ".dat"));
    }

    public void onServerStop() {
        LongDistanceRelayInteraction.reset();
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
            dirtyGrids.add(grid);
            DatPersistenceScheduler.INSTANCE.markDirty(DatPersistenceScheduler.Target.NETWORK_GRID);
        }
    }

    public boolean saveGrid() {
        File saveDir = NetworkManager.getSaveFile();
        if (dirtyGrids.isEmpty()) {
            return true;
        }

        boolean success = true;
        List<IGrid> snapshot = new ObjectArrayList<>(dirtyGrids);
        for (IGrid grid : snapshot) {
            try {
                if (tryWriteCompressedNbt(grid.serialize(), new File(saveDir, grid.getId().toString() + ".dat"), "grid " + grid.getId())) {
                    dirtyGrids.remove(grid);
                } else {
                    success = false;
                }
            } catch (Exception e) {
                success = false;
                CirculationFlowNetworks.LOGGER.error("Failed to serialize grid {}", grid.getId(), e);
            }
        }
        return success;
    }

    public void initGrid() {
        var f = getSaveFile();
        var entries = new ObjectArrayList<GridEntry>();
        if (!f.exists() || !f.isDirectory()) {
            EnergyMachineManager.INSTANCE.initGrid(entries);
            ChargingManager.INSTANCE.initGrid(entries);
            init = true;
            return;
        }

        File[] files = f.listFiles(file -> file.isFile() && file.getName().endsWith(".dat"));
        if (files == null || files.length == 0) {
            EnergyMachineManager.INSTANCE.initGrid(entries);
            ChargingManager.INSTANCE.initGrid(entries);
            init = true;
            return;
        }

        for (File file : files) {
            var nbt = tryReadCompressedNbt(file, "grid file " + file.getName());
            if (nbt == null) {
                continue;
            }
            if (!nbt.contains("dim")) continue;
            String dimKey = nbt.getString("dim").orElse("");
            if (dimKey.isEmpty() || !isRegisteredDimension(dimKey)) continue;
            var grid = Grid.deserialize(nbt);
            if (grid == null) continue;
            if (grid.getNodes().isEmpty()) {
                if (file.delete()) {
                    continue;
                }
            }

            String resolvedDimId = resolveGridDimension(grid);
            if (!isRegisteredDimension(resolvedDimId)) {
                CirculationFlowNetworks.LOGGER.warn("Skipping grid {} due to inconsistent or unavailable dimension data", file.getName());
                continue;
            }
            entries.add(new GridEntry(resolvedDimId, grid));
        }

        for (var entry : entries) {
            var grid = entry.grid();
            grids.put(grid.getId(), grid);

            var registered = new ObjectArrayList<INode>();
            boolean collision = false;
            for (INode node : grid.getNodes()) {
                var l = posNodes.get(entry.dimId);
                var p = node.getPos().asLong();
                if (l.containsKey(p)) {
                    collision = true;
                    break;
                }
                activeNodes.add(node);
                registerNodeIndices(entry.dimId, node);
                validationTracker.markPending(entry.dimId, node.getPos());
                registered.add(node);
            }
            if (collision) {
                for (INode node : registered) {
                    activeNodes.remove(node);
                    validationTracker.removePending(entry.dimId, node.getPos());
                    unregisterNodeIndices(entry.dimId, node);
                }
                grids.remove(grid.getId());
                grid.getNodes().clear();
                grid.setHubNode(null);
            }
        }
        EnergyMachineManager.INSTANCE.initGrid(entries);
        ChargingManager.INSTANCE.initGrid(entries);
        validationTracker.mergeEarlyIntoPending();
        init = true;
        validatePendingNodesInLoadedWorlds();
    }

    static final class NodeValidationTracker {
        private final Object2ObjectMap<String, Long2ObjectMap<LongSet>> pending = new Object2ObjectOpenHashMap<>();
        private final Object2ObjectMap<String, LongSet> early = new Object2ObjectOpenHashMap<>();

        {
            pending.defaultReturnValue(Long2ObjectMaps.emptyMap());
        }

        void markEarly(String dimId, BlockPos pos) {
            var positions = early.get(dimId);
            if (positions == null) {
                early.put(dimId, positions = new LongOpenHashSet());
            }
            positions.add(pos.asLong());
        }

        void clearEarly(String dimId, BlockPos pos) {
            var positions = early.get(dimId);
            if (positions != null) {
                positions.remove(pos.asLong());
                if (positions.isEmpty()) {
                    early.remove(dimId);
                }
            }
        }

        void mergeEarlyIntoPending() {
            for (var entry : early.object2ObjectEntrySet()) {
                String dimId = entry.getKey();
                for (long posLong : entry.getValue()) {
                    markPending(dimId, BlockPos.of(posLong));
                }
            }
            early.clear();
        }

        void markPending(String dimId, BlockPos pos) {
            long chunkCoord = Functions.mergeChunkCoords(pos);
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
            positions.add(pos.asLong());
        }

        void removePending(String dimId, BlockPos pos) {
            long posLong = pos.asLong();
            long chunkCoord = Functions.mergeChunkCoords(pos);
            removePendingInternal(dimId, posLong, chunkCoord);
        }

        void removePending(String dimId, long posLong) {
            long chunkCoord = Functions.mergeChunkCoords(BlockPos.of(posLong));
            removePendingInternal(dimId, posLong, chunkCoord);
        }

        private void removePendingInternal(String dimId, long posLong, long chunkCoord) {
            var dimMap = pending.get(dimId);
            if (dimMap == pending.defaultReturnValue()) return;
            var positions = dimMap.get(chunkCoord);
            if (positions == dimMap.defaultReturnValue()) return;
            positions.remove(posLong);
            if (positions.isEmpty()) dimMap.remove(chunkCoord);
            if (dimMap.isEmpty()) pending.remove(dimId);
        }

        void removeIfRegistered(String dimId, BlockPos pos, Long2ReferenceMap<INode> posNodesForDim, INode node) {
            if (node != null && posNodesForDim.get(pos.asLong()) == node) {
                removePending(dimId, pos);
            }
        }

        @Nullable LongSet getChunkPositions(String dimId, long chunkCoord) {
            var dimMap = pending.get(dimId);
            if (dimMap == pending.defaultReturnValue()) return null;
            var positions = dimMap.get(chunkCoord);
            return positions == dimMap.defaultReturnValue() ? null : positions;
        }

        boolean isPendingEmpty() {
            return pending.isEmpty();
        }

        String[] pendingDimensionsSnapshot() {
            // Fastutil entries retain table indices that validation may invalidate by removing dimensions.
            return pending.keySet().toArray(new String[0]);
        }

        LongArrayList pendingChunksSnapshot(String dimId) {
            return new LongArrayList(pending.get(dimId).keySet());
        }

        void batchRemovePending(String dimId, LongArrayList positions) {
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

    record GridEntry(String dimId, IGrid grid) {
    }
}
