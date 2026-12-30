package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.manager.EnergyMachineManager.MachineMembership;
import com.circulation.circulation_networks.manager.EnergyMachineManager.MachineState;
import com.circulation.circulation_networks.network.nodes.HubNode;

import com.github.bsideup.jabel.Desugar;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;


import net.minecraft.util.math.BlockPos;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;


import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Server-thread owner of durable handler bindings, shared transfer accounts,
 * and topology-driven machine routes. All mutations are server-thread confined.
 */
public final class MachineBindingIndex {

    private static final int MIN_SATURATED_THROTTLE_TIMER =
        CFNBlockEntityEx.SATURATED_ENERGY_THROTTLE_STAGE * 3 / 4;
    private static final int SATURATED_THROTTLE_TIMER_COUNT =
        CFNBlockEntityEx.MAX_ENERGY_THROTTLE_TIMER - MIN_SATURATED_THROTTLE_TIMER + 1;

    public static final MachineBindingIndex INSTANCE = new MachineBindingIndex();

    private MachineBindingIndex() {
    }

    static final class PriorityRollbackException extends IllegalStateException {

        PriorityRollbackException(RuntimeException cause) {
            super("Machine priority rollback could not restore every transfer slot", cause);
        }
    }

    private final Reference2ObjectOpenHashMap<INode, NodeRecord> nodes = new Reference2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<Long2ObjectOpenHashMap<ReferenceOpenHashSet<NodeRecord>>> nodesByPosition = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<Long2ObjectOpenHashMap<Binding>> machineRoutes = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<Long2ObjectOpenHashMap<ObjectArrayList<Binding>>> machineRoutesByChunk =
        new Int2ObjectOpenHashMap<>();
    private final Reference2ObjectOpenHashMap<IEnergyHandler, EnergyAccount> sharedAccounts = new Reference2ObjectOpenHashMap<>();
    private final ObjectArrayList<Binding> allBindings = new ObjectArrayList<>();
    private final ObjectArrayList<SupplyLink> pendingRoutes = new ObjectArrayList<>();
    private final ObjectArrayList<SupplyLink> deferredRouteRetries = new ObjectArrayList<>();
    private final ObjectArrayList<Binding> pendingMachineRoutes = new ObjectArrayList<>();
    private final ObjectArrayList<Binding> deferredMachineRouteRetries = new ObjectArrayList<>();
    private final ObjectArrayList<GridParticipantIndex> pendingChannelBindings = new ObjectArrayList<>();
    private final ObjectArrayList<Binding> pendingRebinds = new ObjectArrayList<>();
    private final ObjectArrayList<Binding> pendingMappings = new ObjectArrayList<>();
    private final ObjectArrayList<Binding> beginBindings = new ObjectArrayList<>();
    private final ObjectArrayList<Binding> activeEndBindings = new ObjectArrayList<>();
    private final ObjectArrayList<EnergyAccount> transferAccounts = new ObjectArrayList<>();
    // Only real deferred credits require per-account checks after the commit callbacks.
    private final ObjectArrayList<EnergyAccount> deferredAccounts = new ObjectArrayList<>();
    private final ObjectArrayList<EnergyAccount> beginBackends = new ObjectArrayList<>();
    final ObjectArrayList<EnergyAccount> activeEndBackends = new ObjectArrayList<>();
    private final ObjectArrayList<EnergyAccount> pendingQuarantines = new ObjectArrayList<>();
    private final ObjectArrayList<EnergyAccount> pendingBackendClosures = new ObjectArrayList<>();
    private final ObjectArrayList<CFNBlockEntityEx> throttledBlockEntities = new ObjectArrayList<>();
    private final Reference2IntOpenHashMap<CFNBlockEntityEx> throttleIndices =
        new Reference2IntOpenHashMap<>();
    private final ObjectArrayList<ProviderCleanupDebt> terminalProviderCleanupDebts = new ObjectArrayList<>();
    private final ConcurrentLinkedQueue<BindingSink> invalidations = new ConcurrentLinkedQueue<>();
    private final ObjectArrayList<BindingSink> afterSettlement = new ObjectArrayList<>();
    private final Reference2IntOpenHashMap<IEnergyHandler> physicalOwners = new Reference2IntOpenHashMap<>();
    private final LifecyclePlan bindingPlan = new LifecyclePlan();
    private final LifecyclePlan backendPlan = new LifecyclePlan();
    private long ownershipRevision = 1;
    private final ObjectArrayList<MachineMembership> roleInputs = new ObjectArrayList<>();
    private final ObjectArrayList<MachineState> parallelRoles = new ObjectArrayList<>();
    private final ObjectArrayList<MachineState> serverRoles = new ObjectArrayList<>();
    private final EnergyWorkers.Batch prepareRole = (from, to) -> prepareRoles(parallelRoles, from, to);
    private final Runnable prepareServerRoles = () -> prepareRoles(serverRoles, 0, serverRoles.size());
    private int eligibleBindings;
    @Nullable private EnergyWorkers workers;
    private int topologyTransactionDepth;
    private boolean commitRequested;
    private boolean committing;
    private boolean tickActive;
    private boolean backendsBegun;
    private boolean stopping;
    private boolean providerCallbackActive;
    private boolean hasBegunTick;
    private long activeTickEpoch;
    private boolean accountsOpen;
    private long lastBeginEpoch;
    private long structuralMutationCount;
    private long quarantineEnqueueCount;
    private long quarantineProcessedCount;
    private int throttleEntriesAtTickStart;
    private int saturatedThrottleCursor;
    private boolean throttleCountdownPending;

    public void onServerStart() {
        useWorkers(EnergyWorkers.configured());
    }

    void useWorkers(EnergyWorkers next) {
        if (tickActive) throw new IllegalStateException("Cannot change workers during a tick");
        if (workers != null) workers.close();
        workers = next;
    }

    @Nullable
    EnergyWorkers workersFor(int count) {
        return workers != null && workers.eligible(Math.min(count, eligibleBindings)) ? workers : null;
    }

    void ownershipChanged() {
        ++ownershipRevision;
        bindingPlan.invalidate();
        backendPlan.invalidate();
    }

    boolean uniqueOwner(EnergyAccount account) {
        if (account.ownershipRevision != ownershipRevision) {
            account.uniqueOwner = physicalOwners.isEmpty() || physicalOwners.getInt(account.backend) == 1;
            account.ownershipRevision = ownershipRevision;
        }
        return account.uniqueOwner;
    }

    interface TickPreparation {
        boolean shouldBegin();
        boolean parallelSafe();
        boolean prepareBegin(long epoch);
        void applyBegin(long epoch);

        default void beginServerTick(long epoch) {
            if (shouldBegin() && prepareBegin(epoch)) applyBegin(epoch);
        }
    }

    /**
     * Rebuild the two index ranges only after membership/ownership changes. Thread assignment is
     * frozen before dispatch. One compact result flag per entry preserves the original apply order
     * while allowing unchanged begin-only handlers to skip the second object traversal.
     */
    private static final class LifecyclePlan implements EnergyWorkers.Batch, Runnable {
        private TickPreparation[] entries = new TickPreparation[0];
        private int[] lanes = new int[0];
        private int[] ready = new int[0];
        private boolean filtered;
        private boolean[] apply = new boolean[0];
        private volatile boolean anyChange;
        private int size, eligible;
        private boolean dirty = true;
        private boolean inUse;
        private long epoch;

        void invalidate() {
            dirty = true;
            if (!inUse && size != 0) {
                Arrays.fill(entries, 0, size, null);
                size = 0;
            }
        }

        private void rebuild(ObjectArrayList<? extends TickPreparation> source) {
            int n = source.size();
            if (entries.length < n) {
                int capacity = Math.max(n, entries.length + (entries.length >> 1));
                entries = new TickPreparation[capacity];
                lanes = new int[capacity];
                apply = new boolean[capacity];
            }
            final Object[] data = source.elements();
            int server = n;
            eligible = 0;
            for (int i = 0; i < n; ++i) {
                TickPreparation entry = (TickPreparation) data[i];
                entries[i] = entry;
                if (entry.parallelSafe()) lanes[eligible++] = i;
                else lanes[--server] = i;
            }
            size = n;
            dirty = false;
        }

        private void prepare(int index) {
            TickPreparation entry = entries[index];
            if (entry.shouldBegin() && entry.prepareBegin(epoch)) {
                apply[index] = true;
                if (!anyChange) anyChange = true;
            }
        }

        @Override public void acceptRange(int from, int to) {
            if (!filtered && eligible == size) {
                // The eligible indices are 0..size-1 in an unrestricted plan.
                for (int i = from; i < to; ++i) prepare(i);
                return;
            }
            final int[] indices = filtered ? ready : lanes;
            for (int i = from; i < to; ++i) prepare(indices[i]);
        }

        @Override public void run() {
            for (int i = size - 1; i >= eligible; --i) prepare(lanes[i]);
        }

        void execute(ObjectArrayList<? extends TickPreparation> source, EnergyWorkers pool, long epoch,
                     int throttleCount, @Nullable EnergyWorkers.Timing[] costs) {
            if (dirty) rebuild(source);
            this.epoch = epoch;
            inUse = true;
            try {
                int jobs = eligible;
                // There is at most one task per binding (or physical backend) in this plan.
                // Skip the serial prescan if even the lowest possible ready count would activate
                // exactly the same number of workers. prepare() still checks each task at use.
                filtered = throttleCount > 0 && pool.activeCount(eligible) != pool.activeCount(eligible - throttleCount);
                if (filtered) {
                    // Suspended machines must not wake an entire server's worth of workers.
                    if (ready.length < eligible) ready = new int[eligible];
                    jobs = 0;
                    for (int i = 0; i < eligible; ++i) {
                        int index = lanes[i];
                        if (entries[index].shouldBegin()) ready[jobs++] = index;
                    }
                }
                if (pool.eligible(jobs)) {
                    pool.run(jobs, this, eligible == size ? null : this, costs);
                } else {
                    for (int i = 0; i < size; i++) prepare(i);
                }
                if (anyChange) {
                    for (int i = 0; i < size; ++i) {
                        if (apply[i]) entries[i].applyBegin(epoch);
                    }
                }
            } finally {
                // BEGIN-only machines normally stay unchanged. In that case no thread
                // writes this array and the owner has no second pass to perform.
                if (anyChange) {
                    Arrays.fill(apply, 0, size, false);
                    anyChange = false;
                }
                inUse = false;
                if (dirty) invalidate();
            }
        }
    }

    private void drainInvalidations() {
        for (BindingSink sink; (sink = invalidations.poll()) != null;) {
            // A successful BEGIN_END_TICK owns its binding and any deferred feedback through end.
            // Leaving the signal pending makes the account unavailable to routing immediately.
            if (tickActive && sink.binding.activeEndEpoch == activeTickEpoch) afterSettlement.add(sink);
            else sink.apply();
        }
    }

    private void releaseDeferredInvalidations() {
        final Object[] signals = afterSettlement.elements();
        for (int i = 0, n = afterSettlement.size(); i < n; ++i) {
            invalidations.add((BindingSink) signals[i]);
        }
        afterSettlement.clear();
    }

    Binding bindBlockEntity(CFNBlockEntityEx blockEntity, IEnergyHandler handler,
                            @Nullable MappedEnergyHandlerProvider mappedProvider) {
        BlockPos pos = blockEntity.cfn_getBlockPos();
        MachineState binding = new EnergyMachineManager.MachineState(blockEntity, handler, mappedProvider, null,
            blockEntity.cfn_getWorld() == null ? 0 : blockEntity.cfn_getDimensionId(), pos == null ? 0 : pos.toLong());
        return bind(binding);
    }

    Binding bind(MachineState state) {
        Binding binding = state;
        CFNBlockEntityEx blockEntity = binding.blockEntity;
        requireNoProviderCallback("bind a block entity");
        requireRunning();
        unbindBlockEntity(blockEntity);
        binding.allIndex = allBindings.size();
        allBindings.add(binding);
        try {
            binding.bindInitial();
            if (blockEntity instanceof MachineRuntimeAccess access) access.cfn_installMachineState(state);
            return binding;
        } catch (RuntimeException | Error exception) {
            clearAttachment(binding);
            removeBinding(binding);
            try {
                binding.unbind();
            } catch (RuntimeException | Error cleanupException) {
                exception.addSuppressed(cleanupException);
            }
            throw exception;
        }
    }

    @Nullable Binding binding(CFNBlockEntityEx blockEntity) {
        Objects.requireNonNull(blockEntity, "blockEntity");
        if (blockEntity instanceof MachineRuntimeAccess access) return access.cfn_getMachineState();
        // Only standalone extension implementations lack the TileEntity mixin.
        final Object[] entries = allBindings.elements();
        for (int i = 0, n = allBindings.size(); i < n; ++i) {
            Binding binding = (Binding) entries[i];
            if (binding.blockEntity == blockEntity) return binding;
        }
        return null;
    }

    private static void clearAttachment(Binding binding) {
        if (binding.blockEntity instanceof MachineRuntimeAccess access && access.cfn_getMachineState() == binding) {
            access.cfn_removeMachineState();
        }
    }

    public boolean unbindBlockEntity(CFNBlockEntityEx blockEntity) {
        Binding current = binding(blockEntity);
        return current != null && unbind(current);
    }

    boolean unbind(Binding binding) {
        requireNoProviderCallback("unbind a block entity");
        if (binding.allIndex < 0) return false;
        clearAttachment(binding);
        removeBinding(binding);
        try {
            binding.unbind();
        } finally {
            clearEnergyThrottle(binding.blockEntity);
        }
        return true;
    }

    public void beginServerTick(long epoch) {
        if (tickActive) {
            throw new IllegalStateException("A server-tick binding window is already active for epoch " + activeTickEpoch);
        }
        if (hasBegunTick && epoch <= lastBeginEpoch) {
            throw new IllegalArgumentException(
                "Server-tick epoch must increase monotonically: previous " + lastBeginEpoch + ", received " + epoch
            );
        }
        if (topologyTransactionDepth != 0) {
            throw new IllegalStateException("Cannot begin a server tick while a topology transaction is open");
        }
        drainInvalidations();
        tickActive = true;
        backendsBegun = false;
        activeTickEpoch = epoch;
        accountsOpen = true;
        hasBegunTick = true;
        lastBeginEpoch = epoch;
        try {
            rebindPendingBindings();
            throttleEntriesAtTickStart = throttledBlockEntities.size();
            throttleCountdownPending = true;
            EnergyWorkers pool = workersFor(beginBindings.size());
            if (pool == null) {
                for (int index = 0; index < beginBindings.size(); ) {
                    Binding binding = beginBindings.get(index);
                    binding.beginServerTick(epoch);
                    if (binding.beginIndex == index) index++;
                }
            } else {
                bindingPlan.execute(beginBindings, pool, epoch, throttledBlockEntities.size(), pool.bindingCosts);
            }
            drainInvalidations();
            drainPendingMappings(epoch);
            pool = workersFor(beginBackends.size());
            if (pool == null) {
                for (int index = 0; index < beginBackends.size(); ) {
                    EnergyAccount account = beginBackends.get(index);
                    account.beginServerTick(epoch);
                    if (account.beginIndex == index) index++;
                }
            } else {
                backendPlan.execute(beginBackends, pool, epoch, throttledBlockEntities.size(), pool.backendCosts);
            }
            drainInvalidations();
            backendsBegun = true;
            retryPendingBackendClosures();
            commitPendingUpdates();
        } catch (RuntimeException exception) {
            throw rollbackBegunTick(epoch, exception);
        }
    }

    public void endServerTick(long epoch) {
        if (!tickActive || activeTickEpoch != epoch) {
            throw new IllegalStateException(
                "Server-tick binding epoch mismatch: expected " + (tickActive ? activeTickEpoch : "no active epoch")
                    + ", received " + epoch
            );
        }
        RuntimeException failure = null;
        try {
            for (int index = 0; index < activeEndBindings.size(); index++) {
                Binding binding = activeEndBindings.get(index);
                if (!binding.bound || binding.activeEndEpoch != epoch) {
                    continue;
                }
                EnergyAccount direct = binding.energyAccount;
                try {
                    binding.endServerTick(epoch);
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                } finally {
                    if (direct != null && !direct.manageLifecycle && direct.backend instanceof DeferredReceiveCommit) {
                        try {
                            applyReceiveCommitFeedback(direct, epoch);
                        } catch (RuntimeException exception) {
                            failure = aggregate(failure, exception);
                        }
                    }
                }
            }
            for (int index = 0; index < activeEndBackends.size(); index++) {
                EnergyAccount lease = activeEndBackends.get(index);
                if (lease.activeEndEpoch != epoch) {
                    continue;
                }
                try {
                    lease.endServerTick(epoch);
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                } finally {
                    try {
                        applyReceiveCommitFeedback(lease, epoch);
                    } catch (RuntimeException exception) {
                        failure = aggregate(failure, exception);
                    }
                }
            }
            failure = finishAccounts(failure);
            failure = quarantineRequestedBackends(failure);
            releaseDeferredInvalidations();
            drainInvalidations();
            retryPendingBackendClosures();
        } finally {
            advanceEnergyThrottleTimers();
            backendsBegun = false;
            accountsOpen = false;
            deferredAccounts.clear();
            activeEndBindings.clear();
            activeEndBackends.clear();
            tickActive = false;
            releaseDeferredRetries();
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static void applyReceiveCommitFeedback(EnergyAccount lease, long epoch) {
        if (!(lease.backend instanceof DeferredReceiveCommit feedback)) {
            return;
        }
        EnergyAmount rejected = null;
        try {
            rejected = feedback.drainRejectedReceive();
            if (rejected == null || !rejected.isInitialized()) {
                throw new IllegalStateException("Deferred receive backend returned invalid commit feedback");
            }
            if (lease.isActive(epoch)) {
                lease.settleDeferredReceive(rejected, epoch);
            } else if (!rejected.isZero()) {
                throw new IllegalStateException("Deferred receive backend rejected energy without an active account");
            }
        } catch (RuntimeException failure) {
            lease.rejectUnconfirmed(epoch, failure);
        } finally {
            if (rejected != null) rejected.recycle();
        }
    }

    private RuntimeException rollbackBegunTick(long epoch, RuntimeException failure) {
        failure = finishAccounts(failure);
        for (int index = activeEndBackends.size() - 1; index >= 0; index--) {
            EnergyAccount lease = activeEndBackends.get(index);
            if (lease.activeEndEpoch == epoch) {
                try {
                    lease.endServerTick(epoch);
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                }
            }
        }
        for (int index = activeEndBindings.size() - 1; index >= 0; index--) {
            Binding binding = activeEndBindings.get(index);
            if (binding.bound && binding.activeEndEpoch == epoch) {
                try {
                    binding.endServerTick(epoch);
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                }
            }
        }
        backendsBegun = false;
        deferredAccounts.clear();
        activeEndBindings.clear();
        activeEndBackends.clear();
        tickActive = false;
        releaseDeferredInvalidations();
        releaseDeferredRetries();
        advanceEnergyThrottleTimers();
        return failure;
    }

    boolean isEnergyThrottled(CFNBlockEntityEx blockEntity) {
        return blockEntity.cfn_getEnergyThrottleTimer() != 0;
    }

    void markEnergyBudgetFailure(CFNBlockEntityEx blockEntity) {
        scheduleEnergyThrottleFailure(blockEntity, blockEntity.cfn_getEnergyLastThrottleTimer());
    }

    void beginEnergyRoleEvaluation(CFNBlockEntityEx blockEntity) {
        Binding binding = binding(blockEntity);
        if (binding != null) {
            binding.routeRetryPending = false;
        }
    }

    void markEnergyRoleFailure(CFNBlockEntityEx blockEntity) {
        Binding binding = binding(blockEntity);
        if (binding == null) {
            throw new IllegalStateException("Cannot throttle an invalid role without an indexed handler binding");
        }
        binding.routeRetryPending = true;
        markEnergyBudgetFailure(blockEntity);
    }

    void markEnergyRouteRetry(CFNBlockEntityEx blockEntity) {
        Binding binding = binding(blockEntity);
        if (binding != null) {
            binding.routeRetryPending = true;
        }
    }

    void markEnergyBudgetSuccess(CFNBlockEntityEx blockEntity) {
        if (blockEntity.cfn_getEnergyThrottleTimer() != 0) {
            throw new IllegalStateException("A throttled block entity reported a successful energy budget read");
        }
        blockEntity.cfn_setEnergyLastThrottleTimer(0);
    }

    void markSharedEnergyBudgetFailure(EnergyAccount lease) {
        int previousStage = 0;
        for (int index = 0; index < lease.references; index++) {
            previousStage = Math.max(
                previousStage, lease.bindingAt(index).blockEntity.cfn_getEnergyLastThrottleTimer()
            );
        }
        int nextStage = nextThrottleStage(previousStage);
        int nextTimer = previousStage == CFNBlockEntityEx.SATURATED_ENERGY_THROTTLE_STAGE
            ? nextSaturatedThrottleTimer()
            : nextStage;
        for (int index = 0; index < lease.references; index++) {
            markEnergyThrottleFailure(lease.bindingAt(index).blockEntity, nextTimer, nextStage);
        }
    }

    private void scheduleEnergyThrottleFailure(CFNBlockEntityEx blockEntity, int previousStage) {
        int nextStage = nextThrottleStage(previousStage);
        int nextTimer = previousStage == CFNBlockEntityEx.SATURATED_ENERGY_THROTTLE_STAGE
            ? nextSaturatedThrottleTimer()
            : nextStage;
        markEnergyThrottleFailure(blockEntity, nextTimer, nextStage);
    }

    private void markEnergyThrottleFailure(CFNBlockEntityEx blockEntity, int nextTimer, int nextStage) {
        int currentTimer = blockEntity.cfn_getEnergyThrottleTimer();
        if (currentTimer == 0) {
            throttleIndices.put(blockEntity, throttledBlockEntities.size());
            throttledBlockEntities.add(blockEntity);
        }
        blockEntity.cfn_setEnergyLastThrottleTimer(nextStage);
        blockEntity.cfn_setEnergyThrottleTimer(nextTimer);
    }

    private void clearEnergyThrottle(CFNBlockEntityEx blockEntity) {
        int foundIndex = throttleIndices.getOrDefault(blockEntity, -1);
        if (foundIndex >= 0) {
            removeThrottleAt(foundIndex);
        }
        blockEntity.cfn_setEnergyThrottleTimer(0);
        blockEntity.cfn_setEnergyLastThrottleTimer(0);
    }

    private void removeThrottleAt(int index) {
        CFNBlockEntityEx removed = throttledBlockEntities.get(index);
        throttleIndices.removeInt(removed);
        CFNBlockEntityEx moved = swapRemove(throttledBlockEntities, index);
        if (moved != null) throttleIndices.put(moved, index);
    }

    private void advanceEnergyThrottleTimers() {
        if (!throttleCountdownPending) {
            return;
        }
        throttleCountdownPending = false;
        int lastOriginalIndex = Math.min(throttleEntriesAtTickStart, throttledBlockEntities.size()) - 1;
        for (int index = lastOriginalIndex; index >= 0; index--) {
            CFNBlockEntityEx blockEntity = throttledBlockEntities.get(index);
            int timer = blockEntity.cfn_getEnergyThrottleTimer();
            if (timer <= 0) {
                throw new IllegalStateException("Energy throttle list contains a block entity without a timer");
            }
            timer--;
            blockEntity.cfn_setEnergyThrottleTimer(timer);
            if (timer == 0) {
                removeThrottleAt(index);
                Binding binding = binding(blockEntity);
                if (binding != null && binding.routeRetryPending) {
                    binding.enqueueBlockEntityRouteRefresh();
                }
            }
        }
        throttleEntriesAtTickStart = 0;
    }

    private static int nextThrottleStage(int previousStage) {
        if (previousStage == 0) {
            return 1;
        }
        if (previousStage != 1 && previousStage != 2 && previousStage != 4 && previousStage != 8
            && previousStage != 16
            && previousStage != CFNBlockEntityEx.SATURATED_ENERGY_THROTTLE_STAGE) {
            throw new IllegalArgumentException("Invalid previous energy throttle stage: " + previousStage);
        }
        return Math.min(previousStage << 1, CFNBlockEntityEx.SATURATED_ENERGY_THROTTLE_STAGE);
    }

    private int nextSaturatedThrottleTimer() {
        int timer = MIN_SATURATED_THROTTLE_TIMER + saturatedThrottleCursor;
        saturatedThrottleCursor++;
        if (saturatedThrottleCursor == SATURATED_THROTTLE_TIMER_COUNT) {
            saturatedThrottleCursor = 0;
        }
        return timer;
    }

    // Published with each worker phase and closed only after the last barrier.
    boolean accountsOpen(long epoch) {
        return accountsOpen && activeTickEpoch == epoch;
    }

    void trackDeferredAccount(EnergyAccount account) {
        deferredAccounts.add(account);
    }

    @Nullable
    private RuntimeException finishAccounts(@Nullable RuntimeException failure) {
        // Immediate transfers have already settled in place. A single transition
        // makes their budgets read-only for warning collection, including on abort.
        accountsOpen = false;
        final Object[] accounts = deferredAccounts.elements();
        for (int i = 0, size = deferredAccounts.size(); i < size; ++i) {
            EnergyAccount account = (EnergyAccount) accounts[i];
            if (account.hasPendingCredits()) {
                failure = aggregate(failure, new IllegalStateException(
                    "Machine transfer account cannot settle with deferred credits outstanding"));
            }
        }
        return failure;
    }

    private RuntimeException quarantineRequestedBackends(@Nullable RuntimeException failure) {
        while (!pendingQuarantines.isEmpty()) {
            EnergyAccount lease = pendingQuarantines.remove(pendingQuarantines.size() - 1);
            lease.quarantineIndex = -1;
            if (!lease.quarantineRequested()) {
                continue;
            }
            quarantineProcessedCount++;
            try {
                lease.suspendBindings(true);
            } catch (RuntimeException exception) {
                failure = aggregate(failure, exception);
            }
        }
        return failure;
    }

    void enqueueQuarantine(EnergyAccount lease) {
        if (lease.quarantineIndex >= 0) {
            return;
        }
        lease.quarantineIndex = pendingQuarantines.size();
        pendingQuarantines.add(lease);
        quarantineEnqueueCount++;
    }

    private void removeQuarantine(EnergyAccount lease) {
        if (lease.quarantineIndex < 0) {
            lease.clearQuarantine();
            return;
        }
        if (lease.quarantineIndex >= pendingQuarantines.size()
            || pendingQuarantines.get(lease.quarantineIndex) != lease) {
            throw new IllegalStateException("Backend quarantine queue is inconsistent");
        }
        EnergyAccount moved = swapRemove(pendingQuarantines, lease.quarantineIndex);
        if (moved != null) {
            moved.quarantineIndex = lease.quarantineIndex;
        }
        lease.quarantineIndex = -1;
        lease.clearQuarantine();
    }

    private void enqueueBackendClosure(EnergyAccount lease) {
        lease.markClosePending();
        if (lease.closeIndex >= 0) {
            return;
        }
        lease.closeIndex = pendingBackendClosures.size();
        pendingBackendClosures.add(lease);
    }

    private void removeBackendClosure(EnergyAccount lease) {
        if (lease.closeIndex < 0) {
            lease.clearClosePending();
            return;
        }
        if (lease.closeIndex >= pendingBackendClosures.size()
            || pendingBackendClosures.get(lease.closeIndex) != lease) {
            throw new IllegalStateException("Backend close queue is inconsistent");
        }
        EnergyAccount moved = swapRemove(pendingBackendClosures, lease.closeIndex);
        if (moved != null) {
            moved.closeIndex = lease.closeIndex;
        }
        lease.closeIndex = -1;
        lease.clearClosePending();
    }

    private void retryPendingBackendClosures() {
        for (int index = pendingBackendClosures.size() - 1; index >= 0; index--) {
            EnergyAccount lease = pendingBackendClosures.get(index);
            if (!lease.isReadyForClosure()) {
                continue;
            }
            try {
                finishLastBackendRelease(lease);
            } catch (RuntimeException exception) {
                CirculationFlowNetworks.LOGGER.error(
                    "Deferred backend escrow close retry failed for {}", lease.backend.getClass().getName(), exception
                );
            }
        }
    }

    /**
     * Captures counters used by stable-tick regression tests. Production tick
     * processing never calls this method, so snapshot allocation occurs only
     * when a test explicitly samples the index.
     */
    @SuppressWarnings("unused")
    TickMetrics tickMetrics() {
        return new TickMetrics(
            pendingQuarantines.size(),
            quarantineEnqueueCount,
            quarantineProcessedCount,
            structuralMutationCount
        );
    }

    SupplyLink registerSupply(INode node, MachineState machine) {
        requireRunning();
        NodeRecord record = nodeRecord(node);
        SupplyLink link = new SupplyLink(record, machine);
        record.routes.add(link);
        if (record.active) enqueue(link);
        return link;
    }

    void registerMachineRoute(int dimensionId, long machinePosition, Binding route) {
        Objects.requireNonNull(route, "route");
        requireRunning();
        Long2ObjectOpenHashMap<Binding> dimensionRoutes = machineRoutes.computeIfAbsent(
            dimensionId,
            ignored -> new Long2ObjectOpenHashMap<>()
        );
        if (dimensionRoutes.containsKey(machinePosition)) {
            throw new IllegalStateException("A machine route is already registered at this position");
        }
        Binding entry = route;
        if (entry.dimensionId != dimensionId || entry.packedPosition != machinePosition || entry.registered) {
            throw new IllegalStateException("Invalid machine route registration");
        }
        entry.registered = true;
        dimensionRoutes.put(machinePosition, entry);
        try {
            indexMachineRouteChunk(entry);
            structuralMutationCount++;
        } catch (RuntimeException | Error exception) {
            entry.registered = false;
            dimensionRoutes.remove(machinePosition);
            if (dimensionRoutes.isEmpty()) {
                machineRoutes.remove(dimensionId);
            }
            throw exception;
        }
        enqueue(entry);
    }

    void unregisterMachineRoute(int dimensionId, long machinePosition, Binding route) {
        Objects.requireNonNull(route, "route");
        Long2ObjectOpenHashMap<Binding> dimensionRoutes = machineRoutes.get(dimensionId);
        if (dimensionRoutes == null) {
            return;
        }
        Binding entry = dimensionRoutes.get(machinePosition);
        if (entry == null) {
            return;
        }
        if (entry != route) {
            throw new IllegalStateException("A different machine route is registered at this position");
        }
        entry.unregisterIndex();
        dimensionRoutes.remove(machinePosition);
        if (dimensionRoutes.isEmpty()) {
            machineRoutes.remove(dimensionId);
        }
        unindexMachineRouteChunk(entry);
        structuralMutationCount++;
    }

    public void beginTopologyTransaction() {
        if (topologyTransactionDepth == Integer.MAX_VALUE) {
            throw new IllegalStateException("Topology transaction nesting overflow");
        }
        topologyTransactionDepth++;
    }

    public void endTopologyTransaction() {
        if (topologyTransactionDepth == 0) {
            throw new IllegalStateException("No topology transaction is open");
        }
        topologyTransactionDepth--;
        if (topologyTransactionDepth == 0 && commitRequested) {
            commitPendingUpdates();
        }
    }

    public void onNodeGridChanged(INode node, @Nullable IGrid oldGrid, @Nullable IGrid newGrid) {
        Objects.requireNonNull(node, "node");
        if (isStopping()) return;
        NodeRecord nodeRecord = nodes.get(node);
        boolean wasTracked = nodeRecord != null;
        if (nodeRecord == null) {
            nodeRecord = nodeRecord(node);
        }
        if (wasTracked && nodeRecord.grid != oldGrid) {
            throw new IllegalStateException("Node grid change does not match the registered old grid");
        }
        nodeRecord.grid = newGrid;
        if (node instanceof IHubNode hub) {
            HubChannelManager.INSTANCE.onHubGridChanged(hub, oldGrid, nodeRecord.active ? newGrid : null);
            if (oldGrid != null) {
                queueChannelBinding(oldGrid, HubNode.EMPTY);
            }
            if (newGrid != null) {
                queueChannelBinding(newGrid, nodeRecord.active ? hub.getChannelId() : HubNode.EMPTY);
            }
        }
        enqueueNode(nodeRecord);
        enqueueMachineRoute(nodeRecord.dimensionId, nodeRecord.packedPosition);
        releaseDetachedNode(nodeRecord);
    }

    void updateMachinePriority(int dimensionId, long packedPosition, Binding expectedRoute, int priority) {
        Objects.requireNonNull(expectedRoute, "expectedRoute");
        Binding machineRoute = machineRoute(dimensionId, packedPosition);
        if (machineRoute == null) {
            throw new IllegalStateException(
                "Cannot update priority without a registered machine route at dimension " + dimensionId
                    + " position " + EnergyHandlerRuntime.formatPosition(packedPosition)
            );
        }
        if (machineRoute != expectedRoute) {
            throw new IllegalStateException(
                "Cannot update priority through a stale machine route at dimension " + dimensionId
                    + " position " + EnergyHandlerRuntime.formatPosition(packedPosition)
            );
        }
        machineRoute.queuePriority(priority);
    }

    public void onNodeActiveChanged(INode node, boolean oldActive, boolean newActive, @Nullable IGrid grid) {
        Objects.requireNonNull(node, "node");
        if (isStopping()) return;
        NodeRecord nodeRecord = nodes.get(node);
        boolean wasTracked = nodeRecord != null;
        if (nodeRecord == null) {
            nodeRecord = nodeRecord(node);
        }
        nodeRecord.grid = grid;
        if (wasTracked && nodeRecord.active != oldActive) {
            throw new IllegalStateException("Node activity change does not match the registered old state");
        }
        nodeRecord.active = newActive;
        if (node instanceof IHubNode hub && grid != null) {
            HubChannelManager.INSTANCE.onHubGridChanged(hub, oldActive ? grid : null, newActive ? grid : null);
            queueChannelBinding(grid, newActive ? hub.getChannelId() : HubNode.EMPTY);
        }
        enqueueNode(nodeRecord);
        enqueueMachineRoute(nodeRecord.dimensionId, nodeRecord.packedPosition);
        releaseDetachedNode(nodeRecord);
    }

    public void onHubChannelBindingChanged(IHubNode hub, UUID oldChannelId, UUID newChannelId) {
        Objects.requireNonNull(hub, "hub");
        Objects.requireNonNull(oldChannelId, "oldChannelId");
        Objects.requireNonNull(newChannelId, "newChannelId");
        if (isStopping() || oldChannelId.equals(newChannelId)) {
            return;
        }
        // A channel change only moves the grid's participants. Supply edges still point
        // at the same grid and do not need to be queued for another refresh.
        IGrid grid = hub.getGrid();
        if (grid != null) {
            queueChannelBinding(grid, nodeRecord(hub).active ? newChannelId : HubNode.EMPTY);
        }
    }

    public void onEnergyTypeOverrideChanged(int dimensionId,
                                            long packedPosition,
                                            @Nullable IEnergyHandler.EnergyType oldType,
                                            @Nullable IEnergyHandler.EnergyType newType) {
        if (oldType == newType) {
            return;
        }
        enqueuePosition(dimensionId, packedPosition);
    }

    public void onEnergyTypeOverridesLoaded(EnergyTypeOverrideManager overrideManager) {
        Objects.requireNonNull(overrideManager, "overrideManager");
        var iterator = nodes.reference2ObjectEntrySet().fastIterator();
        while (iterator.hasNext()) enqueueNode(iterator.next().getValue());
        final Object[] machines = allBindings.elements();
        for (int index = 0, n = allBindings.size(); index < n; ++index) {
            Binding machine = (Binding) machines[index];
            if (machine.registered) enqueue(machine);
        }
    }

    public void commitPendingUpdates() {
        if (topologyTransactionDepth != 0) {
            commitRequested = true;
            return;
        }
        if (committing) {
            commitRequested = true;
            return;
        }
        if (!commitRequested && pendingChannelBindings.isEmpty()
            && pendingRoutes.isEmpty() && pendingMachineRoutes.isEmpty()) {
            return;
        }
        committing = true;
        try {
            do {
                commitRequested = false;
                commitPendingChannelBindings();
                drainRoutes();
                drainMachineRoutes();
            } while (commitRequested || !pendingChannelBindings.isEmpty()
                || !pendingRoutes.isEmpty() || !pendingMachineRoutes.isEmpty());
        } finally {
            committing = false;
        }
    }

    public void onServerStop() {
        requireNoProviderCallback("stop the machine binding index");
        if (stopping) {
            throw new IllegalStateException("Machine binding index is already stopping");
        }
        if (workers != null) {
            workers.close();
            workers = null;
        }
        stopping = true;
        retryPendingBackendClosures();
        ObjectArrayList<SupplyLink> routeSnapshot = new ObjectArrayList<>();
        var nodeIterator = nodes.reference2ObjectEntrySet().fastIterator();
        while (nodeIterator.hasNext()) routeSnapshot.addAll(nodeIterator.next().getValue().routes);
        ObjectArrayList<Binding> machineRouteSnapshot = new ObjectArrayList<>(allBindings.size());
        var dimensions = machineRoutes.int2ObjectEntrySet().fastIterator();
        while (dimensions.hasNext()) {
            var machines = dimensions.next().getValue().long2ObjectEntrySet().fastIterator();
            while (machines.hasNext()) machineRouteSnapshot.add(machines.next().getValue());
        }
        ObjectArrayList<Binding> bindingSnapshot = new ObjectArrayList<>(allBindings);

        machineRoutes.clear();
        machineRoutesByChunk.clear();
        allBindings.clear();
        pendingRoutes.clear();
        deferredRouteRetries.clear();
        pendingMachineRoutes.clear();
        deferredMachineRouteRetries.clear();
        Object[] pendingGrids = pendingChannelBindings.elements();
        for (int i = 0, n = pendingChannelBindings.size(); i < n; ++i) {
            ((GridParticipantIndex) pendingGrids[i]).pendingChannelId = null;
        }
        pendingChannelBindings.clear();
        pendingRebinds.clear();
        throttledBlockEntities.clear();
        throttleIndices.clear();
        for (int index = 0; index < pendingQuarantines.size(); index++) {
            pendingQuarantines.get(index).quarantineIndex = -1;
        }
        pendingQuarantines.clear();
        nodes.clear();
        nodesByPosition.clear();

        RuntimeException failure = null;
        Error fatal = null;
        try {
            // Releasing arbitrary supply edges first would shift and reindex the same dense
            // priority bucket once per machine. Clear the queues while all accounts still exist.
            try {
                RoutingIndex.INSTANCE.detachForStop();
            } catch (RuntimeException exception) {
                failure = aggregate(failure, exception);
            } catch (Error error) {
                fatal = aggregate(fatal, error);
            }
            for (int index = 0; index < routeSnapshot.size(); index++) {
                try {
                    routeSnapshot.get(index).shutdown();
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                } catch (Error error) {
                    fatal = aggregate(fatal, error);
                }
            }
            for (int index = 0; index < machineRouteSnapshot.size(); index++) {
                try {
                    machineRouteSnapshot.get(index).shutdown();
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                } catch (Error error) {
                    fatal = aggregate(fatal, error);
                }
            }
            for (int index = 0; index < bindingSnapshot.size(); index++) {
                try {
                    Binding binding = bindingSnapshot.get(index);
                    binding.allIndex = -1;
                    clearAttachment(binding);
                    binding.unbind();
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                } catch (Error error) {
                    fatal = aggregate(fatal, error);
                }
            }
            retryPendingBackendClosures();
            if (!sharedAccounts.isEmpty()) {
                failure = aggregate(failure, new IllegalStateException(
                    "Shared backend leases retain physical escrow after handler unbind"
                ));
            }
            if (!pendingBackendClosures.isEmpty()) {
                java.math.BigInteger balance = java.math.BigInteger.ZERO;
                final Object[] accounts = pendingBackendClosures.elements();
                for (int i = 0, n = pendingBackendClosures.size(); i < n; ++i) {
                    balance = balance.add(((EnergyAccount) accounts[i]).reservedAmount());
                }
                failure = aggregate(failure, new IllegalStateException(
                    "Could not return " + balance + " FE of extraction escrow to "
                        + pendingBackendClosures.size() + " backend(s) before server stop"
                ));
            }
            try {
                RoutingIndex.INSTANCE.onServerStop();
            } catch (RuntimeException exception) {
                failure = aggregate(failure, exception);
            } catch (Error error) {
                fatal = aggregate(fatal, error);
            }
        } finally {
            for (int index = 0; index < terminalProviderCleanupDebts.size(); index++) {
                ProviderCleanupDebt debt = terminalProviderCleanupDebts.get(index);
                CirculationFlowNetworks.LOGGER.error(
                    "Terminating ambiguous at-most-once provider cleanup debt for provider {}, endpoint {}, backend {}: {}",
                    debt.reference.provider.getClass().getName(), debt.reference.boundHandler.getClass().getName(),
                    debt.reference.sharedBackend.getClass().getName(), debt.operation, debt.failure
                );
            }
            terminalProviderCleanupDebts.clear();
            beginBindings.clear();
            activeEndBindings.clear();
            activeEndBackends.clear();
            pendingMappings.clear();
            invalidations.clear();
            afterSettlement.clear();
            eligibleBindings = 0;
            physicalOwners.clear();
            ownershipChanged();
            // Never carry a previous world's live callbacks into another integrated server.
            for (int i = 0; i < pendingBackendClosures.size(); ++i) {
                EnergyAccount account = pendingBackendClosures.get(i);
                try {
                    if (account.unbindAfterClose) account.backend.unbindBlockEntity();
                    if (account.finalProviderReference && account.finalBinding != null) {
                        releaseSharedProviderReferenceAtMostOnce(providerReference(account.finalBinding, account.backend),
                            "server stop with unresolved escrow");
                    }
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                }
            }
            pendingBackendClosures.clear();
            sharedAccounts.clear();
            transferAccounts.clear();
            beginBackends.clear();
            routeSnapshot.clear();
            machineRouteSnapshot.clear();
            bindingSnapshot.clear();
            topologyTransactionDepth = 0;
            commitRequested = false;
            committing = false;
            tickActive = false;
            backendsBegun = false;
            accountsOpen = false;
            deferredAccounts.clear();
            hasBegunTick = false;
            activeTickEpoch = 0L;
            lastBeginEpoch = 0L;
            structuralMutationCount = 0L;
            quarantineEnqueueCount = 0L;
            quarantineProcessedCount = 0L;
            throttleEntriesAtTickStart = 0;
            saturatedThrottleCursor = 0;
            throttleCountdownPending = false;
            providerCallbackActive = false;
            stopping = false;
        }
        if (fatal != null) {
            if (failure != null) {
                fatal.addSuppressed(failure);
            }
            throw fatal;
        }
        if (failure != null) {
            throw failure;
        }
    }

    static RuntimeException aggregate(@Nullable RuntimeException aggregate, RuntimeException exception) {
        if (aggregate == null) {
            return exception;
        }
        aggregate.addSuppressed(exception);
        return aggregate;
    }

    private static Error aggregate(@Nullable Error aggregate, Error error) {
        if (aggregate == null) {
            return error;
        }
        aggregate.addSuppressed(error);
        return aggregate;
    }

    @Desugar
    private record ProviderReference(MappedEnergyHandlerProvider provider,
                                     IEnergyHandler boundHandler,
                                     IEnergyHandler sharedBackend) {
        private ProviderReference {
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(boundHandler, "boundHandler");
            Objects.requireNonNull(sharedBackend, "sharedBackend");
        }
    }

    @Desugar
    private record ProviderCleanupDebt(ProviderReference reference, String operation, Throwable failure) {
        private ProviderCleanupDebt {
            Objects.requireNonNull(reference, "reference");
            Objects.requireNonNull(operation, "operation");
            Objects.requireNonNull(failure, "failure");
        }
    }

    @Desugar
    private record SharedBackendAcquisition(EnergyAccount lease,
                                            int referenceIndex,
                                            boolean previousReferenceConsumed,
                                            @Nullable ProviderReference displacedProviderReference) {
        private SharedBackendAcquisition {
            Objects.requireNonNull(lease, "lease");
        }
    }

    private NodeRecord nodeRecord(INode node) {
        NodeRecord nodeRecord = nodes.get(node);
        if (nodeRecord != null) {
            return nodeRecord;
        }
        BlockPos position = node.getPos();

        nodeRecord = new NodeRecord(node, node.getDimensionId(), position.toLong(),
            node.isActive(), node.getGrid());
        nodes.put(node, nodeRecord);
        addNodePosition(nodeRecord);
        return nodeRecord;
    }

    private void addNodePosition(NodeRecord nodeRecord) {
        nodesByPosition.computeIfAbsent(nodeRecord.dimensionId, ignored -> new Long2ObjectOpenHashMap<>())
                       .computeIfAbsent(nodeRecord.packedPosition, ignored -> new ReferenceOpenHashSet<>())
                       .add(nodeRecord);
    }

    private void releaseDetachedNode(NodeRecord record) {
        if (record.active || record.grid != null || !record.routes.isEmpty()) return;
        nodes.remove(record.node);
        var positions = nodesByPosition.get(record.dimensionId);
        var records = positions.get(record.packedPosition);
        records.remove(record);
        if (records.isEmpty()) positions.remove(record.packedPosition);
        if (positions.isEmpty()) nodesByPosition.remove(record.dimensionId);
    }

    private void enqueuePosition(int dimensionId, long packedPosition) {
        Long2ObjectOpenHashMap<ReferenceOpenHashSet<NodeRecord>> dimensionNodes = nodesByPosition.get(dimensionId);
        if (dimensionNodes != null) {
            ReferenceOpenHashSet<NodeRecord> positionNodes = dimensionNodes.get(packedPosition);
            if (positionNodes != null) {
                for (NodeRecord nodeRecord : positionNodes) {
                    enqueueNode(nodeRecord);
                }
            }
        }
        Binding machineRoute = machineRoute(dimensionId, packedPosition);
        if (machineRoute != null) {
            enqueue(machineRoute);
        }
    }

    private void enqueueNode(NodeRecord nodeRecord) {
        final Object[] links = nodeRecord.routes.elements();
        for (int i = 0, n = nodeRecord.routes.size(); i < n; ++i) enqueue((SupplyLink) links[i]);
    }

    private void enqueue(SupplyLink entry) {
        if (entry.registered) {
            entry.refreshQueued = true;
            if (!entry.retryDeferred && !entry.pendingQueued) {
                entry.pendingQueued = true;
                pendingRoutes.add(entry);
            }
        }
    }

    private void enqueue(Binding entry) {
        if (entry.registered) {
            entry.refreshQueued = true;
            if (!entry.retryDeferred && !entry.pendingQueued) {
                entry.pendingQueued = true;
                pendingMachineRoutes.add(entry);
            }
        }
    }

    private void enqueueMachineRoute(int dimensionId, long packedPosition) {
        Binding entry = machineRoute(dimensionId, packedPosition);
        if (entry != null) {
            enqueue(entry);
        }
    }

    void enqueueMachineRoutesForChunk(int dimensionId, long chunk) {
        Long2ObjectOpenHashMap<ObjectArrayList<Binding>> dimensionChunks =
            machineRoutesByChunk.get(dimensionId);
        ObjectArrayList<Binding> entries = dimensionChunks == null ? null : dimensionChunks.get(chunk);
        if (entries == null) {
            return;
        }
        final Object[] rows = entries.elements();
        for (int index = 0, size = entries.size(); index < size; ++index) {
            enqueue((Binding) rows[index]);
        }
    }

    @Nullable
    Binding machineRoute(int dimensionId, long machinePosition) {
        Long2ObjectOpenHashMap<Binding> dimensionRoutes = machineRoutes.get(dimensionId);
        return dimensionRoutes == null ? null : dimensionRoutes.get(machinePosition);
    }

    private void indexMachineRouteChunk(Binding entry) {
        if (entry.chunkIndex >= 0) {
            throw new IllegalStateException("Machine route already has chunk membership");
        }
        Long2ObjectOpenHashMap<ObjectArrayList<Binding>> dimensionChunks =
            machineRoutesByChunk.computeIfAbsent(entry.dimensionId, ignored -> new Long2ObjectOpenHashMap<>());
        ObjectArrayList<Binding> chunkEntries =
            dimensionChunks.computeIfAbsent(entry.chunk, ignored -> new ObjectArrayList<>());
        entry.chunkIndex = chunkEntries.size();
        chunkEntries.add(entry);
    }

    private void unindexMachineRouteChunk(Binding entry) {
        if (entry.chunkIndex < 0) {
            return;
        }
        Long2ObjectOpenHashMap<ObjectArrayList<Binding>> dimensionChunks =
            machineRoutesByChunk.get(entry.dimensionId);
        ObjectArrayList<Binding> chunkEntries =
            dimensionChunks == null ? null : dimensionChunks.get(entry.chunk);
        if (chunkEntries == null || entry.chunkIndex >= chunkEntries.size()
            || chunkEntries.get(entry.chunkIndex) != entry) {
            throw new IllegalStateException("Machine route chunk index is inconsistent");
        }
        Binding moved = swapRemove(chunkEntries, entry.chunkIndex);
        if (moved != null) {
            moved.chunkIndex = entry.chunkIndex;
        }
        entry.chunkIndex = -1;
        if (chunkEntries.isEmpty()) {
            dimensionChunks.remove(entry.chunk);
            if (dimensionChunks.isEmpty()) {
                machineRoutesByChunk.remove(entry.dimensionId);
            }
        }
    }

    private void rebindPendingBindings() {
        // Only inspect the current batch. A failed attempt must not retry in this tick.
        for (int index = pendingRebinds.size() - 1; index >= 0; index--) {
            Binding binding = pendingRebinds.get(index);
            if (!binding.rebindQueued || binding.allIndex < 0) {
                swapRemove(pendingRebinds, index);
                continue;
            }
            if (lastBeginEpoch < binding.nextRebindEpoch) continue;
            swapRemove(pendingRebinds, index);
            binding.rebindQueued = false;
            try {
                binding.rebindBeforeTick();
            } catch (RuntimeException exception) {
                try {
                    // An unsuccessful bind has already unbound the adapter. Its retained escrow
                    // must survive another retry even when the capability is temporarily missing.
                    if (binding.bound) binding.suspend(true);
                } catch (RuntimeException cleanup) {
                    exception.addSuppressed(cleanup);
                }
                binding.queueRebind();
                // A known compatible adapter waiting for its faces/network must retain its route
                // and retry. Replacing it would discard fault warnings and restart discovery.
                if (binding.rebindAttempts == 4 && !(exception instanceof EnergyHandlerNotReadyException)) {
                    EnergyMachineManager.INSTANCE.onRepeatedBindingFailure(binding.blockEntity);
                }
                if (binding.rebindAttempts <= 2 || binding.rebindAttempts == 8) {
                    CirculationFlowNetworks.LOGGER.warn("Energy handler {} could not rebind; will retry",
                        binding.handler.getClass().getName(), exception);
                }
            }
        }
    }

    static final class TickMetrics {
        final int pendingQuarantines;
        final long quarantineEnqueues;
        final long quarantineProcessed;
        final long structuralMutations;

        private TickMetrics(int pendingQuarantines,
                            long quarantineEnqueues,
                            long quarantineProcessed,
                            long structuralMutations) {
            this.pendingQuarantines = pendingQuarantines;
            this.quarantineEnqueues = quarantineEnqueues;
            this.quarantineProcessed = quarantineProcessed;
            this.structuralMutations = structuralMutations;
        }
    }

    private void drainRoutes() {
        for (int index = 0; index < pendingRoutes.size(); index++) {
            SupplyLink entry = pendingRoutes.get(index);
            entry.pendingQueued = false;
            commitRoute(entry);
        }
        pendingRoutes.clear();
    }

    private void prepareRoles(ObjectArrayList<MachineState> roles, int from, int to) {
        final Object[] inputs = roleInputs.elements();
        final Object[] machines = roles.elements();
        for (int i = from; i < to; ++i) {
            ((MachineState) machines[i]).prepareRoles(inputs);
        }
    }

    private void drainMachineRoutes() {
        EnergyWorkers pool = tickActive ? workersFor(pendingMachineRoutes.size()) : null;
        try {
            if (pool != null) {
                final Object[] pending = pendingMachineRoutes.elements();
                for (int i = 0, n = pendingMachineRoutes.size(); i < n; ++i) {
                    Binding route = (Binding) pending[i];
                    if (!route.registered || route.retryDeferred || !route.refreshQueued || route.priorityQueued
                        || route.deactivationIncomplete || !(route instanceof MachineState state)) continue;
                    if (state.captureRoles(roleInputs)) {
                        (state.parallelSafe() ? parallelRoles : serverRoles).add(state);
                    }
                }
                if (pool.eligible(parallelRoles.size())) {
                    pool.run(parallelRoles.size(), prepareRole, serverRoles.isEmpty() ? null : prepareServerRoles,
                        pool.roleCosts);
                }
            }
            for (int index = 0; index < pendingMachineRoutes.size(); index++) {
                Binding entry = pendingMachineRoutes.get(index);
                entry.pendingQueued = false;
                commitMachineRoute(entry);
            }
            pendingMachineRoutes.clear();
        } finally {
            if (pool != null) {
                final Object[] rows = roleInputs.elements();
                for (int i = 0, n = roleInputs.size(); i < n; ++i) ((MachineMembership) rows[i]).previewRole = null;
                roleInputs.clear();
                parallelRoles.clear();
                serverRoles.clear();
            }
        }
    }

    private void commitPendingChannelBindings() {
        if (pendingChannelBindings.isEmpty()) return;
        Object[] pending = pendingChannelBindings.elements();
        int from = 0;
        try {
            for (int n = pendingChannelBindings.size(); from < n; ) {
                GridParticipantIndex grid = (GridParticipantIndex) pending[from];
                UUID current = grid.channelId();
                int to = from + 1;
                if (current != null && HubNode.EMPTY.equals(grid.pendingChannelId)) {
                    // Only coalesce consecutive returns to distinct local queues. Joining a shared
                    // destination must preserve the original order of the grids' matching priorities.
                    while (to < n) {
                        GridParticipantIndex next = (GridParticipantIndex) pending[to];
                        if (next.group != grid.group || !HubNode.EMPTY.equals(next.pendingChannelId)) break;
                        ++to;
                    }
                    RoutingIndex.INSTANCE.unbind(grid.group, pendingChannelBindings, from, to);
                } else {
                    RoutingIndex.INSTANCE.migrateGrid(grid.grid, current == null ? HubNode.EMPTY : current, grid.pendingChannelId);
                }
                while (from < to) ((GridParticipantIndex) pending[from++]).pendingChannelId = null;
            }
        } finally {
            pendingChannelBindings.removeElements(0, from);
        }
    }

    private void commitRoute(SupplyLink entry) {
        if (!entry.registered || entry.retryDeferred) {
            return;
        }
        if (!entry.node.active) {
            try {
                entry.deactivate();
            } catch (RuntimeException exception) {
                handleRouteFailure(entry, "revoke", exception);
            }
            return;
        }
        if (entry.refreshQueued) {
            entry.refreshQueued = false;
            try {
                entry.refresh();
            } catch (RuntimeException exception) {
                entry.refreshQueued = true;
                handleRouteFailure(entry, "refresh", exception);
            }
        }
    }

    private void commitMachineRoute(Binding entry) {
        if (entry.deactivationIncomplete) {
            try {
                entry.deactivate();
            } catch (RuntimeException exception) {
                CirculationFlowNetworks.LOGGER.error(
                    "Machine route {} failed during cleanup retry at dimension {} position {}",
                    entry.getClass().getName(), entry.dimensionId,
                    EnergyHandlerRuntime.formatPosition(entry.packedPosition), exception
                );
                deferRetry(entry);
                return;
            }
        }
        if (!entry.registered || entry.retryDeferred) {
            return;
        }
        if (entry.priorityQueued) {
            entry.priorityQueued = false;
            try {
                entry.updateMachinePriority(entry.pendingPriority);
            } catch (RuntimeException exception) {
                entry.priorityQueued = true;
                handleMachinePriorityFailure(entry, exception);
                return;
            }
        }
        if (entry.refreshQueued) {
            entry.refreshQueued = false;
            try {
                entry.refresh();
                entry.routed = true;
            } catch (RuntimeException exception) {
                entry.refreshQueued = true;
                handleMachineRouteFailure(entry, exception);
            }
        }
    }

    private void handleRouteFailure(SupplyLink entry, String operation, RuntimeException exception) {
        CirculationFlowNetworks.LOGGER.error(
            "Node route {} failed during {} at dimension {} position {}",
            entry.machine.blockEntity.cfn_getTypeName(), operation, entry.node.dimensionId,
            EnergyHandlerRuntime.formatPosition(entry.node.packedPosition), exception
        );
        deferRetry(entry);
        try {
            entry.deactivate();
        } catch (RuntimeException revokeException) {
            CirculationFlowNetworks.LOGGER.error(
                "Node route {} failed during recovery revoke at dimension {} position {}",
                entry.machine.blockEntity.cfn_getTypeName(), entry.node.dimensionId,
                EnergyHandlerRuntime.formatPosition(entry.node.packedPosition), revokeException
            );
        }
    }

    private void handleMachineRouteFailure(Binding entry, RuntimeException exception) {
        CirculationFlowNetworks.LOGGER.error(
            "Machine route {} failed during refresh at dimension {} position {}",
            entry.getClass().getName(), entry.dimensionId,
            EnergyHandlerRuntime.formatPosition(entry.packedPosition), exception
        );
        deferRetry(entry);
        try {
            entry.deactivate();
        } catch (RuntimeException revokeException) {
            CirculationFlowNetworks.LOGGER.error(
                "Machine route {} failed during recovery revoke at dimension {} position {}",
                entry.getClass().getName(), entry.dimensionId,
                EnergyHandlerRuntime.formatPosition(entry.packedPosition), revokeException
            );
        }
    }

    private void handleMachinePriorityFailure(Binding entry, RuntimeException exception) {
        if (exception instanceof PriorityRollbackException) {
            entry.refreshQueued = true;
            try {
                entry.deactivate();
            } catch (RuntimeException revokeException) {
                exception.addSuppressed(revokeException);
                CirculationFlowNetworks.LOGGER.error(
                    "Machine route {} failed during priority recovery revoke at dimension {} position {}",
                    entry.getClass().getName(), entry.dimensionId,
                    EnergyHandlerRuntime.formatPosition(entry.packedPosition), revokeException
                );
            }
        }
        CirculationFlowNetworks.LOGGER.error(
            "Machine route {} failed during priority update at dimension {} position {}",
            entry.getClass().getName(), entry.dimensionId,
            EnergyHandlerRuntime.formatPosition(entry.packedPosition), exception
        );
        deferRetry(entry);
    }

    private void deferRetry(SupplyLink entry) {
        if (!entry.retryDeferred) {
            entry.retryDeferred = true;
            deferredRouteRetries.add(entry);
        }
    }

    private void deferRetry(Binding entry) {
        if (!entry.retryDeferred) {
            entry.retryDeferred = true;
            deferredMachineRouteRetries.add(entry);
        }
    }

    private void releaseDeferredRetries() {
        for (int index = 0; index < deferredRouteRetries.size(); index++) {
            SupplyLink entry = deferredRouteRetries.get(index);
            entry.retryDeferred = false;
            if (entry.registered) {
                enqueue(entry);
            }
        }
        deferredRouteRetries.clear();
        for (int index = 0; index < deferredMachineRouteRetries.size(); index++) {
            Binding entry = deferredMachineRouteRetries.get(index);
            entry.retryDeferred = false;
            if (entry.registered) {
                enqueue(entry);
            }
        }
        deferredMachineRouteRetries.clear();
    }

    void queueChannelBinding(IGrid grid, UUID channelId) {
        Objects.requireNonNull(grid, "grid");
        Objects.requireNonNull(channelId, "channelId");
        GridParticipantIndex index = GridParticipantIndex.of(grid);
        if (index.pendingChannelId == null) {
            UUID current = index.channelId();
            if (channelId.equals(current == null ? HubNode.EMPTY : current)) return;
            pendingChannelBindings.add(index);
        }
        index.pendingChannelId = channelId;
    }

    private void classify(Binding binding) {
        ownershipChanged();
        if (binding.eligible && ++eligibleBindings == 1) {
            // A server with empty rules needs no extra handler identity index.
            final Object[] accounts = transferAccounts.elements();
            for (int i = 0, n = transferAccounts.size(); i < n; ++i) {
                physicalOwners.addTo(((EnergyAccount) accounts[i]).backend, 1);
            }
        }
        HandlerBindingPolicy policy = binding.policy();
        if (binding.checkBeforeBegin || policy.tickLifecycle() != HandlerBindingPolicy.TickLifecycle.STATIC) {
            binding.beginIndex = beginBindings.size();
            beginBindings.add(binding);
        }
    }

    private void unclassify(Binding binding) {
        binding.activeEndEpoch = Long.MIN_VALUE;
        ownershipChanged();
        if (binding.eligible && --eligibleBindings == 0) physicalOwners.clear();
        if (binding.beginIndex >= 0) {
            Binding moved = swapRemove(beginBindings, binding.beginIndex);
            if (moved != null) moved.beginIndex = binding.beginIndex;
            binding.beginIndex = -1;
        }
        removePendingMapping(binding);
    }

    /**
     * Queues a mapped binding exactly once. Mapping changes may be reported by
     * lifecycle callbacks or capability listeners, but resolving every mapped
     * binding on a stable tick is unnecessary.
     */
    private void enqueueMapping(Binding binding) {
        if (binding.pendingMappingIndex >= 0) {
            return;
        }
        binding.pendingMappingIndex = pendingMappings.size();
        pendingMappings.add(binding);
    }

    private void removePendingMapping(Binding binding) {
        int index = binding.pendingMappingIndex;
        if (index < 0) {
            return;
        }
        if (index >= pendingMappings.size() || pendingMappings.get(index) != binding) {
            throw new IllegalStateException("Pending mapping queue is inconsistent");
        }
        Binding moved = swapRemove(pendingMappings, index);
        if (moved != null) {
            moved.pendingMappingIndex = index;
        }
        binding.pendingMappingIndex = -1;
    }

    private void drainPendingMappings(long epoch) {
        while (!pendingMappings.isEmpty()) {
            Binding binding = pendingMappings.remove(pendingMappings.size() - 1);
            binding.pendingMappingIndex = -1;
            binding.refreshMapping(epoch);
        }
    }

    @Nullable
    static <T> T swapRemove(ObjectArrayList<T> list, int index) {
        int lastIndex = list.size() - 1;
        T moved = index == lastIndex ? null : list.get(lastIndex);
        if (moved != null) list.set(index, moved);
        list.remove(lastIndex);
        return moved;
    }

    private EnergyAccount acquireExclusiveBackend(Binding binding,
                                                 IEnergyHandler backend,
                                                 HandlerBindingPolicy policy,
                                                 boolean manageLifecycle,
                                                 EnergyHandlerRuntime.FailureContext failureContext) {
        if (policy.mappingScope() != HandlerBindingPolicy.MappingScope.NONE) {
            throw new IllegalArgumentException("Transfer backend must not require another mapped backend");
        }
        EnergyAccount lease = new EnergyAccount(this, backend, policy, manageLifecycle, false, failureContext);
        lease.attach(binding);
        try {
            classifyBackend(lease);
        } catch (RuntimeException | Error exception) {
            lease.detach(binding, binding.backendReferenceIndex);
            binding.backendReferenceIndex = -1;
            cleanupFailedBackendClassification(lease, exception);
            throw exception;
        }
        return lease;
    }

    private SharedBackendAcquisition acquireSharedBackend(Binding binding,
                                                          IEnergyHandler backend,
                                                          @Nullable EnergyAccount previousLease,
                                                          int previousReferenceIndex,
                                                          boolean previousProviderReference,
                                                          EnergyHandlerRuntime.FailureContext failureContext) {
        EnergyAccount lease = sharedAccounts.get(backend);
        boolean created = false;
        if (lease == null) {
            HandlerBindingPolicy backendPolicy = Objects.requireNonNull(backend.bindingPolicy(), "backend.bindingPolicy()");
            if (backendPolicy.mappingScope() != HandlerBindingPolicy.MappingScope.NONE) {
                throw new IllegalArgumentException("Shared backend must not require another mapped backend");
            }
            lease = new EnergyAccount(this, backend, backendPolicy, true, true, failureContext);
            sharedAccounts.put(backend, lease);
            created = true;
        } else if (lease.closePending()) {
            return revivePendingSharedBackend(
                lease, binding, previousLease, previousReferenceIndex, previousProviderReference
            );
        } else if (lease == previousLease) {
            if (!previousProviderReference) {
                throw new IllegalStateException("Shared backend binding has no provider reference to transfer");
            }
            if (previousReferenceIndex < 0 || previousReferenceIndex >= lease.references
                || lease.bindingAt(previousReferenceIndex) != binding) {
                throw new IllegalStateException("Existing shared backend reference is inconsistent");
            }
            return new SharedBackendAcquisition(
                lease,
                previousReferenceIndex,
                true,
                providerReference(binding, lease.backend)
            );
        }
        if (lease.references == Integer.MAX_VALUE) {
            throw new IllegalStateException("Shared backend reference count overflow");
        }
        int referenceIndex = lease.addReference(binding);
        try {
            if (created) {
                classifyBackend(lease);
            }
        } catch (RuntimeException | Error exception) {
            lease.detach(binding, referenceIndex);
            if (created) {
                sharedAccounts.remove(backend);
                cleanupFailedBackendClassification(lease, exception);
            }
            throw exception;
        }
        return new SharedBackendAcquisition(lease, referenceIndex, false, null);
    }

    private SharedBackendAcquisition revivePendingSharedBackend(EnergyAccount lease,
                                                                Binding binding,
                                                                @Nullable EnergyAccount previousLease,
                                                                int previousReferenceIndex,
                                                                boolean previousProviderReference) {
        if (!lease.shared || sharedAccounts.get(lease.backend) != lease) {
            throw new IllegalStateException("Pending shared backend lease is inconsistent");
        }
        if (lease.references != 1) {
            throw new IllegalStateException("Pending shared backend close must retain exactly one reference");
        }
        Binding finalBinding = Objects.requireNonNull(
            lease.finalBinding, "Pending shared backend close has no final binding"
        );
        int finalReferenceIndex = lease.finalReferenceIndex;
        if (finalReferenceIndex < 0 || finalReferenceIndex >= lease.references
            || lease.bindingAt(finalReferenceIndex) != finalBinding) {
            throw new IllegalStateException("Pending shared backend final reference is inconsistent");
        }
        if (lease.closeIndex < 0 || lease.closeIndex >= pendingBackendClosures.size()
            || pendingBackendClosures.get(lease.closeIndex) != lease) {
            throw new IllegalStateException("Pending shared backend close queue is inconsistent");
        }
        if (lease.clearFinalBindingReference && finalBinding.energyAccount != lease) {
            throw new IllegalStateException("Pending final binding does not reference its shared backend lease");
        }
        boolean consumesPreviousReference = previousLease == lease;
        if (consumesPreviousReference
            && (finalBinding != binding || previousReferenceIndex != finalReferenceIndex
            || !previousProviderReference)) {
            throw new IllegalStateException("Reacquiring binding does not match its pending shared backend reference");
        }
        ProviderReference displacedProviderReference = lease.finalProviderReference
            ? providerReference(finalBinding, lease.backend)
            : null;
        if (!consumesPreviousReference) {
            lease.replaceReference(finalReferenceIndex, binding);
        }
        if (lease.clearFinalBindingReference && !consumesPreviousReference) {
            clearReleasedBinding(finalBinding, lease);
        }
        removeBackendClosure(lease);
        lease.clearFinalRelease();
        return new SharedBackendAcquisition(
            lease,
            finalReferenceIndex,
            consumesPreviousReference,
            displacedProviderReference
        );
    }

    private static ProviderReference providerReference(Binding binding, IEnergyHandler backend) {
        return new ProviderReference(
            Objects.requireNonNull(binding.mappedProvider, "mappedProvider"), binding.handler, backend
        );
    }

    private void cleanupFailedBackendClassification(EnergyAccount lease, Throwable failure) {
        try {
            if (lease.accountIndex >= 0) {
                removeBackendClassification(lease);
            }
            if (!lease.close()) {
                failure.addSuppressed(new IllegalStateException(
                    "Failed backend classification retained physical extraction escrow"
                ));
            }
        } catch (RuntimeException | Error cleanupException) {
            failure.addSuppressed(cleanupException);
        }
    }

    private void classifyBackend(EnergyAccount lease) {
        if (lease.backend instanceof DeferredReceiveCommit
            && lease.policy.tickLifecycle() != HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK) {
            throw new IllegalArgumentException("Deferred receivers require a matching end-of-tick callback");
        }
        ownershipChanged();
        lease.accountIndex = transferAccounts.size();
        transferAccounts.add(lease);
        if (eligibleBindings > 0) physicalOwners.addTo(lease.backend, 1);
        if (lease.checkBeforeBegin
            || lease.manageLifecycle && lease.policy.tickLifecycle() != HandlerBindingPolicy.TickLifecycle.STATIC) {
            lease.beginIndex = beginBackends.size();
            beginBackends.add(lease);
        }
        if (tickActive && backendsBegun && lease.beginIndex >= 0) {
            lease.beginServerTick(activeTickEpoch);
        }
    }

    private void releaseBackend(Binding binding,
                                EnergyAccount lease,
                                boolean providerReference,
                                int referenceIndex,
                                boolean clearBindingReference) {
        if (lease.references <= 0) {
            throw new IllegalStateException("Backend lease reference count is inconsistent");
        }
        if (lease.references == 1) {
            lease.prepareFinalRelease(binding, providerReference, referenceIndex, clearBindingReference);
            enqueueBackendClosure(lease);
            if (lease.isReadyForClosure()) {
                finishLastBackendRelease(lease);
            }
            return;
        }
        lease.detach(binding, referenceIndex);
        if (clearBindingReference) {
            clearReleasedBinding(binding, lease);
        }
        if (providerReference) {
            releaseSharedProviderReferenceAtMostOnce(
                providerReference(binding, lease.backend), "shared backend reference release"
            );
        }
    }

    private void finishLastBackendRelease(EnergyAccount lease) {
        if (lease.references != 1) {
            throw new IllegalStateException("Pending backend close must retain exactly one provider reference");
        }
        Binding binding = Objects.requireNonNull(lease.finalBinding, "Backend close has no binding reference");
        boolean providerReference = lease.finalProviderReference;
        int referenceIndex = lease.finalReferenceIndex;
        boolean clearBindingReference = lease.clearFinalBindingReference;
        boolean closed = false;
        RuntimeException failure = null;
        try {
            closed = lease.close();
        } catch (RuntimeException exception) {
            failure = aggregate(failure, exception);
        }
        if (!closed) {
            enqueueBackendClosure(lease);
            if (failure != null) {
                throw failure;
            }
            return;
        }
        if (lease.activeEndEpoch != Long.MIN_VALUE) {
            long epoch = lease.activeEndEpoch;
            try {
                lease.endServerTick(epoch);
            } catch (RuntimeException exception) {
                failure = aggregate(failure, exception);
            } finally {
                try {
                    applyReceiveCommitFeedback(lease, epoch);
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                }
            }
        }
        if (lease.bindingAt(0) != binding) {
            throw new IllegalStateException("Final backend lease reference belongs to a different binding");
        }
        removeBackendClosure(lease);
        removeQuarantine(lease);
        removeBackendClassification(lease);
        if (lease.shared) {
            EnergyAccount removed = sharedAccounts.remove(lease.backend);
            if (removed != lease) {
                failure = aggregate(failure, new IllegalStateException("Shared backend lease is inconsistent"));
            }
        }
        lease.detach(binding, referenceIndex);
        if (clearBindingReference) {
            clearReleasedBinding(binding, lease);
        }
        lease.clearFinalRelease();
        if (lease.unbindAfterClose) {
            lease.unbindAfterClose = false;
            try {
                binding.handler.unbindBlockEntity();
            } catch (RuntimeException exception) {
                failure = aggregate(failure, exception);
            }
        }
        if (providerReference) {
            releaseSharedProviderReferenceAtMostOnce(
                providerReference(binding, lease.backend), "final shared backend release"
            );
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void removeBackendClassification(EnergyAccount lease) {
        ownershipChanged();
        if (lease.accountIndex >= 0) {
            if (eligibleBindings > 0 && physicalOwners.addTo(lease.backend, -1) == 1) {
                physicalOwners.removeInt(lease.backend);
            }
            EnergyAccount moved = swapRemove(transferAccounts, lease.accountIndex);
            if (moved != null) moved.accountIndex = lease.accountIndex;
            lease.accountIndex = -1;
        }
        if (lease.beginIndex >= 0) {
            EnergyAccount moved = swapRemove(beginBackends, lease.beginIndex);
            if (moved != null) moved.beginIndex = lease.beginIndex;
            lease.beginIndex = -1;
        }
    }

    private static void clearReleasedBinding(Binding binding, EnergyAccount lease) {
        if (binding.energyAccount != lease) {
            throw new IllegalStateException("Released binding does not reference its backend lease");
        }
        binding.energyAccount = null;
        binding.providerReference = false;
        binding.backendReferenceIndex = -1;
    }

    private void removeBinding(Binding binding) {
        if (binding.allIndex < 0) {
            return;
        }
        Binding moved = swapRemove(allBindings, binding.allIndex);
        if (moved != null) moved.allIndex = binding.allIndex;
        binding.allIndex = -1;
    }

    // Unbind callbacks and the last NBT snapshot may still change a node. The world must
    // retain those changes, but its already drained machine index must stay empty.
    boolean isStopping() {
        return stopping || CirculationFlowNetworks.isStopping();
    }

    private void requireRunning() {
        if (isStopping()) {
            throw new IllegalStateException("Machine binding index is stopping");
        }
    }

    private void requireNoProviderCallback(String operation) {
        if (providerCallbackActive) {
            throw new IllegalStateException("Cannot " + operation + " during a mapped provider callback");
        }
    }

    private IEnergyHandler acquireSharedProviderReference(Binding binding) {
        MappedEnergyHandlerProvider provider = Objects.requireNonNull(binding.mappedProvider, "mappedProvider");
        requireNoProviderCallback("acquire a shared provider reference");
        providerCallbackActive = true;
        try {
            return Objects.requireNonNull(
                provider.acquireSharedBackend(binding.handler),
                "Mapped energy handler provider returned null shared backend"
            );
        } finally {
            providerCallbackActive = false;
        }
    }

    private IEnergyHandler resolveRuntimeProvider(Binding binding, long epoch) {
        MappedEnergyHandlerProvider provider = Objects.requireNonNull(binding.mappedProvider, "mappedProvider");
        requireNoProviderCallback("resolve a runtime provider backend");
        providerCallbackActive = true;
        try {
            return Objects.requireNonNull(
                provider.resolveRuntime(binding.handler, epoch),
                "Mapped energy handler provider returned null runtime backend"
            );
        } finally {
            providerCallbackActive = false;
        }
    }

    /**
     * Provider release is intentionally at-most-once. A callback may throw
     * after mutating external state, so retrying could release the same
     * reference twice. Internal ownership is committed before this method is
     * called; any failure is retained as terminal ambiguous cleanup debt until
     * server stop and is never used to fabricate an internal rollback.
     */
    private void releaseSharedProviderReferenceAtMostOnce(ProviderReference reference, String operation) {
        requireNoProviderCallback("release a shared provider reference");
        providerCallbackActive = true;
        try {
            reference.provider.releaseSharedBackend(reference.boundHandler, reference.sharedBackend);
        } catch (RuntimeException | Error failure) {
            terminalProviderCleanupDebts.add(new ProviderCleanupDebt(reference, operation, failure));
            CirculationFlowNetworks.LOGGER.error(
                "Mapped provider release failed after committed {} for provider {}, endpoint {}, backend {}; "
                    + "recording terminal ambiguous cleanup debt without retry",
                operation, reference.provider.getClass().getName(), reference.boundHandler.getClass().getName(),
                reference.sharedBackend.getClass().getName(), failure
            );
        } finally {
            providerCallbackActive = false;
        }
    }

    /** Lifecycle and index fields embedded in the machine itself, including its pending topology operations. */
    abstract static class Binding implements TickPreparation, MachineRuntimeAccess.TransferCheck {
        abstract void close();
        abstract void revoke();
        abstract void refresh();
        abstract void updateMachinePriority(int priority);

        final boolean eligible;
        private volatile BindingSink sink;
        private RuntimeException beginFailure;
        private final MachineBindingIndex owner;
        final CFNBlockEntityEx blockEntity;
        private final IEnergyHandler handler;
        @Nullable
        private HandlerBindingPolicy policy;
        private HandlerTickResult preparedResult;
        final int dimensionId;
        final long packedPosition;
        final BlockPos position;
        final EnergyHandlerRuntime.FailureContext context;
        private final long chunk;
        boolean registered;
        boolean routed;
        private boolean refreshQueued;
        private boolean priorityQueued;
        private boolean retryDeferred;
        private boolean pendingQueued;
        private boolean deactivationIncomplete;
        private int pendingPriority;
        private int chunkIndex = -1;

        private void queuePriority(int priority) {
            if (!registered) {
                throw new IllegalStateException("Cannot queue priority for an unregistered machine route");
            }
            pendingPriority = priority;
            priorityQueued = true;
            if (!retryDeferred && !pendingQueued) {
                pendingQueued = true;
                owner.pendingMachineRoutes.add(this);
            }
        }

        private void unregisterIndex() {
            if (!registered) {
                return;
            }
            closeRoute();
            registered = false;
            pendingQueued = false;
            retryDeferred = false;
            refreshQueued = false;
            priorityQueued = false;
        }

        private void shutdown() {
            closeRoute();
            registered = false;
            pendingQueued = false;
            retryDeferred = false;
            refreshQueued = false;
            priorityQueued = false;
        }

        private void closeRoute() {
            routed = false;
            try {
                close();
                deactivationIncomplete = false;
            } catch (RuntimeException | Error exception) {
                deactivationIncomplete = true;
                throw exception;
            }
        }

        private void deactivate() {
            if (!routed && !deactivationIncomplete) {
                return;
            }
            routed = false;
            try {
                revoke();
                deactivationIncomplete = false;
            } catch (RuntimeException | Error exception) {
                deactivationIncomplete = true;
                throw exception;
            }
        }


        @Nullable
        private final MappedEnergyHandlerProvider mappedProvider;
        @Nullable
        private volatile EnergyAccount energyAccount;
        private boolean providerReference;
        private long generation;
        boolean bound;
        private boolean rebindQueued;
        private long nextRebindEpoch;
        private int rebindAttempts;
        private boolean mappingDirty;
        private boolean checkBeforeBegin;
        boolean clean;
        private boolean routeRetryPending;
        private int beginIndex = -1;
        private int pendingMappingIndex = -1;
        int backendReferenceIndex = -1;
        private int allIndex = -1;
        private long activeEndEpoch = Long.MIN_VALUE;

        Binding(MachineBindingIndex owner,
                        CFNBlockEntityEx blockEntity,
                        IEnergyHandler handler,
                        @Nullable MappedEnergyHandlerProvider mappedProvider,
                        int dimensionId, long packedPosition) {
            this.dimensionId = dimensionId;
            this.packedPosition = packedPosition;
            BlockPos current = blockEntity.cfn_getBlockPos();
            position = current != null && current.toLong() == packedPosition
                ? current.toImmutable() : BlockPos.fromLong(packedPosition);
            this.chunk = ChunkCoordUtils.mergeChunkCoords(position);
            this.context = EnergyHandlerRuntime.machineContext(dimensionId, packedPosition,
                EnergyHandlerRuntime.nextBindingGeneration());
            this.owner = owner;
            this.blockEntity = blockEntity;
            eligible = blockEntity instanceof MachineRuntimeAccess access && access.cfn_canPrepareInParallel();
            this.handler = handler;
            this.mappedProvider = mappedProvider;
        }

        public IEnergyHandler handler() {
            return handler;
        }

        public boolean isActive() {
            return bound && energyAccount != null && !pendingInvalidation();
        }

        boolean cleanForRouting() {
            EnergyAccount account = energyAccount;
            return owner.tickActive && (clean || account != null && account.clean());
        }

        boolean checksMappedEndpoint() {
            return checkBeforeBegin && policy.mappingScope() != HandlerBindingPolicy.MappingScope.NONE;
        }

        // Only aliases with a manual opt-out install this reader. A clean
        // endpoint cannot block a different alias of the same physical store.
        @Override public final boolean blocked(CFNBlockEntityEx tile, int flags) {
            return clean || MachineRuntimeAccess.TransferCheck.DEFAULT.blocked(tile, flags);
        }

        void deferRoleRefresh() {
            owner.deferRetry(this);
        }

        public EnergyAccount account() {
            if (!isActive()) {
                throw new IllegalStateException("Binding has been invalidated");
            }
            return Objects.requireNonNull(energyAccount, "Binding has no backend lease");
        }

        public HandlerBindingPolicy policy() {
            return Objects.requireNonNull(policy, "Binding policy is not frozen");
        }

        private void bindInitial() {
            bindDirectHandler();
            if (bound) {
                resolveActiveHandler(Long.MIN_VALUE);
                mappingDirty = false;
            }
        }

        private void rebindBeforeTick() {
            if (bound || allIndex < 0) {
                return;
            }
            owner.clearEnergyThrottle(blockEntity);
            bindDirectHandler();
            if (bound) {
                if (energyAccount == null || energyAccount.backend != handler
                    || policy().mappingScope() != HandlerBindingPolicy.MappingScope.NONE) {
                    resolveActiveHandler(Long.MIN_VALUE);
                }
                mappingDirty = false;
            }
            enqueueBlockEntityRouteRefresh();
        }

        @Override
        public boolean shouldBegin() {
            BindingSink current = sink;
            return bound && (current == null || current.pending == 0) && !owner.isEnergyThrottled(blockEntity)
                && !blockEntity.cfn_isRemoved();
        }

        @Override
        public boolean parallelSafe() {
            // Endpoint mappings can change during discovery. Wait for the owner to resolve
            // them before submitting the shared physical backend as a single job.
            return eligible && policy().mappingScope() == HandlerBindingPolicy.MappingScope.NONE
                && energyAccount != null && energyAccount.parallelSafe();
        }

        private boolean skipBeforeBegin(long epoch) {
            boolean next = EnergyHandlerRuntime.isClean(handler, context);
            // The flag is sampled every tick, but stable bindings need no
            // physical account write. A mapped endpoint owns only its routes.
            if (next != clean) {
                clean = next;
                if (policy.mappingScope() == HandlerBindingPolicy.MappingScope.NONE) {
                    if (next) energyAccount.markClean(epoch);
                    else energyAccount.clearClean();
                }
            }
            return next || policy.tickLifecycle() == HandlerBindingPolicy.TickLifecycle.STATIC || pendingInvalidation();
        }

        @Override
        public boolean prepareBegin(long epoch) {
            if (beginFailure != null) beginFailure = null;
            if (checkBeforeBegin && skipBeforeBegin(epoch)) return false;
            try {
                HandlerTickResult result = handler.beginServerTick(epoch);
                // A quiet begin-only binding has no apply step. Keep its two
                // result slots untouched, including on worker threads.
                if (result == HandlerTickResult.UNCHANGED
                    && policy.tickLifecycle() != HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK) return false;
                preparedResult = result;
                return true;
            } catch (RuntimeException exception) {
                beginFailure = exception;
                return true;
            }
        }

        @Override
        public void applyBegin(long epoch) {
            if (!bound) return;
            if (beginFailure != null) {
                RuntimeException failure = beginFailure;
                beginFailure = null;
                handleBeginFailure(epoch, failure);
                return;
            }
            if (preparedResult != HandlerTickResult.UNCHANGED && !handleBeginResult(preparedResult, epoch)) return;
            if (policy.tickLifecycle() == HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK) {
                activeEndEpoch = epoch;
                owner.activeEndBindings.add(this);
            }
        }

        private boolean handleBeginResult(@Nullable HandlerTickResult result, long epoch) {
            if (result == null) {
                handleBeginFailure(epoch, new NullPointerException("handler.beginServerTick()"));
                return false;
            }
            if (result == HandlerTickResult.SUSPEND_UNTIL_REBIND || result == HandlerTickResult.RETRY_BINDING) {
                owner.markEnergyBudgetFailure(blockEntity);
                suspend(result == HandlerTickResult.RETRY_BINDING);
                return false;
            }
            if (policy().mappingScope() != HandlerBindingPolicy.MappingScope.NONE) {
                mappingDirty = true;
                owner.enqueueMapping(this);
            }
            enqueueBlockEntityRouteRefresh();
            return true;
        }

        private void handleBeginFailure(long epoch, RuntimeException exception) {
            CirculationFlowNetworks.LOGGER.error("Energy handler {} failed to begin epoch {}",
                handler.getClass().getName(), epoch, exception);
            owner.markEnergyBudgetFailure(blockEntity);
            suspend(true);
        }

        private void refreshMapping(long epoch) {
            if (!bound || !mappingDirty) {
                return;
            }
            resolveActiveHandler(epoch);
            mappingDirty = false;
            enqueueBlockEntityRouteRefresh();
        }

        private void endServerTick(long epoch) {
            if (activeEndEpoch != epoch) {
                return;
            }
            activeEndEpoch = Long.MIN_VALUE;
            try {
                handler.endServerTick(epoch);
            } catch (RuntimeException exception) {
                CirculationFlowNetworks.LOGGER.error("Energy handler {} failed to end epoch {}",
                    handler.getClass().getName(), epoch, exception);
                // Drain any deferred feedback while the handler is still bound.
                if (sink != null) sink.suspendUntilRebind();
            }
        }

        private void resolveActiveHandler(long epoch) {
            EnergyAccount previousLease = energyAccount;
            boolean previousProviderReference = providerReference;
            int previousReferenceIndex = backendReferenceIndex;
            backendReferenceIndex = -1;
            EnergyAccount acquiredLease;
            boolean acquiredProviderReference = false;
            SharedBackendAcquisition sharedAcquisition = null;
            try {
                switch (policy().mappingScope()) {
                    case NONE -> acquiredLease = owner.acquireExclusiveBackend(
                        this, handler, policy(), false, context
                    );
                    case RUNTIME_DYNAMIC -> {
                        IEnergyHandler backend = owner.resolveRuntimeProvider(this, epoch);
                        HandlerBindingPolicy backendPolicy = Objects.requireNonNull(
                            backend.bindingPolicy(), "backend.bindingPolicy()"
                        );
                        if (backendPolicy.mappingScope() != HandlerBindingPolicy.MappingScope.NONE) {
                            throw new IllegalArgumentException("Mapped runtime backend must not require another backend");
                        }
                        acquiredLease = owner.acquireExclusiveBackend(
                            this, backend, backendPolicy, true, context
                        );
                    }
                    case SHARED_BACKEND -> {
                        IEnergyHandler backend = owner.acquireSharedProviderReference(this);
                        acquiredProviderReference = true;
                        try {
                            sharedAcquisition = owner.acquireSharedBackend(
                                this,
                                backend,
                                previousLease,
                                previousReferenceIndex,
                                previousProviderReference,
                                context
                            );
                            acquiredLease = sharedAcquisition.lease;
                        } catch (RuntimeException | Error exception) {
                            owner.releaseSharedProviderReferenceAtMostOnce(
                                MachineBindingIndex.providerReference(this, backend), "failed shared backend acquisition"
                            );
                            throw exception;
                        }
                    }
                    default -> throw new IllegalStateException("Unknown handler mapping scope");
                }
            } catch (RuntimeException | Error exception) {
                backendReferenceIndex = previousReferenceIndex;
                throw exception;
            }
            if (sharedAcquisition != null) {
                backendReferenceIndex = sharedAcquisition.referenceIndex;
            }
            energyAccount = acquiredLease;
            providerReference = acquiredProviderReference;
            if (previousLease != null
                && (sharedAcquisition == null || !sharedAcquisition.previousReferenceConsumed)) {
                owner.releaseBackend(this, previousLease, previousProviderReference, previousReferenceIndex, false);
            }
            if (sharedAcquisition != null && sharedAcquisition.displacedProviderReference != null) {
                owner.releaseSharedProviderReferenceAtMostOnce(
                    sharedAcquisition.displacedProviderReference, "shared backend reference transfer"
                );
            }
        }

        private void unbind() {
            if (!bound && !rebindQueued && energyAccount == null) {
                return;
            }
            rebindQueued = false;
            advanceGeneration();
            boolean wasBound = bound;
            bound = false;
            if (wasBound) {
                owner.unclassify(this);
            }
            releaseHandler(wasBound, false);
        }

        /** Return any refundable balance before detaching the capability that can receive it. */
        private void releaseHandler(boolean wasBound, boolean retry) {
            RuntimeException failure = null;
            boolean direct = energyAccount != null && !energyAccount.manageLifecycle;
            boolean keep = retry && direct && energyAccount.hasReservedExtract();
            if (keep) energyAccount.invalidationPending = true;
            try {
                if (!keep) releaseBackendIfPresent();
            } catch (RuntimeException exception) {
                failure = exception;
            }
            if (wasBound && direct && energyAccount != null && energyAccount.closePending()) {
                energyAccount.unbindAfterClose = true;
            } else if (wasBound) {
                try {
                    handler.unbindBlockEntity();
                } catch (RuntimeException exception) {
                    failure = aggregate(failure, exception);
                }
            }
            mappingDirty = false;
            if (failure != null) throw failure;
        }

        private void bindDirectHandler() {
            advanceGeneration();
            long bindingGeneration = generation;
            boolean handlerBindAttempted = false;
            try {
                handlerBindAttempted = true;
                sink = new BindingSink(this, bindingGeneration);
                blockEntity.cfn_bindEnergyHandler(handler, sink);
                HandlerBindingPolicy boundPolicy = Objects.requireNonNull(
                    handler.bindingPolicy(), "handler.bindingPolicy()"
                );
                if (policy != null && policy != boundPolicy) {
                    throw new IllegalStateException("Energy handler changed its frozen binding policy after rebind");
                }
                if (boundPolicy.mappingScope() != HandlerBindingPolicy.MappingScope.NONE && mappedProvider == null) {
                    throw new IllegalArgumentException("A mapped handler policy requires a mapped energy handler provider");
                }
                if (policy == null) {
                    policy = boundPolicy;
                    checkBeforeBegin = (!(handler instanceof IEnergyHandler.OnDemandCleanCheck)
                        || policy.mappingScope() != HandlerBindingPolicy.MappingScope.NONE)
                        && EnergyHandlerRuntime.hasCleanCheck(handler);
                }
                // A direct account can outlive a rebind to retain a rejected
                // packet. Its prior opt-out must be replaced by the new flag.
                clean = energyAccount != null && !energyAccount.manageLifecycle && energyAccount.clean();
                bound = true;
                mappingDirty = boundPolicy.mappingScope() != HandlerBindingPolicy.MappingScope.NONE;
                owner.classify(this);
            } catch (RuntimeException | Error exception) {
                bound = false;
                if (handlerBindAttempted) {
                    try {
                        handler.unbindBlockEntity();
                    } catch (RuntimeException | Error cleanupException) {
                        exception.addSuppressed(cleanupException);
                    }
                }
                throw exception;
            }
        }

        private void invalidate(long invalidationGeneration) {
            if (invalidationGeneration != generation || !bound || allIndex < 0) {
                return;
            }
            suspend(true);
        }

        private void backendChanged(long invalidationGeneration) {
            if (invalidationGeneration != generation || !bound || allIndex < 0) {
                return;
            }
            if (policy().mappingScope() == HandlerBindingPolicy.MappingScope.NONE) {
                enqueueBlockEntityRouteRefresh();
                return;
            }
            mappingDirty = true;
            owner.enqueueMapping(this);
        }

        private void suspend(long invalidationGeneration) {
            if (invalidationGeneration != generation || !bound || allIndex < 0) {
                return;
            }
            suspend(false);
        }

        void suspend(boolean queueRebind) {
            if (!bound) return;
            sink = null;
            owner.unclassify(this);
            bound = false;
            if (queueRebind) queueRebind();
            try {
                releaseHandler(true, queueRebind);
            } finally {
                enqueueBlockEntityRouteRefresh();
            }
        }

        private void queueRebind() {
            if (rebindQueued || allIndex < 0) return;
            rebindQueued = true;
            if (owner.lastBeginEpoch - nextRebindEpoch > 200L) rebindAttempts = 0;
            nextRebindEpoch = owner.lastBeginEpoch + Math.min(200, 1 << Math.min(rebindAttempts, 8));
            rebindAttempts = Math.min(9, rebindAttempts + 1);
            owner.pendingRebinds.add(this);
        }

        private void releaseBackendIfPresent() {
            if (energyAccount != null && !energyAccount.closePending()) {
                EnergyAccount lease = energyAccount;
                boolean releaseProviderReference = providerReference;
                int referenceIndex = backendReferenceIndex;
                owner.releaseBackend(this, lease, releaseProviderReference, referenceIndex, true);
            }
        }

        void enqueueBlockEntityRouteRefresh() {
            var world = blockEntity.cfn_getWorld();
            if (world == null) {
                return;
            }
            owner.enqueuePosition((world.provider.getDimension()), (blockEntity.cfn_getBlockPos().toLong()));
        }

        boolean pendingInvalidation() {
            BindingSink current = sink;
            return !bound || mappingDirty || current != null && current.pending != 0;
        }

        private void advanceGeneration() {
            sink = null;
            if (generation == Long.MAX_VALUE) {
                throw new IllegalStateException("Handler binding generation exhausted");
            }
            generation++;
        }
    }

    /** Only this cold notification path crosses from listeners/workers back to the server. */
    private static final class BindingSink implements HandlerInvalidationSink {
        private static final int MAPPING = 1, REBIND = 2, SUSPEND = 3;
        private final Binding binding;
        private final long generation;
        private volatile int pending;

        BindingSink(Binding binding, long generation) {
            this.binding = binding;
            this.generation = generation;
        }

        public void invalidate() { signal(REBIND); }
        public void backendChanged() { signal(MAPPING); }
        public void suspendUntilRebind() { signal(SUSPEND); }

        private synchronized void signal(int action) {
            if (binding.sink != this) return;
            int previous = pending;
            pending = Math.max(previous, action);
            EnergyAccount account = binding.energyAccount;
            if (account != null) account.invalidationPending = true;
            if (previous == 0) binding.owner.invalidations.add(this);
        }

        void apply() {
            int action;
            synchronized (this) {
                action = pending;
                pending = 0;
            }
            if (binding.sink != this) return;
            if (action == SUSPEND) binding.suspend(generation);
            else if (action == REBIND) binding.invalidate(generation);
            else if (action == MAPPING) binding.backendChanged(generation);
        }
    }

    private static final class NodeRecord {

        private final INode node;
        private final int dimensionId;
        private final long packedPosition;
        private final ObjectArrayList<SupplyLink> routes = new ObjectArrayList<>(0);
        private boolean active;
        @Nullable
        private IGrid grid;

        private NodeRecord(INode node,
                           int dimensionId,
                           long packedPosition,
                           boolean active,
                           @Nullable IGrid grid) {
            this.node = node;
            this.dimensionId = dimensionId;
            this.packedPosition = packedPosition;
            this.active = active;
            this.grid = grid;
        }
    }

    /** One live supply relationship. The node and machine indexes point to this same object. */
    static final class SupplyLink {
        private final NodeRecord node;
        private final MachineState machine;
        @Nullable private IGrid effectiveGrid;
        private int nodeIndex;
        private boolean registered = true;
        private boolean refreshQueued;
        private boolean retryDeferred;
        private boolean pendingQueued;

        private SupplyLink(NodeRecord node, MachineState machine) {
            this.node = node;
            this.machine = machine;
            nodeIndex = node.routes.size();
        }

        private void refresh() {
            IGrid next = node.node.isActive() ? node.node.getGrid() : null;
            if (effectiveGrid == next) return;
            machine.moveGridContribution(effectiveGrid, next);
            effectiveGrid = next;
        }

        void unregister() {
            if (registered) {
                SupplyLink moved = swapRemove(node.routes, nodeIndex);
                if (moved != null) moved.nodeIndex = nodeIndex;
                INSTANCE.releaseDetachedNode(node);
            }
            shutdown();
        }

        private void shutdown() {
            registered = pendingQueued = retryDeferred = refreshQueued = false;
            nodeIndex = -1;
            deactivate();
        }

        private void deactivate() {
            if (effectiveGrid == null) return;
            machine.moveGridContribution(effectiveGrid, null);
            effectiveGrid = null;
        }
    }
}
