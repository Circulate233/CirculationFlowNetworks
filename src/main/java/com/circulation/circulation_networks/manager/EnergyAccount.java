package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.manager.EnergyMachineManager.MachineMembership;
import com.circulation.circulation_networks.manager.EnergyMachineManager.Status;
import com.circulation.circulation_networks.manager.MachineBindingIndex.Binding;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

/**
 * Default physical machine account. Budget snapshots are lazy because some
 * handlers need grid metadata, while consumption is shared by every slot.
 */
final class EnergyAccount implements MachineBindingIndex.TickPreparation {
    // Registration, lifecycle and end-of-round bookkeeping.
    int accountIndex = -1;
    int beginIndex = -1;
    long activeEndEpoch = Long.MIN_VALUE;
    int quarantineIndex = -1;
    int closeIndex = -1;
    boolean unbindAfterClose;
    boolean finalProviderReference;
    int finalReferenceIndex = -1;
    boolean clearFinalBindingReference;
    long ownershipRevision;
    private long observedLimitEpoch = Long.MIN_VALUE;
    private long warningRecordedEpoch = Long.MIN_VALUE;
    private long receiveCandidatePassId = Long.MIN_VALUE;
    private long exhaustedExtractPassId = Long.MIN_VALUE;

    // Keep fields used by the same admission check together. The layout is
    // a locality hint only. No offsets or alignment are assumed.
    long queuedPhase;
    private int mainOnlyAliases;
    boolean uniqueOwner;
    private int sendRoleReferences;
    private int receiveRoleReferences;
    // Only unassigned energy is spendable. Pending transfers live in the receiving account's credit array.
    private long escrow;
    // The index closes the round once after all commit callbacks. Keep the last
    // touched round for alias reuse and for read-only post-commit warnings.
    private long accountEpoch = Long.MIN_VALUE;
    private int outstandingHolds;
    private int activeDeferredCredits;
    volatile boolean invalidationPending;
    // Structural bits belong to the server. Only the assigned preparation lane
    // may set CLEAN during a phase. The barrier precedes any structural mutation.
    // Asynchronous invalidations retain their separate volatile publication.
    private static final int CLOSED = 1, CLOSE_PENDING = 2, QUARANTINE_REQUESTED = 4, CLEAN = 8, LAZY_CLEAN = 16;
    private byte lifecycleFlags;
    final boolean checkBeforeBegin;
    private final boolean checkOnDemand;
    private boolean warningMissing;
    final MachineBindingIndex owner;
    final IEnergyHandler backend;
    final HandlerBindingPolicy policy;
    final boolean manageLifecycle;
    final boolean shared;
    private final EnergyHandlerRuntime.FailureContext failureContext;

    private RuntimeException beginFailure;
    private HandlerTickResult preparedResult;
    // Direct machines own one reference. Allocate the extra list only if a second endpoint joins.
    @Nullable private Binding primary;
    @Nullable private ObjectArrayList<Binding> aliases;
    int references;
    @Nullable
    Binding finalBinding;

    // Allocate each side on its first structural registration. Routing starts
    // after registration, so a sampler always owns its side.
    // Keep it through role changes, including any outstanding deferred refund.
    private EnergyBudget extractBudget;
    private EnergyBudget receiveBudget;
    private boolean typeKnown;
    @Nullable private HubMetadata typeMetadata;
    @Nullable private EnergyNumericType numericType;
    @Nullable
    private HubMetadata reservedMetadata;
    @Nullable private BigInteger largeEscrow;
    // A refusal can teach the next tick to combine small credits. A refused
    // whole packet must reuse its funding before drawing any more. No cached demand.
    static final byte SINGLE = 0, COMBINE = 1, REUSE = 2;
    byte combineInputs;
    // null is an immediate receiver. Only a deferred backend ever grows a credit array.
    private static final DeferredCredit[] EMPTY_CREDITS = new DeferredCredit[0];
    @Nullable private DeferredCredit[] credits;

    EnergyAccount(MachineBindingIndex owner,
                  IEnergyHandler backend,
                  HandlerBindingPolicy policy,
                  boolean manageLifecycle,
                  boolean shared,
                  EnergyHandlerRuntime.FailureContext failureContext) {
        this.owner = owner;
        this.backend = backend;
        if (backend instanceof DeferredReceiveCommit) credits = EMPTY_CREDITS;
        this.policy = policy;
        this.manageLifecycle = manageLifecycle;
        checkOnDemand = backend instanceof IEnergyHandler.OnDemandCleanCheck;
        checkBeforeBegin = manageLifecycle && !checkOnDemand && EnergyHandlerRuntime.hasCleanCheck(backend);
        this.shared = shared;
        this.failureContext = failureContext;
    }

    void attach(Binding binding) {
        if (binding.backendReferenceIndex >= 0) {
            throw new IllegalStateException("Handler binding already owns a backend lease reference");
        }
        binding.backendReferenceIndex = addReference(binding);
    }

    Binding bindingAt(int index) {
        return index == 0 ? primary : aliases.get(index - 1);
    }

    private static boolean mainOnly(Binding binding) {
        return !binding.eligible || binding.policy().mappingScope() == HandlerBindingPolicy.MappingScope.RUNTIME_DYNAMIC;
    }

    int addReference(Binding binding) {
        if (references == 0) {
            primary = binding;
        } else {
            owner.ownershipChanged();
            if (aliases == null) aliases = new ObjectArrayList<>(2);
            aliases.add(binding);
        }
        if (mainOnly(binding)) ++mainOnlyAliases;
        return references++;
    }

    void replaceReference(int index, Binding binding) {
        owner.ownershipChanged();
        Binding previous = bindingAt(index);
        if (index == 0) primary = binding;
        else aliases.set(index - 1, binding);
        if (mainOnly(previous)) --mainOnlyAliases;
        if (mainOnly(binding)) ++mainOnlyAliases;
    }

    void detach(Binding binding, int index) {
        if (index < 0 || index >= references || bindingAt(index) != binding) {
            throw new IllegalStateException("Handler binding backend lease reference is inconsistent");
        }
        if (mainOnly(binding)) --mainOnlyAliases;
        if (--references == 0) {
            primary = null;
            aliases = null;
            return;
        }
        owner.ownershipChanged();
        Binding last = aliases.remove(references - 1);
        if (index != references) {
            if (index == 0) primary = last;
            else aliases.set(index - 1, last);
            last.backendReferenceIndex = index;
        }
    }

    void prepareFinalRelease(Binding binding,
                                     boolean providerReference,
                                     int referenceIndex,
                                     boolean clearBindingReference) {
        if (finalBinding != null) {
            throw new IllegalStateException("Backend lease already has a pending final release");
        }
        if (referenceIndex < 0 || referenceIndex >= references || bindingAt(referenceIndex) != binding) {
            throw new IllegalStateException("Backend final release reference is inconsistent");
        }
        finalBinding = binding;
        finalProviderReference = providerReference;
        finalReferenceIndex = referenceIndex;
        clearFinalBindingReference = clearBindingReference;
    }

    void clearFinalRelease() {
        finalBinding = null;
        finalProviderReference = false;
        finalReferenceIndex = -1;
        clearFinalBindingReference = false;
    }

    @Override
    public boolean parallelSafe() {
        return mainOnlyAliases == 0 && (lifecycleFlags & (CLOSE_PENDING | QUARANTINE_REQUESTED)) == 0
            && owner.uniqueOwner(this);
    }

    @Override
    public boolean shouldBegin() {
        // Last round's manual flag cannot prevent the next check.
        return (lifecycleFlags & ~(CLEAN | LAZY_CLEAN)) == 0 && (!invalidationPending || checkInvalidation())
            && !allBindingsThrottled();
    }

    @Override
    public boolean prepareBegin(long epoch) {
        if (beginFailure != null) beginFailure = null;
        if (checkBeforeBegin && skipBeforeBegin(epoch)) return false;
        try {
            HandlerTickResult result = backend.beginServerTick(epoch);
            if (result == HandlerTickResult.UNCHANGED
                && policy.tickLifecycle() != HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK) return false;
            preparedResult = result;
            return true;
        } catch (RuntimeException exception) {
            beginFailure = exception;
            return true;
        }
    }

    private boolean skipBeforeBegin(long epoch) {
        if (EnergyHandlerRuntime.isClean(backend, failureContext)) {
            if (!clean()) markClean(epoch);
            return true;
        }
        if (clean()) clearClean();
        return policy.tickLifecycle() == HandlerBindingPolicy.TickLifecycle.STATIC || !available();
    }

    @Override
    public void applyBegin(long epoch) {
        if ((lifecycleFlags & (CLOSED | CLOSE_PENDING)) != 0) return;
        if (beginFailure != null) {
            RuntimeException failure = beginFailure;
            beginFailure = null;
            CirculationFlowNetworks.LOGGER.error(
                "Shared energy backend {} failed to begin epoch {}", backend.getClass().getName(), epoch, failure
            );
            owner.markSharedEnergyBudgetFailure(this);
            suspendBindings(false);
            return;
        }
        if (preparedResult != HandlerTickResult.UNCHANGED && !handleBeginResult(preparedResult)) return;
        if (policy.tickLifecycle() == HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK) {
            activeEndEpoch = epoch;
            owner.activeEndBackends.add(this);
        }
    }

    /** Only the execution lane owning this account checks listeners. The common case needs no alias scan. */
    boolean available() {
        // A lazy verdict expires at the barrier. A manual flag is sticky
        // until its next begin check, and structural flags always block access.
        if (lifecycleFlags != 0 && (lifecycleFlags != LAZY_CLEAN || owner.accountsOpen(accountEpoch))) return false;
        return !invalidationPending || checkInvalidation();
    }

    private boolean checkInvalidation() {
        invalidationPending = false;
        for (int i = 0, size = references; i < size; ++i) {
            if (bindingAt(i).pendingInvalidation()) {
                invalidationPending = true;
                return false;
            }
        }
        return true;
    }

    boolean handleBeginResult(@Nullable HandlerTickResult result) {
        if (result == null) {
            owner.markSharedEnergyBudgetFailure(this);
            CirculationFlowNetworks.LOGGER.error(
                "Shared energy backend {} returned null from beginServerTick", backend.getClass().getName()
            );
            suspendBindings(false);
            return false;
        }
        if (result == HandlerTickResult.SUSPEND_UNTIL_REBIND || result == HandlerTickResult.RETRY_BINDING) {
            owner.markSharedEnergyBudgetFailure(this);
            suspendBindings(result == HandlerTickResult.RETRY_BINDING);
            return false;
        }
        for (int index = 0; index < references; index++) {
            bindingAt(index).enqueueBlockEntityRouteRefresh();
        }
        return true;
    }

    boolean allBindingsThrottled() {
        if (references == 0) {
            throw new IllegalStateException("Active backend lease has no endpoint bindings");
        }
        for (int index = 0; index < references; index++) {
            Binding binding = bindingAt(index);
            if (!binding.clean && !owner.isEnergyThrottled(binding.blockEntity)) {
                return false;
            }
        }
        return true;
    }

    void reportBudgetFailure(CFNBlockEntityEx source) {
        if (shared) {
            owner.markSharedEnergyBudgetFailure(this);
        } else {
            owner.markEnergyBudgetFailure(source);
        }
    }

    void reportBudgetSuccess(CFNBlockEntityEx source) {
        owner.markEnergyBudgetSuccess(source);
    }

    boolean closePending() { return (lifecycleFlags & CLOSE_PENDING) != 0; }
    void markClosePending() { lifecycleFlags |= CLOSE_PENDING; }
    void clearClosePending() { lifecycleFlags &= ~CLOSE_PENDING; }
    boolean quarantineRequested() { return (lifecycleFlags & QUARANTINE_REQUESTED) != 0; }
    void clearQuarantine() { lifecycleFlags &= ~QUARANTINE_REQUESTED; }

    void requestQuarantine() {
        lifecycleFlags |= QUARANTINE_REQUESTED;
        owner.enqueueQuarantine(this);
    }

    void suspendBindings(boolean queueRebind) {
        clearQuarantine();
        if (references == 1) {
            primary.suspend(queueRebind);
            return;
        }
        Binding[] snapshot = new Binding[references];
        for (int i = 0; i < references; ++i) snapshot[i] = bindingAt(i);
        RuntimeException failure = null;
        for (int index = 0; index < snapshot.length; index++) {
            Binding binding = snapshot[index];
            if (!binding.bound) {
                continue;
            }
            try {
                binding.suspend(queueRebind);
            } catch (RuntimeException exception) {
                failure = MachineBindingIndex.aggregate(failure, exception);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    void endServerTick(long epoch) {
        if (policy.tickLifecycle() == HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK) {
            if (activeEndEpoch != epoch) {
                throw new IllegalStateException("Backend lifecycle epoch mismatch: expected "
                    + activeEndEpoch + ", received " + epoch);
            }
            activeEndEpoch = Long.MIN_VALUE;
            backend.endServerTick(epoch);
        }
    }

    boolean isReadyForClosure() {
        return policy.tickLifecycle() != HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK
            || activeEndEpoch == Long.MIN_VALUE;
    }

    public IEnergyHandler handler() {
        return backend;
    }

    boolean hasPendingCredits() {
        return activeDeferredCredits != 0 || outstandingHolds != 0;
    }

    // Called by the owner of this physical account. A prefetch lane may
    // update account-local state, never the binding or settlement indexes.
    boolean activate(long epoch) {
        if (!owner.accountsOpen(epoch)) {
            throw new IllegalStateException("Cannot activate a machine transfer account outside epoch " + epoch);
        }
        if (accountEpoch == epoch) return available();
        // The index has already checked that this is a new, open round.
        // A demand verdict from a previous round has therefore expired.
        if ((lifecycleFlags & ~LAZY_CLEAN) != 0 || invalidationPending && !checkInvalidation()) return false;
        if (hasPendingCredits()) {
            throw new IllegalStateException("Machine transfer account still owns unsettled deferred credits");
        }
        accountEpoch = epoch;
        if (lifecycleFlags == LAZY_CLEAN) {
            // The previous visit already released the old samples and the
            // handler opted out before a new one could be taken. Recheck now.
            lifecycleFlags = 0;
        } else {
            typeKnown = false;
            typeMetadata = null;
            if (extractBudget != null) extractBudget.expire();
            if (receiveBudget != null) receiveBudget.expire();
        }
        return !checkOnDemand || checkDemand();
    }

    public boolean isActive(long epoch) {
        return (lifecycleFlags & CLOSED) == 0 && accountEpoch == epoch && owner.accountsOpen(epoch);
    }

    private boolean checkDemand() {
        // Empty storage can still have an undelivered withdrawal. Do not let
        // a capacity-based hint strand it. Explicit early opt-outs stay binding.
        if (!hasReservedExtract() && EnergyHandlerRuntime.isClean(backend, failureContext)) {
            lifecycleFlags |= LAZY_CLEAN;
            // accountEpoch already dates this verdict. Avoid writing the
            // separate observer timestamp on every unobserved full receiver.
            if (warningMissing) warningMissing = false;
            return false;
        }
        return available();
    }

    boolean clean() {
        return (lifecycleFlags & CLEAN) != 0 || (lifecycleFlags & LAZY_CLEAN) != 0 && owner.accountsOpen(accountEpoch);
    }
    boolean lastDemandWasClean() { return lifecycleFlags == LAZY_CLEAN; }
    void clearClean() { lifecycleFlags &= ~CLEAN; }

    void markClean(long epoch) {
        lifecycleFlags |= CLEAN;
        clearWarning(epoch);
    }

    private void clearWarning(long epoch) {
        warningRecordedEpoch = epoch;
        warningMissing = false;
    }

    public boolean isSettled(long epoch) {
        return (lifecycleFlags & CLOSED) == 0 && accountEpoch == epoch
            && !owner.accountsOpen(epoch) && !hasPendingCredits();
    }

    boolean extractExhausted(long epoch) {
        return escrow == 0 && extractBudget != null && extractBudget.isInitialized(epoch) && extractBudget.limit() == 0;
    }

    // A short offer has already initialized this side. Escrow alone cannot
    // distinguish a partial withdrawal from a source that just returned zero.
    boolean hasFreshOutput(long epoch) {
        return extractBudget.isPositive(epoch);
    }

    boolean hasReservedExtract() {
        return escrow > 0;
    }

    long reservedLimit() { return escrow; }

    /** Exact balance for wide packets and shutdown diagnostics. */
    BigInteger reservedAmount() {
        return largeEscrow == null ? BigInteger.valueOf(escrow) : largeEscrow;
    }

    boolean hasRemainingExtract(long epoch, @Nullable HubMetadata metadata) {
        requireEpoch(epoch);
        if (!available()) return false;
        if (hasReservedExtract()) return true;
        // An exact replay can spend escrow without ever reading new supply.
        if (extractBudget == null || !extractBudget.isInitialized(epoch)) initializeExtract(epoch, metadata);
        return extractBudget.limit() > 0;
    }

    boolean acceptsMore() {
        // Only called after a positive acceptance on the prepared input budget.
        return available() && receiveBudget.limit() > 0;
    }

    public boolean hasRemainingReceive(long epoch, @Nullable HubMetadata metadata) {
        if (isActive(epoch)) {
            if (!available()) return false;
            initializeReceive(epoch, metadata);
        } else if (!isSettled(epoch) || receiveBudget == null || !receiveBudget.isInitialized(epoch)) {
            throw new IllegalStateException("Machine transfer account has no receive state for epoch " + epoch);
        }
        return receiveBudget.isPositive(epoch);
    }

    public boolean claimReceiveCandidate(long passId,
                                         long epoch,
                                         @Nullable HubMetadata metadata,
                                         CFNBlockEntityEx blockEntity) {
        if (!activate(epoch)) return false;
        requireTransferPassId(passId);
        if (receiveCandidatePassId == passId) {
            return false;
        }
        receiveCandidatePassId = passId;
        return prepareLimit(false, epoch, metadata, blockEntity);
    }

    public boolean hasExtractCandidate(long passId,
                                       long epoch,
                                       @Nullable HubMetadata metadata,
                                       CFNBlockEntityEx blockEntity) {
        if (!activate(epoch)) return false;
        requireTransferPassId(passId);
        if (exhaustedExtractPassId == passId) {
            return false;
        }
        if (hasReservedExtract()) {
            return true;
        }
        if (prepareLimit(true, epoch, metadata, blockEntity)) return true;
        exhaustedExtractPassId = passId;
        return false;
    }

    boolean prepareLimit(boolean extract, long epoch, @Nullable HubMetadata metadata, CFNBlockEntityEx blockEntity) {
        if (extract) initializeExtract(epoch, metadata);
        else initializeReceive(epoch, metadata);
        EnergyBudget limit = extract ? extractBudget : receiveBudget;
        if (observedLimitEpoch != epoch) {
            observeLimit(extract, limit.wasInitiallyPositive(epoch), epoch, metadata, blockEntity);
            observedLimitEpoch = epoch;
        }
        return limit.isPositive(epoch) && available();
    }

    private void observeLimit(boolean extract, boolean valid, long epoch,
                              @Nullable HubMetadata metadata, CFNBlockEntityEx blockEntity) {
        IEnergyHandler.EnergyType physicalRole = effectiveRole();
        // Backoff applies to the whole machine. Only consult the opposite direction if
        // the requested one has no capacity and suspending storage could block useful work.
        if (!valid && physicalRole == IEnergyHandler.EnergyType.STORAGE) {
            if (extract) {
                initializeReceive(epoch, metadata);
                valid = receiveBudget.wasInitiallyPositive(epoch);
            } else {
                initializeExtract(epoch, metadata);
                valid = extractBudget.wasInitiallyPositive(epoch);
            }
        }
        if (receiveBudget != null && receiveBudget.isInitialized(epoch) && !receiveBudget.wasInitiallyPositive(epoch)) {
            warningMissing = false;
        }
        // A full, continuously powered network may draw again next tick. Keep the
        // current budget at zero, but do not suspend its shared endpoints.
        if (valid || (physicalRole == IEnergyHandler.EnergyType.RECEIVE
            && backend instanceof DeferredReceiveCommit deferred && deferred.pollWhenFull())) {
            if (blockEntity.cfn_getEnergyLastThrottleTimer() != 0) {
                reportBudgetSuccess(blockEntity);
            }
        } else {
            reportBudgetFailure(blockEntity);
        }
    }

    void registerRole(IEnergyHandler.EnergyType role) {
        if (role == IEnergyHandler.EnergyType.INVALID) {
            throw new IllegalArgumentException("Invalid energy role cannot be registered on a physical account");
        }
        if ((role == IEnergyHandler.EnergyType.SEND || role == IEnergyHandler.EnergyType.STORAGE)
            && sendRoleReferences == Integer.MAX_VALUE) {
            throw new IllegalStateException("Physical account send-role reference count overflow");
        }
        if ((role == IEnergyHandler.EnergyType.RECEIVE || role == IEnergyHandler.EnergyType.STORAGE)
            && receiveRoleReferences == Integer.MAX_VALUE) {
            throw new IllegalStateException("Physical account receive-role reference count overflow");
        }
        if (role == IEnergyHandler.EnergyType.SEND || role == IEnergyHandler.EnergyType.STORAGE) {
            if (extractBudget == null) extractBudget = new EnergyBudget();
            sendRoleReferences++;
        }
        if (role == IEnergyHandler.EnergyType.RECEIVE || role == IEnergyHandler.EnergyType.STORAGE) {
            if (receiveBudget == null) receiveBudget = new EnergyBudget();
            receiveRoleReferences++;
        }
    }

    void unregisterRole(IEnergyHandler.EnergyType role) {
        boolean send = role == IEnergyHandler.EnergyType.SEND || role == IEnergyHandler.EnergyType.STORAGE;
        boolean receive = role == IEnergyHandler.EnergyType.RECEIVE || role == IEnergyHandler.EnergyType.STORAGE;
        if (role == IEnergyHandler.EnergyType.INVALID
            || (send && sendRoleReferences <= 0) || (receive && receiveRoleReferences <= 0)) {
            throw new IllegalStateException("Physical account role reference count underflow");
        }
        if (send) {
            sendRoleReferences--;
        }
        if (receive) {
            receiveRoleReferences--;
        }
    }

    private IEnergyHandler.EnergyType effectiveRole() {
        if (sendRoleReferences > 0 && receiveRoleReferences > 0) {
            return IEnergyHandler.EnergyType.STORAGE;
        }
        if (sendRoleReferences > 0) {
            return IEnergyHandler.EnergyType.SEND;
        }
        if (receiveRoleReferences > 0) {
            return IEnergyHandler.EnergyType.RECEIVE;
        }
        throw new IllegalStateException("Physical account has no active structural role");
    }

    void recordWarning(long epoch, @Nullable HubMetadata metadata) {
        if (warningRecordedEpoch == epoch || accountEpoch == epoch && (lifecycleFlags & LAZY_CLEAN) != 0) return;
        boolean settled = isSettled(epoch);
        if (isActive(epoch)) {
            initializeReceive(epoch, metadata);
        } else if (!settled || receiveBudget == null || !receiveBudget.isInitialized(epoch)) {
            throw new IllegalStateException("Machine transfer account has no receive state for warning epoch " + epoch);
        }
        boolean missing = receiveBudget.knownLimit() && receiveBudget.isPositive(epoch);
        if (missing && settled) missing = backend.hasUnmetReceiveDemand();
        warningMissing = missing;
        warningRecordedEpoch = settled ? epoch : Long.MIN_VALUE;
    }

    boolean hasCachedWarning() {
        return warningMissing;
    }

    public EnergyAmount remainingReceive(long epoch, @Nullable HubMetadata metadata) {
        if (isActive(epoch)) {
            initializeReceive(epoch, metadata);
        } else if (!isSettled(epoch) || receiveBudget == null || !receiveBudget.isInitialized(epoch)) {
            throw new IllegalStateException("Machine transfer account has no receive state for epoch " + epoch);
        }
        return receiveBudget.snapshot(epoch);
    }
    private void requireEpoch(long epoch) {
        if (!isActive(epoch)) {
            throw new IllegalStateException("Machine transfer account is not active for epoch " + epoch);
        }
    }

    private void requireOpen() {
        if ((lifecycleFlags & CLOSED) != 0) {
            throw new IllegalStateException("Machine transfer account is closed");
        }
    }

    private static void requireTransferPassId(long passId) {
        if (passId <= 0L) {
            throw new IllegalArgumentException("Machine transfer pass id must be positive");
        }
    }


    @Nullable
    private EnergyNumericType type(@Nullable HubMetadata metadata) {
        if (typeKnown && typeMetadata == metadata) return numericType;
        return readType(metadata);
    }

    @Nullable
    private EnergyNumericType readType(@Nullable HubMetadata metadata) {
        numericType = EnergyHandlerRuntime.numericType(backend, metadata, failureContext);
        typeMetadata = metadata;
        typeKnown = true;
        return numericType;
    }

    // A positive prepared budget has already selected a type. Only an alias
    // supplying a different hub context needs the handler's selector here.
    @Nullable
    private EnergyNumericType transferType(@Nullable HubMetadata metadata) {
        return typeMetadata == metadata ? numericType : readType(metadata);
    }

    boolean queueSample(long epoch, boolean extract, long phase) {
        if (extract && hasReservedExtract()) return false;
        if (!available() || accountEpoch == epoch && (extract ? extractBudget : receiveBudget).hasSample(epoch)
            || !parallelSafe()) return false;
        // The membership counts include every grid, and storage counts on
        // both sides. A sole membership cannot recur in this directional scan.
        if ((extract ? sendRoleReferences : receiveRoleReferences) > 1) queuedPhase = phase;
        return true;
    }

    /** Worker-owned read-only upper bound. No throttle, warning, statistics or actual transfer here. */
    void prefetchExtract(long epoch, @Nullable HubMetadata metadata) {
        if (!activate(epoch)) return;
        EnergyHandlerRuntime.sample(backend, type(metadata), metadata, true, extractBudget, epoch, failureContext);
        extractBudget.markSpeculative(metadata);
    }

    void prefetchReceive(long epoch, @Nullable HubMetadata metadata) {
        if (!activate(epoch)) return;
        EnergyHandlerRuntime.sample(backend, type(metadata), metadata, false, receiveBudget, epoch, failureContext);
        receiveBudget.markSpeculative(metadata);
    }

    // A direct read on a bound machine can precede its first grid membership.
    private void initializeExtract(long epoch, @Nullable HubMetadata metadata) {
        if (extractBudget == null) extractBudget = new EnergyBudget();
        if (!extractBudget.useSample(epoch, metadata)) {
            EnergyHandlerRuntime.sample(backend, type(metadata), metadata, true, extractBudget, epoch, failureContext);
        }
    }

    private void initializeReceive(long epoch, @Nullable HubMetadata metadata) {
        if (receiveBudget == null) receiveBudget = new EnergyBudget();
        if (!receiveBudget.useSample(epoch, metadata)) {
            EnergyHandlerRuntime.sample(backend, type(metadata), metadata, false, receiveBudget, epoch, failureContext);
        }
    }

    /**
     * A completed extraction becomes spendable escrow immediately, including any part the next
     * receiver refuses. The caller debits only a confirmed acceptance. No borrowed reservation
     * object or rollback callback is needed when a capability returns zero or throws.
     */
    long offer(long maximum, long epoch, @Nullable HubMetadata metadata) {
        requireEpoch(epoch);
        if (!available()) return 0;
        if (escrow >= maximum) return maximum;
        // Item charging and partial escrow can reach this point without a
        // prepared budget. Ordinary machine offers already consumed the sample.
        if (extractBudget == null || !extractBudget.isInitialized(epoch)) initializeExtract(epoch, metadata);
        long request = Math.min(maximum - escrow, extractBudget.limit());
        if (request > 0) {
            long extracted = EnergyHandlerRuntime.transfer(backend, transferType(metadata), metadata, true, request, failureContext);
            if (extracted < 0 || extracted > request) {
                violation("extract");
                return 0;
            }
            extractBudget.complete(extracted);
            if (extracted > 0) {
                if (receiveBudget != null) receiveBudget.discardSpeculation();
                // The request was bounded by maximum - escrow. This sum cannot overflow.
                escrow += extracted;
                reservedMetadata = metadata;
            }
        }
        return escrow;
    }

    boolean needsLargeOffer(long epoch, @Nullable HubMetadata metadata) {
        if (largeEscrow != null) return true;
        initializeExtract(epoch, metadata);
        return extractBudget.large() != null || Long.MAX_VALUE - escrow < extractBudget.limit();
    }

    BigInteger offerLarge(BigInteger maximum, long epoch, @Nullable HubMetadata metadata) {
        requireEpoch(epoch);
        if (!available()) return BigInteger.ZERO;
        BigInteger available = largeEscrow == null ? BigInteger.valueOf(escrow) : largeEscrow;
        if (available.compareTo(maximum) >= 0) return maximum;
        initializeExtract(epoch, metadata);
        BigInteger budget = extractBudget.large();
        if (budget == null) budget = BigInteger.valueOf(extractBudget.limit());
        BigInteger request = maximum.subtract(available).min(budget);
        if (request.signum() > 0) {
            BigInteger extracted = EnergyHandlerRuntime.transferLarge(backend, transferType(metadata), metadata, true,
                request, failureContext);
            if (extracted.signum() < 0 || extracted.compareTo(request) > 0) {
                violation("extractBig");
                return BigInteger.ZERO;
            }
            extractBudget.complete(extracted);
            if (extracted.signum() > 0) {
                if (receiveBudget != null) receiveBudget.discardSpeculation();
                available = available.add(extracted);
                setEscrow(available);
                reservedMetadata = metadata;
            }
        }
        return available;
    }

    private void setEscrow(BigInteger value) {
        if (value.signum() < 0) throw new IllegalStateException("Insufficient physical escrow");
        largeEscrow = value.bitLength() > 63 ? value : null;
        escrow = largeEscrow == null ? value.longValue() : Long.MAX_VALUE;
    }

    void spend(long amount) {
        if (amount < 0 || amount > escrow) throw new IllegalStateException("Insufficient physical escrow");
        if (largeEscrow == null) escrow -= amount;
        else setEscrow(largeEscrow.subtract(BigInteger.valueOf(amount)));
        if (escrow == 0 && outstandingHolds == 0) reservedMetadata = null;
    }

    void spend(BigInteger amount) {
        if (largeEscrow == null) spend(amount.longValueExact());
        else setEscrow(largeEscrow.subtract(amount));
        if (escrow == 0 && outstandingHolds == 0) reservedMetadata = null;
    }

    private void refund(long amount, @Nullable BigInteger large) {
        if (large == null && Long.MAX_VALUE - escrow >= amount) {
            escrow += amount;
        } else {
            setEscrow((largeEscrow == null ? BigInteger.valueOf(escrow) : largeEscrow)
                .add(large == null ? BigInteger.valueOf(amount) : large));
        }
        if (--outstandingHolds < 0) throw new IllegalStateException("Missing deferred source hold");
        if (escrow == 0 && outstandingHolds == 0) reservedMetadata = null;
    }

    /** Returns false for a refused packet. Only the receiver with a deferred backend records a credit. */
    boolean accept(EnergyAccount source, long amount, @Nullable HubMetadata metadata,
                   MachineMembership sender, MachineMembership receiver, Status status, long epoch) {
        if (!available()) return false;
        DeferredCredit credit = credits == null ? null : prepareCredit();
        long accepted = receive(amount, metadata);
        if (accepted == 0) return false;
        if (credit != null) {
            recordCredit(credit, source, accepted, null, sender, receiver, status);
        }
        source.spend(accepted);
        if (credit == null) status.interaction(accepted, null, sender, receiver, epoch);
        return true;
    }

    long receive(long amount, @Nullable HubMetadata metadata) {
        long accepted = EnergyHandlerRuntime.transfer(backend, transferType(metadata), metadata, false, amount, failureContext);
        if (accepted == 0) {
            refuseInput(amount < receiveBudget.limit() || receiveBudget.large() != null);
            return 0;
        }
        if (accepted < 0 || accepted > amount) {
            if (accepted > 0 && credits != null) undoDeferred(EnergyAmount.obtain(accepted));
            violation("receive");
            return 0;
        }
        receiveBudget.complete(accepted);
        if (extractBudget != null) extractBudget.discardSpeculation();
        return accepted;
    }

    boolean acceptLarge(EnergyAccount source, BigInteger amount, @Nullable HubMetadata metadata,
                        MachineMembership sender, MachineMembership receiver, Status status, long epoch) {
        if (!available()) return false;
        DeferredCredit credit = credits == null ? null : prepareCredit();
        BigInteger accepted = receiveLarge(amount, metadata);
        if (accepted.signum() == 0) return false;
        if (credit != null) {
            recordCredit(credit, source, 0, accepted, sender, receiver, status);
        }
        source.spend(accepted);
        if (credit == null) status.interaction(0, accepted, sender, receiver, epoch);
        return true;
    }

    BigInteger receiveLarge(BigInteger amount, @Nullable HubMetadata metadata) {
        BigInteger accepted = EnergyHandlerRuntime.transferLarge(backend, transferType(metadata), metadata, false,
            amount, failureContext);
        if (accepted.signum() < 0 || accepted.compareTo(amount) > 0) {
            if (accepted.signum() > 0 && credits != null) undoDeferred(EnergyAmount.obtain(accepted));
            violation("receiveBig");
            return BigInteger.ZERO;
        }
        if (accepted.signum() == 0) {
            refuseInput(receiveBudget.large() != null && amount.compareTo(receiveBudget.large()) < 0);
            return BigInteger.ZERO;
        }
        receiveBudget.complete(accepted);
        if (extractBudget != null) extractBudget.discardSpeculation();
        return accepted;
    }

    private void refuseInput(boolean small) {
        if (credits != null || !receiveBudget.knownLimit()) combineInputs = SINGLE;
        else if (small) combineInputs = COMBINE;
        else if (combineInputs != SINGLE) combineInputs = REUSE;
        receiveBudget.exhaust();
    }

    EnergyBudget demand(long epoch, @Nullable HubMetadata metadata) {
        requireEpoch(epoch);
        if (receiveBudget == null || !receiveBudget.isInitialized(epoch)) initializeReceive(epoch, metadata);
        return receiveBudget;
    }

    private IllegalStateException violation(String operation) {
        IllegalStateException failure = new IllegalStateException("Energy handler exceeded the " + operation + " request");
        EnergyHandlerRuntime.logContractViolation(backend, operation, failureContext, failure);
        if (extractBudget != null) extractBudget.exhaust();
        if (receiveBudget != null) receiveBudget.exhaust();
        requestQuarantine();
        return failure;
    }

    private void undoDeferred(EnergyAmount amount) {
        try {
            ((DeferredReceiveCommit) backend).rollbackPendingReceive(amount);
        } catch (RuntimeException exception) {
            EnergyHandlerRuntime.logContractViolation(backend, "rollbackPendingReceive", failureContext, exception);
        } finally {
            amount.recycle();
        }
    }

    private void recordCredit(DeferredCredit credit, EnergyAccount source, long amount, @Nullable BigInteger large,
                              MachineMembership sender, MachineMembership receiver, Status status) {
        // A backend may be both a source and a receiver. Register once on its
        // first real hold, after acceptance, exclusively on the server thread.
        if (!hasPendingCredits()) owner.trackDeferredAccount(this);
        if (!source.hasPendingCredits()) owner.trackDeferredAccount(source);
        credit.record(source, amount, large, sender, receiver, status);
        activeDeferredCredits++;
    }

    private DeferredCredit prepareCredit() {
        if (credits == EMPTY_CREDITS) credits = new DeferredCredit[4];
        if (credits.length == activeDeferredCredits) {
            credits = java.util.Arrays.copyOf(credits, activeDeferredCredits * 2);
        }
        if (credits[activeDeferredCredits] == null) credits[activeDeferredCredits] = new DeferredCredit();
        return credits[activeDeferredCredits];
    }

    /** Earlier credits settle first. Assign the rejection from the tail before changing any balances. */
    void settleDeferredReceive(EnergyAmount rejected, long epoch) {
        requireEpoch(epoch);
        if (rejected.isNegative()) throw violation("deferred rejection");
        long left = rejected.asLongClamped();
        BigInteger large = rejected.fitsLong() ? null : rejected.asBigInteger();
        for (int i = activeDeferredCredits - 1; i >= 0; i--) {
            DeferredCredit credit = credits[i];
            credit.source.requireEpoch(epoch);
            if (large == null && credit.large == null) {
                credit.refund = Math.min(left, credit.amount);
                left -= credit.refund;
            } else {
                BigInteger unmatched = large == null ? BigInteger.valueOf(left) : large;
                BigInteger amount = credit.large == null ? BigInteger.valueOf(credit.amount) : credit.large;
                BigInteger refund = unmatched.min(amount);
                if (credit.large != null) credit.largeRefund = refund;
                else credit.refund = refund.longValueExact();
                unmatched = unmatched.subtract(refund);
                large = unmatched.bitLength() > 63 ? unmatched : null;
                left = large == null ? unmatched.longValue() : Long.MAX_VALUE;
            }
        }
        if (left != 0) throw violation("deferred rejection");
        for (int i = 0; i < activeDeferredCredits; i++) credits[i].settle(epoch);
        activeDeferredCredits = 0;
        if (!rejected.isZero()) receiveBudget.restore(rejected);
    }

    /** Broken feedback cannot leave source holds open across epochs. Only unconfirmed credits are returned. */
    void rejectUnconfirmed(long epoch, RuntimeException failure) {
        EnergyHandlerRuntime.logContractViolation(backend, "deferred feedback", failureContext, failure);
        requestQuarantine();
        if (!isActive(epoch)) return;
        for (int i = 0; i < activeDeferredCredits; ++i) {
            DeferredCredit credit = credits[i];
            if (credit.source != null) {
                credit.source.refund(credit.amount, credit.large);
                credit.clear();
            }
        }
        activeDeferredCredits = 0;
    }

    boolean close() {
        requireOpen();
        if (activeDeferredCredits != 0 || outstandingHolds != 0) return false;
        if (escrow > 0) {
            EnergyNumericType type = EnergyHandlerRuntime.numericType(backend, reservedMetadata, failureContext);
            // A narrow or rate-limited capability may accept just one unit per call.
            // Retain the balance for the next close attempt instead of spinning on shutdown.
            if (largeEscrow != null && type == EnergyNumericType.BIG) {
                BigInteger restored = EnergyHandlerRuntime.transferLarge(backend, type, reservedMetadata, false,
                    largeEscrow, failureContext);
                if (restored.signum() < 0 || restored.compareTo(largeEscrow) > 0) throw violation("restore");
                if (restored.signum() == 0) return false;
                spend(restored);
            } else {
                long restored = EnergyHandlerRuntime.transfer(backend, type, reservedMetadata, false,
                    escrow, failureContext);
                if (restored < 0 || restored > escrow) throw violation("restore");
                if (restored == 0) return false;
                spend(restored);
            }
            if (escrow > 0) return false;
        }
        accountEpoch = Long.MIN_VALUE;
        extractBudget = receiveBudget = null;
        credits = null;
        typeMetadata = reservedMetadata = null;
        lifecycleFlags |= CLOSED;
        return true;
    }

    /** Allocated only for backends with a delayed commit, retained to the peak simultaneous credit count. */
    private static final class DeferredCredit {
        private EnergyAccount source;
        private MachineMembership sender;
        private MachineMembership receiver;
        private Status status;
        private long amount;
        private long refund;
        private BigInteger large;
        private BigInteger largeRefund;

        void record(EnergyAccount source, long amount, @Nullable BigInteger large, MachineMembership sender,
                    MachineMembership receiver, Status status) {
            this.source = source;
            source.outstandingHolds++;
            this.amount = amount;
            this.large = large;
            this.sender = sender;
            this.receiver = receiver;
            this.status = status;
        }

        void settle(long epoch) {
            source.refund(refund, largeRefund);
            try {
                if (large == null) {
                    if (amount > refund) status.interaction(amount - refund, null, sender, receiver, epoch);
                } else if (large.compareTo(largeRefund) > 0) {
                    status.interaction(0, large.subtract(largeRefund), sender, receiver, epoch);
                }
            } finally {
                clear();
            }
        }

        void clear() {
            source = null;
            sender = receiver = null;
            status = null;
            large = largeRefund = null;
            refund = 0;
        }
    }
}
