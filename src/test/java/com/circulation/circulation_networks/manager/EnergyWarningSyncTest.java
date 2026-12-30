package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.circulation.circulation_networks.api.IEnergyHandler.EnergyType.RECEIVE;
import static org.junit.jupiter.api.Assertions.*;

class EnergyWarningSyncTest {
    private final boolean original = CFNConfig.NODE.rendering.energyWarningIcons;
    private final EnergyMachineManager manager = new EnergyMachineManager();

    @AfterEach
    void restoreConfig() {
        CFNConfig.NODE.rendering.energyWarningIcons = original;
    }

    @Test
    void disablingPausesChecksAndResetsObserverAndRevisionStateOnlyOnce() throws Exception {
        var observers = (WarningObserverIndex) field("warningObservers");
        var snapshots = (WarningSnapshotSynchronizer) field("warningSnapshots");
        var player = UUID.randomUUID();
        var positions = new LongOpenHashSet(new long[]{9});
        var revisions = new LongArrayList();
        WarningSnapshotSynchronizer.SnapshotSink sink = (dimension, revision, visible) -> revisions.add(revision);

        CFNConfig.NODE.rendering.energyWarningIcons = true;
        for (int i = 1; i < 20; i++) assertFalse(manager.advanceWarningTick());
        assertTrue(manager.advanceWarningTick());
        observers.update(player, "test", 0, 0);
        snapshots.synchronize(player, "test", 20, positions, pos -> true, sink);
        assertFalse(observers.chunks().isEmpty());
        long generation = (long) field("warningSessionGeneration");

        CFNConfig.NODE.rendering.energyWarningIcons = false;
        for (int i = 0; i < 40; i++) assertFalse(manager.advanceWarningTick());
        assertTrue(observers.chunks().isEmpty());
        assertEquals(generation + 1, field("warningSessionGeneration"));
        assertEquals(60L, field("warningTickCounter")); // Shared manual rescan clock still advances.

        CFNConfig.NODE.rendering.energyWarningIcons = true;
        for (int i = 1; i < 20; i++) assertFalse(manager.advanceWarningTick());
        assertTrue(manager.advanceWarningTick());
        snapshots.synchronize(player, "test", 80, positions, pos -> true, sink);
        assertArrayEquals(new long[]{1L, 1L}, revisions.toLongArray());
    }

    @Test
    void reloadBetweenSamplingAndDispatchDoesNotEvenConstructAPacket() throws Exception {
        CFNConfig.NODE.rendering.energyWarningIcons = false;
        var send = EnergyMachineManager.class.getDeclaredMethod("sendWarningSnapshot",
            net.minecraft.entity.player.EntityPlayerMP.class, String.class, long.class, LongCollection.class);
        send.setAccessible(true);
        // These values would be rejected by the packet constructor if the final switch check were missing.
        send.invoke(manager, null, "", 1L, null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void settlementRetainsOnlyObservedReceiversAndIgnoresDetachmentDuringEndCallbacks() throws Exception {
        var observers = (WarningObserverIndex) field("warningObservers");
        var warnings = (Object2ObjectOpenHashMap<String, LongSet>) field("warningPositionsScratch");
        var candidates = (ObjectArrayList<?>) field("observedReceivers");
        var epoch = EnergyMachineManager.class.getDeclaredField("interactionEpoch");
        var prepare = EnergyMachineManager.class.getDeclaredMethod("prepareAccountWarnings");
        var settle = EnergyMachineManager.class.getDeclaredMethod("settleAccountWarnings");
        epoch.setAccessible(true);
        prepare.setAccessible(true);
        settle.setAccessible(true);
        Grid grid = new Grid(UUID.randomUUID());
        var near = new MachineFixture(1, RECEIVE, false);
        var detached = new MachineFixture(2, RECEIVE, false);
        var far = new MachineFixture(3200, RECEIVE, false);
        String dimension = "legacy:0";
        observers.update(UUID.randomUUID(), dimension, 0, 0);
        try {
            for (var machine : new MachineFixture[]{near, detached, far}) {
                machine.attach(grid, 0);
                machine.slot.configure(grid, machine.binding.account(), machine.policy, null, grid.getInteraction(),
                    RECEIVE, 0, EnergyHandlerRuntime.FailureContext.UNKNOWN, dimension);
            }
            for (int tick = 1; tick <= 2; ++tick) {
                warnings.clear();
                epoch.setLong(manager, tick);
                MachineFixture.INDEX.beginServerTick(tick);
                try {
                    prepare.invoke(manager);
                    assertEquals(tick == 1 ? 2 : 1, candidates.size());
                } finally {
                    MachineFixture.INDEX.endServerTick(tick);
                }
                if (tick == 1) detached.slot.detachGrid();
                settle.invoke(manager);
                assertEquals(new LongOpenHashSet(new long[]{near.pos.toLong()}), warnings.get(dimension));
                assertEquals(1, near.queries);
                assertEquals(1, detached.queries);
                assertEquals(0, far.queries);
                candidates.clear();
                near.timer = 2; // The second check uses the previous warning during backoff.
            }
        } finally {
            MachineFixture.INDEX.onServerStop();
        }
    }

    @Test
    void packedCoordinatesMatchMinecraftAtSignedBoundariesAndRandomPositions() {
        long[] limits = {Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE, 1L << 37, 1L << 25, 1L << 38};
        for (long packed : limits) checkCoordinates(packed);
        var random = new java.util.Random(1122);
        for (int i = 0; i < 4096; ++i) checkCoordinates(random.nextLong());
    }

    private static void checkCoordinates(long packed) {
        BlockPos pos = BlockPos.fromLong(packed);
        assertEquals(pos.getX(), ChunkCoordUtils.blockX(packed));
        assertEquals(pos.getY(), ChunkCoordUtils.blockY(packed));
        assertEquals(pos.getZ(), ChunkCoordUtils.blockZ(packed));
        assertEquals(ChunkCoordUtils.mergeChunkCoords(pos), ChunkCoordUtils.chunkOf(packed));
    }

    @Test
    void separatedObserverWindowsMatchFullDistanceTestsAcrossMotionAndDimensionChanges() {
        var observers = new WarningObserverIndex(3);
        UUID[] players = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        var online = new ObjectOpenHashSet<UUID>();
        var positions = new LongOpenHashSet();
        for (int i = 0; i < players.length; ++i) {
            online.add(players[i]);
            int center = 256 * (i - 2);
            observers.update(players[i], "d", center >> 4, -1);
            for (int x = -48; x <= 63; ++x) {
                positions.add(new BlockPos(center + x, 64, -1).toLong());
                positions.add(new BlockPos(center + x, 113, -1).toLong());
            }
        }
        observers.preparePositions("d", positions);
        assertEquals(196, observers.chunks().get("d").size());
        for (int i = 0; i < players.length; ++i) {
            for (double offset : new double[]{0, .5D, 15.5D, 15.999D}) {
                double x = 256 * (i - 2) + offset;
                var candidates = observers.candidates("d", positions, (int) Math.floor(x) >> 4, -1);
                assertTrue(candidates.size() < positions.size());
                assertEquals(candidates.size(), new LongOpenHashSet(candidates).size());
                assertEquals(visible(positions, x), visible(candidates, x));
            }
        }
        // A new snapshot must replace old buckets even when its size has not changed.
        positions.remove(new BlockPos(0, 64, -1).toLong());
        positions.add(new BlockPos(0, 65, -1).toLong());
        observers.preparePositions("d", positions);
        assertEquals(visible(positions, .5D), visible(observers.candidates("d", positions, 0, -1), .5D));
        observers.update(players[0], "other", 0, -1);
        observers.update(players[1], "d", 0, -1);
        online.remove(players[3]);
        observers.retainPlayers(online);
        assertEquals(49, observers.chunks().get("other").size());
        assertEquals(49, observers.chunks().get("d").size());
        observers.preparePositions("d", positions);
        assertSame(positions, observers.candidates("d", positions, 0, -1));
        observers.retainPlayers(java.util.Collections.emptySet());
        assertTrue(observers.chunks().isEmpty());
    }

    private static LongSet visible(LongCollection positions, double x) {
        var result = new LongOpenHashSet();
        for (var it = positions.iterator(); it.hasNext(); ) {
            long packed = it.nextLong();
            BlockPos pos = BlockPos.fromLong(packed);
            double dx = pos.getX() + .5D - x;
            double dy = pos.getY() + 1.25D - 65.25D;
            if (dx * dx + dy * dy <= 48 * 48) result.add(packed);
        }
        return result;
    }

    @Test
    void snapshotComparisonIgnoresTraversalOrderButPreservesRetriesRemovalsAndExpiry() {
        long[] nanos = {0L};
        var sync = new WarningSnapshotSynchronizer(60, () -> nanos[0]);
        var id = UUID.randomUUID();
        var revisions = new LongArrayList();
        var last = new LongOpenHashSet();
        WarningSnapshotSynchronizer.SnapshotSink sink = (dimension, revision, visible) -> {
            revisions.add(revision);
            last.clear();
            last.addAll(visible);
        };
        var initial = new LongArrayList(new long[]{7, 11, 22});
        sync.synchronize(id, "d", 20, initial, p -> true, sink);
        sync.synchronize(id, "d", 40, new LongOpenHashSet(new long[]{22, 7, 11}), p -> true, sink);
        assertEquals(1, revisions.size());
        var changed = new LongArrayList(new long[]{7, 13, 22});
        assertThrows(IllegalStateException.class, () -> sync.synchronize(id, "d", 60, changed, p -> true,
            (dimension, revision, visible) -> { throw new IllegalStateException("send failed"); }));
        sync.synchronize(id, "d", 80, changed, p -> true, sink);
        assertEquals(new LongOpenHashSet(changed), last);
        nanos[0] = 3_000_000_000L;
        sync.synchronize(id, "d", 100, changed, p -> true, sink);
        sync.synchronize(id, "d", 120, changed, p -> p != 13L, sink);
        sync.synchronize(id, "d", 140, changed, p -> false, sink);
        assertTrue(last.isEmpty());
        sync.synchronize(id, "d", 200, changed, p -> false, sink);
        sync.synchronize(id, "other", 220, initial, p -> false, sink);
        sync.synchronize(id, "d", 240, changed, p -> false, sink);
        assertArrayEquals(new long[]{1, 3, 4, 5, 6, 1, 7}, revisions.toLongArray());
    }

    private Object field(String name) throws Exception {
        var field = EnergyMachineManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(manager);
    }
}
