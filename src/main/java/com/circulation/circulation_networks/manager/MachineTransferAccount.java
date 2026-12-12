package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.network.nodes.HubNode;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Default physical machine account. Budget snapshots are lazy because some
 * handlers need grid metadata, while consumption is shared by every slot.
 */
final class MachineTransferAccount {

    private final MachineBindingIndex owner;
    private final MachineBindingIndex.BackendLease lease;
    private final IEnergyHandler handler;
    private final EnergyHandlerRuntime.FailureContext failureContext;
    private final Runnable quarantine;
    private final MachineTransferBudget extractBudget = new MachineTransferBudget();
    private final MachineTransferBudget receiveBudget = new MachineTransferBudget();
    private final EnergyAmount reservedExtract = EnergyAmount.obtain(0L);
    private final EnergyAmount deferredExtract = EnergyAmount.obtain(0L);
    private final EnergyAmount activeReservation = EnergyAmount.obtain(0L);
    private final EnergyAmount deferredCreditTotal = EnergyAmount.obtain(0L);
    private final EnergyAmount settlementAccepted = EnergyAmount.obtain(0L);
    private final EnergyAmount settlementPiece = EnergyAmount.obtain(0L);
    private final ObjectArrayList<DeferredCredit> deferredCredits = new ObjectArrayList<>();
    @Nullable
    private HubNode.HubMetadata reservedMetadata;
    private long activeEpoch = Long.MIN_VALUE;
    private long settledEpoch = Long.MIN_VALUE;
    private long receiveCandidatePassId = Long.MIN_VALUE;
    private long exhaustedExtractPassId = Long.MIN_VALUE;
    private boolean reservationOpen;
    private int activeDeferredCredits;
    private boolean closed;
    private long budgetSampleEpoch = Long.MIN_VALUE;
    private boolean budgetSampleValid;
    private boolean warningKnown;
    private boolean warningMissing;
    private long warningRecordedEpoch = Long.MIN_VALUE;
    private int sendRoleReferences;
    private int receiveRoleReferences;

    MachineTransferAccount(MachineBindingIndex owner,
                           MachineBindingIndex.BackendLease lease,
                           IEnergyHandler handler,
                           HandlerBindingPolicy policy,
                           EnergyHandlerRuntime.FailureContext failureContext,
                           Runnable quarantine) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.lease = Objects.requireNonNull(lease, "lease");
        this.handler = Objects.requireNonNull(handler, "handler");
        Objects.requireNonNull(policy, "policy");
        this.failureContext = Objects.requireNonNull(failureContext, "failureContext");
        this.quarantine = Objects.requireNonNull(quarantine, "quarantine");
    }

    public IEnergyHandler handler() {
        return handler;
    }

    public void beginEpoch(long epoch) {
        requireOpen();
        if (activeEpoch != Long.MIN_VALUE) {
            throw new IllegalStateException("Machine transfer account epoch " + activeEpoch + " is still active");
        }
        if (activeDeferredCredits != 0 || deferredExtract.isPositive()) {
            throw new IllegalStateException("Machine transfer account still owns unsettled deferred credits");
        }
        activeEpoch = epoch;
        settledEpoch = Long.MIN_VALUE;
        extractBudget.reset();
        receiveBudget.reset();
        budgetSampleEpoch = Long.MIN_VALUE;
        budgetSampleValid = false;
        warningRecordedEpoch = Long.MIN_VALUE;
    }

    public void activate(long epoch) {
        if (activeEpoch == epoch) {
            return;
        }
        if (settledEpoch == epoch) {
            throw new IllegalStateException("Machine transfer account epoch " + epoch + " is already settled");
        }
        owner.activateAccount(this, epoch);
    }

    public void endEpoch(long epoch) {
        requireOpen();
        requireEpoch(epoch);
        if (reservationOpen) {
            rollbackExtract(epoch);
        }
        if (activeDeferredCredits != 0 || deferredExtract.isPositive()) {
            throw new IllegalStateException("Machine transfer account cannot settle with deferred credits outstanding");
        }
        activeEpoch = Long.MIN_VALUE;
        settledEpoch = epoch;
    }

    public boolean isActive(long epoch) {
        return !closed && activeEpoch == epoch;
    }

    public boolean isSettled(long epoch) {
        return !closed && settledEpoch == epoch;
    }

    boolean hasReservedExtract() {
        return reservedExtract.compareTo(deferredExtract) > 0;
    }

    public boolean hasRemainingExtract(long epoch, @Nullable HubNode.HubMetadata metadata) {
        requireEpoch(epoch);
        if (hasReservedExtract()) {
            return true;
        }
        initializeExtract(epoch, metadata);
        return extractBudget.isPositive(epoch);
    }

    public boolean hasRemainingReceive(long epoch, @Nullable HubNode.HubMetadata metadata) {
        if (activeEpoch == epoch) {
            initializeReceive(epoch, metadata);
        } else if (settledEpoch != epoch || !receiveBudget.isInitialized(epoch)) {
            throw new IllegalStateException("Machine transfer account has no receive state for epoch " + epoch);
        }
        return receiveBudget.isPositive(epoch);
    }

    public boolean claimReceiveCandidate(long passId,
                                         long epoch,
                                         @Nullable HubNode.HubMetadata metadata,
                                         IEnergyHandler.EnergyType role,
                                         CFNBlockEntityEx blockEntity) {
        activate(epoch);
        if (!isActive(epoch)) {
            return false;
        }
        requireTransferPassId(passId);
        requireEpoch(epoch);
        if (receiveCandidatePassId == passId) {
            return false;
        }
        receiveCandidatePassId = passId;
        if (!sampleBudget(role, epoch, metadata, blockEntity)) {
            return false;
        }
        // Sampling may have proven validity from the extract side alone, so the receive budget is resolved here.
        return hasRemainingReceive(epoch, metadata);
    }

    public boolean hasExtractCandidate(long passId,
                                       long epoch,
                                       @Nullable HubNode.HubMetadata metadata,
                                       IEnergyHandler.EnergyType role,
                                       CFNBlockEntityEx blockEntity) {
        activate(epoch);
        if (!isActive(epoch)) {
            return false;
        }
        requireTransferPassId(passId);
        requireEpoch(epoch);
        if (exhaustedExtractPassId == passId) {
            return false;
        }
        if (hasReservedExtract()) {
            return true;
        }
        if (!sampleBudget(role, epoch, metadata, blockEntity)) {
            exhaustedExtractPassId = passId;
            return false;
        }
        if (extractBudget.isPositive(epoch)) {
            return true;
        }
        exhaustedExtractPassId = passId;
        return false;
    }

    boolean sampleBudget(IEnergyHandler.EnergyType role,
                         long epoch,
                         @Nullable HubNode.HubMetadata metadata,
                         CFNBlockEntityEx blockEntity) {
        if (role == IEnergyHandler.EnergyType.INVALID) {
            throw new IllegalStateException("Invalid energy role reached physical budget sampling");
        }
        if (budgetSampleEpoch == epoch) {
            return budgetSampleValid;
        }
        IEnergyHandler.EnergyType physicalRole = effectiveRole();
        boolean extractPositive = false;
        boolean receivePositive = false;
        if (physicalRole != IEnergyHandler.EnergyType.RECEIVE) {
            initializeExtract(epoch, metadata);
            extractPositive = extractBudget.wasInitiallyPositive(epoch);
        }
        // A storage endpoint is already valid once its extract side has capacity, so the second physical probe
        // is skipped. Both sides remain lazily resolvable, and the receive side is resolved on demand by
        // hasRemainingReceive/sampleWarning.
        if (physicalRole != IEnergyHandler.EnergyType.SEND
            && !(physicalRole == IEnergyHandler.EnergyType.STORAGE && extractPositive)) {
            initializeReceive(epoch, metadata);
            receivePositive = receiveBudget.wasInitiallyPositive(epoch);
        }
        boolean valid = switch (physicalRole) {
            case SEND -> extractPositive;
            case RECEIVE -> receivePositive;
            case STORAGE -> extractPositive || receivePositive;
            case INVALID -> false;
        };
        if (receiveBudget.isInitialized(epoch) && !receiveBudget.wasInitiallyPositive(epoch)) {
            warningKnown = true;
            warningMissing = false;
        }
        // A full, continuously powered network may draw again next tick. Keep the
        // current budget at zero, but do not suspend its shared endpoints.
        if (valid || (physicalRole == IEnergyHandler.EnergyType.RECEIVE
            && handler instanceof DeferredReceiveCommit deferred && deferred.pollWhenFull())) {
            if (blockEntity.cfn_getEnergyLastThrottleTimer() != 0) {
                lease.reportBudgetSuccess(blockEntity);
            }
        } else {
            lease.reportBudgetFailure(blockEntity);
        }
        budgetSampleEpoch = epoch;
        budgetSampleValid = valid;
        return valid;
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
            sendRoleReferences++;
        }
        if (role == IEnergyHandler.EnergyType.RECEIVE || role == IEnergyHandler.EnergyType.STORAGE) {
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

    /**
     * Resolves the receive state a warning verdict needs while this account is still active.
     * {@link #recordWarning(long, HubNode.HubMetadata)} runs after the binding window closed and can no longer
     * sample a transfer budget, so one must be in place before settlement. Deferred backends may separately
     * confirm their post-commit demand. A failed sample always throttles this endpoint, and a throttled endpoint
     * reports from its cached verdict instead.
     */
    void sampleWarning(IEnergyHandler.EnergyType role,
                       long epoch,
                       @Nullable HubNode.HubMetadata metadata,
                       CFNBlockEntityEx blockEntity) {
        if (!sampleBudget(role, epoch, metadata, blockEntity)) {
            return;
        }
        initializeReceive(epoch, metadata);
    }

    void recordWarning(long epoch, @Nullable HubNode.HubMetadata metadata) {
        if (activeEpoch == epoch) {
            initializeReceive(epoch, metadata);
        } else if (settledEpoch != epoch || !receiveBudget.isInitialized(epoch)) {
            throw new IllegalStateException("Machine transfer account has no receive state for warning epoch " + epoch);
        }
        if (warningRecordedEpoch == epoch) {
            return;
        }
        boolean missing = receiveBudget.wasInitiallyPositive(epoch) && receiveBudget.isPositive(epoch);
        if (missing && settledEpoch == epoch && handler instanceof DeferredReceiveCommit feedback) {
            missing = feedback.hasUnmetReceiveDemand();
        }
        warningMissing = missing;
        warningKnown = true;
        warningRecordedEpoch = settledEpoch == epoch ? epoch : Long.MIN_VALUE;
    }

    boolean hasCachedWarning() {
        return warningKnown && warningMissing;
    }

    public EnergyAmount remainingExtract(long epoch, @Nullable HubNode.HubMetadata metadata) {
        requireEpoch(epoch);
        initializeExtract(epoch, metadata);
        return extractBudget.snapshot(epoch).add(reservedExtract).subtract(deferredExtract);
    }
    public EnergyAmount remainingReceive(long epoch, @Nullable HubNode.HubMetadata metadata) {
        if (activeEpoch == epoch) {
            initializeReceive(epoch, metadata);
        } else if (settledEpoch != epoch || !receiveBudget.isInitialized(epoch)) {
            throw new IllegalStateException("Machine transfer account has no receive state for epoch " + epoch);
        }
        return receiveBudget.snapshot(epoch);
    }
    public EnergyAmount reserveExtract(EnergyAmount maximum,
                                       long epoch,
                                       @Nullable HubNode.HubMetadata metadata) {
        Objects.requireNonNull(maximum, "maximum");
        requireEpoch(epoch);
        if (reservationOpen) {
            throw new IllegalStateException("Machine transfer account already has an open extraction reservation");
        }
        if (!activeReservation.isZero()) {
            throw new IllegalStateException("Closed extraction reservation retains an active amount");
        }
        if (!maximum.isPositive()) {
            return EnergyAmount.obtain(0L);
        }
        EnergyAmount reserved = availableReservedExtract().min(maximum);
        if (reserved.isNegative()) {
            reserved.recycle();
            throw new IllegalStateException("Deferred extraction exceeds reserved physical escrow");
        }
        EnergyAmount request = null;
        try {
            if (reserved.compareTo(maximum) == 0) {
                openReservation(reserved);
                return reserved;
            }
            initializeExtract(epoch, metadata);
            EnergyAmount missing = EnergyAmount.obtain(maximum).subtract(reserved);
            try {
                request = cappedRequest(missing, extractBudget, epoch);
            } finally {
                missing.recycle();
            }
            if (request.isPositive()) {
                EnergyAmount extracted = EnergyHandlerRuntime.extract(handler, request, metadata, failureContext);
                try {
                    EnergyAmount validated = validateAndConsume(extracted, request, extractBudget, epoch, "extractEnergy");
                    reservedExtract.add(validated);
                    reserved.add(validated);
                    if (validated.isPositive()) reservedMetadata = metadata;
                } finally {
                    extracted.recycle();
                }
            }
            if (reserved.isPositive()) openReservation(reserved);
            return reserved;
        } catch (RuntimeException | Error exception) {
            reserved.recycle();
            throw exception;
        } finally {
            if (request != null) request.recycle();
        }
    }
    public void commitExtract(EnergyAmount accepted, long epoch) {
        Objects.requireNonNull(accepted, "accepted");
        requireEpoch(epoch);
        requireReservation();
        if (accepted.isNegative() || accepted.compareTo(activeReservation) > 0) {
            throw new IllegalArgumentException("Committed extraction exceeds the reserved amount");
        }
        EnergyAmount available = availableReservedExtract();
        try {
            if (accepted.compareTo(available) > 0) {
                throw new IllegalStateException("Committed extraction exceeds available physical escrow");
            }
        } finally {
            available.recycle();
        }
        reservedExtract.subtract(accepted);
        if (!reservedExtract.isPositive()) {
            reservedExtract.setZero();
            reservedMetadata = null;
        }
        closeReservation();
    }
    public void rollbackExtract(long epoch) {
        requireEpoch(epoch);
        requireReservation();
        closeReservation();
    }
    public boolean hasOpenExtractReservation() {
        return reservationOpen;
    }
    public EnergyAmount receive(EnergyAmount maximum,
                                long epoch,
                                @Nullable HubNode.HubMetadata metadata) {
        if (defersReceiveCommit()) {
            throw new IllegalStateException("Deferred receive requires a physical source escrow credit");
        }
        Objects.requireNonNull(maximum, "maximum");
        requireEpoch(epoch);
        initializeReceive(epoch, metadata);
        EnergyAmount request = cappedRequest(maximum, receiveBudget, epoch);
        try {
            EnergyAmount received = EnergyHandlerRuntime.receive(handler, request, metadata, failureContext);
            try {
                return validateAndConsume(received, request, receiveBudget, epoch, "receiveEnergy");
            } catch (RuntimeException | Error exception) {
                received.recycle();
                throw exception;
            }
        } finally {
            request.recycle();
        }
    }
    public boolean defersReceiveCommit() {
        return handler instanceof DeferredReceiveCommit;
    }
    public EnergyAmount receiveDeferred(EnergyAmount maximum,
                                        MachineTransferAccount source,
                                        long epoch,
                                        @Nullable HubNode.HubMetadata metadata,
                                        EnergyMachineManager.MachineTransferSlot sender,
                                        EnergyMachineManager.MachineTransferSlot receiver,
                                        EnergyMachineManager.Status status) {
        Objects.requireNonNull(maximum, "maximum");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(sender, "sender");
        Objects.requireNonNull(receiver, "receiver");
        Objects.requireNonNull(status, "status");
        requireEpoch(epoch);
        source.requireEpoch(epoch);
        if (!(handler instanceof DeferredReceiveCommit feedback)) {
            throw new IllegalStateException("Physical receive backend does not defer commit");
        }
        DeferredCredit credit = reusableCredit(activeDeferredCredits);
        initializeReceive(epoch, metadata);
        EnergyAmount request = cappedRequest(maximum, receiveBudget, epoch);
        EnergyAmount received = null;
        boolean sourceHeld = false;
        boolean receiveBudgetConsumed = false;
        try {
            received = EnergyHandlerRuntime.receive(handler, request, metadata, failureContext);
            validateAndConsume(received, request, receiveBudget, epoch, "receiveEnergy");
            receiveBudgetConsumed = true;
            if (!received.isPositive()) {
                return received;
            }
            source.holdDeferredExtract(received, epoch);
            sourceHeld = true;
            credit.assign(source, received, sender, receiver, status);
            activeDeferredCredits++;
            deferredCreditTotal.add(received);
            return received;
        } catch (RuntimeException | Error exception) {
            if (received != null && received.isPositive()) {
                if (sourceHeld) {
                    try {
                        source.releaseDeferredHold(received, epoch);
                    } catch (RuntimeException | Error rollbackException) {
                        exception.addSuppressed(rollbackException);
                    }
                }
                try {
                    feedback.rollbackPendingReceive(received);
                    if (receiveBudgetConsumed) {
                        receiveBudget.restore(epoch, received);
                    }
                } catch (RuntimeException | Error rollbackException) {
                    exception.addSuppressed(rollbackException);
                }
            }
            if (received != null) {
                received.recycle();
            }
            throw exception;
        } finally {
            request.recycle();
        }
    }
    public void restoreReceive(EnergyAmount rejected, long epoch) {
        Objects.requireNonNull(rejected, "rejected");
        requireEpoch(epoch);
        if (rejected.isNegative()) {
            throw new IllegalArgumentException("Rejected receive amount cannot be negative");
        }
        if (!rejected.isPositive()) {
            return;
        }
        if (!receiveBudget.isInitialized(epoch)) {
            throw new IllegalStateException("Cannot restore an uninitialized receive budget for epoch " + epoch);
        }
        receiveBudget.restore(epoch, rejected);
    }
    public void settleDeferredReceive(EnergyAmount rejected, long epoch) {
        Objects.requireNonNull(rejected, "rejected");
        requireEpoch(epoch);
        if (!defersReceiveCommit()) {
            if (rejected.isPositive()) {
                throw new IllegalStateException("Immediate receive backend returned deferred feedback");
            }
            return;
        }
        if (rejected.isNegative() || rejected.compareTo(deferredCreditTotal) > 0) {
            throw new IllegalStateException("Deferred receive rejection exceeds recorded source credits");
        }
        settlementAccepted.copyFrom(deferredCreditTotal).subtract(rejected);
        for (int index = 0; index < activeDeferredCredits; index++) {
            DeferredCredit credit = deferredCredits.get(index);
            settlementPiece.copyFrom(credit.amount).min(settlementAccepted);
            Objects.requireNonNull(credit.source, "Deferred credit source")
                .validateDeferredSettlement(credit.amount, settlementPiece, epoch);
            settlementAccepted.subtract(settlementPiece);
        }
        settlementAccepted.copyFrom(deferredCreditTotal).subtract(rejected);
        for (int index = 0; index < activeDeferredCredits; index++) {
            DeferredCredit credit = deferredCredits.get(index);
            settlementPiece.copyFrom(credit.amount).min(settlementAccepted);
            Objects.requireNonNull(credit.source, "Deferred credit source")
                .settleDeferredExtract(credit.amount, settlementPiece, epoch);
            if (settlementPiece.isPositive()) {
                Objects.requireNonNull(credit.status, "Deferred credit status")
                    .interaction(
                        settlementPiece,
                        Objects.requireNonNull(credit.sender, "Deferred credit sender slot"),
                        Objects.requireNonNull(credit.receiver, "Deferred credit receiver slot"),
                        epoch
                    );
            }
            settlementAccepted.subtract(settlementPiece);
            credit.clear();
        }
        activeDeferredCredits = 0;
        deferredCreditTotal.setZero();
        settlementAccepted.setZero();
        settlementPiece.setZero();
        restoreReceive(rejected, epoch);
    }
    public boolean close() {
        requireOpen();
        if (reservationOpen) {
            closeReservation();
        }
        if (activeDeferredCredits != 0 || deferredExtract.isPositive()) {
            return false;
        }
        if (reservedExtract.isPositive()) {
            if (!restorePendingExtraction()) {
                return false;
            }
        }
        activeEpoch = Long.MIN_VALUE;
        settledEpoch = Long.MIN_VALUE;
        extractBudget.reset();
        receiveBudget.reset();
        receiveCandidatePassId = Long.MIN_VALUE;
        exhaustedExtractPassId = Long.MIN_VALUE;
        reservedExtract.recycle();
        deferredExtract.recycle();
        activeReservation.recycle();
        deferredCreditTotal.recycle();
        settlementAccepted.recycle();
        settlementPiece.recycle();
        for (int index = 0; index < deferredCredits.size(); index++) {
            deferredCredits.get(index).recycle();
        }
        deferredCredits.clear();
        reservedMetadata = null;
        closed = true;
        return true;
    }

    private void openReservation(EnergyAmount amount) {
        activeReservation.copyFrom(amount);
        reservationOpen = true;
    }

    private void closeReservation() {
        activeReservation.setZero();
        reservationOpen = false;
    }

    private void requireReservation() {
        if (!reservationOpen) {
            throw new IllegalStateException("Machine transfer account has no open extraction reservation");
        }
    }

    private boolean restorePendingExtraction() {
        while (reservedExtract.isPositive()) {
            EnergyAmount request = EnergyAmount.obtain(reservedExtract);
            try {
                EnergyAmount restored = EnergyHandlerRuntime.receive(handler, request, reservedMetadata, failureContext);
                try {
                if (restored.isNegative() || restored.compareTo(request) > 0) {
                    IllegalStateException violation = new IllegalStateException("Energy handler returned " + restored
                        + " while restoring reserved extraction " + request);
                    EnergyHandlerRuntime.logContractViolation(handler, "restoreExtract", failureContext, violation);
                    quarantine.run();
                    return false;
                }
                if (!restored.isPositive()) {
                    return false;
                }
                reservedExtract.subtract(restored);
                } finally {
                    restored.recycle();
                }
            } finally {
                request.recycle();
            }
        }
        reservedExtract.setZero();
        reservedMetadata = null;
        return true;
    }

    private EnergyAmount availableReservedExtract() {
        return EnergyAmount.obtain(reservedExtract).subtract(deferredExtract);
    }

    private void holdDeferredExtract(EnergyAmount amount, long epoch) {
        requireEpoch(epoch);
        requireReservation();
        if (amount.isNegative() || amount.compareTo(activeReservation) > 0) {
            throw new IllegalArgumentException("Deferred extraction exceeds the active reservation");
        }
        deferredExtract.add(amount);
        closeReservation();
    }

    private void releaseDeferredHold(EnergyAmount amount, long epoch) {
        requireEpoch(epoch);
        if (amount.isNegative() || amount.compareTo(deferredExtract) > 0) {
            throw new IllegalStateException("Deferred hold rollback exceeds assigned physical escrow");
        }
        deferredExtract.subtract(amount);
    }

    private void validateDeferredSettlement(EnergyAmount credit, EnergyAmount accepted, long epoch) {
        requireEpoch(epoch);
        if (credit.isNegative() || accepted.isNegative() || accepted.compareTo(credit) > 0
            || credit.compareTo(deferredExtract) > 0 || accepted.compareTo(reservedExtract) > 0) {
            throw new IllegalStateException("Deferred source settlement does not match physical escrow");
        }
    }

    private void settleDeferredExtract(EnergyAmount credit, EnergyAmount accepted, long epoch) {
        validateDeferredSettlement(credit, accepted, epoch);
        deferredExtract.subtract(credit);
        reservedExtract.subtract(accepted);
        if (!reservedExtract.isPositive()) {
            reservedExtract.setZero();
            reservedMetadata = null;
        }
    }

    private DeferredCredit reusableCredit(int index) {
        if (index == deferredCredits.size()) {
            deferredCredits.add(new DeferredCredit());
        }
        return deferredCredits.get(index);
    }

    private void initializeExtract(long epoch, @Nullable HubNode.HubMetadata metadata) {
        if (extractBudget.isInitialized(epoch)) {
            return;
        }
        EnergyAmount amount = EnergyHandlerRuntime.canExtract(handler, metadata, failureContext);
        try {
            extractBudget.initialize(epoch, amount);
        } finally {
            amount.recycle();
        }
    }

    private void initializeReceive(long epoch, @Nullable HubNode.HubMetadata metadata) {
        if (receiveBudget.isInitialized(epoch)) {
            return;
        }
        EnergyAmount amount = EnergyHandlerRuntime.canReceive(handler, metadata, failureContext);
        try {
            receiveBudget.initialize(epoch, amount);
        } finally {
            amount.recycle();
        }
    }

    private static EnergyAmount cappedRequest(EnergyAmount maximum, MachineTransferBudget budget, long epoch) {
        return budget.snapshot(epoch).min(maximum);
    }

    /** The caller retains ownership of {@code actual} on both success and failure. */
    private EnergyAmount validateAndConsume(EnergyAmount actual,
                                            EnergyAmount request,
                                            MachineTransferBudget budget,
                                            long epoch,
                                            String operation) {
        if (!actual.isNegative() && actual.compareTo(request) <= 0) {
            budget.consume(epoch, actual);
            return actual;
        }
        IllegalStateException violation = new IllegalStateException(
            "Energy handler returned " + actual + " for " + operation + " request " + request
        );
        EnergyHandlerRuntime.logContractViolation(handler, operation, failureContext, violation);
        if (extractBudget.isInitialized(epoch)) {
            extractBudget.exhaust(epoch);
        }
        if (receiveBudget.isInitialized(epoch)) {
            receiveBudget.exhaust(epoch);
        }
        quarantine.run();
        throw violation;
    }

    private void requireEpoch(long epoch) {
        if (activeEpoch != epoch) {
            throw new IllegalStateException("Machine transfer account epoch mismatch: expected "
                + activeEpoch + ", received " + epoch);
        }
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Machine transfer account is closed");
        }
    }

    private static void requireTransferPassId(long passId) {
        if (passId <= 0L) {
            throw new IllegalArgumentException("Machine transfer pass id must be positive");
        }
    }

    private static final class DeferredCredit {
        private final EnergyAmount amount = EnergyAmount.obtain(0L);
        @Nullable
        private MachineTransferAccount source;
        @Nullable
        private EnergyMachineManager.MachineTransferSlot sender;
        @Nullable
        private EnergyMachineManager.MachineTransferSlot receiver;
        @Nullable
        private EnergyMachineManager.Status status;

        private void assign(MachineTransferAccount source,
                            EnergyAmount amount,
                            EnergyMachineManager.MachineTransferSlot sender,
                            EnergyMachineManager.MachineTransferSlot receiver,
                            EnergyMachineManager.Status status) {
            this.source = source;
            this.amount.copyFrom(amount);
            this.sender = Objects.requireNonNull(sender, "sender");
            this.receiver = Objects.requireNonNull(receiver, "receiver");
            this.status = status;
        }

        private void clear() {
            amount.setZero();
            source = null;
            sender = null;
            receiver = null;
            status = null;
        }

        private void recycle() {
            clear();
            amount.recycle();
        }
    }
}
