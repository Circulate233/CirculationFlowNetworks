package com.circulation.circulation_networks.manager;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import com.github.bsideup.jabel.Desugar;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Tracks primitive chunk residency separately from persistent machine-position buckets.
 * Chunk events only update the residency sets and enqueue the affected bucket; tick-pre
 * owns all transition work and only inspects buckets that a residency event touched, so a
 * tick with no chunk activity costs nothing regardless of how many cold buckets are retained.
 *
 * @param <R> lightweight machine position record type
 */
final class MachineChunkResidencyIndex<R extends MachineChunkResidencyIndex.PositionRecord> {

    private final Int2ObjectMap<LongSet> loadedChunks = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectMap<Long2ObjectMap<Bucket<R>>> machineBuckets = new Int2ObjectOpenHashMap<>();
    private final ObjectArrayList<Bucket<R>> residencyCandidates = new ObjectArrayList<>();
    private volatile boolean residencyWorkPending;

    /** Marks one chunk resident without touching machine records or runtime state. */
    public synchronized void markLoaded(int dimensionId, long chunkCoordinate) {
        if (loadedChunks.computeIfAbsent(dimensionId, ignored -> new LongOpenHashSet()).add(chunkCoordinate)) {
            enqueueResidencyCandidate(dimensionId, chunkCoordinate);
        }
    }

    /** Marks one chunk non-resident without touching machine records or runtime state. */
    public synchronized void markUnloaded(int dimensionId, long chunkCoordinate) {
        LongSet dimensionChunks = loadedChunks.get(dimensionId);
        if (dimensionChunks == null) {
            return;
        }
        if (!dimensionChunks.remove(chunkCoordinate)) {
            return;
        }
        if (dimensionChunks.isEmpty()) {
            loadedChunks.remove(dimensionId);
        }
        Long2ObjectMap<Bucket<R>> buckets = machineBuckets.get(dimensionId);
        if (buckets != null) markUnloaded(buckets.get(chunkCoordinate));
    }

    private void markUnloaded(Bucket<R> bucket) {
        if (bucket != null && bucket.loaded) {
            // The next load may arrive before tick-pre, even with a different World or TileEntity.
            bucket.unloadPending = true;
            enqueueResidencyCandidate(bucket);
        }
    }

    /** Clears primitive residency for a dimension while retaining its cold machine records. */
    public synchronized void clearDimensionResidency(int dimensionId) {
        LongSet resident = loadedChunks.remove(dimensionId);
        if (resident == null) {
            return;
        }
        Long2ObjectMap<Bucket<R>> dimensionBuckets = machineBuckets.get(dimensionId);
        if (dimensionBuckets == null) {
            return;
        }
        // A long-running dimension may have far more cold buckets than loaded chunks.
        if (resident.size() < dimensionBuckets.size()) {
            for (long chunk : resident) markUnloaded(dimensionBuckets.get(chunk));
        } else {
            for (Bucket<R> bucket : dimensionBuckets.values()) markUnloaded(bucket);
        }
    }

    public synchronized boolean isMarkedLoaded(int dimensionId, long chunkCoordinate) {
        LongSet dimensionChunks = loadedChunks.get(dimensionId);
        return dimensionChunks != null && dimensionChunks.contains(chunkCoordinate);
    }

    /** Adds or replaces a lightweight record after tick-pre has observed a loaded machine. */
    public synchronized void put(int dimensionId, long chunkCoordinate, R record) {
        Objects.requireNonNull(record, "record");
        Long2ObjectMap<Bucket<R>> dimensionBuckets = machineBuckets.computeIfAbsent(
            dimensionId, ignored -> new Long2ObjectOpenHashMap<>()
        );
        Bucket<R> bucket = dimensionBuckets.get(chunkCoordinate);
        if (bucket == null) {
            bucket = new Bucket<>(dimensionId, chunkCoordinate);
            bucket.loaded = isMarkedLoaded(dimensionId, chunkCoordinate);
            dimensionBuckets.put(chunkCoordinate, bucket);
        }
        bucket.records.put(record.packedPosition(), record);
    }

    public synchronized R get(int dimensionId, long chunkCoordinate, long packedPosition) {
        Long2ObjectMap<Bucket<R>> dimensionBuckets = machineBuckets.get(dimensionId);
        Bucket<R> bucket = dimensionBuckets == null ? null : dimensionBuckets.get(chunkCoordinate);
        return bucket == null ? null : bucket.records.get(packedPosition);
    }

    /** Removes a definitive machine position from its persistent bucket. */
    public synchronized boolean remove(int dimensionId, long chunkCoordinate, long packedPosition) {
        Long2ObjectMap<Bucket<R>> dimensionBuckets = machineBuckets.get(dimensionId);
        if (dimensionBuckets == null) {
            return false;
        }
        Bucket<R> bucket = dimensionBuckets.get(chunkCoordinate);
        if (bucket == null || bucket.records.remove(packedPosition) == null) {
            return false;
        }
        removeEmptyBucket(dimensionId, chunkCoordinate, dimensionBuckets, bucket);
        return true;
    }

    /** Prunes only buckets affected by a scope change, retaining unrelated dimensions and chunks. */
    public synchronized void removeIf(int dimensionId, LongSet chunks, Predicate<R> predicate) {
        Long2ObjectMap<Bucket<R>> dimensionBuckets = machineBuckets.get(dimensionId);
        if (dimensionBuckets == null) return;
        for (long chunk : chunks) {
            Bucket<R> bucket = dimensionBuckets.get(chunk);
            if (bucket == null) continue;
            bucket.records.values().removeIf(predicate);
            removeEmptyBucket(dimensionId, chunk, dimensionBuckets, bucket);
        }
    }

    /** Removes records that no longer have a retention reason, such as removed node scope. */
    public synchronized void removeIf(Predicate<R> predicate) {
        Objects.requireNonNull(predicate, "predicate");
        var dimensions = machineBuckets.values().iterator();
        while (dimensions.hasNext()) {
            var buckets = dimensions.next();
            var iterator = buckets.values().iterator();
            while (iterator.hasNext()) {
                Bucket<R> bucket = iterator.next();
                bucket.records.values().removeIf(predicate);
                if (bucket.records.isEmpty()) {
                    dropResidencyCandidate(bucket);
                    iterator.remove();
                }
            }
            if (buckets.isEmpty()) dimensions.remove();
        }
    }

    /**
     * Checks every bucket whose chunk residency was touched since the previous tick and
     * invokes transition work only when the bucket's residency actually changed. Buckets
     * that no chunk event touched are never inspected.
     */
    public void tick(TransitionSink<R> sink) {
        Objects.requireNonNull(sink, "sink");
        if (!residencyWorkPending) {
            return;
        }
        List<Transition<R>> transitions = null;
        synchronized (this) {
            if (residencyCandidates.isEmpty()) {
                return;
            }
            for (int index = 0, count = residencyCandidates.size(); index < count; index++) {
                Bucket<R> bucket = residencyCandidates.get(index);
                bucket.candidateIndex = -1;
                LongSet dimensionResidency = loadedChunks.get(bucket.dimensionId);
                boolean loaded = dimensionResidency != null && dimensionResidency.contains(bucket.chunkCoordinate);
                if (!bucket.unloadPending && loaded == bucket.loaded) {
                    continue;
                }
                if (transitions == null) {
                    transitions = new ObjectArrayList<>();
                }
                List<R> records = new ObjectArrayList<>(bucket.records.values());
                if (bucket.unloadPending) {
                    transitions.add(new Transition<>(bucket.dimensionId, bucket.chunkCoordinate, false, records));
                    bucket.unloadPending = false;
                }
                if (loaded) {
                    transitions.add(new Transition<>(bucket.dimensionId, bucket.chunkCoordinate, true, records));
                }
                bucket.loaded = loaded;
            }
            residencyCandidates.clear();
            residencyWorkPending = false;
        }
        if (transitions == null) {
            return;
        }
        for (int transitionIndex = 0, transitionCount = transitions.size(); transitionIndex < transitionCount; transitionIndex++) {
            Transition<R> transition = transitions.get(transitionIndex);
            if (transition.loaded) {
                for (int recordIndex = 0, recordCount = transition.records.size(); recordIndex < recordCount; recordIndex++) {
                    R record = transition.records.get(recordIndex);
                    if (!sink.reconcileLoaded(transition.dimensionId, transition.chunkCoordinate, record)) {
                        remove(transition.dimensionId, transition.chunkCoordinate, record.packedPosition());
                    }
                }
            } else {
                sink.dehydrateUnloaded(
                    transition.dimensionId, transition.chunkCoordinate, transition.records
                );
            }
        }
    }

    public synchronized void clear() {
        loadedChunks.clear();
        machineBuckets.clear();
        residencyCandidates.clear();
        residencyWorkPending = false;
    }

    private void enqueueResidencyCandidate(int dimensionId, long chunkCoordinate) {
        Long2ObjectMap<Bucket<R>> dimensionBuckets = machineBuckets.get(dimensionId);
        Bucket<R> bucket = dimensionBuckets == null ? null : dimensionBuckets.get(chunkCoordinate);
        if (bucket != null) {
            enqueueResidencyCandidate(bucket);
        }
    }

    private void enqueueResidencyCandidate(Bucket<R> bucket) {
        if (bucket.candidateIndex >= 0) {
            return;
        }
        bucket.candidateIndex = residencyCandidates.size();
        residencyCandidates.add(bucket);
        residencyWorkPending = true;
    }

    private void dropResidencyCandidate(Bucket<R> bucket) {
        int candidateIndex = bucket.candidateIndex;
        if (candidateIndex < 0) {
            return;
        }
        bucket.candidateIndex = -1;
        int lastIndex = residencyCandidates.size() - 1;
        if (candidateIndex != lastIndex) {
            Bucket<R> moved = residencyCandidates.get(lastIndex);
            residencyCandidates.set(candidateIndex, moved);
            moved.candidateIndex = candidateIndex;
        }
        residencyCandidates.remove(lastIndex);
        residencyWorkPending = !residencyCandidates.isEmpty();
    }

    private void removeEmptyBucket(int dimensionId,
                                   long chunkCoordinate,
                                   Long2ObjectMap<Bucket<R>> dimensionBuckets,
                                   Bucket<R> bucket) {
        if (!bucket.records.isEmpty()) {
            return;
        }
        dropResidencyCandidate(bucket);
        dimensionBuckets.remove(chunkCoordinate);
        if (dimensionBuckets.isEmpty()) {
            machineBuckets.remove(dimensionId);
        }
    }

    /** Lightweight record contract required for position-keyed cold storage. */
    interface PositionRecord {

        /** Returns the packed block position used as the stable record identity. */
        long packedPosition();
    }

    /** Tick-pre transition callbacks that own runtime dehydration and loaded reconciliation. */
    interface TransitionSink<R> {

        /** Deactivates every runtime in a bucket that has just become non-resident. */
        void dehydrateUnloaded(int dimensionId, long chunkCoordinate, List<R> records);

        /**
         * Resolves one saved position in a bucket that has just become resident.
         *
         * @return true to retain the position record, false when removal is definitive
         */
        boolean reconcileLoaded(int dimensionId, long chunkCoordinate, R record);
    }

    private static final class Bucket<R extends PositionRecord> {
        private final int dimensionId;
        private final long chunkCoordinate;
        private final Long2ObjectMap<R> records = new Long2ObjectOpenHashMap<>();
        private boolean loaded;
        private boolean unloadPending;
        private int candidateIndex = -1;

        private Bucket(int dimensionId, long chunkCoordinate) {
            this.dimensionId = dimensionId;
            this.chunkCoordinate = chunkCoordinate;
        }
    }

    @Desugar
    private record Transition<R extends PositionRecord>(
        int dimensionId,
        long chunkCoordinate,
        boolean loaded,
        List<R> records
    ) {
    }
}
