package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.manager.MachineBindingIndex.SupplyLink;
import com.circulation.circulation_networks.manager.MachineRuntimeAccess.TransferCheck;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyAmounts;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.IMachineNodeBlockEntity;
import com.circulation.circulation_networks.api.node.IEnergySupplyNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.events.BlockEntityLifeCycleEvent;
import com.circulation.circulation_networks.packets.NodeNetworkRendering;
import com.circulation.circulation_networks.packets.EnergyWarningRendering;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMaps;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import it.unimi.dsi.fastutil.objects.ReferenceSets;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;

import net.minecraft.world.World;
import net.minecraftforge.common.DimensionManager;

import net.minecraft.entity.player.EntityPlayerMP;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import java.math.BigInteger;
import com.circulation.circulation_networks.api.IInteraction;
import com.circulation.circulation_networks.network.Grid;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import net.minecraft.server.MinecraftServer;

public final class EnergyMachineManager {

    public static final EnergyMachineManager INSTANCE = new EnergyMachineManager();

    public enum RegistrationResult {
        REGISTERED,
        ALREADY_REGISTERED,
        WAITING_FOR_SCOPE,
        WAITING_FOR_READY,
        UNSUPPORTED,
        STALE,
        FAILED
    }

    private static final long NODE_RESCAN_COOLDOWN_TICKS = 40L;
    private static final long WARNING_RANGE_SYNC_INTERVAL_TICKS = 60L;
    private static final long WARNING_EVALUATION_INTERVAL_TICKS = 20L;
    private static final double WARNING_RENDER_DISTANCE_SQ = 48.0D * 48.0D;
    /**
     * Chunk radius that fully contains {@link #WARNING_RENDER_DISTANCE_SQ} around a player. It is a deliberate
     * over-approximation of the exact distance test so warning sampling can be skipped for machines no player
     * could ever be shown, without ever excluding a machine the exact test would accept.
     */
    private static final int WARNING_OBSERVER_CHUNK_RADIUS = 3;
    /**
     * Ticks that one read of a machine-scoped interaction tracker keeps per-machine accounting alive. It only has
     * to outlast the polling interval of an open GUI or HUD so a continuously observed machine never falls out of
     * the window between two reads.
     */
    private static final long MACHINE_INTERACTION_DEMAND_TICKS = 100L;
    /** Backstop against unbounded growth if machine ticks stop draining queued statistics reads. */
    private static final int MAX_DEFERRED_INTERACTION_QUERIES = 256;
    private static final int POSITION_READY_MAX_RESOLUTION_ATTEMPTS = 2;
    private static final int MIN_DISCOVERY_THROTTLE_TIMER =
        CFNBlockEntityEx.MIN_ENERGY_DISCOVERY_THROTTLE_TIMER;
    private static final int DISCOVERY_THROTTLE_TIMER_COUNT =
        CFNBlockEntityEx.ENERGY_DISCOVERY_THROTTLE_SPREAD;
    private static final int DISCOVERY_THROTTLE_WHEEL_SIZE =
        CFNBlockEntityEx.MAX_STORED_ENERGY_THROTTLE_TIMER + 1;
    private static final long NO_DISCOVERY_THROTTLE_MEMBERSHIP = Long.MIN_VALUE;
    private final Int2ObjectMap<Long2ObjectMap<ReferenceSet<IEnergySupplyNode>>> scopeNode = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectMap<Object2ObjectMap<IEnergySupplyNode, LongSet>> nodeScope = new Int2ObjectOpenHashMap<>();
    private final Reference2ObjectMap<INode, ReferenceSet<CFNBlockEntityEx>> gridMachineMap = new Reference2ObjectOpenHashMap<>();
    private final Reference2ObjectMap<CFNBlockEntityEx, ReferenceSet<INode>> machineGridMap = new Reference2ObjectOpenHashMap<>();
    private final Reference2LongMap<IEnergySupplyNode> nodeRescanTicks = new Reference2LongOpenHashMap<>();
    private final Int2ObjectOpenHashMap<String> warningDimensions = new Int2ObjectOpenHashMap<>();
    private final Object2ObjectOpenHashMap<String, LongSet> warningPositionsScratch = new Object2ObjectOpenHashMap<>();
    private final ReferenceSet<MachineMembership> bindingWarningSlots = new ReferenceOpenHashSet<>();
    private final WarningObserverIndex warningObservers = new WarningObserverIndex(WARNING_OBSERVER_CHUNK_RADIUS);
    private final Object2ObjectMap<String, LongSet> warningObserverChunksScratch = warningObservers.chunks();
    private final WarningSnapshotSynchronizer warningSnapshots =
        new WarningSnapshotSynchronizer(WARNING_RANGE_SYNC_INTERVAL_TICKS);
    private final ObjectOpenHashSet<UUID> onlineWarningPlayerIdsScratch = new ObjectOpenHashSet<>();
    private final Object lifecycleLock = new Object();
    private final MachineLifecyclePositionIndex<CFNBlockEntityEx> lifecyclePositions =
        new MachineLifecyclePositionIndex<>();
    private final MachineChunkResidencyIndex<MachinePositionRecord> machineChunkResidency =
        new MachineChunkResidencyIndex<>();
    private final MachineChunkResidencyIndex.TransitionSink<MachinePositionRecord> machineChunkTransitions =
        new MachineChunkResidencyIndex.TransitionSink<>() {
            @Override
            public void dehydrateUnloaded(int dimensionId,
                                          long chunkCoordinate,
                                          List<MachinePositionRecord> records) {
                dehydrateMachineChunk(dimensionId, records);
            }

            @Override
            public boolean reconcileLoaded(int dimensionId,
                                           long chunkCoordinate,
                                           MachinePositionRecord record) {
                return reconcileLoadedMachinePosition(dimensionId, chunkCoordinate, record);
            }
        };
    private ObjectArrayList<LifecycleCommand> lifecycleInbox = new ObjectArrayList<>();
    private ObjectArrayList<LifecycleCommand> lifecycleDrain = new ObjectArrayList<>();
    private final ReferenceSet<CFNBlockEntityEx> unloadedLifecycleEntities = new ReferenceOpenHashSet<>();
    private final ObjectArrayList<ObjectArrayList<CFNBlockEntityEx>> discoveryThrottleWheel =
        new ObjectArrayList<>(DISCOVERY_THROTTLE_WHEEL_SIZE);
    private ObjectArrayList<CFNBlockEntityEx> discoveryThrottleDrain = new ObjectArrayList<>();
    private final Reference2LongMap<CFNBlockEntityEx> discoveryThrottleMembership =
        new Reference2LongOpenHashMap<>();
    private final ObjectArrayList<Runnable> deferredInteractionQueries = new ObjectArrayList<>();
    private final ObjectArrayList<Runnable> deferredInteractionQueryDrain = new ObjectArrayList<>();
    // A ready and an unavailable signal for the same world/position replace each other in
    // arrival order. An older world's last unload cannot displace a new world's first load.
    private Reference2ObjectOpenHashMap<World, Long2ObjectOpenHashMap<PositionNotice>> positionLifecycleInbox =
        new Reference2ObjectOpenHashMap<>();
    private Reference2ObjectOpenHashMap<World, Long2ObjectOpenHashMap<PositionNotice>> positionLifecycleDrain =
        new Reference2ObjectOpenHashMap<>();
    private final ObjectArrayList<MachineMembership> observedReceivers = new ObjectArrayList<>();
    private boolean warningSyncActive;
    private long warningTickCounter;
    private long warningPlayersVersion = Long.MIN_VALUE;
    private int warningPlayerCount;
    private long warningSessionGeneration = 1L;
    private long interactionEpoch;
    private long machineInteractionDemandEpoch = Long.MIN_VALUE;
    private int discoveryThrottleCursor;
    private int discoveryThrottleWheelCursor;
    private boolean lifecycleDraining;

    {
        scopeNode.defaultReturnValue(Long2ObjectMaps.emptyMap());
        nodeScope.defaultReturnValue(Object2ObjectMaps.emptyMap());
        gridMachineMap.defaultReturnValue(ReferenceSets.emptySet());
        discoveryThrottleMembership.defaultReturnValue(NO_DISCOVERY_THROTTLE_MEMBERSHIP);
        for (int index = 0; index < DISCOVERY_THROTTLE_WHEEL_SIZE; index++) {
            discoveryThrottleWheel.add(new ObjectArrayList<>());
        }
    }

    @SuppressWarnings("unused")
    public Map<CFNBlockEntityEx, ReferenceSet<INode>> getMachineGridMap() {
        return machineGridMap;
    }

    public void onBlockEntityValidate(BlockEntityLifeCycleEvent.Validate event) {
        if (event.getWorld().isRemote) return;
        submitLifecycle(event, MachineLifecyclePositionIndex.Action.DISCOVERED);
    }

    public void onBlockEntityInvalidate(BlockEntityLifeCycleEvent.Invalidate event) {
        if (event.getWorld().isRemote) return;
        submitLifecycle(event, MachineLifecyclePositionIndex.Action.INVALIDATE);
    }

    public void onBlockEntityReady(CFNBlockEntityEx blockEntity) {
        submitLifecycle(blockEntity, MachineLifecyclePositionIndex.Action.READY);
    }

    void onRepeatedBindingFailure(CFNBlockEntityEx blockEntity) {
        var world = blockEntity.cfn_getWorld();
        if (world == null) return;
        MachineState runtime = attached(blockEntity);
        if (runtime != null && runtime.ownerManager != null) {
            onManagerUnavailableAtPosition(world, blockEntity.cfn_getBlockPos(), runtime.ownerManager);
        }
    }

    public void onBlockPositionReady(World world, BlockPos position) {
        submitPositionLifecycle(world, position, PositionNotice.READY);
    }

    public void onManagerUnavailableAtPosition(World world,
                                               BlockPos position,
                                               IEnergyHandlerManager unavailableManager) {
        submitPositionLifecycle(world, position,
            new PositionNotice(Objects.requireNonNull(unavailableManager, "unavailableManager"), 0));
    }

    public void onServerTick() {
        var server = (CirculationFlowNetworks.server);
        if (server == null) {
            return;
        }
        if (!NetworkManager.INSTANCE.isInit()) {
            NetworkManager.INSTANCE.initGrid();
            PocketNodeManager.INSTANCE.load();
        }
        NetworkManager.INSTANCE.beginCallbacks();
        try {
            runEnergyTick(server);
        } finally {
            observedReceivers.clear();
            NetworkManager.INSTANCE.endCallbacks();
        }
    }

    private void runEnergyTick(MinecraftServer server) {
        boolean bindingWindowOpen = false;
        boolean routingWindowOpen = false;
        boolean evaluateWarnings;
        try {
            reconcileMachineChunkResidency();
            advanceDiscoveryThrottleWheel();
            loadPositionLifecycle();
            loadCache();
            if (interactionEpoch == Long.MAX_VALUE) {
                throw new IllegalStateException("Machine transfer epoch exhausted");
            }
            evaluateWarnings = advanceWarningTick();
            interactionEpoch++;
            if (!EnergyHandlerRuntime.beginBindings(interactionEpoch)) {
                return;
            }
            bindingWindowOpen = true;

            if (evaluateWarnings) {
                clearWarningPositionsScratch();
                refreshWarningObserverChunks(server);
            }
            routingWindowOpen = true;
            EnergyScheduler.INSTANCE.route(interactionEpoch);
            try {
                ChargingManager.INSTANCE.onServerTick(server, interactionEpoch);
            } catch (RuntimeException exception) {
                CirculationFlowNetworks.LOGGER.error("Charging tick failed", exception);
            }
            if (evaluateWarnings) {
                prepareAccountWarnings();
            }
        } finally {
            try {
                if (routingWindowOpen) EnergyScheduler.INSTANCE.endRouting(interactionEpoch);
            } finally {
                if (bindingWindowOpen) EnergyHandlerRuntime.endBindings(interactionEpoch);
            }
        }
        if (evaluateWarnings) {
            settleAccountWarnings();
            sendWarningsToNearbyPlayers(server);
        }
        drainDeferredInteractionQueries();
    }

    /**
     * Queues a one-shot per-machine statistics read for the end of a machine tick that has already accounted for
     * it. Per-machine accounting is demand-driven, so a read issued the moment a player asks for it would observe
     * a tick that was never accounted; submitting the read instead renews the accounting window now and reports
     * one fully accounted tick.
     *
     * @param query server-thread callback that performs the read and its output
     */
    public void submitDeferredInteractionQuery(Runnable query) {
        Objects.requireNonNull(query, "query");
        renewMachineInteractionDemand();
        if (deferredInteractionQueries.size() >= MAX_DEFERRED_INTERACTION_QUERIES) {
            CirculationFlowNetworks.LOGGER.warn(
                "Dropping a deferred machine interaction query because {} are already pending",
                deferredInteractionQueries.size()
            );
            return;
        }
        deferredInteractionQueries.add(query);
    }

    private void drainDeferredInteractionQueries() {
        if (deferredInteractionQueries.isEmpty()) {
            return;
        }
        deferredInteractionQueryDrain.addAll(deferredInteractionQueries);
        deferredInteractionQueries.clear();
        try {
            for (int index = 0; index < deferredInteractionQueryDrain.size(); index++) {
                try {
                    deferredInteractionQueryDrain.get(index).run();
                } catch (RuntimeException exception) {
                    CirculationFlowNetworks.LOGGER.error("Deferred machine interaction query failed", exception);
                }
            }
        } finally {
            deferredInteractionQueryDrain.clear();
        }
    }

    private synchronized RegistrationResult addMachine(CFNBlockEntityEx blockEntity,
                                                       @Nullable IEnergyHandlerManager excludedManager,
                                                       boolean explicitOwnerInvalidation) {
        if (blockEntity instanceof IMachineNodeBlockEntity) {
            return RegistrationResult.UNSUPPORTED;
        }
        if (!isCurrentBlockEntity(blockEntity)) {
            cancelDiscoveryThrottle(blockEntity);
            removeMachine(blockEntity);
            return RegistrationResult.STALE;
        }
        if (blockEntity.cfn_isEnergyBlacklisted()) {
            cancelDiscoveryThrottle(blockEntity);
            removeMachine(blockEntity);
            return RegistrationResult.UNSUPPORTED;
        }
        var pos = blockEntity.cfn_getBlockPos();
        long chunkCoord = ChunkCoordUtils.mergeChunkCoords(pos);

        var dim = blockEntity.cfn_getDimensionId();
        long packedPosition = (pos.toLong());
        var map = scopeNode.get(dim);
        if (map == scopeNode.defaultReturnValue()) {
            cancelDiscoveryThrottle(blockEntity);
            removeMachine(blockEntity);
            return RegistrationResult.WAITING_FOR_SCOPE;
        }
        ReferenceSet<IEnergySupplyNode> set = map.get(chunkCoord);
        if (set.isEmpty()) {
            cancelDiscoveryThrottle(blockEntity);
            removeMachine(blockEntity);
            return RegistrationResult.WAITING_FOR_SCOPE;
        }

        ReferenceSet<IEnergySupplyNode> candidateNodes = new ReferenceOpenHashSet<>();
        for (var node : set) {
            if (!node.supplyScopeCheck(pos)) continue;
            if (node.isBlacklisted(blockEntity)) continue;
            candidateNodes.add(node);
        }

        if (candidateNodes.isEmpty()) {
            cancelDiscoveryThrottle(blockEntity);
            removeMachine(blockEntity);
            return RegistrationResult.WAITING_FOR_SCOPE;
        }
        if (isDiscoveryThrottled(blockEntity)) {
            return RegistrationResult.WAITING_FOR_READY;
        }
        MachineState currentRuntime = attached(blockEntity);
        ReferenceSet<INode> currentNodes = currentRuntime == null ? null : currentRuntime.links.keySet();
        boolean currentRegistrationValid = currentRuntime != null && currentRuntime.ownerManager != null
            && currentNodes != null
            && isValidMachineRegistration(
                blockEntity, currentRuntime.ownerManager, currentNodes, dim, packedPosition
            );
        IEnergyHandlerManager handlerManager = blockEntity.cfn_getEnergyManager(excludedManager);
        if (handlerManager == null) {
            if (!explicitOwnerInvalidation && currentRegistrationValid) {
                rememberMachinePosition(blockEntity, currentRuntime.ownerManager, false);
                return RegistrationResult.ALREADY_REGISTERED;
            }
            if (explicitOwnerInvalidation || currentRuntime != null) {
                removeMachine(blockEntity);
            }
            rememberMachinePosition(blockEntity, null, false);
            scheduleDiscoveryThrottle(blockEntity, explicitOwnerInvalidation ? 20 : MIN_DISCOVERY_THROTTLE_TIMER);
            return RegistrationResult.WAITING_FOR_READY;
        }
        cancelDiscoveryThrottle(blockEntity);
        MachinePositionRecord coldRecord = machineChunkResidency.get(dim, chunkCoord, packedPosition);
        ReferenceSet<INode> retainedNodes = null;
        IEnergyHandlerManager selectedManager = handlerManager;
        if (!explicitOwnerInvalidation && coldRecord != null && coldRecord.ownerManager != null) {
            selectedManager = selectRegistrationManager(
                coldRecord.ownerManager, coldRecord.ownerPriority, handlerManager, false
            );
        }
        if (currentRuntime != null && currentRuntime.ownerManager != null) {
            if (currentRegistrationValid) {
                ReferenceSet<INode> validCurrentNodes = Objects.requireNonNull(
                    currentNodes, "Valid machine registration lost its supply-node index"
                );
                selectedManager = selectRegistrationManager(
                    currentRuntime.ownerManager, currentRuntime.ownerPriority, handlerManager,
                    explicitOwnerInvalidation
                );
                if (!explicitOwnerInvalidation && selectedManager == currentRuntime.ownerManager
                    && candidateNodes.containsAll(validCurrentNodes)) {
                    if (candidateNodes.size() == validCurrentNodes.size()) {
                        if (coldRecord == null || coldRecord.ownerManager != selectedManager) {
                            rememberMachinePosition(blockEntity, selectedManager, false);
                        }
                        return RegistrationResult.ALREADY_REGISTERED;
                    }
                    retainedNodes = validCurrentNodes;
                }
            }
        }
        rememberMachinePosition(blockEntity, selectedManager, false);
        return updateMachineRegistration(blockEntity, selectedManager, candidateNodes, retainedNodes, dim, packedPosition);
    }

    private boolean isDiscoveryThrottled(CFNBlockEntityEx blockEntity) {
        if (blockEntity.cfn_getEnergyLastThrottleTimer() != 0) {
            if (discoveryThrottleMembership.containsKey(blockEntity)) {
                throw new IllegalStateException("Energy-budget backoff retained a discovery throttle membership");
            }
            return false;
        }
        boolean marked = blockEntity.cfn_getEnergyThrottleTimer() != 0;
        if (marked != discoveryThrottleMembership.containsKey(blockEntity)) {
            throw new IllegalStateException("Discovery throttle marker and wheel membership disagree");
        }
        return marked;
    }

    void scheduleDiscoveryThrottle(CFNBlockEntityEx blockEntity) {
        scheduleDiscoveryThrottle(blockEntity, MIN_DISCOVERY_THROTTLE_TIMER);
    }

    private void scheduleDiscoveryThrottle(CFNBlockEntityEx blockEntity, int minimumDelay) {
        if (blockEntity.cfn_getEnergyThrottleTimer() != 0
            || blockEntity.cfn_getEnergyLastThrottleTimer() != 0) {
            throw new IllegalStateException("Cannot schedule discovery retry over an existing energy throttle");
        }
        if (discoveryThrottleMembership.containsKey(blockEntity)) {
            throw new IllegalStateException("Discovery throttle already contains the block entity");
        }
        int timer = minimumDelay + discoveryThrottleCursor;
        discoveryThrottleCursor++;
        if (discoveryThrottleCursor == DISCOVERY_THROTTLE_TIMER_COUNT) {
            discoveryThrottleCursor = 0;
        }
        int bucketIndex = discoveryThrottleWheelCursor + timer;
        if (bucketIndex >= DISCOVERY_THROTTLE_WHEEL_SIZE) {
            bucketIndex -= DISCOVERY_THROTTLE_WHEEL_SIZE;
        }
        ObjectArrayList<CFNBlockEntityEx> bucket = discoveryThrottleWheel.get(bucketIndex);
        int entryIndex = bucket.size();
        blockEntity.cfn_setEnergyThrottleTimer(timer);
        bucket.add(blockEntity);
        discoveryThrottleMembership.put(blockEntity, packDiscoveryThrottleMembership(bucketIndex, entryIndex));
    }

    void advanceDiscoveryThrottleWheel() {
        if (!discoveryThrottleDrain.isEmpty()) {
            throw new IllegalStateException("Discovery throttle expiry drain was not cleared");
        }
        discoveryThrottleWheelCursor++;
        if (discoveryThrottleWheelCursor == DISCOVERY_THROTTLE_WHEEL_SIZE) {
            discoveryThrottleWheelCursor = 0;
        }
        ObjectArrayList<CFNBlockEntityEx> bucket = discoveryThrottleWheel.get(discoveryThrottleWheelCursor);
        int count = bucket.size();
        if (count == 0) {
            return;
        }
        for (int index = 0; index < count; index++) {
            CFNBlockEntityEx blockEntity = bucket.get(index);
            if (blockEntity.cfn_getEnergyLastThrottleTimer() != 0) {
                throw new IllegalStateException("Discovery throttle acquired an energy-budget backoff stage");
            }
            int timer = blockEntity.cfn_getEnergyThrottleTimer();
            if (timer <= 0
                || timer > CFNBlockEntityEx.MAX_STORED_ENERGY_THROTTLE_TIMER) {
                throw new IllegalStateException("Discovery throttle bucket contains an invalid marker: " + timer);
            }
            long expectedMembership = packDiscoveryThrottleMembership(discoveryThrottleWheelCursor, index);
            if (discoveryThrottleMembership.getLong(blockEntity) != expectedMembership) {
                throw new IllegalStateException("Discovery throttle bucket membership is inconsistent");
            }
        }
        discoveryThrottleWheel.set(discoveryThrottleWheelCursor, discoveryThrottleDrain);
        discoveryThrottleDrain = bucket;
        for (int index = 0; index < count; index++) {
            CFNBlockEntityEx blockEntity = bucket.get(index);
            long removed = discoveryThrottleMembership.removeLong(blockEntity);
            long expectedMembership = packDiscoveryThrottleMembership(discoveryThrottleWheelCursor, index);
            if (removed != expectedMembership) {
                throw new IllegalStateException("Discovery throttle membership changed during expiry");
            }
            blockEntity.cfn_setEnergyThrottleTimer(0);
        }
        try {
            for (int index = 0; index < count; index++) {
                submitLifecycle(discoveryThrottleDrain.get(index), MachineLifecyclePositionIndex.Action.DISCOVERY_RETRY);
            }
        } finally {
            discoveryThrottleDrain.clear();
        }
    }

    void cancelDiscoveryThrottle(CFNBlockEntityEx blockEntity) {
        if (blockEntity.cfn_getEnergyLastThrottleTimer() != 0) {
            if (discoveryThrottleMembership.containsKey(blockEntity)) {
                throw new IllegalStateException("Energy-budget backoff retained a discovery throttle membership");
            }
            return;
        }
        int timer = blockEntity.cfn_getEnergyThrottleTimer();
        if (timer == 0) {
            if (discoveryThrottleMembership.containsKey(blockEntity)) {
                throw new IllegalStateException("Discovery throttle membership exists without a marker");
            }
            return;
        }
        long membership = discoveryThrottleMembership.getLong(blockEntity);
        if (membership == NO_DISCOVERY_THROTTLE_MEMBERSHIP) {
            throw new IllegalStateException("Block entity has a discovery marker without a wheel membership");
        }
        removeDiscoveryThrottleMembership(blockEntity, membership);
        blockEntity.cfn_setEnergyThrottleTimer(0);
    }

    private void removeDiscoveryThrottleMembership(CFNBlockEntityEx blockEntity, long membership) {
        int bucketIndex = (int) (membership >>> 32);
        int entryIndex = (int) membership;
        if (bucketIndex < 0 || bucketIndex >= DISCOVERY_THROTTLE_WHEEL_SIZE) {
            throw new IllegalStateException("Discovery throttle membership has an invalid bucket index");
        }
        ObjectArrayList<CFNBlockEntityEx> bucket = discoveryThrottleWheel.get(bucketIndex);
        int lastIndex = bucket.size() - 1;
        if (entryIndex < 0 || entryIndex > lastIndex || bucket.get(entryIndex) != blockEntity) {
            throw new IllegalStateException("Discovery throttle membership does not point to its block entity");
        }
        CFNBlockEntityEx moved = bucket.get(lastIndex);
        if (entryIndex != lastIndex) {
            long expectedMovedMembership = packDiscoveryThrottleMembership(bucketIndex, lastIndex);
            if (discoveryThrottleMembership.getLong(moved) != expectedMovedMembership) {
                throw new IllegalStateException("Discovery throttle moved membership is inconsistent");
            }
        }
        long removed = discoveryThrottleMembership.removeLong(blockEntity);
        if (removed != membership) {
            throw new IllegalStateException("Discovery throttle membership changed during removal");
        }
        if (entryIndex != lastIndex) {
            bucket.set(entryIndex, moved);
            discoveryThrottleMembership.put(moved, packDiscoveryThrottleMembership(bucketIndex, entryIndex));
        }
        bucket.remove(lastIndex);
    }

    private static long packDiscoveryThrottleMembership(int bucketIndex, int entryIndex) {
        return ((long) bucketIndex << 32) | (entryIndex & 0xffffffffL);
    }

    private static <T> void swapRemove(ObjectArrayList<T> list, int index) {
        int lastIndex = list.size() - 1;
        if (index != lastIndex) {
            list.set(index, list.get(lastIndex));
        }
        list.remove(lastIndex);
    }

    private static IEnergyHandlerManager selectRegistrationManager(IEnergyHandlerManager currentOwner,
                                                                   int currentPriority,
                                                                   IEnergyHandlerManager candidate,
                                                                   boolean explicitOwnerInvalidation) {
        Objects.requireNonNull(currentOwner, "currentOwner");
        Objects.requireNonNull(candidate, "candidate");
        if (currentPriority != currentOwner.getPriority()) {
            throw new IllegalStateException("Machine owner priority changed after registration");
        }
        if (explicitOwnerInvalidation || candidate.getPriority() > currentPriority) {
            return candidate;
        }
        return currentOwner;
    }

    static boolean isExactOwner(@Nullable IEnergyHandlerManager currentOwner,
                                IEnergyHandlerManager expectedOwner) {
        return currentOwner == Objects.requireNonNull(expectedOwner, "expectedOwner");
    }

    private RegistrationResult updateMachineRegistration(CFNBlockEntityEx blockEntity,
                                                         IEnergyHandlerManager handlerManager,
                                                         ReferenceSet<IEnergySupplyNode> candidateNodes,
                                                         @Nullable ReferenceSet<INode> retainedNodes,
                                                         int dimensionId,
                                                         long packedPosition) {
        MachineBindingIndex bindingIndex = MachineBindingIndex.INSTANCE;
        boolean transactionOpen = false;
        try {
            evictDisplacedMachineRoute(dimensionId, packedPosition, blockEntity);
            bindingIndex.beginTopologyTransaction();
            transactionOpen = true;
            ReferenceSet<IEnergySupplyNode> additions = candidateNodes;
            if (retainedNodes != null) {
                // Expanding coverage does not replace the physical account, its reserved
                // energy or the priority order of slots already on the same grid.
                additions = new ReferenceOpenHashSet<>(candidateNodes);
                additions.removeAll(retainedNodes);
            } else {
                removeMachine(blockEntity);
                MappedEnergyHandlerProvider mappedProvider = handlerManager instanceof MappedEnergyHandlerProvider provider
                    ? provider : null;
                MachineState runtime = new MachineState(
                    blockEntity, Objects.requireNonNull(handlerManager.newBlockEntityInstance(), "Energy handler manager returned null"),
                    mappedProvider, handlerManager, dimensionId, packedPosition
                );
                runtime.install();
                runtime.register();
            }
            MachineState state = Objects.requireNonNull(attached(blockEntity), "Missing attached machine");
            for (IEnergySupplyNode node : additions) attachNodeMembership(state, node);
            if (!isValidMachineRegistration(blockEntity, handlerManager, candidateNodes, dimensionId, packedPosition)) {
                throw new IllegalStateException("Machine registration transaction did not produce a complete binding");
            }
            transactionOpen = false;
            bindingIndex.endTopologyTransaction();
            for (IEnergySupplyNode node : additions) {
                notifyMachineLink(blockEntity, node, true);
            }
            return RegistrationResult.REGISTERED;
        } catch (EnergyHandlerNotReadyException exception) {
            RegistrationRollback rollback = rollbackFailedMachineRegistration(blockEntity, transactionOpen, exception);
            if (!rollback.failed()) {
                return RegistrationResult.WAITING_FOR_READY;
            }
            Throwable failure = rollback.failure();
            CirculationFlowNetworks.LOGGER.error(
                "Failed to roll back not-ready machine registration for {} at dimension {} position {} with handler manager {}",
                blockEntity.cfn_getTypeName(), dimensionId, EnergyHandlerRuntime.formatPosition(packedPosition),
                handlerManager.getClass().getName(), failure
            );
            if (failure instanceof Error error) {
                throw error;
            }
            return RegistrationResult.FAILED;
        } catch (RuntimeException exception) {
            Throwable failure = rollbackFailedMachineRegistration(blockEntity, transactionOpen, exception).failure();
            CirculationFlowNetworks.LOGGER.error(
                "Failed to register machine {} at dimension {} position {} with handler manager {}",
                blockEntity.cfn_getTypeName(), dimensionId, EnergyHandlerRuntime.formatPosition(packedPosition),
                handlerManager.getClass().getName(), failure
            );
            if (failure instanceof Error error) {
                throw error;
            }
            return RegistrationResult.FAILED;
        } catch (Error error) {
            Throwable failure = rollbackFailedMachineRegistration(blockEntity, transactionOpen, error).failure();
            CirculationFlowNetworks.LOGGER.error(
                "Fatal machine registration failure for {} at dimension {} position {} with handler manager {}",
                blockEntity.cfn_getTypeName(), dimensionId, EnergyHandlerRuntime.formatPosition(packedPosition),
                handlerManager.getClass().getName(), failure
            );
            throw (Error) failure;
        }
    }

    private RegistrationRollback rollbackFailedMachineRegistration(CFNBlockEntityEx blockEntity,
                                                                   boolean transactionOpen,
                                                                   Throwable failure) {
        boolean rollbackFailed = false;
        try {
            removeMachine(blockEntity, false);
        } catch (RuntimeException | Error rollbackException) {
            rollbackFailed = true;
            failure = aggregateFailure(failure, rollbackException);
        }
        if (transactionOpen) {
            try {
                MachineBindingIndex.INSTANCE.endTopologyTransaction();
            } catch (RuntimeException | Error rollbackException) {
                rollbackFailed = true;
                failure = aggregateFailure(failure, rollbackException);
            }
        }
        return new RegistrationRollback(failure, rollbackFailed);
    }

    public synchronized void removeMachine(CFNBlockEntityEx blockEntity) {
        removeMachine(blockEntity, true);
    }

    private void removeMachine(CFNBlockEntityEx blockEntity, boolean notify) {
        MachineState state = blockEntity instanceof MachineRuntimeAccess access ? access.cfn_removeMachineState() : null;
        ReferenceSet<INode> connectedNodes = machineGridMap.remove(blockEntity);
        if (state == null && connectedNodes == null) return;

        CleanupAccumulator cleanup = new CleanupAccumulator();
        if (connectedNodes != null) {
            for (INode node : connectedNodes) {
                cleanup.run(() -> removeNodeMembership(blockEntity, node));
                if (notify && node instanceof IEnergySupplyNode supply) {
                    cleanup.run(() -> notifyMachineLink(blockEntity, supply, false));
                }
            }
        }
        if (state != null) {
            cleanup.add(unregisterRouteCompletely(state, null));
            cleanup.run(state::release);
        }
        cleanup.finish();
    }

    public synchronized RegistrationResult addMachineNode(CFNBlockEntityEx blockEntity) {
        if (MachineBindingIndex.INSTANCE.isStopping()) return RegistrationResult.STALE;
        if (!(blockEntity instanceof IMachineNodeBlockEntity machineNode)) {
            return RegistrationResult.UNSUPPORTED;
        }
        cancelDiscoveryThrottle(blockEntity);
        if (!isCurrentBlockEntity(blockEntity)) {
            removeMachineNode(blockEntity);
            return RegistrationResult.STALE;
        }
        var position = blockEntity.cfn_getBlockPos();
        var dimensionId = blockEntity.cfn_getDimensionId();
        long packedPosition = (position.toLong());
        MachineState route = attached(blockEntity);
        if (route != null && route.handler() == machineNode.getEnergyHandler() && route.isActive()
            && route.registered && !route.disposed && route.dimensionId == dimensionId
            && route.packedPosition == packedPosition) {
            attachMachineNodeMemberships(route, machineNode.getNode());
            return RegistrationResult.ALREADY_REGISTERED;
        }
        boolean transactionOpen = false;
        try {
            evictDisplacedMachineRoute(dimensionId, packedPosition, blockEntity);
            MachineBindingIndex.INSTANCE.beginTopologyTransaction();
            transactionOpen = true;
            removeMachineNode(blockEntity);
            MachineState replacement = new MachineState(
                blockEntity, Objects.requireNonNull(machineNode.getEnergyHandler(), "Machine node returned null handler"),
                null, null, dimensionId, packedPosition
            );
            replacement.install();
            replacement.register();
            attachMachineNodeMemberships(replacement, machineNode.getNode());
            rememberMachinePosition(blockEntity, null, true);
            if (!replacement.isActive() || !replacement.registered || attached(blockEntity) != replacement) {
                throw new IllegalStateException("Machine-node registration transaction did not produce a complete binding");
            }
            transactionOpen = false;
            MachineBindingIndex.INSTANCE.endTopologyTransaction();
            return RegistrationResult.REGISTERED;
        } catch (RuntimeException exception) {
            Throwable failure = rollbackFailedMachineRegistration(blockEntity, transactionOpen, exception).failure();
            CirculationFlowNetworks.LOGGER.error(
                "Failed to register machine node {} at dimension {} position {}",
                blockEntity.cfn_getTypeName(), dimensionId, EnergyHandlerRuntime.formatPosition(packedPosition), failure
            );
            if (failure instanceof Error error) {
                throw error;
            }
            return RegistrationResult.FAILED;
        } catch (Error error) {
            Throwable failure = rollbackFailedMachineRegistration(blockEntity, transactionOpen, error).failure();
            CirculationFlowNetworks.LOGGER.error(
                "Fatal machine-node registration failure for {} at dimension {} position {}",
                blockEntity.cfn_getTypeName(), dimensionId, EnergyHandlerRuntime.formatPosition(packedPosition), failure
            );
            throw (Error) failure;
        }
    }

    private synchronized void removeMachineNode(CFNBlockEntityEx blockEntity) {
        removeMachine(blockEntity, false);
    }

    private boolean isCurrentBlockEntity(CFNBlockEntityEx blockEntity) {
        var world = blockEntity.cfn_getWorld();
        var position = blockEntity.cfn_getBlockPos();
        if (world == null || position == null || blockEntity.cfn_isRemoved()
            || world.getChunkProvider().getLoadedChunk(position.getX() >> 4, position.getZ() >> 4) == null) {
            return false;
        }

        return world.getTileEntity(position) == blockEntity;

    }

    private void attachNodeMembership(MachineState state, INode node) {
        if (state.links.containsKey(node)) return;
        // A machine node gets its grid from the node itself. Its ordinary graph connections
        // still appear in the visualization, without adding another supply contribution.
        SupplyLink link = state.machineNode ? null : MachineBindingIndex.INSTANCE.registerSupply(node, state);
        state.links.put(node, link);
        if (state.links.size() == 1) machineGridMap.put(state.blockEntity, state.links.keySet());
        var machines = gridMachineMap.get(node);
        if (machines == gridMachineMap.defaultReturnValue()) {
            gridMachineMap.put(node, machines = new ReferenceOpenHashSet<>());
        }
        machines.add(state.blockEntity);
    }

    private void attachMachineNodeMemberships(MachineState state, INode machineNode) {
        CFNBlockEntityEx blockEntity = state.blockEntity;
        var world = blockEntity.cfn_getWorld();
        if (world == null) {
            throw new IllegalStateException("Cannot attach machine-node membership without a world");
        }
        for (INode candidate : NetworkManager.INSTANCE.getNodesCoveringPosition(
            world, blockEntity.cfn_getBlockPos()
        )) {
            if (candidate.linkScopeCheck(machineNode) != INode.LinkType.DISCONNECT) {
                attachNodeMembership(state, candidate);
            }
        }
    }

    private void notifyMachineLink(CFNBlockEntityEx blockEntity, IEnergySupplyNode node, boolean added) {
        var grid = node.getGrid();
        if (grid == null) {
            return;
        }
        var players = NodeNetworkRendering.getPlayers(grid);
        if (players == null || players.isEmpty()) {
            return;
        }
        int operation = added ? NodeNetworkRendering.MACHINE_ADD : NodeNetworkRendering.MACHINE_REMOVE;
        for (var player : players) {
            CirculationFlowNetworks.sendToPlayer(new NodeNetworkRendering(player, blockEntity, node, operation), player);
        }
    }

    private void removeNodeMembership(CFNBlockEntityEx blockEntity, INode node) {
        var machines = gridMachineMap.get(node);
        if (machines != gridMachineMap.defaultReturnValue()) {
            machines.remove(blockEntity);
            if (machines.isEmpty()) {
                gridMachineMap.remove(node);
            }
        }
    }

    private boolean isValidMachineRegistration(CFNBlockEntityEx blockEntity,
                                               @Nullable IEnergyHandlerManager requiredManager,
                                               ReferenceSet<? extends INode> expectedNodes,
                                               int dimensionId,
                                               long packedPosition) {
        MachineState route = attached(blockEntity);
        if (route == null || !route.isActive() || !route.registered || route.disposed
            || (requiredManager != null && route.ownerManager != requiredManager)
            || route.dimensionId != dimensionId || route.packedPosition != packedPosition) {
            return false;
        }
        if (MachineBindingIndex.INSTANCE.machineRoute(dimensionId, packedPosition) != route) {
            return false;
        }
        if (route.machineNode || route.links.isEmpty() || route.links.size() != expectedNodes.size()) return false;
        for (INode node : expectedNodes) {
            if (route.links.get(node) == null || !gridMachineMap.get(node).contains(blockEntity)) return false;
        }
        return true;
    }

    private void rememberMachinePosition(CFNBlockEntityEx blockEntity,
                                         @Nullable IEnergyHandlerManager ownerManager,
                                         boolean directMachineNode) {
        var world = blockEntity.cfn_getWorld();
        if (world == null) {
            throw new IllegalStateException("Cannot retain a machine position without a world");
        }
        var position = blockEntity.cfn_getBlockPos();
        machineChunkResidency.put(
            (world.provider.getDimension()), ChunkCoordUtils.mergeChunkCoords(position),
            new MachinePositionRecord(
                (world.provider.getDimension()), (position.toLong()), directMachineNode, ownerManager
            )
        );
    }

    @Nullable
    private static MachineState attached(CFNBlockEntityEx tile) {
        return tile instanceof MachineRuntimeAccess access ? access.cfn_getMachineState() : null;
    }

    private Throwable unregisterRouteCompletely(MachineState route, @Nullable Throwable failure) {
        try {
            route.unregister();
        } catch (RuntimeException | Error exception) {
            failure = aggregateFailure(failure, exception);
            try {
                route.unregister();
            } catch (RuntimeException | Error retryException) {
                failure = aggregateFailure(failure, retryException);
            }
        }
        return failure;
    }

    private void evictDisplacedMachineRoute(int dimensionId, long packedPosition, CFNBlockEntityEx replacement) {
        var displaced = MachineBindingIndex.INSTANCE.machineRoute(dimensionId, packedPosition);
        if (displaced != null && displaced.blockEntity != replacement) removeMachine(displaced.blockEntity, true);
    }

    public void addNode(INode node) {
        if (MachineBindingIndex.INSTANCE.isStopping()) return;
        if (node instanceof IEnergySupplyNode energySupplyNode) {
            var world = node.getWorld();
            int dimId = world.provider.getDimension();
            LongSet chunksCovered = indexSupplyNodeScope(energySupplyNode, dimId);
            bootstrapLoadedChunks(world, chunksCovered);
        }
    }

    private LongSet indexSupplyNodeScope(IEnergySupplyNode energySupplyNode, int dimensionId) {
        int nodeX = energySupplyNode.getPos().getX();
        int nodeZ = energySupplyNode.getPos().getZ();
        int range = (int) energySupplyNode.getEnergyScope();
        int minChunkX = (nodeX - range) >> 4;
        int maxChunkX = (nodeX + range) >> 4;
        int minChunkZ = (nodeZ - range) >> 4;
        int maxChunkZ = (nodeZ + range) >> 4;
        LongSet chunksCovered = new LongOpenHashSet();
        Long2ObjectMap<ReferenceSet<IEnergySupplyNode>> map = scopeNode.get(dimensionId);
        if (map == scopeNode.defaultReturnValue()) {
            map = new Long2ObjectOpenHashMap<>();
            map.defaultReturnValue(ReferenceSets.emptySet());
            scopeNode.put(dimensionId, map);
        }
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                long chunkCoordinate = ChunkCoordUtils.mergeChunkCoords(chunkX, chunkZ);
                chunksCovered.add(chunkCoordinate);
                ReferenceSet<IEnergySupplyNode> nodes = map.get(chunkCoordinate);
                if (nodes == map.defaultReturnValue()) {
                    nodes = new ReferenceOpenHashSet<>();
                    map.put(chunkCoordinate, nodes);
                }
                nodes.add(energySupplyNode);
            }
        }
        Object2ObjectMap<IEnergySupplyNode, LongSet> nodeScopeMap = nodeScope.get(dimensionId);
        if (nodeScopeMap == nodeScope.defaultReturnValue()) {
            nodeScopeMap = new Object2ObjectOpenHashMap<>();
            nodeScope.put(dimensionId, nodeScopeMap);
        }
        nodeScopeMap.put(energySupplyNode, LongSets.unmodifiable(chunksCovered));
        return chunksCovered;
    }

    public boolean rescanMachinesAroundNode(IEnergySupplyNode node) {
        if (MachineBindingIndex.INSTANCE.isStopping()) return false;
        long currentTick = warningTickCounter;
        long lastTick = nodeRescanTicks.getLong(node);
        if (currentTick - lastTick < NODE_RESCAN_COOLDOWN_TICKS) {
            return false;
        }
        nodeRescanTicks.put(node, currentTick);

        var world = node.getWorld();
        int nodeX = node.getPos().getX();
        int nodeZ = node.getPos().getZ();
        int range = (int) node.getEnergyScope();
        int minChunkX = (nodeX - range) >> 4;
        int maxChunkX = (nodeX + range) >> 4;
        int minChunkZ = (nodeZ - range) >> 4;
        int maxChunkZ = (nodeZ + range) >> 4;

        for (int cx = minChunkX; cx <= maxChunkX; ++cx) {
            for (int cz = minChunkZ; cz <= maxChunkZ; ++cz) {

                var chunk = world.getChunkProvider().getLoadedChunk(cx, cz);
                if (chunk == null || chunk.isEmpty()) {
                    continue;
                }
                for (var tileEntity : chunk.getTileEntityMap().values()) {
                    onBlockEntityReady(CFNBlockEntityEx.cfn_cast(tileEntity));
                }

            }
        }
        return true;
    }

    void initGrid(ObjectArrayList<IGrid> loaded) {
        if (MachineBindingIndex.INSTANCE.isStopping()) return;
        var bootstrapChunks = new Int2ObjectOpenHashMap<LongSet>();
        Object[] grids = loaded.elements();
        for (int i = 0, n = loaded.size(); i < n; ++i) {
            for (INode node : ((IGrid) grids[i]).getNodes()) {
                if (!(node instanceof IEnergySupplyNode energySupplyNode)) continue;
                int dim = node.getDimensionId();
                LongSet chunksCovered = indexSupplyNodeScope(energySupplyNode, dim);
                LongSet worldChunks = bootstrapChunks.computeIfAbsent(dim, ignored -> new LongOpenHashSet());
                worldChunks.addAll(chunksCovered);
            }
        }
        var iterator = bootstrapChunks.int2ObjectEntrySet().fastIterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            World world = DimensionManager.getWorld(entry.getIntKey());
            if (world != null) bootstrapLoadedChunks(world, entry.getValue());
        }
    }

    private void bootstrapLoadedChunks(World world, LongSet chunkCoordinates) {

        ReferenceSet<CFNBlockEntityEx> blockEntities = new ReferenceOpenHashSet<>();
        for (long chunkCoordinate : chunkCoordinates) {
            int chunkX = (int) (chunkCoordinate >> 32);
            int chunkZ = (int) chunkCoordinate;

            var chunk = world.getChunkProvider().getLoadedChunk(chunkX, chunkZ);
            if (chunk == null || chunk.isEmpty()) {
                continue;
            }
            markChunkLoaded((world.provider.getDimension()), chunkX, chunkZ);
            for (var blockEntity : chunk.getTileEntityMap().values()) {
                blockEntities.add(CFNBlockEntityEx.cfn_cast(blockEntity));
            }

        }
        for (CFNBlockEntityEx blockEntity : blockEntities) {
            submitLifecycle(blockEntity, MachineLifecyclePositionIndex.Action.TOPOLOGY_CHANGED);
        }
    }

    public void markChunkLoaded(int dimensionId, int chunkX, int chunkZ) {
        machineChunkResidency.markLoaded(dimensionId, ChunkCoordUtils.mergeChunkCoords(chunkX, chunkZ));
    }

    public void markChunkUnloaded(int dimensionId, int chunkX, int chunkZ) {
        long chunk = ChunkCoordUtils.mergeChunkCoords(chunkX, chunkZ);
        synchronized (lifecycleLock) {
            lifecyclePositions.releaseChunk(dimensionId, chunk, unloadedLifecycleEntities::add);
        }
        machineChunkResidency.markUnloaded(dimensionId, chunk);
    }

    public void clearDimensionChunkResidency(int dimensionId) {
        synchronized (lifecycleLock) {
            lifecyclePositions.releaseDimension(dimensionId, unloadedLifecycleEntities::add);
        }
        machineChunkResidency.clearDimensionResidency(dimensionId);
    }

    private void reconcileMachineChunkResidency() {
        synchronized (lifecycleLock) {
            for (CFNBlockEntityEx blockEntity : unloadedLifecycleEntities) cancelDiscoveryThrottle(blockEntity);
            unloadedLifecycleEntities.clear();
        }
        machineChunkResidency.tick(machineChunkTransitions);
    }

    private void dehydrateMachineChunk(int dimensionId, List<MachinePositionRecord> records) {
        Throwable failure = null;
        for (int index = 0, count = records.size(); index < count; index++) {
            MachinePositionRecord record = records.get(index);
            var route = MachineBindingIndex.INSTANCE.machineRoute(dimensionId, record.packedPosition());
            if (route == null) {
                continue;
            }
            try {
                removeMachine(route.blockEntity, false);
            } catch (RuntimeException | Error exception) {
                failure = aggregateFailure(failure, exception);
            }
        }
        if (failure != null) {
            CirculationFlowNetworks.LOGGER.error(
                "Failed to fully dehydrate machines in an unloaded chunk for dimension {}", dimensionId, failure
            );
            if (failure instanceof Error error) {
                throw error;
            }
        }
    }

    private boolean reconcileLoadedMachinePosition(int dimensionId,
                                                   long chunkCoordinate,
                                                   MachinePositionRecord record) {
        World world = DimensionManager.getWorld(dimensionId);
        if (world == null || world.getChunkProvider().getLoadedChunk(
            (int) (chunkCoordinate >> 32), (int) chunkCoordinate) == null) {
            return true;
        }
        BlockPos position = (BlockPos.fromLong((record.packedPosition())));

        var nativeBlockEntity = world.getTileEntity(position);

        if (!(nativeBlockEntity instanceof CFNBlockEntityEx blockEntity) || blockEntity.cfn_isRemoved()) {
            return hasScopeRetention(dimensionId, position, record);
        }
        if (!(blockEntity instanceof IMachineNodeBlockEntity) && blockEntity.cfn_isEnergyBlacklisted()) {
            return hasScopeRetention(dimensionId, position, record);
        }
        submitLifecycle(world, position, blockEntity, MachineLifecyclePositionIndex.Action.DISCOVERED, null);
        return true;
    }

    private boolean hasScopeRetention(int dimensionId, BlockPos position, MachinePositionRecord record) {
        if (record.directMachineNode()) {
            return false;
        }
        Long2ObjectMap<ReferenceSet<IEnergySupplyNode>> dimensionScopes = scopeNode.get(dimensionId);
        if (dimensionScopes == scopeNode.defaultReturnValue()) {
            return false;
        }
        ReferenceSet<IEnergySupplyNode> nodes = dimensionScopes.get(ChunkCoordUtils.mergeChunkCoords(position));
        if (nodes == null || nodes.isEmpty()) {
            return false;
        }
        for (IEnergySupplyNode node : nodes) {
            if (node.supplyScopeCheck(position)) {
                return true;
            }
        }
        return false;
    }

    private void submitPositionLifecycle(World world, BlockPos position, PositionNotice notice) {
        if (world.isRemote) return;
        synchronized (lifecycleLock) {
            if (CirculationFlowNetworks.isStopping()) return;
            positionLifecycleInbox.computeIfAbsent(world, ignored -> new Long2ObjectOpenHashMap<>())
                .put(position.toLong(), notice);
        }
    }

    private void loadPositionLifecycle() {
        synchronized (lifecycleLock) {
            if (positionLifecycleInbox.isEmpty()) return;
            var drained = positionLifecycleInbox;
            positionLifecycleInbox = positionLifecycleDrain;
            positionLifecycleDrain = drained;
        }
        try {
            var worlds = positionLifecycleDrain.reference2ObjectEntrySet().fastIterator();
            while (worlds.hasNext()) {
                var entry = worlds.next();
                World world = entry.getKey();
                int dimensionId = world.provider.getDimension();
                if (DimensionManager.getWorld(dimensionId) != world) continue;
                var positions = entry.getValue().long2ObjectEntrySet().fastIterator();
                while (positions.hasNext()) {
                    var item = positions.next();
                    long packed = item.getLongKey();
                    PositionNotice notice = item.getValue();
                    if (!machineChunkResidency.isMarkedLoaded(dimensionId,
                        MachineLifecyclePositionIndex.chunkOf(packed))) continue;

                    BlockPos pos = BlockPos.fromLong(packed);
                    var chunk = world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4);
                    var current = chunk == null ? null : world.getTileEntity(pos);
                    if (!(current instanceof CFNBlockEntityEx tile) || tile.cfn_isRemoved()) {
                        if (notice.excluded == null) retryPositionReady(world, packed, notice.attempts + 1);
                        continue;
                    }
                    if (notice.excluded != null) {
                        // An obsolete owner must not overwrite a pending discovery for a replacement tile.
                        MachineState runtime = attached(tile);
                        if (runtime == null || !isExactOwner(runtime.ownerManager, notice.excluded)) continue;
                        submitLifecycle(world, pos, tile, MachineLifecyclePositionIndex.Action.MANAGER_UNAVAILABLE,
                            notice.excluded);
                    } else {
                        submitLifecycle(world, pos, tile, MachineLifecyclePositionIndex.Action.READY, null);
                    }
                }
            }
        } finally {
            positionLifecycleDrain.clear();
        }
    }

    private void retryPositionReady(World world, long packed, int attempts) {
        if (attempts >= POSITION_READY_MAX_RESOLUTION_ATTEMPTS) {
            CirculationFlowNetworks.LOGGER.warn(
                "Dropping unresolved position READY at dimension {} position {} after {} tick-pre attempts",
                world.provider.getDimension(), EnergyHandlerRuntime.formatPosition(packed), attempts
            );
            return;
        }
        synchronized (lifecycleLock) {
            // New callbacks may already have signalled an unload or a new load during the lookup.
            var pending = positionLifecycleInbox.computeIfAbsent(world, ignored -> new Long2ObjectOpenHashMap<>());
            if (!pending.containsKey(packed)) pending.put(packed, new PositionNotice(null, attempts));
        }
    }

    private void submitLifecycle(BlockEntityLifeCycleEvent event,
                                 MachineLifecyclePositionIndex.Action action) {
        submitLifecycle(event.getWorld(), event.getPos(), CFNBlockEntityEx.cfn_cast(event.getBlockEntity()), action, null);
    }

    private void submitLifecycle(CFNBlockEntityEx blockEntity,
                                 MachineLifecyclePositionIndex.Action action) {
        var world = blockEntity.cfn_getWorld();
        var position = blockEntity.cfn_getBlockPos();
        if (world == null || position == null) {
            CirculationFlowNetworks.LOGGER.error("Cannot submit {} lifecycle for {} without a world and position",
                action, blockEntity.cfn_getTypeName());
            return;
        }
        submitLifecycle(world, position, blockEntity, action, null);
    }

    private void submitLifecycle(World world,
                                 BlockPos position,
                                 CFNBlockEntityEx blockEntity,
                                 MachineLifecyclePositionIndex.Action action,
                                 @Nullable IEnergyHandlerManager excludedManager) {
        LifecycleCommand command;
        synchronized (lifecycleLock) {
            if (world.isRemote || CirculationFlowNetworks.isStopping()) return;
            int dimensionId = (world.provider.getDimension());
            long packedPosition = (position.toLong());
            long generation = lifecyclePositions.submit(
                dimensionId, packedPosition, blockEntity, action
            );
            if (generation == -1L) {
                return;
            }
            command = new LifecycleCommand(
                dimensionId, packedPosition, blockEntity, generation, action, excludedManager
            );
            lifecycleInbox.add(command);
        }
    }

    private boolean isCurrentLifecycleCommand(LifecycleCommand command) {
        synchronized (lifecycleLock) {
            return isCurrentLifecycleCommandLocked(command);
        }
    }

    private boolean isCurrentLifecycleCommandLocked(LifecycleCommand command) {
        return lifecyclePositions.isCurrent(
            command.dimensionId(), command.packedPosition(), command.blockEntity(), command.generation(), command.action()
        );
    }

    private void applyLifecycleCommand(LifecycleCommand command) {
        var blockEntity = command.blockEntity();
        if (command.action() == MachineLifecyclePositionIndex.Action.INVALIDATE) {
            cancelDiscoveryThrottle(blockEntity);
            if (blockEntity instanceof IMachineNodeBlockEntity) {
                removeMachineNode(blockEntity);
            } else {
                removeMachine(blockEntity);
            }
            synchronized (lifecycleLock) {
                if (!isCurrentLifecycleCommandLocked(command)) return;
                lifecyclePositions.removeInvalidated(
                    command.dimensionId(), command.packedPosition(), command.blockEntity(), command.generation()
                );
            }
            long chunkCoordinate = ChunkCoordUtils.mergeChunkCoords((BlockPos.fromLong((command.packedPosition()))));
            if (machineChunkResidency.isMarkedLoaded(command.dimensionId(), chunkCoordinate)) {
                machineChunkResidency.remove(command.dimensionId(), chunkCoordinate, command.packedPosition());
            }
            return;
        }
        var world = blockEntity.cfn_getWorld();
        var position = blockEntity.cfn_getBlockPos();
        if (world == null || position == null
            || (world.provider.getDimension()) != command.dimensionId()
            || (position.toLong()) != command.packedPosition()
            || !isCurrentBlockEntity(blockEntity)) {
            try {
                cancelDiscoveryThrottle(blockEntity);
                removeMachine(blockEntity, false);
            } finally {
                synchronized (lifecycleLock) {
                    lifecyclePositions.releaseCurrent(command.dimensionId(), command.packedPosition(), blockEntity,
                        command.generation(), command.action());
                }
            }
            return;
        }
        if (command.action() == MachineLifecyclePositionIndex.Action.DISCOVERED) {
            submitLifecycle(
                world, position, blockEntity, MachineLifecyclePositionIndex.Action.DISCOVERY_RETRY, null
            );
            return;
        }
        if (command.action() == MachineLifecyclePositionIndex.Action.READY) {
            cancelDiscoveryThrottle(blockEntity);
        }
        evictDisplacedMachineRoute(command.dimensionId(), command.packedPosition(), blockEntity);
        RegistrationResult result;
        if (blockEntity instanceof IMachineNodeBlockEntity) {
            if (command.action() == MachineLifecyclePositionIndex.Action.MANAGER_UNAVAILABLE) {
                result = RegistrationResult.ALREADY_REGISTERED;
            } else {
                result = addMachineNode(blockEntity);
            }
        } else {
            IEnergyHandlerManager excludedManager = command.excludedManager();
            if (command.action() == MachineLifecyclePositionIndex.Action.MANAGER_UNAVAILABLE) {
                if (excludedManager == null) {
                    throw new IllegalStateException("Manager-unavailable lifecycle is missing its exact owner");
                }
                MachineState runtime = attached(blockEntity);
                if (runtime == null || !isExactOwner(runtime.ownerManager, excludedManager)) {
                    result = RegistrationResult.ALREADY_REGISTERED;
                } else {
                    result = addMachine(blockEntity, excludedManager, true);
                }
            } else {
                if (excludedManager != null) {
                    throw new IllegalStateException("Only manager-unavailable lifecycle may exclude a manager");
                }
                result = addMachine(blockEntity, null, false);
            }
        }
        if (result == RegistrationResult.UNSUPPORTED
            && command.action() != MachineLifecyclePositionIndex.Action.DISCOVERED) {
            synchronized (lifecycleLock) {
                lifecyclePositions.releaseCurrent(
                    command.dimensionId(), command.packedPosition(), command.blockEntity(), command.generation(),
                    command.action()
                );
            }
        } else if (result == RegistrationResult.REGISTERED || result == RegistrationResult.ALREADY_REGISTERED
            || result == RegistrationResult.UNSUPPORTED) {
            synchronized (lifecycleLock) {
                if (!isCurrentLifecycleCommandLocked(command)) return;
                lifecyclePositions.markApplied(
                    command.dimensionId(), command.packedPosition(), command.blockEntity(), command.generation(),
                    command.action()
                );
            }
        } else if (result == RegistrationResult.STALE || result == RegistrationResult.WAITING_FOR_SCOPE) {
            synchronized (lifecycleLock) {
                lifecyclePositions.releaseCurrent(
                    command.dimensionId(), command.packedPosition(), command.blockEntity(), command.generation(),
                    command.action()
                );
            }
        } else {
            deferLifecycle(command);
        }
    }

    private void deferLifecycle(LifecycleCommand command) {
        synchronized (lifecycleLock) {
            if (!isCurrentLifecycleCommandLocked(command)) return;
            lifecyclePositions.markDeferred(
                command.dimensionId(), command.packedPosition(), command.blockEntity(), command.generation(),
                command.action()
            );
        }
        CFNBlockEntityEx blockEntity = command.blockEntity();
        if (isCurrentBlockEntity(blockEntity) && blockEntity.cfn_getEnergyThrottleTimer() == 0
            && blockEntity.cfn_getEnergyLastThrottleTimer() == 0) {
            rememberMachinePosition(blockEntity, null, blockEntity instanceof IMachineNodeBlockEntity);
            scheduleDiscoveryThrottle(blockEntity, 20);
        }
    }

    private void loadCache() {
        synchronized (lifecycleLock) {
            if (lifecycleDraining || lifecycleInbox.isEmpty()) {
                return;
            }
            lifecycleDraining = true;
            // Unloads release generations in the position index. The current-command check
            // below discards stale work without scanning both queues for each unloaded chunk.
            var drained = lifecycleInbox;
            lifecycleInbox = lifecycleDrain;
            lifecycleDrain = drained;
        }
        try {
            for (int index = 0, count = lifecycleDrain.size(); index < count; index++) {
                LifecycleCommand command = lifecycleDrain.get(index);
                if (!isCurrentLifecycleCommand(command)) {
                    continue;
                }
                try {
                    applyLifecycleCommand(command);
                } catch (RuntimeException exception) {
                    CirculationFlowNetworks.LOGGER.error(
                        "Failed to commit block entity lifecycle at dimension {} position {} generation {}",
                        command.dimensionId(), EnergyHandlerRuntime.formatPosition(command.packedPosition()),
                        command.generation(), exception
                    );
                    deferLifecycle(command);
                }
            }
        } finally {
            lifecycleDrain.clear();
            synchronized (lifecycleLock) {
                lifecycleDraining = false;
            }
        }
    }

    public void removeNode(INode node) {
        LongSet coveredChunks = null;
        if (node instanceof IEnergySupplyNode supply) {
            int dimId = supply.getDimensionId();
            nodeRescanTicks.removeLong(supply);
            var nodeScopes = nodeScope.get(dimId);
            if (nodeScopes != nodeScope.defaultReturnValue()) coveredChunks = nodeScopes.remove(supply);
            var chunks = scopeNode.get(dimId);
            if (coveredChunks != null && chunks != scopeNode.defaultReturnValue()) {
                var keys = coveredChunks.iterator();
                while (keys.hasNext()) {
                    long key = keys.nextLong();
                    var set = chunks.get(key);
                    if (set != chunks.defaultReturnValue() && set.remove(supply) && set.isEmpty()) chunks.remove(key);
                }
            }
        }

        Throwable failure = null;
        // Detach the reverse set first. Removing the last link can now release a machine
        // without copying this entire set or mutating the collection being traversed.
        var connected = gridMachineMap.remove(node);
        for (CFNBlockEntityEx machine : connected) {
            MachineState state = attached(machine);
            if (state == null || !state.links.containsKey(node)) continue;
            if (state.machineNode) {
                state.links.remove(node);
                if (state.links.isEmpty()) machineGridMap.remove(machine);
                continue;
            }
            if (!(node instanceof IEnergySupplyNode supply)) continue;
            try {
                notifyMachineLink(machine, supply, false);
            } catch (RuntimeException | Error exception) {
                failure = aggregateFailure(failure, exception);
            }
            try {
                if (state.links.size() == 1) {
                    removeMachine(machine, false);
                } else {
                    state.removeSupplyNode(supply);
                    state.topologyChanged();
                }
            } catch (RuntimeException | Error exception) {
                failure = aggregateFailure(failure, exception);
            }
        }
        if (coveredChunks != null && !coveredChunks.isEmpty()) {
            int dimId = node.getDimensionId();
            machineChunkResidency.removeIf(dimId, coveredChunks, record -> !record.directMachineNode()
                && !hasScopeRetention(dimId, BlockPos.fromLong(record.packedPosition()), record));
        }
        throwCleanupFailure(failure);
    }

    public void onServerStop() {
        EnergyHandlerRuntime.stopBindings();
        scopeNode.clear();
        nodeScope.clear();
        gridMachineMap.clear();
        machineGridMap.clear();
        machineChunkResidency.clear();
        for (CFNBlockEntityEx blockEntity : discoveryThrottleMembership.keySet()) {
            blockEntity.cfn_setEnergyThrottleTimer(0);
        }
        for (int index = 0; index < discoveryThrottleWheel.size(); index++) {
            discoveryThrottleWheel.get(index).clear();
        }
        discoveryThrottleDrain.clear();
        discoveryThrottleMembership.clear();
        discoveryThrottleCursor = 0;
        discoveryThrottleWheelCursor = 0;
        deferredInteractionQueries.clear();
        deferredInteractionQueryDrain.clear();
        machineInteractionDemandEpoch = Long.MIN_VALUE;
        nodeRescanTicks.clear();
        bindingWarningSlots.clear();
        warningTickCounter = 0L;
        resetWarningSync();
        warningDimensions.clear();
        synchronized (lifecycleLock) {
            lifecyclePositions.clear();
            unloadedLifecycleEntities.clear();
            lifecycleInbox.clear();
            lifecycleDrain.clear();
            positionLifecycleInbox.clear();
            positionLifecycleDrain.clear();
            lifecycleDraining = false;
        }
        interactionEpoch = 0L;
    }

    public @NotNull ReferenceSet<IEnergySupplyNode> getEnergyNodes(World world, BlockPos pos) {
        return getEnergyNodes(world, pos.getX() >> 4, pos.getZ() >> 4);
    }

    public @NotNull ReferenceSet<IEnergySupplyNode> getEnergyNodes(World world, int chunkX, int chunkZ) {
        var map = scopeNode.get((world.provider.getDimension()));
        return map.get(ChunkCoordUtils.mergeChunkCoords(chunkX, chunkZ));
    }

    public @NotNull Set<CFNBlockEntityEx> getMachinesSuppliedBy(IEnergySupplyNode node) {
        return gridMachineMap.getOrDefault(node, ReferenceSets.emptySet());
    }

    /**
     * Returns the current-tick interaction totals owned by a registered machine route.
     * Transfers through every linked grid contribute to this one tracker.
     *
     * <p>Per-machine accounting is demand-driven, so this call renews the accounting window. A tracker that was
     * not being observed reports the current tick as zero and becomes accurate from the next tick onward.
     */
    @Nullable
    public synchronized Interaction getMachineInteraction(CFNBlockEntityEx blockEntity) {
        Objects.requireNonNull(blockEntity, "blockEntity");
        renewMachineInteractionDemand();
        MachineState route = attached(blockEntity);
        return route != null && route.isQueryable() ? route.interaction : null;
    }

    /**
     * Keeps per-machine interaction accounting alive for {@link #MACHINE_INTERACTION_DEMAND_TICKS} more ticks.
     *
     * <p>Reading a machine-scoped tracker renews the window automatically. A consumer whose read is a one-shot
     * action rather than a poll should call this while the read is still upcoming — otherwise the first read
     * after a quiet period reports the current tick as zero.
     */
    public void renewMachineInteractionDemand() {
        long epoch = interactionEpoch;
        long renewed = epoch > Long.MAX_VALUE - MACHINE_INTERACTION_DEMAND_TICKS
            ? Long.MAX_VALUE
            : epoch + MACHINE_INTERACTION_DEMAND_TICKS;
        if (renewed > machineInteractionDemandEpoch) {
            machineInteractionDemandEpoch = renewed;
        }
    }

    /** Reports whether any consumer read a machine-scoped tracker recently enough to require accounting. */
    private boolean isMachineInteractionDemanded() {
        return interactionEpoch <= machineInteractionDemandEpoch;
    }

    /**
     * Returns one consistent priority and binding-identity snapshot for a currently connected machine.
     * The target must still own its registered, bound and routed runtime and at least one active grid slot.
     *
     * @param blockEntity exact block-entity identity being inspected
     * @return current priority state, or {@code null} when the target is not currently configurable
     */
    @Nullable
    public synchronized ConnectedMachinePriority getConnectedMachinePriority(CFNBlockEntityEx blockEntity) {
        Objects.requireNonNull(blockEntity, "blockEntity");
        MachineState route = attached(blockEntity);
        if (route == null || !route.isPriorityConfigurable(blockEntity)) {
            return null;
        }
        return new ConnectedMachinePriority(
            blockEntity.cfn_getEnergyPriority(), route.context.bindingGeneration
        );
    }

    /**
     * Queues a runtime priority update and then persists it when the submitted binding identity is still current.
     * The generation check, exact block-entity identity check and route/grid validation execute in this one synchronized
     * critical section so a stale GUI cannot modify a replacement machine at the same position.
     *
     * @param blockEntity exact current block-entity identity resolved by the server
     * @param expectedGeneration binding generation returned by {@link #getConnectedMachinePriority(CFNBlockEntityEx)}
     * @param priority complete signed integer priority to apply
     * @return {@code true} when the matching current binding accepted the update; otherwise {@code false}
     */
    public synchronized boolean setConnectedMachinePriority(CFNBlockEntityEx blockEntity,
                                                            long expectedGeneration,
                                                            int priority) {
        Objects.requireNonNull(blockEntity, "blockEntity");
        MachineState route = attached(blockEntity);
        if (route == null || !route.isPriorityConfigurable(blockEntity)
            || route.context.bindingGeneration != expectedGeneration) {
            return false;
        }
        if (blockEntity.cfn_getEnergyPriority() == priority) {
            return true;
        }
        MachineBindingIndex.INSTANCE.updateMachinePriority(
            route.dimensionId, route.packedPosition, route, priority
        );
        blockEntity.cfn_setEnergyPriority(priority);
        return true;
    }

    /** Immutable GUI authority snapshot for one connected machine binding. */
    public static final class ConnectedMachinePriority {
        private final int priority;
        private final long bindingGeneration;

        private ConnectedMachinePriority(int priority, long bindingGeneration) {
            this.priority = priority;
            this.bindingGeneration = bindingGeneration;
        }

        /** Returns the persistent full-range signed machine priority. */
        public int priority() {
            return priority;
        }

        /** Returns the runtime binding identity that must accompany a later priority submission. */
        public long bindingGeneration() {
            return bindingGeneration;
        }
    }

    @Nullable
    private static HubMetadata getHubMetadata(@Nullable IGrid grid) {
        if (grid == null) {
            return null;
        }
        IHubNode hubNode = grid.getHubNode();
        return hubNode != null ? hubNode.getHubData() : null;
    }

    static void recordDistributedChannelTickTimeNanos(RoutingGroup channel,
                                                      long durationNanos) {
        if (durationNanos <= 0L) {
            return;
        }
        int gridCount = channel.gridCount();
        if (gridCount == 0) {
            return;
        }
        long baseShare = durationNanos / gridCount;
        long remainder = durationNanos % gridCount;
        int recipients = baseShare == 0L ? (int) remainder : gridCount;
        long epoch = channel.routingEpoch();
        for (int index = 0; index < recipients; ++index) {
            long share = baseShare + (index < remainder ? 1L : 0L);
            ((Grid) channel.gridAt(index)).getInteraction().recordGridTickTimeNanos(share, epoch);
        }
    }

    @Nullable
    private IEnergyHandler.EnergyType getOverride(@Nullable EnergyTypeOverrideManager overrideManager,
                                                  int dimId,
                                                  long posLong) {
        if (overrideManager == null || overrideManager.isEmpty()) {
            return null;
        }
        Long2ObjectMap<IEnergyHandler.EnergyType> dimOverrides = overrideManager.getOverridesForDim(dimId);
        return dimOverrides == null ? null : dimOverrides.get(posLong);
    }

    boolean advanceWarningTick() {
        warningTickCounter++; // Also drives the manual node rescan cooldown.
        if (!CFNConfig.NODE.rendering.energyWarningIcons) {
            if (warningSyncActive) resetWarningSync();
            return false;
        }
        if (warningTickCounter % WARNING_EVALUATION_INTERVAL_TICKS != 0L) return false;
        warningSyncActive = true;
        return true;
    }

    // A fresh session lets clients accept revision 1 after a server-side toggle.
    private String warningDimension(int dimension) {
        String key = warningDimensions.get(dimension);
        if (key == null) {
            key = "legacy:" + dimension;
            warningDimensions.put(dimension, key);
        }
        return key;
    }

    private void resetWarningSync() {
        warningSyncActive = false;
        observedReceivers.clear();
        warningPositionsScratch.clear();
        warningObservers.clear();
        warningSnapshots.clear();
        onlineWarningPlayerIdsScratch.clear();
        warningPlayersVersion = Long.MIN_VALUE;
        warningPlayerCount = 0;
        if (warningSessionGeneration == Long.MAX_VALUE) {
            throw new IllegalStateException("Energy warning session generation exhausted");
        }
        warningSessionGeneration++;
    }

    private void clearWarningPositionsScratch() {
        for (var positions : warningPositionsScratch.values()) {
            positions.clear();
        }
    }

    /**
     * Updates the chunk window that currently has a warning observer. Sampling a warning costs a real handler
     * read, so the render-distance test that {@link #sendWarningsToNearbyPlayers} applies to finished snapshots
     * is hoisted in front of sampling: a machine no player is near is never probed at all.
     */
    private void refreshWarningObserverChunks(MinecraftServer server) {
        var players = server.getPlayerList().getPlayers();
        long version = HubChannelManager.INSTANCE.getOnlinePlayersVersion();
        boolean rosterChanged = warningPlayersVersion != version || warningPlayerCount != players.size();
        if (rosterChanged) {
            onlineWarningPlayerIdsScratch.clear();
        }
        for (int index = 0; index < players.size(); index++) {
            var player = players.get(index);
            UUID playerId = (player.getUniqueID());
            if (rosterChanged) {
                onlineWarningPlayerIdsScratch.add(playerId);
            }
            BlockPos position = (player.getPosition());
            warningObservers.update(playerId, warningDimension(player.dimension),
                ChunkCoordUtils.getChunkX(position), ChunkCoordUtils.getChunkZ(position));
        }
        if (rosterChanged) {
            warningObservers.retainPlayers(onlineWarningPlayerIdsScratch);
            warningSnapshots.retainPlayers(onlineWarningPlayerIdsScratch);
            warningPlayersVersion = version;
            warningPlayerCount = players.size();
        }
    }

    private void settleAccountWarnings() {
        if (warningObserverChunksScratch.isEmpty()) return;
        collectBindingWarnings(warningPositionsScratch, warningObserverChunksScratch);
        Object[] receivers = observedReceivers.elements();
        for (int i = 0, n = observedReceivers.size(); i < n; ++i) {
            MachineMembership slot = (MachineMembership) receivers[i];
            // End callbacks may quarantine or detach a binding before settlement.
            if (slot.bucket != null && slot.bucket.role() == IEnergyHandler.EnergyType.RECEIVE) {
                slot.collectWarning(warningPositionsScratch, interactionEpoch, warningObserverChunksScratch);
            }
        }
    }

    private void collectBindingWarnings(Object2ObjectMap<String, LongSet> warnings,
                                        Object2ObjectMap<String, LongSet> observers) {
        // Faulted slots have left the transfer indexes. Only visit this small fault set, without
        // querying capabilities or waking up healthy, full, or unobserved machines.
        for (MachineMembership slot : bindingWarningSlots) {
            if (slot.warningDimensionKey != null && slot.hasWarningObserver(observers)) {
                slot.addWarningPosition(warnings);
            }
        }
    }

    private void prepareAccountWarnings() {
        if (warningObserverChunksScratch.isEmpty()) return;
        RoutingIndex groups = RoutingIndex.INSTANCE;
        for (int i = 0, n = groups.size(); i < n; ++i) {
            PriorityRoleIndex receivers = groups.at(i).receive();
            for (var bucket = receivers.firstBucket(); bucket != null; bucket = bucket.next()) {
                Object[] members = bucket.elements();
                for (int j = 0, count = bucket.participantCount(); j < count; ++j) {
                    MachineMembership slot = (MachineMembership) members[j];
                    if (slot.prepareWarning(interactionEpoch, warningObserverChunksScratch)) observedReceivers.add(slot);
                }
            }
        }
    }

    private void sendWarningsToNearbyPlayers(MinecraftServer server) {
        var dimensions = warningPositionsScratch.object2ObjectEntrySet().fastIterator();
        while (dimensions.hasNext()) {
            var entry = dimensions.next();
            warningObservers.preparePositions(entry.getKey(), entry.getValue());
        }
        var players = server.getPlayerList().getPlayers();
        for (int index = 0, count = players.size(); index < count; index++) {
            var player = players.get(index);
            UUID playerId = (player.getUniqueID());
            String dimensionKey = warningDimension(player.dimension);
            LongSet dimWarnings = warningPositionsScratch.get(dimensionKey);
            if (dimWarnings == null) {
                dimWarnings = LongSets.EMPTY_SET;
            }
            try {
                warningSnapshots.synchronize(
                    playerId,
                    dimensionKey,
                    warningTickCounter,
                    warningObservers.candidates(dimensionKey, dimWarnings,
                        MathHelper.floor(player.posX) >> 4,
                        MathHelper.floor(player.posZ) >> 4),
                    packed -> player.getDistanceSq(ChunkCoordUtils.blockX(packed) + 0.5D,
                        ChunkCoordUtils.blockY(packed) + 1.25D, ChunkCoordUtils.blockZ(packed) + 0.5D)
                        <= WARNING_RENDER_DISTANCE_SQ,
                    (snapshotDimensionKey, revision, positions) -> sendWarningSnapshot(
                        player, snapshotDimensionKey, revision, positions)
                );
            } catch (RuntimeException exception) {
                CirculationFlowNetworks.LOGGER.error("Failed to update energy warnings for player {}", playerId, exception);
            }
        }
    }

    private void sendWarningSnapshot(EntityPlayerMP player, String dimensionKey, long revision, LongCollection positions) {
        // Config reload may happen between sampling and dispatch.
        if (!CFNConfig.NODE.rendering.energyWarningIcons) return;
        CirculationFlowNetworks.sendToPlayer(
            new EnergyWarningRendering(dimensionKey, warningSessionGeneration, revision, positions), player);
    }

    enum Status {
        EXTRACT,
        INTERACTION,
        RECEIVE;

        void interaction(long value, @Nullable BigInteger large,
                         @Nullable MachineMembership sender,
                         @Nullable MachineMembership receiver,
                         long epoch) {
            if (large == null ? value <= 0 : large.signum() <= 0) {
                throw new IllegalArgumentException("Settled interaction value must be positive");
            }
            if (INSTANCE.isMachineInteractionDemanded()) {
                if (sender != null) {
                    sender.recordMachineOutput(value, large, epoch);
                }
                if (receiver != null) {
                    receiver.recordMachineInput(value, large, epoch);
                }
            }
            // Local storage movements count only the storage side. Across grids both
            // hubs must see the settled flow, including deferred AE2 acceptance.
            boolean crossesGrids = sender != null && receiver != null
                && sender.interactionGrid != receiver.interactionGrid;
            if (sender != null && (this != RECEIVE || crossesGrids)) {
                sender.recordGridOutput(value, large, epoch);
            }
            if (receiver != null && (this != EXTRACT || crossesGrids)) {
                receiver.recordGridInput(value, large, epoch);
            }
        }

    }

    private static final class PositionNotice {
        static final PositionNotice READY = new PositionNotice(null, 0);
        @Nullable final IEnergyHandlerManager excluded;
        final int attempts;

        PositionNotice(@Nullable IEnergyHandlerManager excluded, int attempts) {
            this.excluded = excluded;
            this.attempts = attempts;
        }
    }

    private static final class MachinePositionRecord implements MachineChunkResidencyIndex.PositionRecord {
        private final int dimensionId;
        private final long packedPosition;
        private final boolean directMachineNode;
        @Nullable
        private final IEnergyHandlerManager ownerManager;
        private final int ownerPriority;

        private MachinePositionRecord(int dimensionId,
                                      long packedPosition,
                                      boolean directMachineNode,
                                      @Nullable IEnergyHandlerManager ownerManager) {
            this.dimensionId = dimensionId;
            this.packedPosition = packedPosition;
            this.directMachineNode = directMachineNode;
            this.ownerManager = ownerManager;
            ownerPriority = ownerManager == null ? Integer.MIN_VALUE : ownerManager.getPriority();
        }

        @Override
        public long packedPosition() {
            return packedPosition;
        }

        private int dimensionId() {
            return dimensionId;
        }

        private boolean directMachineNode() {
            return directMachineNode;
        }

        @Nullable
        private IEnergyHandlerManager ownerManager() {
            return ownerManager;
        }

        private int ownerPriority() {
            return ownerPriority;
        }
    }

    static final class LifecycleCommand {

        private final int dimensionId;
        private final long packedPosition;
        private final CFNBlockEntityEx blockEntity;
        private final long generation;
        private final MachineLifecyclePositionIndex.Action action;
        @Nullable
        private final IEnergyHandlerManager excludedManager;

        LifecycleCommand(int dimensionId, long packedPosition, CFNBlockEntityEx blockEntity,
                         long generation,
                         MachineLifecyclePositionIndex.Action action,
                         @Nullable IEnergyHandlerManager excludedManager) {
            this.dimensionId = dimensionId;
            this.packedPosition = packedPosition;
            this.blockEntity = blockEntity;
            this.generation = generation;
            this.action = action;
            this.excludedManager = excludedManager;
        }

        private int dimensionId() {
            return dimensionId;
        }

        private long packedPosition() {
            return packedPosition;
        }

        CFNBlockEntityEx blockEntity() {
            return blockEntity;
        }

        private long generation() {
            return generation;
        }

        private MachineLifecyclePositionIndex.Action action() {
            return action;
        }

        @Nullable
        private IEnergyHandlerManager excludedManager() {
            return excludedManager;
        }
    }

    /** One attached object owns capability lifetime, route state and all grid relationships. */
    public static final class MachineState extends MachineBindingIndex.Binding {
        @Nullable private final IEnergyHandlerManager ownerManager;
        private final int ownerPriority;
        private final boolean machineNode;
        private final Interaction interaction = new Interaction(true);
        // Most tiles participate in just one grid. Each row owns its edge count, even while shielded.
        private final ObjectArrayList<MachineMembership> slots = new ObjectArrayList<>(1);
        private final Reference2ObjectOpenHashMap<INode, SupplyLink> links =
            new Reference2ObjectOpenHashMap<>(1);
        @Nullable private IGrid machineNodeGrid;
        private int priority;
        private boolean routeEnabled;
        private int roleStart, roleEnd;
        private boolean disposed;
        private boolean disposing;

        MachineState(CFNBlockEntityEx blockEntity, IEnergyHandler handler, @Nullable MappedEnergyHandlerProvider provider,
                     @Nullable IEnergyHandlerManager manager, int dimensionId, long packedPosition) {
            super(MachineBindingIndex.INSTANCE, blockEntity, handler, provider, dimensionId, packedPosition);
            ownerManager = manager;
            ownerPriority = manager == null ? Integer.MIN_VALUE : manager.getPriority();
            priority = blockEntity.cfn_getEnergyPriority();
            machineNode = blockEntity instanceof IMachineNodeBlockEntity;
        }

        private void install() {
            MachineBindingIndex.INSTANCE.bind(this);
        }

        private void release() {
            EnergyHandlerRuntime.unbind(this);
        }

        private boolean isQueryable() {
            return registered && routed && !disposed && isActive() && attached(blockEntity) == this;
        }

        private boolean isPriorityConfigurable(CFNBlockEntityEx expectedBlockEntity) {
            return blockEntity == expectedBlockEntity && isQueryable() && routeEnabled && !slots.isEmpty();
        }

        private void register() {
            if (registered || disposed) {
                throw new IllegalStateException("Machine route cannot be registered in its current state");
            }
            MachineBindingIndex.INSTANCE.registerMachineRoute(dimensionId, packedPosition, this);
        }

        private void removeSupplyNode(IEnergySupplyNode node) {
            SupplyLink edge = links.remove(node);
            if (edge != null) {
                Throwable failure = null;
                try {
                    edge.unregister();
                } catch (RuntimeException | Error exception) {
                    failure = aggregateFailure(failure, exception);
                    try {
                        edge.unregister();
                    } catch (RuntimeException | Error retryException) {
                        failure = aggregateFailure(failure, retryException);
                    }
                }
                throwCleanupFailure(failure);
            }
        }

        private void topologyChanged() {
            if (!registered || disposed || !routed) {
                return;
            }
            if (machineNode) {
                refreshMachineNodeGrid();
            }
            rebuildRouteConfiguration();
        }

        private void unregister() {
            if (!registered) {
                if (!disposed) {
                    close();
                }
                return;
            }
            MachineBindingIndex.INSTANCE.unregisterMachineRoute(dimensionId, packedPosition, this);
        }

        @Override
        public void close() {
            if (disposed) {
                return;
            }
            if (disposing) {
                throw new IllegalStateException("Machine route disposal is already in progress");
            }
            disposing = true;
            Throwable failure = null;
            try {
                var edges = links.reference2ObjectEntrySet().fastIterator();
                while (edges.hasNext()) {
                    SupplyLink edge = edges.next().getValue();
                    if (edge == null) continue;
                    try {
                        edge.unregister();
                    } catch (RuntimeException | Error exception) {
                        failure = aggregateFailure(failure, exception);
                        try {
                            edge.unregister();
                        } catch (RuntimeException | Error retryException) {
                            failure = aggregateFailure(failure, retryException);
                        }
                    }
                }
                links.clear();
                failure = detachSlots(failure, true);
                routed = false;
                routeEnabled = false;
                machineNodeGrid = null;
                disposed = true;
                if (failure != null) {
                    CirculationFlowNetworks.LOGGER.error("Failed to dispose machine route at dimension {} position {}",
                        dimensionId, EnergyHandlerRuntime.formatPosition(packedPosition), failure);
                    throwCleanupFailure(failure);
                }
            } finally {
                disposing = false;
            }
        }

        @Override
        public void revoke() {
            routed = false;
            routeEnabled = false;
            throwCleanupFailure(detachSlots(null, false));
        }

        @Override
        public void refresh() {
            if (disposed) {
                return;
            }
            routed = true;
            if (machineNode) {
                refreshMachineNodeGrid();
            }
            rebuildRouteConfiguration();
        }

        @Override
        public void updateMachinePriority(int priority) {
            final Object[] members = slots.elements();
            final int size = slots.size();
            GridParticipantIndex.MoveRollback[] rollbacks = size > 1
                ? new GridParticipantIndex.MoveRollback[size] : null;
            try {
                for (int i = 0; i < size; ++i) ((MachineMembership) members[i]).validatePriority(this.priority);
                for (int i = 0; i < size; ++i) {
                    var rollback = ((MachineMembership) members[i]).updatePriority(priority);
                    if (rollbacks != null) rollbacks[i] = rollback;
                }
            } catch (RuntimeException exception) {
                boolean rollbackFailed = exception instanceof GridParticipantIndex.MoveRollbackException;
                for (int index = rollbacks == null ? -1 : rollbacks.length - 1; index >= 0; index--) {
                    GridParticipantIndex.MoveRollback rollback = rollbacks[index];
                    if (rollback == null) {
                        continue;
                    }
                    try {
                        rollback.owner().rollbackMove(rollback);
                    } catch (RuntimeException rollbackException) {
                        exception.addSuppressed(rollbackException);
                        rollbackFailed = true;
                    }
                }
                if (rollbackFailed) {
                    throw new MachineBindingIndex.PriorityRollbackException(exception);
                }
                throw exception;
            }
            this.priority = priority;
        }

        private void refreshMachineNodeGrid() {
            IMachineNodeBlockEntity machineNodeEntity = (IMachineNodeBlockEntity) blockEntity;
            INode node = machineNodeEntity.getNode();
            IGrid currentGrid = node != null && node.isActive() ? node.getGrid() : null;
            if (machineNodeGrid == currentGrid) {
                return;
            }
            moveGridContribution(machineNodeGrid, currentGrid);
            machineNodeGrid = currentGrid;
        }

        public void moveGridContribution(@Nullable IGrid oldGrid, @Nullable IGrid newGrid) {
            if (oldGrid == newGrid) {
                return;
            }
            if (newGrid != null) {
                incrementGridRefCount(newGrid);
            }
            try {
                if (oldGrid != null) {
                    decrementGridRefCount(oldGrid);
                }
            } catch (RuntimeException | Error exception) {
                if (newGrid != null) {
                    try {
                        decrementGridRefCount(newGrid);
                    } catch (RuntimeException | Error rollbackException) {
                        exception.addSuppressed(rollbackException);
                    }
                }
                throw exception;
            }
        }

        private int membershipIndex(IGrid grid) {
            final Object[] entries = slots.elements();
            for (int i = 0, n = slots.size(); i < n; ++i) {
                if (((MachineMembership) entries[i]).interactionGrid == grid) return i;
            }
            return -1;
        }

        private void incrementGridRefCount(IGrid grid) {
            int index = membershipIndex(grid);
            if (index >= 0) {
                MachineMembership member = slots.get(index);
                member.gridReferences = Math.incrementExact(member.gridReferences);
                return;
            }
            MachineMembership slot = new MachineMembership(blockEntity, packedPosition, interaction);
            slot.interactionGrid = grid;
            slot.gridReferences = 1;
            try {
                if (routeEnabled) configureSlot(grid, slot);
                slots.add(slot);
            } catch (RuntimeException | Error exception) {
                try {
                    slot.detachGrid();
                } catch (RuntimeException | Error rollbackException) {
                    exception.addSuppressed(rollbackException);
                }
                throw exception;
            }
        }

        private void decrementGridRefCount(IGrid grid) {
            int index = membershipIndex(grid);
            if (index < 0) throw new IllegalStateException("Effective machine-grid reference count underflow");
            MachineMembership member = slots.get(index);
            if (member.gridReferences > 1) {
                --member.gridReferences;
                return;
            }
            member.detachGrid();
            slots.remove(index);
        }

        /** Capture only still-live memberships. World, override and grid lookups stay on the server. */
        boolean captureRoles(ObjectArrayList<MachineMembership> rows) {
            if (disposed || !routeEnabled || slots.isEmpty() || !isActive() || cleanForRouting()
                || MachineBindingIndex.INSTANCE.isEnergyThrottled(blockEntity)) return false;
            if (machineNode) {
                INode node = ((IMachineNodeBlockEntity) blockEntity).getNode();
                if (node == null || !node.isActive() || node.getGrid() != machineNodeGrid) return false;
            } else if (INSTANCE.getOverride(EnergyTypeOverrideManager.get(), dimensionId, packedPosition) != null) {
                return false;
            }
            if (!loadedAndUnshielded()) return false;
            roleStart = rows.size();
            final Object[] members = slots.elements();
            for (int i = 0, n = slots.size(); i < n; ++i) {
                MachineMembership member = (MachineMembership) members[i];
                if (member.hubMetadata == getHubMetadata(member.interactionGrid)) rows.add(member);
            }
            roleEnd = rows.size();
            return roleStart < roleEnd;
        }

        void prepareRoles(Object[] rows) {
            // All memberships of the same handler are owned by one task.
            for (int i = roleStart; i < roleEnd; ++i) {
                MachineMembership member = (MachineMembership) rows[i];
                member.previewRole = EnergyHandlerRuntime.type(handler(), member.hubMetadata, context);
            }
        }

        private boolean loadedAndUnshielded() {
            var world = blockEntity.cfn_getWorld();
            return world != null && world.getChunkProvider().getLoadedChunk(
                ChunkCoordUtils.getChunkX(position), ChunkCoordUtils.getChunkZ(position)) != null
                && !CirculationShielderManager.INSTANCE.isBlockedByShielder(dimensionId, position);
        }

        private void rebuildRouteConfiguration() {
            routeEnabled = routed && loadedAndUnshielded();
            if (!routeEnabled) {
                throwCleanupFailure(detachSlots(null, false));
                return;
            }
            if (isActive() && !MachineBindingIndex.INSTANCE.isEnergyThrottled(blockEntity)) {
                MachineBindingIndex.INSTANCE.beginEnergyRoleEvaluation(blockEntity);
            }
            final Object[] members = slots.elements();
            for (int i = 0, n = slots.size(); i < n; ++i) {
                MachineMembership member = (MachineMembership) members[i];
                configureSlot(member.interactionGrid, member);
            }
        }

        private void configureSlot(IGrid grid, MachineMembership slot) {
            slot.attachGridTracking(grid, ((Grid) grid).getInteraction());
            if (!isActive()) {
                slot.suspendTransfer(true);
                return;
            }
            if (cleanForRouting()) {
                // Keep a stable membership in place. A remapped endpoint must
                // never use its previous physical account while refresh waits.
                if (slot.account != account()) slot.suspendTransfer(true);
                deferRoleRefresh();
                return;
            }
            if (MachineBindingIndex.INSTANCE.isEnergyThrottled(blockEntity)) {
                MachineBindingIndex.INSTANCE.markEnergyRouteRetry(blockEntity);
                slot.suspendTransfer();
                return;
            }
            HubMetadata hubMetadata = getHubMetadata(grid);
            HandlerBindingPolicy policy = policy();
            IEnergyHandler.EnergyType override = machineNode
                ? null
                : INSTANCE.getOverride(EnergyTypeOverrideManager.get(), dimensionId, packedPosition);
            IEnergyHandler.EnergyType role = slot.resolveRole(
                handler(), hubMetadata, override, context
            );
            if (role == IEnergyHandler.EnergyType.INVALID) {
                MachineBindingIndex.INSTANCE.markEnergyRoleFailure(blockEntity);
                slot.suspendTransfer(true);
                return;
            }
            slot.configure(grid, account(), policy, hubMetadata, ((Grid) grid).getInteraction(), role, priority, context,
                role == IEnergyHandler.EnergyType.RECEIVE ? INSTANCE.warningDimension(dimensionId) : null);
        }

        private Throwable detachSlots(@Nullable Throwable failure, boolean permanent) {
            final Object[] members = slots.elements();
            for (int i = 0, n = slots.size(); i < n; ++i) {
                MachineMembership member = (MachineMembership) members[i];
                try {
                    member.stopTracking();
                } catch (RuntimeException | Error exception) {
                    failure = aggregateFailure(failure, exception);
                    try {
                        member.stopTracking();
                    } catch (RuntimeException | Error retryException) {
                        failure = aggregateFailure(failure, retryException);
                    }
                }
            }
            if (permanent) slots.clear();
            return failure;
        }
    }

    private static Throwable aggregateFailure(@Nullable Throwable current, Throwable added) {
        if (current == null) {
            return added;
        }
        if (added instanceof Error && !(current instanceof Error)) {
            added.addSuppressed(current);
            return added;
        }
        current.addSuppressed(added);
        return current;
    }

    private static final class RegistrationRollback {
        private final Throwable failure;
        private final boolean failed;

        private RegistrationRollback(Throwable failure, boolean failed) {
            this.failure = Objects.requireNonNull(failure, "failure");
            this.failed = failed;
        }

        private Throwable failure() {
            return failure;
        }

        private boolean failed() {
            return failed;
        }
    }

    private static void throwCleanupFailure(@Nullable Throwable failure) {
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure instanceof RuntimeException runtimeException) {
            throw runtimeException;
        }
        if (failure != null) {
            throw new IllegalStateException("Unexpected checked cleanup failure", failure);
        }
    }

    @FunctionalInterface
    interface CleanupAction {
        void run();
    }

    static final class CleanupAccumulator {
        @Nullable
        private Throwable failure;

        void run(CleanupAction action) {
            try {
                action.run();
            } catch (RuntimeException | Error exception) {
                failure = aggregateFailure(failure, exception);
            }
        }

        void add(@Nullable Throwable added) {
            if (added != null) {
                failure = aggregateFailure(failure, added);
            }
        }

        void finish() {
            throwCleanupFailure(failure);
        }
    }

    static final class MachineMembership {
        private final CFNBlockEntityEx blockEntity;
        // Cache the unbound code only. Removal and throttle are observed at each callback boundary.
        private final TransferCheck check;
        // Only an upper bound. Shared aliases and physical ownership are still checked per window.
        final boolean parallelCandidate;
        @Nullable
        EnergyAccount account;
        @Nullable
        HubMetadata hubMetadata;
        private final long packedPosition;
        private final Interaction machineInteraction;
        private final Interaction gridMachineInteraction = new Interaction(true);
        @Nullable
        private Interaction interaction;
        @Nullable
        private IGrid interactionGrid;
        private int gridReferences;
        @Nullable
        private HandlerBindingPolicy endpointPolicy;
        @Nullable
        private IEnergyHandler.EnergyType accountRole;
        @Nullable IEnergyHandler.EnergyType previewRole;
        @Nullable GridParticipantIndex owner;
        @Nullable PriorityRoleIndex.Bucket bucket;
        int bucketIndex = -1;
        EnergyHandlerRuntime.FailureContext failureContext = EnergyHandlerRuntime.FailureContext.UNKNOWN;
        @Nullable
        private String warningDimensionKey;
        private long warningChunkCoordinate;
        private boolean transferActive;

        MachineMembership(CFNBlockEntityEx blockEntity,
                            long packedPosition,
                            Interaction machineInteraction) {
            this.blockEntity = Objects.requireNonNull(blockEntity, "blockEntity");
            this.packedPosition = packedPosition;
            this.machineInteraction = Objects.requireNonNull(machineInteraction, "machineInteraction");
            MachineRuntimeAccess runtime = blockEntity instanceof MachineRuntimeAccess access ? access : null;
            parallelCandidate = runtime != null && runtime.cfn_canPrepareInParallel();
            TransferCheck reader = runtime == null ? null : runtime.cfn_transferCheck();
            MachineBindingIndex.Binding endpoint = MachineBindingIndex.INSTANCE.binding(blockEntity);
            check = endpoint != null && endpoint.checksMappedEndpoint()
                ? endpoint : reader == null ? TransferCheck.DEFAULT : reader;
        }

        IEnergyHandler.EnergyType resolveRole(IEnergyHandler activeHandler,
                                              @Nullable HubMetadata hubMetadata,
                                              @Nullable IEnergyHandler.EnergyType override,
                                              EnergyHandlerRuntime.FailureContext failureContext) {
            if (override != null) {
                return override;
            }
            if (previewRole != null && this.hubMetadata == hubMetadata) {
                IEnergyHandler.EnergyType resolved = previewRole;
                previewRole = null;
                return resolved;
            }
            // A changed hub invalidates the captured input.
            return EnergyHandlerRuntime.type(activeHandler, hubMetadata, failureContext);
        }

        void configure(IGrid grid,
                       EnergyAccount account,
                       HandlerBindingPolicy endpointPolicy,
                       @Nullable HubMetadata hubMetadata,
                       Interaction interaction,
                       IEnergyHandler.EnergyType role,
                       int priority,
                       EnergyHandlerRuntime.FailureContext failureContext,
                       @Nullable String warningDimensionKey) {
            requireGridTracking(grid, interaction);
            Objects.requireNonNull(account, "account");
            Objects.requireNonNull(endpointPolicy, "endpointPolicy");
            Objects.requireNonNull(failureContext, "failureContext");
            Objects.requireNonNull(interaction, "interaction");
            transferActive = false;
            if (bucket != null && this.endpointPolicy.pairMatching() != endpointPolicy.pairMatching()) {
                bucket.changePairRequirement(endpointPolicy.pairMatching() == HandlerBindingPolicy.PairMatching.REQUIRED);
            }
            this.endpointPolicy = endpointPolicy;
            this.failureContext = failureContext;
            this.hubMetadata = hubMetadata;
            GridParticipantIndex index = GridParticipantIndex.of(grid);
            if (owner == null) {
                index.add(role, this, priority);
            } else {
                GridParticipantIndex owner = requireMembershipOwner();
                if (owner != index) {
                    owner.remove(this);
                    index.add(role, this, priority);
                } else if (bucket.role() != role || bucket.priority() != priority) {
                    index.move(this, role, priority);
                }
            }
            updateAccountRole(account, role);
            if (warningDimensionKey != null && this.warningDimensionKey == null) {
                warningChunkCoordinate = ChunkCoordUtils.chunkOf(packedPosition);
            }
            this.warningDimensionKey = warningDimensionKey;
            transferActive = true;
            clearBindingWarning();
        }

        @Nullable
        GridParticipantIndex.MoveRollback updatePriority(int priority) {
            return owner == null || bucket.priority() == priority ? null : owner.move(this, priority);
        }

        void validatePriority(int expectedPriority) {
            if (owner == null) return;
            if (bucket == null || bucket.priority() != expectedPriority) {
                throw new GridParticipantIndex.MoveRollbackException(
                    new IllegalStateException("Machine priority does not match its routing bucket"));
            }
            owner.validate(this);
        }

        void suspendTransfer() {
            suspendTransfer(false);
        }

        void suspendTransfer(boolean bindingFailed) {
            transferActive = false;
            if (bindingFailed && warningDimensionKey != null) {
                INSTANCE.bindingWarningSlots.add(this);
            }
            if (owner != null) {
                requireMembershipOwner().remove(this);
            }
            clearAccountRole();
            account = null;
            endpointPolicy = null;
            hubMetadata = null;
            failureContext = EnergyHandlerRuntime.FailureContext.UNKNOWN;
        }

        void detachGrid() {
            stopTracking();
            interactionGrid = null;
            gridReferences = 0;
        }

        void stopTracking() {
            suspendTransfer();
            clearBindingWarning();
            warningDimensionKey = null;
            if (interaction != null) {
                GridParticipantIndex.of(interactionGrid).unregisterMachineInteraction(packedPosition, gridMachineInteraction);
                interaction = null;
            }
        }

        private void clearBindingWarning() {
            INSTANCE.bindingWarningSlots.remove(this);
        }

        void attachGridTracking(IGrid grid, Interaction gridInteraction) {
            if (interactionGrid == grid && interaction != null) {
                if (interaction != gridInteraction
                    || GridParticipantIndex.of(grid).machineInteraction(packedPosition) != gridMachineInteraction) {
                    throw new IllegalStateException("Machine slot grid interaction identity changed without detach");
                }
                return;
            }
            if (interactionGrid != null && interactionGrid != grid) {
                throw new IllegalStateException("Machine slot cannot move interaction tracking between grids");
            }
            GridParticipantIndex.of(grid).registerMachineInteraction(packedPosition, gridMachineInteraction);
            interactionGrid = grid;
            interaction = gridInteraction;
        }

        void requireGridTracking(IGrid grid, Interaction gridInteraction) {
            if (interactionGrid != grid || interaction != gridInteraction
                || GridParticipantIndex.of(grid).machineInteraction(packedPosition) != gridMachineInteraction) {
                throw new IllegalStateException("Machine slot grid interaction tracking is inconsistent");
            }
        }

        private void recordGridInput(long value, @Nullable BigInteger large, long epoch) {
            Interaction gridInteraction = interaction;
            if (interactionGrid == null || gridInteraction == null) {
                throw new IllegalStateException("Machine slot cannot record input without grid interaction tracking");
            }
            gridInteraction.recordPositiveInput(value, large, epoch);
        }

        private void recordMachineInput(long value, @Nullable BigInteger large, long epoch) {
            gridMachineInteraction.recordPositiveInput(value, large, epoch);
            machineInteraction.recordPositiveInput(value, large, epoch);
        }

        private void recordGridOutput(long value, @Nullable BigInteger large, long epoch) {
            Interaction gridInteraction = interaction;
            if (interactionGrid == null || gridInteraction == null) {
                throw new IllegalStateException("Machine slot cannot record output without grid interaction tracking");
            }
            gridInteraction.recordPositiveOutput(value, large, epoch);
        }

        private void recordMachineOutput(long value, @Nullable BigInteger large, long epoch) {
            gridMachineInteraction.recordPositiveOutput(value, large, epoch);
            machineInteraction.recordPositiveOutput(value, large, epoch);
        }

        private void updateAccountRole(EnergyAccount nextAccount, IEnergyHandler.EnergyType nextRole) {
            if (account == nextAccount && accountRole == nextRole) {
                return;
            }
            nextAccount.registerRole(nextRole);
            try {
                clearAccountRole();
            } catch (RuntimeException | Error exception) {
                try {
                    nextAccount.unregisterRole(nextRole);
                } catch (RuntimeException | Error rollbackException) {
                    exception.addSuppressed(rollbackException);
                }
                throw exception;
            }
            account = nextAccount;
            accountRole = nextRole;
        }

        private void clearAccountRole() {
            if (account == null) {
                if (accountRole != null) {
                    throw new IllegalStateException("Machine slot retains a role without a physical account");
                }
                return;
            }
            IEnergyHandler.EnergyType role = Objects.requireNonNull(accountRole, "Physical account role is missing");
            account.unregisterRole(role);
            accountRole = null;
        }

        private GridParticipantIndex requireMembershipOwner() {
            if (owner == null) {
                throw new IllegalStateException("Bound machine transfer slot has no owner index");
            }
            return owner;
        }

        boolean removed() {
            return check.blocked(blockEntity, TransferCheck.REMOVED);
        }

        boolean queueSample(long epoch, boolean extract, long phase) {
            return parallelCandidate && transferActive && account != null && account.queuedPhase != phase
                && readyForTransfer() && account.queueSample(epoch, extract, phase);
        }

        boolean isActive(long epoch) {
            return transferActive && account != null && readyForTransfer() && account.activate(epoch);
        }

        void collectWarning(Object2ObjectMap<String, LongSet> warningPositions,
                            long epoch,
                            Object2ObjectMap<String, LongSet> observerChunks) {
            if (!transferActive || warningDimensionKey == null || !hasWarningObserver(observerChunks)) {
                return;
            }
            EnergyAccount currentAccount = requireAccount();
            if (currentAccount.clean() || check instanceof MachineBindingIndex.Binding endpoint && endpoint.clean) return;
            if (MachineBindingIndex.INSTANCE.isEnergyThrottled(blockEntity)) {
                if (currentAccount.hasCachedWarning()) {
                    addWarningPosition(warningPositions);
                }
                return;
            }
            if (!currentAccount.isSettled(epoch)) {
                return;
            }
            try {
                currentAccount.recordWarning(epoch, hubMetadata);
                if (!currentAccount.hasCachedWarning()) {
                    return;
                }
            } catch (RuntimeException exception) {
                CirculationFlowNetworks.LOGGER.error(
                    "Failed to settle machine warning at dimension {} position {}",
                    warningDimensionKey, EnergyHandlerRuntime.formatPosition(packedPosition), exception);
                return;
            }
            addWarningPosition(warningPositions);
        }

        private void addWarningPosition(Object2ObjectMap<String, LongSet> warningPositions) {
            String dimensionKey = Objects.requireNonNull(warningDimensionKey, "warningDimensionKey");
            LongSet dimensionWarnings = warningPositions.get(dimensionKey);
            if (dimensionWarnings == null) {
                dimensionWarnings = new LongOpenHashSet();
                warningPositions.put(dimensionKey, dimensionWarnings);
            }
            dimensionWarnings.add(packedPosition);
        }

        /**
         * Samples this endpoint's warning state only when a player could actually be shown it. Sampling and
         * collecting share one observer window within a tick, so a skipped sample is always paired with a
         * skipped collection and can never leave settlement without the receive state it requires.
         */
        boolean prepareWarning(long epoch, Object2ObjectMap<String, LongSet> observerChunks) {
            if (warningDimensionKey == null || !hasWarningObserver(observerChunks)) return false;
            if (isActive(epoch)) requireAccount().prepareLimit(false, epoch, hubMetadata, blockEntity);
            // A throttled receiver can still contribute its last settled warning.
            return true;
        }

        private boolean hasWarningObserver(Object2ObjectMap<String, LongSet> observerChunks) {
            LongSet chunks = observerChunks.get(
                Objects.requireNonNull(warningDimensionKey, "warningDimensionKey")
            );
            return chunks != null && chunks.contains(warningChunkCoordinate);
        }

        public boolean requiresPairMatch() {
            if (endpointPolicy == null) {
                throw new IllegalStateException("Machine transfer slot has no endpoint policy");
            }
            return endpointPolicy.pairMatching() == HandlerBindingPolicy.PairMatching.REQUIRED;
        }

        IEnergyHandler handler() {
            return requireAccount().handler();
        }

        boolean canRetryExtract(long epoch) {
            return account != null && !account.clean() && !account.extractExhausted(epoch)
                && !check.blocked(blockEntity, TransferCheck.THROTTLED);
        }

        boolean prepareExtractBudget(long epoch) {
            EnergyAccount currentAccount = requireAccount();
            return currentAccount.hasReservedExtract()
                || currentAccount.prepareLimit(true, epoch, hubMetadata, blockEntity);
        }

        boolean prepareReceiveBudget(long epoch) {
            return requireAccount().prepareLimit(false, epoch, hubMetadata, blockEntity);
        }

        boolean readyForTransfer() {
            return !check.blocked(blockEntity, TransferCheck.BOTH);
        }

        boolean claimReceiveCandidate(long passId, long epoch) {
            EnergyAccount currentAccount = account;
            return currentAccount != null && readyForTransfer()
                && currentAccount.claimReceiveCandidate(passId, epoch, hubMetadata, blockEntity);
        }

        boolean hasExtractCandidate(long passId, long epoch) {
            EnergyAccount currentAccount = account;
            return currentAccount != null && readyForTransfer()
                && currentAccount.hasExtractCandidate(passId, epoch, hubMetadata, blockEntity);
        }

        boolean canExtract(MachineMembership receiveSlot) {
            return EnergyHandlerRuntime.canExtract(handler(), receiveSlot.handler(), hubMetadata, failureContext);
        }

        boolean canReceive(MachineMembership sendSlot) {
            return EnergyHandlerRuntime.canReceive(handler(), sendSlot.handler(), hubMetadata, failureContext);
        }

        EnergyAccount requireAccount() {
            if (account == null) {
                throw new IllegalStateException("Machine transfer slot has no physical account");
            }
            return account;
        }
    }

    /**
     * Runtime input/output totals for one interaction owner. Values are initialized lazily by the first record in an
     * epoch; reads from any other epoch return the immutable zero value without touching retained data.
     *
     * <p>Grid-scoped trackers always accumulate. Machine-scoped trackers are demand-driven: every read renews a
     * short accounting window, and outside that window per-machine totals are not maintained at all so an idle
     * server pays nothing for statistics nobody observes. A first read after a quiet period therefore reports the
     * current tick as zero and becomes accurate from the following tick onward.
     */
    public static final class Interaction implements IInteraction {
        private long input;
        private long output;
        @Nullable private BigInteger largeInput;
        @Nullable private BigInteger largeOutput;
        private final boolean machineScoped;
        private long interactionTimeNanos;
        private long preparedEpoch = Long.MIN_VALUE;

        public Interaction() {
            this(false);
        }

        Interaction(boolean machineScoped) {
            this.machineScoped = machineScoped;
        }

        /**
         * Returns a snapshot of settled input for the current machine tick. A current-epoch snapshot is owned by the
         * caller and must be recycled. A stale tracker returns {@link EnergyAmounts#ZERO}, whose recycle method is a no-op.
         */
        public EnergyAmount getInput() {
            renewMachineDemand();
            return inputAt(INSTANCE.interactionEpoch);
        }

        /**
         * Returns a snapshot of settled output for the current machine tick. A current-epoch snapshot is owned by the
         * caller and must be recycled. A stale tracker returns {@link EnergyAmounts#ZERO}, whose recycle method is a no-op.
         */
        public EnergyAmount getOutput() {
            renewMachineDemand();
            return outputAt(INSTANCE.interactionEpoch);
        }

        /** Returns current-tick settled input as text without creating an owned {@link EnergyAmount} snapshot. */
        public String getInputString() {
            renewMachineDemand();
            return preparedEpoch == INSTANCE.interactionEpoch
                ? (largeInput == null ? Long.toString(input) : largeInput.toString()) : "0";
        }

        /** Returns current-tick settled output as text without creating an owned {@link EnergyAmount} snapshot. */
        public String getOutputString() {
            renewMachineDemand();
            return preparedEpoch == INSTANCE.interactionEpoch
                ? (largeOutput == null ? Long.toString(output) : largeOutput.toString()) : "0";
        }

        EnergyAmount inputAt(long epoch) {
            return preparedEpoch == epoch
                ? (largeInput == null ? EnergyAmount.obtain(input) : EnergyAmount.obtain(largeInput)) : EnergyAmounts.ZERO;
        }

        EnergyAmount outputAt(long epoch) {
            return preparedEpoch == epoch
                ? (largeOutput == null ? EnergyAmount.obtain(output) : EnergyAmount.obtain(largeOutput)) : EnergyAmounts.ZERO;
        }

        public String getInteractionTimeMicrosString() {
            return preparedEpoch == INSTANCE.interactionEpoch
                ? Long.toString(interactionTimeNanos / 1_000L)
                : "0";
        }

        private void renewMachineDemand() {
            if (machineScoped) {
                INSTANCE.renewMachineInteractionDemand();
            }
        }

        void recordPositiveInput(long value, @Nullable BigInteger large, long epoch) {
            prepareForTick(epoch);
            if (large == null && largeInput == null && Long.MAX_VALUE - input >= value) {
                input += value;
            } else {
                largeInput = (largeInput == null ? BigInteger.valueOf(input) : largeInput)
                    .add(large == null ? BigInteger.valueOf(value) : large);
            }
        }

        void recordPositiveOutput(long value, @Nullable BigInteger large, long epoch) {
            prepareForTick(epoch);
            if (large == null && largeOutput == null && Long.MAX_VALUE - output >= value) {
                output += value;
            } else {
                largeOutput = (largeOutput == null ? BigInteger.valueOf(output) : largeOutput)
                    .add(large == null ? BigInteger.valueOf(value) : large);
            }
        }

        void recordGridTickTimeNanos(long durationNanos, long epoch) {
            prepareForTick(epoch);
            interactionTimeNanos += durationNanos;
        }

        void prepareForTick(long epoch) {
            if (preparedEpoch == epoch) {
                return;
            }
            reset();
            preparedEpoch = epoch;
        }

        private void reset() {
            input = 0;
            largeInput = null;
            output = 0;
            largeOutput = null;
            interactionTimeNanos = 0L;
        }
    }
}
