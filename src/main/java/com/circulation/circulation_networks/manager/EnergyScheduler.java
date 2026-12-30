package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.manager.EnergyMachineManager.MachineMembership;
import com.circulation.circulation_networks.manager.EnergyMachineManager.Status;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

/** Server-owned phase coordinator. Cursors and the work buffers live for the server session. */
final class EnergyScheduler implements EnergyWorkers.Batch {
    static final EnergyScheduler INSTANCE = new EnergyScheduler();
    private long transferPassId;
    private final PriorityRoleCursor sendCursor = new PriorityRoleCursor();
    private final PriorityRoleCursor receiveCursor = new PriorityRoleCursor();
    private final PriorityRoleCursor itemSendCursor = new PriorityRoleCursor();
    private final PriorityRoleCursor aliasCursor = new PriorityRoleCursor();
    // Only used after a real, undersized input was refused. Bound both the
    // amount by live demand and the number of positions inspected per packet.
    private final MachineMembership[] packet = new MachineMembership[128];
    private final ObjectArrayList<MachineMembership> retrySources = new ObjectArrayList<>();

    private final ObjectArrayList<MachineMembership> samples = new ObjectArrayList<>();
    private long sampleEpoch;
    private long samplePhase;
    private boolean extracting;

    private EnergyScheduler() {}

    @Override
    public void acceptRange(int from, int to) {
        final Object[] tasks = samples.elements();
        final long epoch = sampleEpoch;
        // Dispatch direction once per range. Keep the inner loop and the numeric
        // calls on each side independent even when a batch mixes handler classes.
        if (extracting) {
            for (int i = from; i < to; ++i) {
                MachineMembership member = (MachineMembership) tasks[i];
                member.requireAccount().prefetchExtract(epoch, member.hubMetadata);
            }
        } else {
            for (int i = from; i < to; ++i) {
                MachineMembership member = (MachineMembership) tasks[i];
                member.requireAccount().prefetchReceive(epoch, member.hubMetadata);
            }
        }
    }

    /** Look ahead in traversal order. A window bounds examined positions, including ineligible entries. */
    private int prefetch(PriorityRoleIndex.Bucket bucket, int start, int offset, long epoch, boolean extract, EnergyWorkers pool) {
        PriorityRoleIndex queue = bucket.owner;
        int positions = Math.min(pool.window, queue.size() - offset);
        if (positions < pool.threshold) return positions;
        EnergyWorkers.Timing[] costs = pool.automatic() ? queue.sampleCosts(extract) : null;
        boolean completeWindow = offset == 0 || positions == pool.window;
        if (costs != null) {
            // Clean handlers and aliases can leave only a fraction of a full
            // window eligible. Look up the size band that actually ran. A tail
            // or an unmeasured queue still uses the structural estimate.
            int estimate = completeWindow ? (extract ? queue.extractWindowJobs : queue.receiveWindowJobs) : 0;
            if (estimate == 0) {
                int candidates = queue.parallelCandidates();
                estimate = candidates == queue.size() ? positions : (int) ((long) candidates * positions / queue.size());
            }
            if (pool.useLazyWindow(costs, estimate)) return positions;
        }
        boolean measureSetup = costs != null || pool.profile;
        long startNanos = measureSetup ? System.nanoTime() : 0L;
        int scanned = 0;
        long phase = ++samplePhase;
        try {
            while (bucket != null && scanned < pool.window) {
                Object[] members = bucket.elements();
                int end = start + Math.min(bucket.participantCount() - start, pool.window - scanned);
                scanned += end - start;
                for (int i = start; i < end; ++i) {
                    MachineMembership member = (MachineMembership) members[i];
                    if (member.queueSample(epoch, extract, phase)) samples.add(member);
                }
                bucket = bucket.next();
                start = 0;
            }
            long setup = measureSetup ? System.nanoTime() - startNanos : 0L;
            if (pool.profile) pool.sampleSetupNanos += setup;
            if (pool.eligible(samples.size())) {
                // The selected lane opens the account together with its sample.
                // Each physical account occurs once, and no lane edits an index.
                sampleEpoch = epoch;
                extracting = extract;
                pool.run(samples.size(), this, null, costs, setup);
                if (costs != null && completeWindow) {
                    if (extract) queue.extractWindowJobs = samples.size();
                    else queue.receiveWindowJobs = samples.size();
                }
            }
            return scanned;
        } finally {
            samples.clear();
        }
    }

    void route(long epoch) {
        RoutingIndex groups = RoutingIndex.INSTANCE;
        for (int i = 0, n = groups.size(); i < n; ++i) groups.at(i).beginRouting(epoch);
        for (int i = 0, n = groups.size(); i < n; ++i) {
            RoutingGroup group = groups.at(i);
            PriorityRoleIndex send = group.send(), storage = group.storage(), receive = group.receive();
            if ((send.isEmpty() ? 0 : 1) + (storage.isEmpty() ? 0 : 1) + (receive.isEmpty() ? 0 : 1) < 2) continue;
            long start = System.nanoTime();
            try {
                transferEnergy(send, receive, Status.INTERACTION, epoch);
                transferEnergy(storage, receive, Status.EXTRACT, epoch);
                transferEnergy(send, storage, Status.RECEIVE, epoch);
            } catch (RuntimeException failure) {
                CirculationFlowNetworks.LOGGER.error("Machine routing failed for grid {} in channel {}",
                    group.gridAt(0).getId(), group.channelId(), failure);
            } finally {
                EnergyMachineManager.recordDistributedChannelTickTimeNanos(group, System.nanoTime() - start);
            }
        }
    }

    void endRouting(long epoch) {
        RoutingIndex groups = RoutingIndex.INSTANCE;
        for (int i = 0, n = groups.size(); i < n; ++i) {
            RoutingGroup group = groups.at(i);
            if (group.routingEpoch() == epoch) group.endRouting(epoch);
        }
    }

    static void transferEnergy(PriorityRoleIndex send,
                               PriorityRoleIndex receive,
                               Status status,
                               long epoch) {
        if (send.isEmpty() || receive.isEmpty()) {
            return;
        }
        PriorityRoleCursor sendTraversal = INSTANCE.sendCursor;
        PriorityRoleCursor receiveTraversal = INSTANCE.receiveCursor;
        sendTraversal.prepare(send, epoch, true);
        try {
            receiveTraversal.prepare(receive, epoch, false);
            try {
                if (send.hasPairMatchingParticipant() || receive.hasPairMatchingParticipant()) {
                    transferEnergyWithPairMatching(sendTraversal, receiveTraversal, status, epoch);
                } else {
                    // One probe keeps a previously short walk lazy. If demand changes, the
                    // very next position starts a normal parallel window in the same tick.
                    if (send.shortExtractWalk) sendTraversal.scanned = 1;
                    if (receive.shortReceiveWalk) receiveTraversal.scanned = 1;
                    transferEnergyLinear(
                        sendTraversal, receiveTraversal, status, epoch, INSTANCE.nextTransferPassId()
                    );
                    send.shortExtractWalk = sendTraversal.usedFirstOnly();
                    receive.shortReceiveWalk = receiveTraversal.usedFirstOnly();
                }
            } finally {
                receiveTraversal.close();
            }
        } finally {
            sendTraversal.close();
        }
    }

    static void transferEnergy(PriorityRoleIndex send,
                               ObjectArrayList<ChargeTargets> receive,
                               Status status,
                               long epoch) {
        if (send.isEmpty() || receive.isEmpty()) return;
        PriorityRoleCursor sendTraversal = INSTANCE.itemSendCursor;
        sendTraversal.prepare(send);
        try {
            final Object[] arrays = receive.elements();
            for (int index = 0, size = receive.size(); index < size; ++index) {
                ChargeTargets targets = (ChargeTargets) arrays[index];
                for (int i = 0; i < targets.count; ++i) {
                    int slot = targets.slot(i);
                    EnergyBudget demand = targets.demand(slot);
                    if (demand.limit() == 0) {
                        targets.saveDemand(slot);
                        continue;
                    }
                    IEnergyHandler handler = targets.handler(slot);
                    sendTraversal.reset();
                    boolean exhaustedPrefix = true;
                    for (MachineMembership sender = sendTraversal.next(); sender != null; sender = sendTraversal.next()) {
                        if (!sender.isActive(epoch) || sender.requireAccount().extractExhausted(epoch)) {
                            if (exhaustedPrefix) sendTraversal.skipForRemainingItems();
                            continue;
                        }
                        if ((sender.requiresPairMatch() || targets.requiresPairMatch(slot))
                            && !(EnergyHandlerRuntime.canExtract(sender.handler(), handler, sender.hubMetadata,
                                sender.failureContext)
                                && EnergyHandlerRuntime.canReceive(handler, sender.handler(), targets.metadata))) {
                            exhaustedPrefix = false;
                            continue;
                        }
                        transferToItem(sender, targets, slot, demand, status, epoch);
                        if (exhaustedPrefix) {
                            if (sender.requireAccount().extractExhausted(epoch)) sendTraversal.skipForRemainingItems();
                            else exhaustedPrefix = false;
                        }
                        if (demand.limit() == 0) break;
                    }
                    targets.saveDemand(slot);
                    if (exhaustedPrefix && !sendTraversal.hasRemaining()) return;
                }
            }
        } finally {
            sendTraversal.close();
        }
    }

    /**
     * Pair rules can make a skipped sender usable for a later receiver. Revisit those sources in
     * priority order before advancing the cursor over unseen sources. A spent budget with no
     * escrow cannot recover until settlement.
     */
    private static void transferEnergyWithPairMatching(PriorityRoleCursor sendTraversal,
                                                       PriorityRoleCursor receiveTraversal,
                                                       Status status,
                                                       long epoch) {
        int first = 0;
        try {
            for (MachineMembership receiver = receiveTraversal.next(); receiver != null; receiver = receiveTraversal.next()) {
                if (!receiver.isActive(epoch) || !receiver.prepareReceiveBudget(epoch)) continue;
                first = transferMatchingSources(sendTraversal, receiver, status, epoch, first);
            }
        } finally {
            INSTANCE.retrySources.clear();
        }
    }

    /** A denied pair leaves a source available for the next receiver. A real zero does not. */
    private static int transferMatchingSources(PriorityRoleCursor traversal, MachineMembership receiver,
                                               Status status, long epoch, int first) {
        ObjectArrayList<MachineMembership> retry = INSTANCE.retrySources;
        boolean filled = false;
        if (first < retry.size()) {
            final Object[] seen = retry.elements();
            final int count = retry.size();
            int read = first, discarded = 0;
            while (read < count && !filled) {
                MachineMembership sender = (MachineMembership) seen[read++];
                filled = tryPair(sender, receiver, status, epoch);
                if (!sender.canRetryExtract(epoch)) ++discarded;
                else if (discarded != 0) seen[read - 1 - discarded] = sender;
            }
            // Compact only the scanned prefix. An early fill must not shift a long untouched tail.
            if (discarded != 0) {
                int kept = read - first - discarded;
                if (kept > 0) System.arraycopy(seen, first, seen, first + discarded, kept);
                first += discarded;
                if (first == count) {
                    retry.clear();
                    first = 0;
                }
            }
        }
        while (!filled) {
            MachineMembership sender = traversal.next();
            if (sender == null) break;
            filled = tryPair(sender, receiver, status, epoch);
            if (sender.canRetryExtract(epoch)) retry.add(sender);
        }
        return first;
    }

    private static boolean tryPair(MachineMembership sender, MachineMembership receiver, Status status, long epoch) {
        if (sender.account == receiver.account || !sender.isActive(epoch) || !sender.prepareExtractBudget(epoch)) {
            return false;
        }
        if ((sender.requiresPairMatch() || receiver.requiresPairMatch())
            && !(sender.canExtract(receiver) && receiver.canReceive(sender))) return false;
        return (transfer(sender, receiver, status, epoch) & TRANSFER_RECEIVER_UNAVAILABLE) != 0;
    }

    /**
     * Hold both positions while positive partial transfers consume the remaining
     * budgets. A real zero retires that direction across all aliases. Any surplus
     * remains at its source for the next offer.
     */
    private static void transferEnergyLinear(PriorityRoleCursor sendTraversal,
                                             PriorityRoleCursor receiveTraversal,
                                             Status status, long epoch, long passId) {
        MachineMembership sender = nextActiveSender(sendTraversal, epoch, passId);
        if (sender == null) return;
        for (MachineMembership receiver = receiveTraversal.next(); receiver != null; receiver = receiveTraversal.next()) {
            if (!receiver.claimReceiveCandidate(passId, epoch)) {
                if (receiver.account == null || !receiver.account.lastDemandWasClean()) continue;
                receiver = receiveTraversal.scanCleanInputs(passId, epoch);
                if (receiver == null) continue;
            }
            while (true) {
                if (sender.account == receiver.account) {
                    supplyFromOtherAccounts(sendTraversal, receiver, status, epoch, passId);
                    break;
                }
                int outcome = receiver.account.combineInputs != EnergyAccount.SINGLE
                    ? INSTANCE.transferPacket(sendTraversal, sender, receiver, status, epoch, passId)
                    : transfer(sender, receiver, status, epoch);
                if ((outcome & TRANSFER_SENDER_UNAVAILABLE) != 0) {
                    sender = nextActiveSender(sendTraversal, epoch, passId);
                    if (sender == null) return;
                }
                if ((outcome & TRANSFER_RECEIVER_UNAVAILABLE) != 0) break;
            }
        }
    }

    /**
     * Some inputs only accept a minimum packet. On the next tick, combine real
     * withdrawals in priority order before the first receive call. The main
     * cursor stays at the head, so even a partial acceptance cannot lose a
     * source or move its unused balance behind a lower priority. Explicit pairs
     * and deferred backends keep their single-source settlement contracts.
     */
    private int transferPacket(PriorityRoleCursor primary, MachineMembership first, MachineMembership receiver,
                               Status status, long epoch, long passId) {
        EnergyAccount target = receiver.requireAccount();
        if (!first.readyForTransfer() || !first.account.available()) return TRANSFER_SENDER_UNAVAILABLE;
        if (!receiver.readyForTransfer() || !target.available()) return TRANSFER_RECEIVER_UNAVAILABLE;
        EnergyBudget demand = target.demand(epoch, receiver.hubMetadata);
        long limit = demand.limit();
        if (limit == 0) return TRANSFER_RECEIVER_UNAVAILABLE;
        BigInteger wide = demand.large();
        boolean reuse = target.combineInputs == EnergyAccount.REUSE && first.account.hasReservedExtract();
        target.combineInputs = EnergyAccount.COMBINE;
        long offered = 0;
        BigInteger total = wide == null ? null : BigInteger.ZERO;
        int count = 0;
        long phase = ++samplePhase;
        // The priority buckets are frozen for this pass. Read the small packet
        // window directly, leaving the ordinary cursor and its prefetch state intact.
        PriorityRoleIndex.Bucket bucket = primary.bucket;
        int index = primary.index - 1;
        try {
            scan:
            for (int i = 0; i < packet.length; ++i) {
                while (index == bucket.participantCount()) {
                    bucket = bucket.next();
                    if (bucket == null) break scan;
                    index = 0;
                }
                MachineMembership member = (MachineMembership) bucket.elements()[index++];
                EnergyAccount source = member.account;
                if (source == null || source == target || source.queuedPhase == phase) continue;
                if (reuse && !source.hasReservedExtract()) break;
                if (i != 0 && !member.hasExtractCandidate(passId, epoch)) continue;
                source.queuedPhase = phase;
                if (!receiver.readyForTransfer() || !target.available()) return TRANSFER_RECEIVER_UNAVAILABLE;
                if (wide == null) {
                    long remaining = limit - offered;
                    long part = reuse
                        ? Math.min(remaining, source.reservedLimit())
                        : source.offer(remaining, epoch, member.hubMetadata);
                    // offer returns the entire held balance up to remaining.
                    // Replace part on each withdrawal to count that balance once.
                    while (!reuse && part > 0 && part < remaining && source.hasFreshOutput(epoch)
                        && member.readyForTransfer() && source.available()) {
                        if (!receiver.readyForTransfer() || !target.available()) return TRANSFER_RECEIVER_UNAVAILABLE;
                        part = source.offer(remaining, epoch, member.hubMetadata);
                    }
                    if (part == 0) {
                        if (i == 0) return TRANSFER_SENDER_UNAVAILABLE;
                        continue;
                    }
                    packet[count++] = member;
                    offered += part;
                    if (offered == limit) break;
                } else {
                    BigInteger remaining = wide.subtract(total);
                    BigInteger part = reuse
                        ? source.reservedAmount().min(remaining)
                        : source.offerLarge(remaining, epoch, member.hubMetadata);
                    while (!reuse && part.signum() > 0 && part.compareTo(remaining) < 0 && source.hasFreshOutput(epoch)
                        && member.readyForTransfer() && source.available()) {
                        if (!receiver.readyForTransfer() || !target.available()) return TRANSFER_RECEIVER_UNAVAILABLE;
                        part = source.offerLarge(remaining, epoch, member.hubMetadata);
                    }
                    if (part.signum() == 0) {
                        if (i == 0) return TRANSFER_SENDER_UNAVAILABLE;
                        continue;
                    }
                    packet[count++] = member;
                    total = total.add(part);
                    if (total.equals(wide)) break;
                }
            }
            if (!receiver.readyForTransfer() || !target.available()) return TRANSFER_RECEIVER_UNAVAILABLE;
            if (wide == null) {
                long accepted = target.receive(offered, receiver.hubMetadata);
                if (accepted == 0) return TRANSFER_RECEIVER_UNAVAILABLE;
                for (int i = 0; accepted > 0; ++i) {
                    MachineMembership member = packet[i];
                    EnergyAccount source = member.requireAccount();
                    long part = Math.min(accepted, source.reservedLimit());
                    source.spend(part);
                    status.interaction(part, null, member, receiver, epoch);
                    accepted -= part;
                }
            } else {
                BigInteger accepted = target.receiveLarge(total, receiver.hubMetadata);
                if (accepted.signum() == 0) return TRANSFER_RECEIVER_UNAVAILABLE;
                for (int i = 0; accepted.signum() > 0; ++i) {
                    MachineMembership member = packet[i];
                    EnergyAccount source = member.requireAccount();
                    BigInteger part = accepted.min(source.reservedAmount());
                    source.spend(part);
                    status.interaction(0, part, member, receiver, epoch);
                    accepted = accepted.subtract(part);
                }
            }
            return advanced(first, target, epoch);
        } finally {
            java.util.Arrays.fill(packet, 0, count, null);
        }
    }

    /** An alias is a topology exclusion, not a failed transfer. Keep the primary source in place. */
    private static void supplyFromOtherAccounts(PriorityRoleCursor primary, MachineMembership receiver,
                                                 Status status, long epoch, long passId) {
        PriorityRoleCursor cursor = INSTANCE.aliasCursor;
        cursor.copyRemaining(primary);
        try {
            for (MachineMembership sender = cursor.next(); sender != null; sender = cursor.next()) {
                if (sender.account == receiver.account || !sender.hasExtractCandidate(passId, epoch)) continue;
                int outcome;
                do {
                    outcome = transfer(sender, receiver, status, epoch);
                } while (outcome == 0);
                if ((outcome & TRANSFER_RECEIVER_UNAVAILABLE) != 0) break;
            }
        } finally {
            cursor.close();
        }
    }

    @Nullable
    private static MachineMembership nextActiveSender(PriorityRoleCursor sendTraversal,
                                                        long epoch,
                                                        long passId) {
        for (MachineMembership sender = sendTraversal.next(); sender != null; sender = sendTraversal.next()) {
            if (sender.hasExtractCandidate(passId, epoch)) {
                return sender;
            }
        }
        return null;
    }

    private static final int TRANSFER_SENDER_UNAVAILABLE = 1;
    private static final int TRANSFER_RECEIVER_UNAVAILABLE = 2;

    private static int transfer(MachineMembership sender,
                                MachineMembership receiver,
                                Status status,
                                long epoch) {
        EnergyAccount source = sender.requireAccount();
        EnergyAccount target = receiver.requireAccount();
        if (sender.removed() || !source.available()) return TRANSFER_SENDER_UNAVAILABLE;
        if (receiver.removed() || !target.available()) return TRANSFER_RECEIVER_UNAVAILABLE;
        EnergyBudget demand = target.demand(epoch, receiver.hubMetadata);
        if (demand.limit() == 0) return TRANSFER_RECEIVER_UNAVAILABLE;
        boolean accepted;
        if (demand.large() != null && source.needsLargeOffer(epoch, sender.hubMetadata)) {
            BigInteger offer = source.offerLarge(demand.large(), epoch, sender.hubMetadata);
            if (offer.signum() == 0) return TRANSFER_SENDER_UNAVAILABLE;
            if (receiver.removed()) return TRANSFER_RECEIVER_UNAVAILABLE;
            accepted = target.acceptLarge(source, offer, receiver.hubMetadata, sender, receiver, status, epoch);
        } else {
            long offer = source.offer(demand.limit(), epoch, sender.hubMetadata);
            if (offer == 0) return TRANSFER_SENDER_UNAVAILABLE;
            if (receiver.removed()) return TRANSFER_RECEIVER_UNAVAILABLE;
            accepted = target.accept(source, offer, receiver.hubMetadata, sender, receiver, status, epoch);
        }
        if (!accepted) return TRANSFER_RECEIVER_UNAVAILABLE;
        return advanced(sender, target, epoch);
    }

    private static int advanced(MachineMembership sender, EnergyAccount target, long epoch) {
        int outcome = 0;
        if (!target.acceptsMore()) {
            // All machine passes share the outer receive cursor, including
            // alias and packet searches. An exact escrow replay at its tail
            // must not sample new supply just to decide which cursor to move.
            if (!INSTANCE.receiveCursor.hasRemaining()) return TRANSFER_RECEIVER_UNAVAILABLE;
            outcome = TRANSFER_RECEIVER_UNAVAILABLE;
        }
        if (!sender.requireAccount().hasRemainingExtract(epoch, sender.hubMetadata)) outcome |= TRANSFER_SENDER_UNAVAILABLE;
        // Only reached after a positive acceptance. Zero flags keep both
        // cursors in place with a strictly smaller receive budget.
        return outcome;
    }

    private long nextTransferPassId() {
        if (transferPassId == Long.MAX_VALUE) {
            throw new IllegalStateException("Machine transfer pass id exhausted");
        }
        transferPassId++;
        return transferPassId;
    }

    private static void transferToItem(MachineMembership sender, ChargeTargets targets, int slot,
                                       EnergyBudget demand, Status status, long epoch) {
        EnergyAccount source = sender.requireAccount();
        IEnergyHandler handler = targets.handler(slot);
        if (demand.large() != null && source.needsLargeOffer(epoch, sender.hubMetadata)) {
            BigInteger offered = source.offerLarge(demand.large(), epoch, sender.hubMetadata);
            if (offered.signum() == 0) return;
            BigInteger actual = EnergyHandlerRuntime.transferLarge(handler, targets.type(slot), targets.metadata,
                false, offered, EnergyHandlerRuntime.FailureContext.UNKNOWN);
            if (actual.signum() < 0 || actual.compareTo(offered) > 0) {
                targets.invalidate(slot);
                demand.exhaust();
                return;
            }
            demand.complete(actual);
            if (actual.signum() > 0) {
                source.spend(actual);
                status.interaction(0, actual, sender, null, epoch);
            }
        } else {
            long offered = source.offer(demand.limit(), epoch, sender.hubMetadata);
            if (offered == 0) return;
            long actual = EnergyHandlerRuntime.transfer(handler, targets.type(slot), targets.metadata,
                false, offered, EnergyHandlerRuntime.FailureContext.UNKNOWN);
            if (actual < 0 || actual > offered) {
                targets.invalidate(slot);
                demand.exhaust();
                return;
            }
            demand.complete(actual);
            if (actual > 0) {
                source.spend(actual);
                status.interaction(actual, null, sender, null, epoch);
            }
        }
    }

    static final class PriorityRoleCursor {
        @Nullable
        private PriorityRoleIndex.Bucket firstBucket;
        @Nullable
        private PriorityRoleIndex.Bucket bucket;
        private int index;
        private int firstIndex;
        private boolean inUse;
        @Nullable private EnergyWorkers pool;
        private long epoch;
        private boolean extract;
        // Routing freezes bucket membership. Cache only the current contiguous slice,
        // never members from the next bucket or outside the permitted lookahead.
        private Object[] rows;
        private int limit;
        private int bucketOffset;
        private int scanned;

        void prepare(PriorityRoleIndex roleIndex, long epoch, boolean extract) {
            prepare(roleIndex);
            this.epoch = epoch;
            this.extract = extract;
            pool = MachineBindingIndex.INSTANCE.workersFor(roleIndex.parallelCandidates());
            if (pool != null && pool.window < pool.threshold) pool = null;
        }

        // Item charging rechecks live stacks and walks the supply list synchronously.
        void prepare(PriorityRoleIndex roleIndex) {
            if (inUse) {
                throw new IllegalStateException("Priority role cursor is already in use");
            }
            inUse = true;
            firstBucket = roleIndex.firstBucket();
            firstIndex = 0;
            pool = null;
            scanned = 0;
            reset();
        }

        void reset() {
            if (!inUse) {
                throw new IllegalStateException("Priority role cursor is not in use");
            }
            bucket = firstBucket;
            bucketOffset = 0;
            rows = null;
            index = limit = firstIndex;
        }

        /** Later items may still match a refused sender. Only discard a fully exhausted prefix. */
        void skipForRemainingItems() {
            firstBucket = bucket;
            firstIndex = index;
        }

        void copyRemaining(PriorityRoleCursor source) {
            if (inUse || !source.inUse) throw new IllegalStateException("Invalid cursor fork");
            inUse = true;
            firstBucket = source.firstBucket;
            firstIndex = source.firstIndex;
            bucket = source.bucket;
            index = source.index;
            // Replayed sources already have budgets. Only the unseen tail may open a
            // new window, continuing exactly where the primary cursor stopped.
            epoch = source.epoch;
            extract = source.extract;
            rows = source.rows;
            limit = source.limit;
            bucketOffset = source.bucketOffset;
            scanned = source.scanned;
            pool = source.pool;
        }

        void close() {
            firstBucket = null;
            pool = null;
            bucket = null;
            rows = null;
            index = limit = 0;
            inUse = false;
        }

        boolean hasRemaining() {
            return bucket != null && (index < bucket.participantCount() || bucket.next() != null);
        }

        boolean usedFirstOnly() {
            return pool != null && bucketOffset + index == 1;
        }

        @Nullable
        MachineMembership next() {
            int row = index;
            if (row == limit) return advance();
            index = row + 1;
            return (MachineMembership) rows[row];
        }

        // An earlier clean verdict can predict a long scan, never the
        // outcome of a live check. Read only account-local hints a short
        // distance ahead in the frozen slice. This lets independent loads
        // overlap with the checks we still make in exact traversal order.
        @Nullable
        private MachineMembership scanCleanInputs(long passId, long epoch) {
            final int distance = 4;
            final Object[] members = rows;
            final int end = limit - distance;
            while (index < end) {
                EnergyAccount ahead = ((MachineMembership) members[index + distance]).account;
                if (ahead == null || !ahead.lastDemandWasClean()) break;
                MachineMembership receiver = (MachineMembership) members[index++];
                if (receiver.claimReceiveCandidate(passId, epoch)) return receiver;
            }
            return null;
        }

        /** Only a priority or lookahead boundary needs another scan. */
        @Nullable
        private MachineMembership advance() {
            if (!inUse) throw new IllegalStateException("Priority role cursor is not in use");
            while (bucket != null && index >= bucket.participantCount()) {
                bucketOffset += index;
                bucket = bucket.next();
                index = 0;
            }
            if (bucket == null) {
                rows = null;
                limit = 0;
                return null;
            }
            rows = bucket.elements();
            limit = bucket.participantCount();
            if (pool != null) {
                if (bucketOffset + index == scanned) {
                    scanned += INSTANCE.prefetch(bucket, index, scanned, epoch, extract, pool);
                }
                limit = Math.min(limit, scanned - bucketOffset);
            }
            return (MachineMembership) rows[index++];
        }
    }

}
