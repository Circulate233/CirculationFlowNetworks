package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.IEnergyHandler.EnergyType;
import com.circulation.circulation_networks.manager.EnergyMachineManager.MachineMembership;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

/**
 * Descending dense priority buckets. Equal priorities are stable. Only structural changes
 * move entries, and the membership itself owns its single location in the active group.
 */
final class PriorityRoleIndex {
    private final EnergyType role;
    private final ObjectArrayList<Bucket> buckets = new ObjectArrayList<>(0);
    private int size;
    private int pairs;
    private int parallelCandidates;
    // A large queue may repeatedly use just its head (full loads, one large generator).
    // This is a lookahead hint only. No demand or physical budget survives the tick.
    boolean shortExtractWalk;
    boolean shortReceiveWalk;
    // Only comparable, complete lookaheads share a size hint. The two
    // directions of storage may have very different eligible populations.
    int extractWindowJobs;
    int receiveWindowJobs;
    @Nullable private EnergyWorkers.Timing[] extractCosts;
    @Nullable private EnergyWorkers.Timing[] receiveCosts;

    // One physical queue per channel/role. The two directions of storage can have very
    // different query costs. No per-machine timing state and no thread references.
    EnergyWorkers.Timing[] sampleCosts(boolean extract) {
        if (extract) {
            if (extractCosts == null) extractCosts = new EnergyWorkers.Timing[Integer.SIZE];
            return extractCosts;
        }
        if (receiveCosts == null) receiveCosts = new EnergyWorkers.Timing[Integer.SIZE];
        return receiveCosts;
    }

    private void removeParallelCandidate() {
        if (--parallelCandidates == 0) {
            extractCosts = null;
            receiveCosts = null;
        }
    }

    PriorityRoleIndex(EnergyType role) {
        this.role = role;
    }

    int size() { return size; }
    int parallelCandidates() { return parallelCandidates; }
    boolean isEmpty() { return size == 0; }
    boolean hasPairMatchingParticipant() { return pairs != 0; }
    @Nullable Bucket firstBucket() { return buckets.isEmpty() ? null : buckets.get(0); }

    private Bucket bucket(int priority) {
        int lo = 0, hi = buckets.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            Bucket current = buckets.get(mid);
            if (current.priority == priority) return current;
            if (current.priority > priority) lo = mid + 1;
            else hi = mid;
        }
        Bucket created = new Bucket(this, priority);
        buckets.add(lo, created);
        reindex(lo);
        return created;
    }

    private void reindex(int from) {
        Object[] array = buckets.elements();
        for (int i = from, n = buckets.size(); i < n; ++i) ((Bucket) array[i]).index = i;
    }

    private void dropEmpty(Bucket bucket) {
        if (!bucket.participants.isEmpty()) return;
        buckets.remove(bucket.index);
        reindex(bucket.index);
    }

    void validate(MachineMembership member) {
        Bucket bucket = member.bucket;
        int index = member.bucketIndex;
        if (bucket == null || bucket.owner != this || buckets.get(bucket.index) != bucket
            || index < 0 || index >= bucket.participants.size() || bucket.participants.get(index) != member) {
            throw new IllegalStateException("Machine membership is inconsistent with its routing bucket");
        }
    }

    void add(MachineMembership member, int priority) {
        insert(member, bucket(priority), -1);
    }

    private void insert(MachineMembership member, Bucket target, int index) {
        extractWindowJobs = receiveWindowJobs = 0;
        int row = index < 0 ? target.participants.size() : index;
        target.participants.add(row, member);
        member.bucket = target;
        target.reindex(row);
        ++size;
        if (member.requiresPairMatch()) ++pairs;
        if (member.parallelCandidate) ++parallelCandidates;
    }

    void remove(MachineMembership member) {
        validate(member);
        extractWindowJobs = receiveWindowJobs = 0;
        Bucket current = member.bucket;
        int row = member.bucketIndex;
        current.participants.remove(row);
        current.reindex(row);
        --size;
        if (member.requiresPairMatch()) --pairs;
        if (member.parallelCandidate) removeParallelCandidate();
        member.bucket = null;
        member.bucketIndex = -1;
        dropEmpty(current);
    }

    void move(MachineMembership member, PriorityRoleIndex destination, int priority, int row) {
        validate(member);
        Bucket target = destination.bucket(priority);
        if (member.bucket == target) return;
        if (row > target.participants.size()) throw new IllegalStateException("Invalid priority rollback position");
        target.participants.ensureCapacity(target.participants.size() + 1);
        remove(member);
        destination.insert(member, target, row);
    }

    /** Reverse order makes both membership and empty bucket removal constant time during shutdown. */
    void detachForStop() {
        for (int i = buckets.size() - 1; i >= 0; --i) {
            Bucket bucket = buckets.get(i);
            Object[] members = bucket.elements();
            for (int j = bucket.participantCount() - 1; j >= 0; --j) {
                ((MachineMembership) members[j]).stopTracking();
            }
        }
    }

    /** Stable partition of all departing grids. Compact both rows and buckets in a single forward pass. */
    void redistribute(RoutingGroup source) {
        extractWindowJobs = receiveWindowJobs = 0;
        Object[] all = buckets.elements();
        int count = buckets.size(), retained = 0;
        for (int i = 0; i < count; ++i) {
            Bucket current = (Bucket) all[i];
            Object[] members = current.participants.elements();
            int n = current.participants.size(), kept = 0;
            Bucket target = null;
            for (int j = 0; j < n; ++j) {
                MachineMembership member = (MachineMembership) members[j];
                RoutingGroup group = member.owner.group;
                if (group == source) {
                    if (kept != j) {
                        member.bucketIndex = kept;
                        members[kept] = member;
                    }
                    ++kept;
                    continue;
                }
                PriorityRoleIndex destination = group.role(role);
                if (target == null || target.owner != destination) target = destination.bucket(current.priority);
                destination.insert(member, target, -1);
                --size;
                if (member.requiresPairMatch()) --pairs;
                if (member.parallelCandidate) removeParallelCandidate();
            }
            if (kept < n) current.participants.removeElements(kept, n);
            if (kept != 0) {
                current.index = retained;
                all[retained++] = current;
            }
        }
        if (retained != count) buckets.removeElements(retained, count);
    }

    static final class Bucket {
        final PriorityRoleIndex owner;
        private final int priority;
        private final ObjectArrayList<MachineMembership> participants = new ObjectArrayList<>(2);
        private int index;

        Bucket(PriorityRoleIndex owner, int priority) {
            this.owner = owner;
            this.priority = priority;
        }

        void reindex(int from) {
            Object[] members = participants.elements();
            for (int i = from, n = participants.size(); i < n; ++i) ((MachineMembership) members[i]).bucketIndex = i;
        }

        void changePairRequirement(boolean required) {
            owner.pairs += required ? 1 : -1;
        }

        EnergyType role() { return owner.role; }
        int priority() { return priority; }
        int participantCount() { return participants.size(); }
        MachineMembership participantAt(int index) { return participants.get(index); }
        Object[] elements() { return participants.elements(); }

        @Nullable Bucket next() {
            return index + 1 < owner.buckets.size() ? owner.buckets.get(index + 1) : null;
        }
    }
}
