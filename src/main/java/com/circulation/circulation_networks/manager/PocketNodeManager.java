package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.api.INodeBlockEntity;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.api.node.NodeType;
import com.circulation.circulation_networks.network.nodes.NodeFactory;
import com.circulation.circulation_networks.packets.PocketNodeRendering;
import com.circulation.circulation_networks.pocket.PocketNodeHost;
import com.circulation.circulation_networks.pocket.PocketNodeHostRules;
import com.circulation.circulation_networks.pocket.PocketNodeRecord;
import com.circulation.circulation_networks.registry.NodeTypes;
import com.circulation.circulation_networks.registry.PocketNodeItems;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.item.ItemStack;

import net.minecraft.util.EnumFacing;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.util.ResourceLocation;

import net.minecraft.entity.item.EntityItem;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.util.Constants;
import net.minecraft.entity.player.EntityPlayerMP;

import org.jetbrains.annotations.Nullable;
import java.io.File;
import java.util.Objects;

public final class PocketNodeManager {

    public static final PocketNodeManager INSTANCE = new PocketNodeManager();
    private final Int2ObjectOpenHashMap<Long2ObjectOpenHashMap<PocketNodeHost>> activeHosts = new Int2ObjectOpenHashMap<>();
    private final PocketNodePendingIndex pendingHosts = new PocketNodePendingIndex();
    private final Int2ObjectMap<Long2ObjectMap<LongSet>> activeChunkIndex = new Int2ObjectOpenHashMap<>();
    private boolean loaded;
    private PocketNodeManager() {
    }

    private static Long2ObjectMap<LongSet> getChunkIndex(Int2ObjectMap<Long2ObjectMap<LongSet>> index, int dimId) {
        return index.computeIfAbsent(dimId, ignored -> new Long2ObjectOpenHashMap<>());
    }

    private static void indexChunkPosition(Long2ObjectMap<LongSet> chunkMap, long chunkCoord, long posLong) {
        LongSet positions = chunkMap.get(chunkCoord);
        if (positions == null) {
            positions = new LongOpenHashSet();
            chunkMap.put(chunkCoord, positions);
        }
        positions.add(posLong);
    }

    private static void unindexChunkPosition(@Nullable Long2ObjectMap<LongSet> chunkMap, long chunkCoord, long posLong) {
        if (chunkMap == null) {
            return;
        }
        LongSet positions = chunkMap.get(chunkCoord);
        if (positions == null) {
            return;
        }
        positions.remove(posLong);
        if (positions.isEmpty()) {
            chunkMap.remove(chunkCoord);
        }
    }

    private static @Nullable LongSet getChunkPositions(@Nullable Long2ObjectMap<LongSet> chunkMap, long chunkCoord) {
        return chunkMap == null ? null : chunkMap.get(chunkCoord);
    }

    private static boolean shouldDiscardPendingRecord(World world, PocketNodeRecord record, INode node, NetworkManager.AddNodeResult addResult) {
        if (!node.isActive()) {
            return true;
        }
        if ((world.getChunkProvider().getLoadedChunk(record.pos().getX() >> 4, record.pos().getZ() >> 4) != null) && resolveValidatedRecord(world, record) == null) {
            return true;
        }
        return addResult.getStatus() == NetworkManager.AddNodeResult.Status.HUB_CONFLICT;
    }

    private static boolean canAdoptLoadedPocketNode(World world, PocketNodeRecord record, INode node) {
        if (node == null || !node.isActive()) {
            return false;
        }
        if (node.getNodeType() != record.nodeType()) {
            return false;
        }
        return resolveValidatedRecord(world, record) != null && isRecoverablePocketNode(world, node);
    }

    private static boolean isRecoverablePocketNode(World world, INode node) {
        if (world == null || node == null || !node.getNodeType().allowsPocketNode()) {
            return false;
        }
        BlockPos pos = node.getPos();
        if (!(world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) != null) || getCurrentHostBlockId(world, pos) == null) {
            return false;
        }
        return API.getNodeAt(world, pos) == node;
    }

    @Nullable
    private static EnumFacing inferAttachmentFace(World world, BlockPos pos) {
        if (world == null || !(world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) != null)) {
            return null;
        }
        for (EnumFacing face : EnumFacing.VALUES) {
            BlockPos adjacentPos = pos.offset(face);
            if (!(world.getChunkProvider().getLoadedChunk(adjacentPos.getX() >> 4, adjacentPos.getZ() >> 4) != null)) {
                continue;
            }
            var adjacentState = world.getBlockState(adjacentPos);
            if (adjacentState.getBlock().isAir(adjacentState, world, adjacentPos)) {
                return face;
            }
        }
        return EnumFacing.UP;
    }


    private static boolean hasHostBlock(World world, BlockPos pos) {
        return getCurrentHostBlockId(world, pos) != null;
    }

    private static boolean isAirBlock(World world, BlockPos pos) {
        if (!(world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) != null)) {
            return false;
        }
        var state = world.getBlockState(pos);
        return state.getBlock().isAir(state, world, pos);
    }

    private static boolean hasNodeBlockEntity(World world, BlockPos pos) {
        return (world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) != null) && world.getTileEntity(pos) instanceof INodeBlockEntity;
    }

    private static @Nullable String getCurrentHostBlockId(World world, BlockPos pos) {
        if (!(world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) != null)) {
            return null;
        }
        var state = world.getBlockState(pos);
        if (state.getBlock().isAir(state, world, pos) || world.getTileEntity(pos) instanceof INodeBlockEntity) {
            return null;
        }
        ResourceLocation registryName = state.getBlock().getRegistryName();
        return registryName == null ? null : registryName.toString();
    }

    private static @Nullable PocketNodeRecord resolveValidatedRecord(World world, PocketNodeRecord record) {
        if (!(world.getChunkProvider().getLoadedChunk(record.pos().getX() >> 4, record.pos().getZ() >> 4) != null)) {
            return record;
        }
        boolean isAir = isAirBlock(world, record.pos());
        boolean hasNodeBlockEntity = hasNodeBlockEntity(world, record.pos());
        String currentHostBlockId = getCurrentHostBlockId(world, record.pos());
        String resolvedHostBlockId = PocketNodeHostRules.resolveHostBlockId(record.hostBlockId(), currentHostBlockId, isAir, hasNodeBlockEntity);
        if (!PocketNodeHostRules.isHostStateValid(resolvedHostBlockId, currentHostBlockId, isAir, hasNodeBlockEntity)) {
            return null;
        }
        if (Objects.equals(resolvedHostBlockId, record.hostBlockId())) {
            return record;
        }
        return record.withHostBlockId(resolvedHostBlockId);
    }

    public void load() {
        if (loaded) {
            return;
        }

        clearState();
        loaded = true;

        File saveFile = getSaveFile();
        if (!saveFile.exists()) {
            return;
        }

        NBTTagCompound nbt = DatFileStore.read(saveFile, "pocket node save");

        if (nbt == null) {
            return;
        }

        NBTTagList nodes = nbt.getTagList("nodes", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < nodes.tagCount(); i++) {
            PocketNodeRecord record = PocketNodeRecord.deserialize(nodes.getCompoundTagAt(i));

            if (record != null) {
                putPending(record);
            }
        }

        pendingHosts.retryLoaded(this::isActivationChunkLoaded, record -> tryActivate(record, true));

        recoverPocketHostsFromLoadedNodes();
    }

    public boolean save() {
        DatPersistenceScheduler saves = DatPersistenceScheduler.INSTANCE;
        DatPersistenceScheduler.Target target = DatPersistenceScheduler.Target.POCKET_NODE;
        if (!loaded || (!saves.dirty(target) && activeHosts.isEmpty() && pendingHosts.isEmpty())) {
            return true;
        }

        long revision = saves.revision(target);
        File saveFile = getSaveFile();
        NBTTagCompound nbt = new NBTTagCompound();
        NBTTagList list = new NBTTagList();

        var dimensions = activeHosts.int2ObjectEntrySet().fastIterator();
        while (dimensions.hasNext()) {
            var hosts = dimensions.next().getValue().long2ObjectEntrySet().fastIterator();
            while (hosts.hasNext()) {
                PocketNodeHost host = hosts.next().getValue();
                list.appendTag(host.toRecord().serialize());
            }
        }
        pendingHosts.forEach(record -> list.appendTag(record.serialize()));

        nbt.setTag("nodes", list);

        saves.save(target, revision, saveFile, nbt);
        return true;
    }

    public void onServerStop() {
        clearState();
        loaded = false;
    }

    public void markDirty() {
        if (loaded) {
            DatPersistenceScheduler.INSTANCE.markDirty(DatPersistenceScheduler.Target.POCKET_NODE);
        }
    }

    public void onChunkLoad(World world, int chunkX, int chunkZ) {
        if (!loaded || world.isRemote) {
            return;
        }
        int dimId = (world.provider.getDimension());
        long chunkCoord = ChunkCoordUtils.mergeChunkCoords(chunkX, chunkZ);

        LongSet activePositions = getChunkPositions(activeChunkIndex.get(dimId), chunkCoord);
        if (activePositions != null && !activePositions.isEmpty()) {
            Long2ObjectMap<PocketNodeHost> activeDimMap = activeHosts.get(dimId);
            // Validating one host may load another chunk. Only populated chunks need a snapshot.
            for (long posLong : activePositions.toLongArray()) {
                PocketNodeHost host = activeDimMap == null ? null : activeDimMap.get(posLong);
                if (host == null) {
                    continue;
                }
                PocketNodeRecord resolvedRecord = resolveValidatedRecord(world, host.record());
                if (activeHosts.get(dimId) != activeDimMap || activeDimMap.get(posLong) != host) continue;
                if (resolvedRecord == null) {
                    removeActiveHost(dimId, posLong);
                    NetworkManager.INSTANCE.removeNode(host.node());
                    syncRemove(dimId, host.record().pos());
                    markDirty();
                    continue;
                }
                if (resolvedRecord != host.record()) {
                    activeDimMap.put(posLong, new PocketNodeHost(resolvedRecord, host.node()));
                    markDirty();
                }
            }
        }

        pendingHosts.retryChunk(dimId, chunkCoord, record -> tryActivate(record, true));
    }

    private boolean isActivationChunkLoaded(PocketNodeRecord record) {
        var world = (DimensionManager.getWorld((record.dimensionId())));
        return world != null && (world.getChunkProvider().getLoadedChunk(record.pos().getX() >> 4, record.pos().getZ() >> 4) != null);
    }

    public RegisterPocketNodeResult registerPocketNodeDetailed(World world, BlockPos pos, NodeType<?> nodeType, @Nullable EnumFacing attachmentFace, @Nullable String customName) {
        if (world.isRemote || nodeType == null || !nodeType.allowsPocketNode() || NodeTypes.getById(nodeType.id()) != nodeType) {
            return RegisterPocketNodeResult.FAILED;
        }

        int dimId = (world.provider.getDimension());
        long posLong = pos.toLong();
        if (hasActiveHost(dimId, posLong) || pendingHosts.contains(dimId, posLong)) {
            return RegisterPocketNodeResult.OCCUPIED;
        }
        if (API.getNodeAt(world, pos) != null) {
            return RegisterPocketNodeResult.OCCUPIED;
        }
        if (!(world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) != null) || !hasHostBlock(world, pos)) {
            return RegisterPocketNodeResult.FAILED;
        }

        String hostBlockId = getCurrentHostBlockId(world, pos);
        if (hostBlockId == null) {
            return RegisterPocketNodeResult.FAILED;
        }

        PocketNodeRecord record = new PocketNodeRecord(dimId, pos, nodeType, attachmentFace, customName, hostBlockId);
        RegisterPocketNodeResult activated = tryActivate(record, false);
        if (activated.isSuccess()) {
            markDirty();
            syncAdd(record);
        }
        return activated;
    }

    public boolean removePocketNode(World world, BlockPos pos, boolean dropItem) {
        if (!loaded) {
            return false;
        }
        int dimId = (world.provider.getDimension());
        long posLong = pos.toLong();
        PocketNodeHost activeHost = removeActiveHost(dimId, posLong);
        if (activeHost != null) {
            NetworkManager.INSTANCE.removeNode(activeHost.node());
            if (dropItem) {
                dropItem(world, activeHost.record());
            }
            syncRemove(dimId, pos);
            markDirty();
            return true;
        }
        PocketNodeRecord pendingRecord = removePending(dimId, posLong);
        if (pendingRecord != null) {
            if (dropItem) {
                dropItem(world, pendingRecord);
            }
            syncRemove(dimId, pos);
            markDirty();
            return true;
        }
        return false;
    }

    public void onHostBlockBroken(World world, BlockPos pos) {
        if (!loaded || world.isRemote) {
            return;
        }
        onHostBlockStateChanged(world, pos);
    }

    public void onHostBlockStateChanged(World world, BlockPos pos) {
        if (!loaded || world.isRemote) {
            return;
        }
        if (world instanceof WorldServer server && !server.isCallingFromMinecraftThread()) {
            BlockPos immutable = pos.toImmutable();
            server.addScheduledTask(() -> {
                if (net.minecraftforge.common.DimensionManager.getWorld(server.provider.getDimension()) == server
                    && server.isBlockLoaded(immutable)) onHostBlockStateChanged(server, immutable);
            });
            return;
        }
        // Every server-side block-state change reaches here, even without pocket nodes.
        if (activeHosts.isEmpty() && pendingHosts.isEmpty()) {
            return;
        }
        if (NetworkManager.INSTANCE.deferringMutations()) {
            BlockPos immutable = pos.toImmutable();
            NetworkManager.INSTANCE.deferMutation(() -> {
                if (world.isBlockLoaded(immutable)) onHostBlockStateChanged(world, immutable);
            });
            return;
        }
        int dimId = (world.provider.getDimension());
        long posLong = pos.toLong();

        Long2ObjectMap<PocketNodeHost> activeDimMap = activeHosts.get(dimId);
        PocketNodeHost activeHost = activeDimMap == null ? null : activeDimMap.get(posLong);
        if (activeHost != null) {
            PocketNodeRecord resolvedRecord = resolveValidatedRecord(world, activeHost.record());
            if (resolvedRecord == null) {
                removePocketNode(world, pos, true);
                return;
            }
            if (resolvedRecord != activeHost.record()) {
                activeDimMap.put(posLong, new PocketNodeHost(resolvedRecord, activeHost.node()));
                markDirty();
            }
        }

        PocketNodeRecord pendingRecord = pendingHosts.get(dimId, posLong);
        if (pendingRecord == null) {
            return;
        }
        PocketNodeRecord resolvedPendingRecord = resolveValidatedRecord(world, pendingRecord);
        if (resolvedPendingRecord == null) {
            removePending(dimId, posLong);
            markDirty();
            return;
        }
        if (resolvedPendingRecord != pendingRecord) {
            pendingHosts.put(resolvedPendingRecord);
            markDirty();
        }
    }

    public ObjectList<PocketNodeRecord> getActiveRecords(int dimId) {
        ObjectList<PocketNodeRecord> result = new ObjectArrayList<>();
        Long2ObjectMap<PocketNodeHost> dimMap = activeHosts.get(dimId);
        if (dimMap == null) {
            return result;
        }
        for (var host : dimMap.values()) {
            result.add(host.toRecord());
        }
        return result;
    }

    public boolean isActivePocketNode(World world, BlockPos pos, @Nullable NodeType<?> nodeType) {
        if (!loaded || world == null || world.isRemote) {
            return false;
        }
        return isActivePocketNode((world.provider.getDimension()), pos, nodeType);
    }

    public boolean isActivePocketNode(int dimId, BlockPos pos, @Nullable NodeType<?> nodeType) {
        if (!loaded || pos == null) {
            return false;
        }
        Long2ObjectMap<PocketNodeHost> dimMap = activeHosts.get(dimId);
        if (dimMap == null) {
            return false;
        }
        PocketNodeHost host = dimMap.get(pos.toLong());
        if (host == null) {
            return false;
        }
        return nodeType == null || host.record().nodeType() == nodeType;
    }

    private RegisterPocketNodeResult tryActivate(PocketNodeRecord record, boolean dropItemOnConflict) {
        var world = (DimensionManager.getWorld((record.dimensionId())));
        if (world == null) {
            return RegisterPocketNodeResult.FAILED;
        }

        // Startup restore must not turn a pending pocket node into a synchronous chunk load.
        // The existing chunk-load callback retries records indexed by their host chunk.
        if (!(world.getChunkProvider().getLoadedChunk(record.pos().getX() >> 4, record.pos().getZ() >> 4) != null)) {
            return RegisterPocketNodeResult.FAILED;
        }

        int dimId = record.dimensionId();
        long posLong = record.pos().toLong();

        PocketNodeRecord resolvedRecord = resolveValidatedRecord(world, record);
        if (resolvedRecord == null) {
            removePending(dimId, posLong);
            markDirty();
            return RegisterPocketNodeResult.FAILED;
        }
        record = resolvedRecord;

        INode mappedNode = API.getNodeAt(world, record.pos());
        if (mappedNode != null) {
            if (canAdoptLoadedPocketNode(world, record, mappedNode)) {
                removePending(dimId, posLong);
                putActive(new PocketNodeHost(record, mappedNode));
                markDirty();
                return RegisterPocketNodeResult.SUCCESS;
            }
            removePending(dimId, posLong);
            markDirty();
            return RegisterPocketNodeResult.OCCUPIED;
        }

        INode node;
        try {
            node = NodeFactory.createNode(record.nodeType(), record.createNodeContext(world));
        } catch (IllegalArgumentException ex) {
            removePending(dimId, posLong);
            markDirty();
            CirculationFlowNetworks.LOGGER.warn(
                "Skipping legacy pocket node record with unsupported type={} pos={} dim={}",
                record.nodeType().id(),
                record.pos(),
                record.dimensionId(),
                ex
            );
            return RegisterPocketNodeResult.FAILED;
        }
        if (record.customName() != null) {
            node.setCustomName(record.customName());
        }
        node.setActive(true);
        NetworkManager.AddNodeResult addResult = NetworkManager.INSTANCE.addNode(node);
        if (!addResult.isSuccess()) {
            node.setActive(false);
            if (shouldDiscardPendingRecord(world, record, node, addResult)) {
                removePending(dimId, posLong);
                if (dropItemOnConflict
                    && addResult.getStatus() == NetworkManager.AddNodeResult.Status.HUB_CONFLICT
                    && (world.getChunkProvider().getLoadedChunk(record.pos().getX() >> 4, record.pos().getZ() >> 4) != null)) {
                    dropItem(world, record);
                }
                markDirty();
            }
            CirculationFlowNetworks.LOGGER.warn(
                "Failed to activate pocket node type={} pos={} dim={} status={}",
                record.nodeType().id(),
                record.pos(),
                record.dimensionId(),
                addResult.getStatus()
            );
            return addResult.getStatus() == NetworkManager.AddNodeResult.Status.HUB_CONFLICT
                ? RegisterPocketNodeResult.HUB_CONFLICT
                : RegisterPocketNodeResult.FAILED;
        }
        removePending(dimId, posLong);
        putActive(new PocketNodeHost(record, node));
        return RegisterPocketNodeResult.SUCCESS;
    }

    private void putActive(PocketNodeHost host) {
        int dimId = host.record().dimensionId();
        long posLong = host.record().pos().toLong();
        long chunkCoord = ChunkCoordUtils.mergeChunkCoords(host.record().pos());
        getActiveDimMap(dimId).put(posLong, host);
        indexChunkPosition(getChunkIndex(activeChunkIndex, dimId), chunkCoord, posLong);
    }

    private @Nullable PocketNodeHost removeActiveHost(int dimId, long posLong) {
        Long2ObjectMap<PocketNodeHost> dimMap = activeHosts.get(dimId);
        if (dimMap == null) {
            return null;
        }
        PocketNodeHost removed = dimMap.remove(posLong);
        if (removed != null) {
            unindexChunkPosition(activeChunkIndex.get(dimId), ChunkCoordUtils.mergeChunkCoords(removed.record().pos()), posLong);
            if (dimMap.isEmpty()) {
                activeHosts.remove(dimId);
                activeChunkIndex.remove(dimId);
            }
        }
        return removed;
    }

    private void putPending(PocketNodeRecord record) {
        pendingHosts.put(record);
    }

    private @Nullable PocketNodeRecord removePending(int dimId, long posLong) {
        return pendingHosts.remove(dimId, posLong);
    }

    private Long2ObjectMap<PocketNodeHost> getActiveDimMap(int dimId) {
        return activeHosts.computeIfAbsent(dimId, ignored -> new Long2ObjectOpenHashMap<>());
    }

    private boolean hasActiveHost(int dimId, long posLong) {
        Long2ObjectMap<PocketNodeHost> dimMap = activeHosts.get(dimId);
        return dimMap != null && dimMap.containsKey(posLong);
    }

    private void dropItem(World world, PocketNodeRecord record) {
        ItemStack stack = PocketNodeItems.createStack(record.nodeType());
        if (stack.isEmpty()) {
            return;
        }
        double x = record.pos().getX() + 0.5D;
        double y = record.pos().getY() + 0.5D;
        double z = record.pos().getZ() + 0.5D;

        world.spawnEntity(new EntityItem(world, x, y, z, stack));

    }

    private void syncAdd(PocketNodeRecord record) {
        syncToDimensionPlayers(record.dimensionId(), new PocketNodeRendering(record));
    }

    private void syncRemove(int dimId, BlockPos pos) {
        syncToDimensionPlayers(dimId, new PocketNodeRendering(dimId, pos));
    }

    private void syncToDimensionPlayers(int dimId, PocketNodeRendering packet) {
        var world = (DimensionManager.getWorld((dimId)));
        if (world == null) {
            return;
        }

        for (var player : world.playerEntities) {
            if (player instanceof EntityPlayerMP serverPlayer) {
                CirculationFlowNetworks.sendToPlayer(packet, serverPlayer);
            }
        }

    }

    private void recoverPocketHostsFromLoadedNodes() {
        for (INode node : new ObjectArrayList<>(NetworkManager.INSTANCE.getActiveNodes())) {
            var world = node.getWorld();
            if (world == null || world.isRemote || !isRecoverablePocketNode(world, node)) {
                continue;
            }
            int dimId = (world.provider.getDimension());
            long posLong = node.getPos().toLong();
            if (hasActiveHost(dimId, posLong) || pendingHosts.contains(dimId, posLong)) {
                continue;
            }
            PocketNodeRecord record = new PocketNodeRecord(
                dimId,
                node.getPos(),
                node.getNodeType(),
                inferAttachmentFace(world, node.getPos()),
                node.getCustomName(),
                getCurrentHostBlockId(world, node.getPos())
            );
            putActive(new PocketNodeHost(record, node));
            markDirty();
            CirculationFlowNetworks.LOGGER.warn(
                "Recovered pocket node state from loaded grid node type={} pos={} dim={}",
                node.getNodeType().id(),
                node.getPos(),
                dimId
            );
        }
    }

    private void clearState() {
        activeHosts.clear();
        pendingHosts.clear();
        activeChunkIndex.clear();
    }

    private File getSaveFile() {
        return new File(NetworkManager.getSaveFile(), "PocketNodes.dat");
    }

    public enum RegisterPocketNodeResult {
        SUCCESS,
        OCCUPIED,
        HUB_CONFLICT,
        FAILED;

        public boolean isSuccess() {
            return this == SUCCESS;
        }
    }
}
