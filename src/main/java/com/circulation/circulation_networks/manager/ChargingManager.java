package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.hub.HubPermissionLevel;
import com.circulation.circulation_networks.api.node.IChargingNode;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.network.hub.HubCapabilitys;
import com.circulation.circulation_networks.network.nodes.HubNode;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrays;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import it.unimi.dsi.fastutil.objects.ReferenceSets;

import baubles.api.BaublesApi;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.ItemStack;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.Optional;

import net.minecraft.server.MinecraftServer;

import org.jetbrains.annotations.Nullable;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static com.circulation.circulation_networks.manager.EnergyScheduler.transferEnergy;

public final class ChargingManager {

    public static final ChargingManager INSTANCE = new ChargingManager();

    /** Built-in managers that fully reset their item handlers on unbind. */
    public interface ReusableItemManager extends IEnergyHandlerManager {}

    private static final class Accessories {
        private static final boolean LOADED = Loader.isModLoaded("baubles");
    }

    private static final byte CHARGE_PREF_INVENTORY = 0x01;
    private static final byte CHARGE_PREF_HOTBAR = 0x02;
    private static final byte CHARGE_PREF_MAIN_HAND = 0x04;
    private static final byte CHARGE_PREF_OFF_HAND = 0x08;
    private static final byte CHARGE_PREF_ARMOR = 0x10;
    private static final byte CHARGE_PREF_ACCESSORY = 0x20;
    private static final byte CHARGE_PREF_ALL = 0b00111111;
    private final Int2ObjectMap<Long2ObjectMap<ReferenceSet<IChargingNode>>> scopeNode = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectMap<Object2ObjectMap<IChargingNode, LongSet>> nodeScope = new Int2ObjectOpenHashMap<>();
    private final ReferenceSet<IHubNode> dimensionalHubs = new ReferenceOpenHashSet<>();
    private final Int2ObjectMap<ReferenceSet<IHubNode>> wideAreaHubs = new Int2ObjectOpenHashMap<>();
    private static final Comparator<Object> BY_GRID = (left, right) ->
        Integer.compare(((ChargeTargets) left).gridOrder, ((ChargeTargets) right).gridOrder);
    private final ObjectArrayList<RoutingGroup> activeChargingGroups = new ObjectArrayList<>();
    private Object[] chargeOrderScratch = ObjectArrays.EMPTY_ARRAY;
    private int[] gridOffsets = IntArrays.EMPTY_ARRAY;
    private final Object2ObjectOpenHashMap<UUID, PlayerChargeState> playerStates = new Object2ObjectOpenHashMap<>();
    private final ObjectArrayList<PlayerChargeState> activePlayerStates = new ObjectArrayList<>();
    private final ObjectOpenHashSet<UUID> onlinePlayerIdsScratch = new ObjectOpenHashSet<>();
    private long onlinePlayersVersion = Long.MIN_VALUE;

    @Optional.Method(modid = "baubles")
    private static void collectAccessory(ChargeTargets targets, EntityPlayer player, int base) {
        var accessories = BaublesApi.getBaublesHandler(player);
        for (int i = 0, n = accessories.getSlots(); i < n; ++i) {
            targets.collect(base + i, accessories.getStackInSlot(i));
        }
    }

    private static void collectChargeablesForGrid(EntityPlayer player, PlayerChargeState state,
                                                    ChargeTargets targets, byte preferences) {
        int slots = state.inventory.size();
        if ((preferences & CHARGE_PREF_INVENTORY) != 0) {
            for (int i = 9; i < slots; ++i) targets.collect(i, state.inventory.get(i));
        }
        if ((preferences & CHARGE_PREF_OFF_HAND) != 0) targets.collect(slots, player.getHeldItemOffhand());
        if ((preferences & CHARGE_PREF_HOTBAR) != 0) {
            for (int i = 0, n = Math.min(9, slots); i < n; ++i) targets.collect(i, state.inventory.get(i));
        } else if ((preferences & CHARGE_PREF_MAIN_HAND) != 0) {
            targets.collect(player.inventory.currentItem, player.getHeldItemMainhand());
        }
        if ((preferences & CHARGE_PREF_ARMOR) != 0) {
            for (int i = 0, n = state.armor.size(); i < n; ++i) targets.collect(slots + 1 + i, state.armor.get(i));
        }
        if ((preferences & CHARGE_PREF_ACCESSORY) != 0 && Accessories.LOADED) {
            collectAccessory(targets, player, slots + 1 + state.armor.size());
        }
    }

    private static byte resolveChargingPreferenceMask(IGrid grid, EntityPlayer player) {
        var hubNode = grid.getHubNode();
        if (hubNode == null) {
            return CHARGE_PREF_ALL;
        }

        if (hubNode.getChannelId().equals(HubNode.EMPTY)) {
            var owner = hubNode.getOwner();
            if (owner != null && !owner.equals(player.getUniqueID())) {
                return 0;
            }
        }

        if (hubNode.getPermissionLevel(player.getUniqueID()) == HubPermissionLevel.NONE) {
            return 0;
        }

        return hubNode.getChargingPreference(player.getUniqueID()).toByte();
    }

    void queueTargets(IGrid grid, ChargeTargets target) {
        GridParticipantIndex index = GridParticipantIndex.of(grid);
        RoutingGroup group = index.group;
        ObjectArrayList<ChargeTargets> targets = group.chargeTargets;
        if (targets == null) group.chargeTargets = targets = new ObjectArrayList<>(1);
        target.gridOrder = index.groupIndex;
        if (targets.isEmpty()) {
            activeChargingGroups.add(group);
        } else if (targets.get(targets.size() - 1).gridOrder > target.gridOrder) {
            group.needsChargeOrdering = true;
        }
        targets.add(target);
    }

    void transferEnergyToTargets(long epoch) {
        Object[] groups = activeChargingGroups.elements();
        for (int i = 0, n = activeChargingGroups.size(); i < n; ++i) {
            RoutingGroup group = (RoutingGroup) groups[i];
            if (group.routingEpoch() != epoch || !group.beginChargingEpoch(epoch)) continue;
            try {
                ObjectArrayList<ChargeTargets> targets = group.chargeTargets;
                if (group.needsChargeOrdering) orderByGrid(targets, group.gridCount());
                long startNanos = System.nanoTime();
                transferEnergy(group.send(), targets, EnergyMachineManager.Status.EXTRACT, epoch);
                transferEnergy(group.storage(), targets, EnergyMachineManager.Status.EXTRACT, epoch);
                EnergyMachineManager.recordDistributedChannelTickTimeNanos(group, System.nanoTime() - startNanos);
            } catch (RuntimeException exception) {
                CirculationFlowNetworks.LOGGER.error("Charging transfer failed for group containing grid {}",
                    group.gridAt(0).getId(), exception);
            }
        }
    }

    // A stable sort preserves player order within a grid. A single grid or ordered input needs no copy.
    private void orderByGrid(ObjectArrayList<ChargeTargets> targets, int gridCount) {
        int size = targets.size();
        Object[] data = targets.elements();
        if (chargeOrderScratch.length < size) chargeOrderScratch = ObjectArrays.grow(chargeOrderScratch, size, 0);
        System.arraycopy(data, 0, chargeOrderScratch, 0, size);
        try {
            if (gridCount > size) {
                // A few players may be on a channel with thousands of inactive grids.
                ObjectArrays.mergeSort(data, 0, size, BY_GRID, chargeOrderScratch);
            } else {
                // Dense channel. Count offsets instead of comparing every pair of sorted runs.
                if (gridOffsets.length < gridCount) gridOffsets = IntArrays.grow(gridOffsets, gridCount, 0);
                Arrays.fill(gridOffsets, 0, gridCount, 0);
                for (int i = 0; i < size; ++i) ++gridOffsets[((ChargeTargets) data[i]).gridOrder];
                for (int i = 1; i < gridCount; ++i) gridOffsets[i] += gridOffsets[i - 1];
                for (int i = size - 1; i >= 0; --i) {
                    ChargeTargets target = (ChargeTargets) chargeOrderScratch[i];
                    data[--gridOffsets[target.gridOrder]] = target;
                }
            }
        } finally {
            Arrays.fill(chargeOrderScratch, 0, size, null);
        }
    }

    static ChargingPluginScope getChargingPluginScope(IHubNode hub) {
        Boolean dimensional = hub.getPluginCapabilityData(HubCapabilitys.CHARGE_CAPABILITY);
        if (dimensional == null) {
            return ChargingPluginScope.NONE;
        }
        return dimensional ? ChargingPluginScope.DIMENSIONAL : ChargingPluginScope.WIDE_AREA;
    }

    @Nullable
    private static HubMetadata getHubMetadata(@Nullable IGrid grid) {
        if (grid == null) {
            return null;
        }
        IHubNode hubNode = grid.getHubNode();
        return hubNode != null ? hubNode.getHubData() : null;
    }

    void onServerTick(MinecraftServer server, long epoch) {
        var players = server.getPlayerList().getPlayers();
        long version = HubChannelManager.INSTANCE.getOnlinePlayersVersion();
        if (onlinePlayersVersion != version || activePlayerStates.size() != players.size()) {
            refreshPlayerStates(server, version);
        }
        try {
            for (int i = 0; i < players.size(); i++) {
                var player = players.get(i);
                PlayerChargeState playerState = activePlayerStates.get(i);
                if (!player.getUniqueID().equals(playerState.playerId)) {
                    refreshPlayerStates(server, version);
                    playerState = activePlayerStates.get(i);
                }
                playerState.prepare(player);
                try {
                    collectPlayerChargeTargets(player, playerState);
                } catch (RuntimeException exception) {
                    CirculationFlowNetworks.LOGGER.error("Charging target collection failed for player {}",
                        player.getUniqueID(), exception);
                }
            }
            collectDimensionalChargeTargets();
            transferEnergyToTargets(epoch);
        } finally {
            recycleChargeTargets();
            for (int i = 0; i < activePlayerStates.size(); i++) {
                activePlayerStates.get(i).clear();
            }
        }
    }

    private void refreshPlayerStates(MinecraftServer server, long version) {
        onlinePlayerIdsScratch.clear();
        activePlayerStates.clear();
        var players = server.getPlayerList().getPlayers();
        for (int i = 0; i < players.size(); i++) {
            var player = players.get(i);
            UUID playerId = player.getUniqueID();
            onlinePlayerIdsScratch.add(playerId);
            PlayerChargeState state = playerStates.get(playerId);
            if (state == null) {
                state = new PlayerChargeState(player);
                playerStates.put(playerId, state);
            }
            activePlayerStates.add(state);
        }
        releaseOfflinePlayerStates();
        onlinePlayersVersion = version;
    }

    private void collectDimensionalChargeTargets() {
        if (activePlayerStates.isEmpty() || dimensionalHubs.isEmpty()) return;
        for (IHubNode hub : dimensionalHubs) {
            IGrid grid = hub.getGrid();
            if (grid != null && grid.getHubNode() == hub && hub.isActive()) {
                collectDimensionalChargeTargetsForGrid(grid);
            }
        }
    }

    private void collectDimensionalChargeTargetsForGrid(IGrid grid) {
        if (!canSupplyCharge(grid)) {
            return;
        }
        Object[] players = activePlayerStates.elements();
        for (int i = 0, n = activePlayerStates.size(); i < n; ++i) {
            PlayerChargeState state = (PlayerChargeState) players[i];
            if (state.reachableGrids.contains(grid)) continue;
            // collectGridChargeTargets checks the current hub's permissions before inspecting any slots.
            collectGridChargeTargets(grid, state.player, state);
        }
    }

    private void collectPlayerChargeTargets(EntityPlayer player,
                                            PlayerChargeState playerState) {
        var reachableGrids = playerState.reachableGrids;

        var map = scopeNode.get(player.dimension);
        if (map != null && !map.isEmpty()) {
            var pos = player.getPosition();
            var nodeSet = map.get(ChunkCoordUtils.mergeChunkCoords(pos));
            if (nodeSet != null && !nodeSet.isEmpty()) {
                for (var node : nodeSet) {
                    if (!node.chargingScopeCheck(pos)) continue;
                    var grid = node.getGrid();
                    if (grid != null && canSupplyCharge(grid)) {
                        reachableGrids.add(grid);
                    }
                }
            }
        }

        var wideHubs = wideAreaHubs.get(player.dimension);
        if (wideHubs != null) {
            for (var hub : wideHubs) {
                if (!hub.isActive()) continue;
                var grid = hub.getGrid();
                if (grid == null || reachableGrids.contains(grid) || !canSupplyCharge(grid)) continue;
                if (hub.getPermissionLevel(player.getUniqueID()) == HubPermissionLevel.NONE) continue;
                reachableGrids.add(grid);
            }
        }

        if (reachableGrids.isEmpty()) {
            return;
        }

        for (var grid : reachableGrids) {
            collectGridChargeTargets(grid, player, playerState);
        }
    }

    private static boolean canSupplyCharge(IGrid grid) {
        RoutingGroup group = GridParticipantIndex.of(grid).group;
        return group.isRoutingActive() && (!group.send().isEmpty() || !group.storage().isEmpty());
    }

    private void collectGridChargeTargets(IGrid grid, EntityPlayer player, PlayerChargeState state) {
        byte preferences = resolveChargingPreferenceMask(grid, player);
        if (preferences == 0) return;
        ChargeTargets targets = state.nextTargets();
        targets.metadata = getHubMetadata(grid);
        collectChargeablesForGrid(player, state, targets, preferences);
        if (targets.count > 0) queueTargets(grid, targets);
    }

    void recycleChargeTargets() {
        Object[] groups = activeChargingGroups.elements();
        for (int i = 0, n = activeChargingGroups.size(); i < n; ++i) {
            RoutingGroup group = (RoutingGroup) groups[i];
            group.chargeTargets.clear();
            group.needsChargeOrdering = false;
        }
        activeChargingGroups.clear();
    }

    private void releaseOfflinePlayerStates() {
        for (var iterator = playerStates.object2ObjectEntrySet().fastIterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            if (onlinePlayerIdsScratch.contains(entry.getKey())) {
                continue;
            }
            entry.getValue().clearAndRelease();
            iterator.remove();
        }
    }

    public void addNode(INode node) {
        if (!(node instanceof IChargingNode chargingNode)) {
            return;
        }

        int nodeX = chargingNode.getPos().getX();
        int nodeZ = chargingNode.getPos().getZ();
        int range = (int) chargingNode.getChargingScope();
        int minChunkX = (nodeX - range) >> 4;
        int maxChunkX = (nodeX + range) >> 4;
        int minChunkZ = (nodeZ - range) >> 4;
        int maxChunkZ = (nodeZ + range) >> 4;

        int dimId = (node.getDimensionId());

        Long2ObjectMap<ReferenceSet<IChargingNode>> dimScopeMap = scopeNode.get(dimId);
        if (dimScopeMap == null) {
            dimScopeMap = new Long2ObjectOpenHashMap<>();
            dimScopeMap.defaultReturnValue(ReferenceSets.emptySet());
            scopeNode.put(dimId, dimScopeMap);
        }

        LongSet coveredChunks = new LongOpenHashSet();
        for (int cx = minChunkX; cx <= maxChunkX; ++cx) {
            for (int cz = minChunkZ; cz <= maxChunkZ; ++cz) {
                long chunkCoord = ChunkCoordUtils.mergeChunkCoords(cx, cz);
                coveredChunks.add(chunkCoord);

                ReferenceSet<IChargingNode> chunkNodeSet = dimScopeMap.get(chunkCoord);
                if (chunkNodeSet == dimScopeMap.defaultReturnValue()) {
                    chunkNodeSet = new ReferenceOpenHashSet<>();
                    dimScopeMap.put(chunkCoord, chunkNodeSet);
                }
                chunkNodeSet.add(chargingNode);
            }
        }

        Object2ObjectMap<IChargingNode, LongSet> dimNodeScopeMap = nodeScope.get(dimId);
        if (dimNodeScopeMap == null) {
            dimNodeScopeMap = new Object2ObjectOpenHashMap<>();
            nodeScope.put(dimId, dimNodeScopeMap);
        }
        dimNodeScopeMap.put(chargingNode, LongSets.unmodifiable(coveredChunks));

        if (chargingNode instanceof IHubNode hubNode) {
            var scope = getChargingPluginScope(hubNode);
            if (scope == ChargingPluginScope.WIDE_AREA || scope == ChargingPluginScope.DIMENSIONAL) {
                addWideAreaHub(hubNode, dimId, scope);
            }
        }
    }

    public void removeNode(INode node) {
        if (!(node instanceof IChargingNode chargingNode)) {
            return;
        }

        int dimId = (node.getDimensionId());

        Object2ObjectMap<IChargingNode, LongSet> dimNodeScopeMap = nodeScope.get(dimId);
        if (dimNodeScopeMap == null) {
            return;
        }

        LongSet coveredChunks = dimNodeScopeMap.remove(chargingNode);
        if (coveredChunks == null || coveredChunks.isEmpty()) {
            return;
        }

        Long2ObjectMap<ReferenceSet<IChargingNode>> dimScopeMap = scopeNode.get(dimId);
        if (dimScopeMap == null) {
            return;
        }

        for (long chunkCoord : coveredChunks) {
            ReferenceSet<IChargingNode> chunkNodeSet = dimScopeMap.get(chunkCoord);
            if (chunkNodeSet == dimScopeMap.defaultReturnValue()) {
                continue;
            }
            if (chunkNodeSet.size() == 1) {
                dimScopeMap.remove(chunkCoord);
            } else {
                chunkNodeSet.remove(chargingNode);
            }
        }

        if (chargingNode instanceof IHubNode hubNode) {
            removeWideAreaHub(hubNode, dimId);
        }
    }

    private void addWideAreaHub(IHubNode hub, int dimId, ChargingPluginScope scope) {
        if (scope == ChargingPluginScope.DIMENSIONAL) dimensionalHubs.add(hub);
        ReferenceSet<IHubNode> dimSet = wideAreaHubs.get(dimId);
        if (dimSet == null) {
            dimSet = new ReferenceOpenHashSet<>();
            wideAreaHubs.put(dimId, dimSet);
        }
        dimSet.add(hub);
    }

    private void removeWideAreaHub(IHubNode hub, int dimId) {
        dimensionalHubs.remove(hub);
        ReferenceSet<IHubNode> dimSet = wideAreaHubs.get(dimId);
        if (dimSet == null) return;
        dimSet.remove(hub);
        if (dimSet.isEmpty()) {
            wideAreaHubs.remove(dimId);
        }
    }

    public void refreshWideAreaState(IHubNode hub) {
        int dimId = (hub.getDimensionId());
        removeWideAreaHub(hub, dimId);
        var scope = getChargingPluginScope(hub);
        if (scope == ChargingPluginScope.WIDE_AREA || scope == ChargingPluginScope.DIMENSIONAL) {
            addWideAreaHub(hub, dimId, scope);
        }
    }

    void initGrid(ObjectArrayList<IGrid> loaded) {
        Object[] grids = loaded.elements();
        for (int i = 0, n = loaded.size(); i < n; ++i) {
            for (INode node : ((IGrid) grids[i]).getNodes()) addNode(node);
        }
    }

    public void onPlayerLogout(EntityPlayer player) {
        if (NetworkManager.INSTANCE.deferringMutations()) {
            NetworkManager.INSTANCE.deferMutation(() -> onPlayerLogout(player));
            return;
        }
        PlayerChargeState state = playerStates.get(player.getUniqueID());
        if (state == null || state.player != player) return;
        playerStates.remove(state.playerId);
        activePlayerStates.remove(state);
        state.clearAndRelease();
        onlinePlayersVersion = Long.MIN_VALUE;
    }

    public void onServerStop() {
        scopeNode.clear();
        nodeScope.clear();
        wideAreaHubs.clear();
        dimensionalHubs.clear();
        recycleChargeTargets();
        chargeOrderScratch = ObjectArrays.EMPTY_ARRAY;
        gridOffsets = IntArrays.EMPTY_ARRAY;
        for (PlayerChargeState state : playerStates.values()) {
            state.clearAndRelease();
        }
        playerStates.clear();
        activePlayerStates.clear();
        onlinePlayerIdsScratch.clear();
        onlinePlayersVersion = Long.MIN_VALUE;
    }

    enum ChargingPluginScope {NONE, WIDE_AREA, DIMENSIONAL}

    private static final class PlayerChargeState {
        UUID playerId;

        EntityPlayer player;

        List<ItemStack> inventory;
        List<ItemStack> armor;
        final ReferenceSet<IGrid> reachableGrids = new ReferenceOpenHashSet<>();

        // Each participating grid has a separate binding array, even for the same stack.
        private final ObjectArrayList<ChargeTargets> targets = new ObjectArrayList<>();
        private int used;

        ChargeTargets nextTargets() {
            if (used == targets.size()) targets.add(new ChargeTargets());
            return targets.get(used++);
        }

        PlayerChargeState(EntityPlayer player) {
            prepare(player);
        }

        void prepare(EntityPlayer player) {
            this.playerId = player.getUniqueID();
            this.player = player;
            this.inventory = player.inventory.mainInventory;
            this.armor = player.inventory.armorInventory;
        }

        void clear() {
            Object[] buffers = targets.elements();
            for (int i = 0; i < used; ++i) ((ChargeTargets) buffers[i]).release();
            used = 0;
            reachableGrids.clear();
        }

        void clearAndRelease() {
            clear();
            targets.clear();
            inventory = null;
            armor = null;
            playerId = null;
            player = null;
        }
    }

}
