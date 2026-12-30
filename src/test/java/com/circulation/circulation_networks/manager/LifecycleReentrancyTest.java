package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.hub.PermissionMode;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.network.nodes.HubNode;
import com.circulation.circulation_networks.pocket.PocketNodeRecord;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LifecycleReentrancyTest {
    private static PocketNodeRecord host(int x) {
        return new PocketNodeRecord(0, new BlockPos(x, 64, 0), null, null, null, null);
    }

    @Test void nestedChunkActivationVisitsEachLiveRecordOnceAndPreservesOuterTraversal() {
        PocketNodePendingIndex pending = new PocketNodePendingIndex();
        PocketNodeRecord first = host(1), second = host(2), distant = host(128);
        pending.put(first);
        pending.put(second);
        pending.put(distant);
        IntArrayList seen = new IntArrayList();
        pending.retryChunk(0, ChunkCoordUtils.mergeChunkCoords(first.pos()), record -> {
            seen.add(record.pos().getX());
            pending.retryChunk(0, ChunkCoordUtils.mergeChunkCoords(distant.pos()), other -> seen.add(other.pos().getX()));
            pending.retryChunk(0, ChunkCoordUtils.mergeChunkCoords(first.pos()), other -> seen.add(other.pos().getX()));
        });
        assertEquals(3, seen.size());
        assertTrue(seen.contains(1) && seen.contains(2) && seen.contains(128));
        pending.retryLoaded(record -> true, record -> seen.add(record.pos().getX()));
        assertEquals(6, seen.size());
    }

    @Test void aRemovedRecordCannotActivateFromAnOlderRetryBatch() {
        PocketNodePendingIndex pending = new PocketNodePendingIndex();
        PocketNodeRecord a = host(1), b = host(2);
        pending.put(a);
        pending.put(b);
        IntArrayList seen = new IntArrayList();
        pending.retryLoaded(record -> true, record -> {
            seen.add(record.pos().getX());
            pending.remove(0, (record == a ? b : a).pos().toLong());
        });
        assertEquals(1, seen.size());
    }

    @Test void structuralChangesWaitForOutermostCallbackAndRetainEventOrder() {
        NetworkManager network = NetworkManager.INSTANCE;
        IntArrayList events = new IntArrayList();
        network.beginCallbacks();
        try {
            network.deferMutation(() -> {
                events.add(1);
                network.beginCallbacks();
                try { network.deferMutation(() -> events.add(3)); }
                finally { network.endCallbacks(); }
            });
            network.beginCallbacks();
            try { network.deferMutation(() -> events.add(2)); }
            finally { network.endCallbacks(); }
            assertTrue(events.isEmpty());
        } finally {
            network.endCallbacks();
        }
        assertArrayEquals(new int[]{1, 2, 3}, events.toIntArray());
        assertFalse(network.deferringMutations());
    }

    @Test void aRetainedChannelViewTracksGridMigrationDeactivationRejoinAndDeletion() throws Exception {
        HubChannelManager channels = HubChannelManager.INSTANCE;
        MachineBindingIndex bindings = MachineBindingIndex.INSTANCE;
        var loaded = HubChannelManager.class.getDeclaredField("loaded");
        loaded.setAccessible(true);
        loaded.setBoolean(channels, true);
        try {
            UUID owner = UUID.randomUUID();
            Grid first = new Grid(UUID.randomUUID()), second = new Grid(UUID.randomUUID());
            NBTTagCompound data = new NBTTagCompound();
            data.setInteger("dim", 0);
            data.setLong("pos", new BlockPos(12, 60, 0).toLong());
            HubNode hub = new HubNode(data);
            first.setHubNode(hub);
            hub.setActive(true);
            hub.setGrid(first);
            assertTrue(channels.createChannel(hub, owner, "active", PermissionMode.PUBLIC));
            bindings.commitPendingUpdates();
            UUID id = hub.getChannelId();
            var grids = channels.getChannelGrids(id);
            assertTrue(grids.contains(first));
            assertThrows(UnsupportedOperationException.class, grids::clear);
            assertThrows(UnsupportedOperationException.class, () -> grids.remove(first));
            assertThrows(UnsupportedOperationException.class, () -> grids.add(second));
            var members = grids.iterator();
            assertSame(first, members.next());
            assertThrows(UnsupportedOperationException.class, members::remove);
            assertEquals(id, first.getParticipantIndex().channelId());

            first.setHubNode(null);
            second.setHubNode(hub);
            hub.setGrid(second);
            bindings.commitPendingUpdates();
            assertFalse(grids.contains(first));
            assertTrue(grids.contains(second));
            assertSame(grids, channels.getChannelGrids(id));
            assertNull(first.getParticipantIndex().channelId());
            assertEquals(id, second.getParticipantIndex().channelId());

            hub.setActive(false);
            bindings.commitPendingUpdates();
            assertTrue(grids.isEmpty());
            assertNull(second.getParticipantIndex().channelId());
            hub.setGrid(second);
            hub.setActive(true);
            bindings.commitPendingUpdates();
            assertTrue(grids.contains(second));
            assertEquals(id, second.getParticipantIndex().channelId());

            assertTrue(channels.deleteChannel(hub, owner));
            bindings.commitPendingUpdates();
            assertTrue(grids.isEmpty());
            assertTrue(channels.getChannelGrids(id).isEmpty());
            assertNull(second.getParticipantIndex().channelId());
        } finally {
            channels.onServerStop();
            bindings.onServerStop();
            NetworkManager.INSTANCE.onServerStop();
            DatPersistenceScheduler.INSTANCE.reset();
        }
    }
}
