package com.circulation.circulation_networks.manager;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;

/**
 * Maintains authoritative per-player warning snapshots. Visible changes and
 * dimension changes are sent on evaluation; unchanged non-empty snapshots are
 * refreshed periodically before the client expires them.
 */
final class WarningSnapshotSynchronizer {

    private final long rangeSyncIntervalTicks;
    private final LongSupplier nanoTime;
    private final Object2ObjectMap<UUID, PlayerState> players = new Object2ObjectOpenHashMap<>();
    private final LongArrayList desiredVisible = new LongArrayList();

    WarningSnapshotSynchronizer(long rangeSyncIntervalTicks) {
        this(rangeSyncIntervalTicks, System::nanoTime);
    }

    WarningSnapshotSynchronizer(long rangeSyncIntervalTicks, LongSupplier nanoTime) {
        if (rangeSyncIntervalTicks <= 0L) {
            throw new IllegalArgumentException("Warning range synchronization interval must be positive");
        }
        this.rangeSyncIntervalTicks = rangeSyncIntervalTicks;
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    /**
     * Updates one player's current dimension and emits a complete visible
     * warning snapshot when required by global, range, retry, or dimension
     * state.
     *
     * @param playerId stable player identity
     * @param dimensionKey canonical, collision-free identity of the player's current dimension
     * @param tick monotonically increasing server tick
     * @param candidates unique positions covering every potentially visible warning
     * @param isVisible position visibility predicate for this player
     * @param sink complete-snapshot receiver
     */
    void synchronize(UUID playerId,
                     String dimensionKey,
                     long tick,
                     LongCollection candidates,
                     LongPredicate isVisible,
                     SnapshotSink sink) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(dimensionKey, "dimensionKey");
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(isVisible, "isVisible");
        Objects.requireNonNull(sink, "sink");

        PlayerState player = players.computeIfAbsent(playerId, ignored -> new PlayerState());
        boolean dimensionChanged = !dimensionKey.equals(player.currentDimension);
        player.currentDimension = dimensionKey;
        DimensionState dimension = player.dimensions.computeIfAbsent(dimensionKey, ignored -> new DimensionState());
        if (dimensionChanged) {
            dimension.syncPending = true;
        }

        desiredVisible.clear();
        boolean visibleChanged = false;
        if (candidates instanceof LongArrayList list) {
            long[] data = list.elements();
            for (int i = 0, n = list.size(); i < n; ++i) {
                long position = data[i];
                if (!isVisible.test(position)) continue;
                desiredVisible.add(position);
                if (!visibleChanged && !dimension.visiblePositions.contains(position)) visibleChanged = true;
            }
        } else {
            for (var iterator = candidates.iterator(); iterator.hasNext(); ) {
                long position = iterator.nextLong();
                if (!isVisible.test(position)) continue;
                desiredVisible.add(position);
                if (!visibleChanged && !dimension.visiblePositions.contains(position)) visibleChanged = true;
            }
        }
        visibleChanged |= desiredVisible.size() != dimension.visiblePositions.size();
        long now = desiredVisible.isEmpty() ? 0L : nanoTime.getAsLong();
        // Client expiry follows client ticks, independently of a slow server's tick rate.
        boolean refreshDue = !desiredVisible.isEmpty()
            && (tick - dimension.lastSentTick >= rangeSyncIntervalTicks
                || now - dimension.lastSentNanos >= 3_000_000_000L);
        if (!dimension.syncPending && !visibleChanged && !refreshDue) {
            return;
        }
        dimension.syncPending = true;
        if (dimension.revision == Long.MAX_VALUE) {
            throw new IllegalStateException("Energy warning revision exhausted");
        }
        long revision = ++dimension.revision;
        sink.send(dimensionKey, revision, desiredVisible);
        if (visibleChanged) {
            dimension.visiblePositions.clear();
            dimension.visiblePositions.addAll(desiredVisible);
        }
        dimension.lastSentTick = tick;
        dimension.lastSentNanos = now;
        dimension.syncPending = false;
    }

    /**
     * Drops synchronization state for players no longer online.
     *
     * @param onlinePlayerIds complete online-player identity set
     */
    void retainPlayers(Set<UUID> onlinePlayerIds) {
        Objects.requireNonNull(onlinePlayerIds, "onlinePlayerIds");
        players.keySet().retainAll(onlinePlayerIds);
    }

    /** Clears all per-session player and revision state. */
    void clear() {
        players.clear();
        desiredVisible.clear();
        desiredVisible.trim();
    }

    /**
     * Receives one complete visible warning snapshot. Implementations must
     * consume or copy {@code positions} before returning.
     */
    interface SnapshotSink {

        /**
         * Sends one complete snapshot for a player dimension.
         *
         * @param dimensionKey canonical target dimension identity
         * @param revision strictly increasing per-player/dimension revision
         * @param positions complete visible packed-position collection
         */
        void send(String dimensionKey, long revision, LongCollection positions);
    }

    private static final class PlayerState {
        private final Object2ObjectMap<String, DimensionState> dimensions = new Object2ObjectOpenHashMap<>();
        private String currentDimension;
    }

    private static final class DimensionState {
        private final LongSet visiblePositions = new LongOpenHashSet();
        private long revision;
        private long lastSentTick;
        private long lastSentNanos;
        private boolean syncPending = true;
    }
}
