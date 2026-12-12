package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.IEnergyHandler.EnergyType;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.network.nodes.HubNode;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class EnergyIndexRecoveryTest {
    @Test
    void restoredEndHubCanJoinAndLeaveBeforeItsWorldLoads() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("dim", 1);
        HubNode hub = new HubNode(tag);
        Grid grid = new Grid(UUID.randomUUID());
        UUID channel = UUID.randomUUID();
        MachineBindingIndex bindings = MachineBindingIndex.INSTANCE;
        try {
            hub.setChannelId(channel);
            hub.setGrid(grid);
            grid.setHubNode(hub);
            hub.setActive(true);
            bindings.beginServerTick(1);
            bindings.endServerTick(1);
            assertEquals(channel, grid.getParticipantIndex().channelId());
            hub.setActive(false);
            bindings.beginServerTick(2);
            bindings.endServerTick(2);
            assertNull(grid.getParticipantIndex().channelId());
        } finally {
            bindings.onServerStop();
        }
    }

    @Test
    void pruningColdChunksDropsOnlyTheirPendingTransitions() {
        MachineChunkResidencyIndex<MachineChunkResidencyIndex.PositionRecord> index =
            new MachineChunkResidencyIndex<>();
        for (int dim = 0; dim < 2; dim++) {
            index.put(dim, 1L, () -> 1L);
            index.put(dim, 2L, () -> 2L);
            index.markLoaded(dim, 1L);
            index.markLoaded(dim, 2L);
        }
        index.removeIf(record -> record.packedPosition() == 1L);
        java.util.List<Integer> loaded = new java.util.ArrayList<>();
        index.tick(new MachineChunkResidencyIndex.TransitionSink<MachineChunkResidencyIndex.PositionRecord>() {
            public void dehydrateUnloaded(int dim, long chunk,
                    java.util.List<MachineChunkResidencyIndex.PositionRecord> records) {
                fail("Unexpected unload");
            }

            public boolean reconcileLoaded(int dim, long chunk, MachineChunkResidencyIndex.PositionRecord record) {
                assertEquals(2L, chunk);
                loaded.add(dim);
                return true;
            }
        });
        java.util.Collections.sort(loaded);
        assertEquals(java.util.Arrays.asList(0, 1), loaded);
        index.removeIf(record -> true);
        assertNull(index.get(1, 2L, 2L));
    }

    @Test
    void reloadBeforeNextTickRetiresOldMachinesEvenAtTheSameCoordinates() {
        MachineChunkResidencyIndex<MachineChunkResidencyIndex.PositionRecord> index =
            new MachineChunkResidencyIndex<>();
        java.util.List<String> calls = new java.util.ArrayList<>();
        MachineChunkResidencyIndex.TransitionSink<MachineChunkResidencyIndex.PositionRecord> sink =
            new MachineChunkResidencyIndex.TransitionSink<MachineChunkResidencyIndex.PositionRecord>() {
                public void dehydrateUnloaded(int dim, long chunk,
                        java.util.List<MachineChunkResidencyIndex.PositionRecord> records) {
                    calls.add("remove " + dim);
                }

                public boolean reconcileLoaded(int dim, long chunk, MachineChunkResidencyIndex.PositionRecord record) {
                    calls.add("load " + dim);
                    return true;
                }
            };
        for (int dim = 0; dim <= 1; dim++) {
            index.markLoaded(dim, 0);
            index.put(dim, 0, () -> 42L);
        }
        index.markUnloaded(1, 0);
        index.markLoaded(1, 0);
        index.tick(sink);
        index.tick(sink);
        assertEquals(java.util.Arrays.asList("remove 1", "load 1"), calls);
        calls.clear();
        index.clearDimensionResidency(0);
        index.markLoaded(0, 0);
        index.tick(sink);
        assertEquals(java.util.Arrays.asList("remove 0", "load 0"), calls);
    }

    @Test
    void reloadKeepsNewReadyEventAndRejectsStaleWorkAtTheSamePosition() {
        MachineLifecyclePositionIndex<Object> index = new MachineLifecyclePositionIndex<>();
        Object oldMachine = new Object();
        Object newMachine = new Object();
        var ready = MachineLifecyclePositionIndex.Action.READY;
        long otherDimension = index.submit(0, 42L, oldMachine, ready);
        long stale = index.submit(1, 42L, oldMachine, ready);
        index.releaseChunk(1, MachineLifecyclePositionIndex.chunkOf(42L));
        long current = index.submit(1, 42L, newMachine, ready);
        assertEquals(-1L, index.submit(1, 42L, newMachine, MachineLifecyclePositionIndex.Action.DISCOVERED));
        assertEquals(-1L, index.submit(1, 42L, oldMachine, MachineLifecyclePositionIndex.Action.INVALIDATE));
        assertFalse(index.isCurrent(1, 42L, oldMachine, stale, ready));
        assertTrue(index.isCurrent(1, 42L, newMachine, current, ready));
        assertTrue(index.isCurrent(0, 42L, oldMachine, otherDimension, ready));
    }

    @Test
    void topologyChangesAreNotDiscardedAsDuplicateDiscovery() {
        MachineLifecyclePositionIndex<Object> index = new MachineLifecyclePositionIndex<>();
        Object machine = new Object();
        long generation = index.submit(0, 42L, machine, MachineLifecyclePositionIndex.Action.DISCOVERED);
        index.markApplied(0, 42L, machine, generation, MachineLifecyclePositionIndex.Action.DISCOVERED);
        assertEquals(-1, index.submit(0, 42L, machine, MachineLifecyclePositionIndex.Action.DISCOVERED));
        assertTrue(index.submit(0, 42L, machine, MachineLifecyclePositionIndex.Action.TOPOLOGY_CHANGED) > 0);
    }

    @Test
    void unloadReleasesDeferredAndAppliedMachineIdentitiesOnlyInItsChunk() throws Exception {
        MachineLifecyclePositionIndex<Object> index = new MachineLifecyclePositionIndex<>();
        Object machine = new Object();
        long first = pack(-17, 64, -1), neighbor = pack(-16, 64, -1);
        long generation = index.submit(0, first, machine, MachineLifecyclePositionIndex.Action.DISCOVERED);
        index.markDeferred(0, first, machine, generation, MachineLifecyclePositionIndex.Action.DISCOVERED);
        index.submit(0, neighbor, new Object(), MachineLifecyclePositionIndex.Action.READY);
        index.submit(1, first, new Object(), MachineLifecyclePositionIndex.Action.READY);
        assertEquals((-2L << 32) | 0xffffffffL, MachineLifecyclePositionIndex.chunkOf(first));
        index.releaseChunk(0, MachineLifecyclePositionIndex.chunkOf(first));
        assertEquals(2, index.size());
        index.releaseDimension(0);
        assertEquals(1, index.size());
        index.releaseDimension(1);
        assertEquals(0, index.size());
    }

    @Test
    void facesKeepStructuralRolesAndUseAnotherUsableFaceWithoutAddingAliases() {
        EnergyFaceSelector<Box> selector = new EnergyFaceSelector<>(box -> box.output, box -> box.input,
            box -> box.extract, box -> box.receive);
        Box first = new Box(), second = new Box();
        first.input = second.input = true;
        second.receive = 100;
        selector.add(first);
        selector.add(second);
        selector.add(second);
        assertEquals(EnergyType.RECEIVE, selector.role());
        assertEquals(100, selector.budget(true));
        assertSame(second, selector.receiver());
        second.receive = 0;
        assertEquals(0, selector.budget(true));
        assertEquals(EnergyType.RECEIVE, selector.role());
        first.output = true;
        first.extract = 50;
        assertEquals(EnergyType.STORAGE, selector.role());
        assertEquals(50, selector.budget(false));
        selector.clear();
        assertEquals(EnergyType.INVALID, selector.role());
    }

    @Test
    void integerJoulesNeverRoundAnOddFeRequestIntoUnaccountedEnergy() {
        assertEquals(0, MekanismLongEnergyConversion.toJoules(1));
        assertEquals(5, MekanismLongEnergyConversion.toJoules(2));
        assertEquals(5, MekanismLongEnergyConversion.toJoules(3));
        assertEquals(0, MekanismLongEnergyConversion.toFe(4));
        assertEquals(2, MekanismLongEnergyConversion.toFe(5));
        long max = MekanismLongEnergyConversion.toJoules(Long.MAX_VALUE);
        assertTrue(max > 0);
        assertEquals(0, max % 5);
        assertEquals(MekanismLongEnergyConversion.MAX_FE, MekanismLongEnergyConversion.toFe(max));
    }

    private static long pack(int x, int y, int z) throws Exception {

        return ((x & 0x3ffffffL) << 38) | ((y & 0xfffL) << 26) | (z & 0x3ffffffL);

    }

    private static final class Box {
        boolean input, output;
        long extract, receive;
    }
}
