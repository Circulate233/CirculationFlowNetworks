package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.node.IEnergySupplyNode;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.Loader;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.circulation.circulation_networks.manager.DatPersistenceScheduler.Target.HUB_CHANNEL;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DatPersistenceTest {
    private final File file = new File("cfn-save-test-" + UUID.randomUUID() + ".dat").getAbsoluteFile();

    private static NBTTagCompound data(int version) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("version", version);
        return tag;
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
    }

    @Test void freezesNestedTagsAndCoalescesPendingVersionsWhileOlderWriteIsRunning() {
        Thread owner = Thread.currentThread();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        IntArrayList observed = new IntArrayList();
        AtomicReference<Thread> writer = new AtomicReference<>();
        DatPersistenceScheduler saves = new DatPersistenceScheduler((target, snapshot) -> {
            assertNotSame(owner, Thread.currentThread());
            if (writer.get() == null) writer.set(Thread.currentThread());
            assertSame(writer.get(), Thread.currentThread());
            entered.countDown();
            await(resume);
            observed.add(snapshot.getCompoundTag("child").getInteger("version"));
        });
        try {
            NBTTagCompound root = new NBTTagCompound();
            NBTTagCompound child = data(1);
            root.setTag("child", child);
            saves.markDirty(HUB_CHANNEL);
            saves.save(HUB_CHANNEL, saves.revision(HUB_CHANNEL), file, root);
            await(entered);
            for (int i = 2; i <= 9; ++i) {
                child.setInteger("version", i);
                saves.markDirty(HUB_CHANNEL);
                saves.save(HUB_CHANNEL, saves.revision(HUB_CHANNEL), file, root);
            }
            child.setInteger("version", 10);
            saves.markDirty(HUB_CHANNEL);
        } finally {
            resume.countDown();
            assertTrue(saves.finishWrites());
        }
        assertArrayEquals(new int[]{1, 9}, observed.toIntArray());
        assertTrue(saves.dirty(HUB_CHANNEL));
        assertFalse(writer.get().isAlive());
        saves.reset();
        assertFalse(saves.dirty(HUB_CHANNEL));
    }

    @Test void retirementSupersedesQueuedSaveAndWaitsForRunningSave() {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        IntArrayList observed = new IntArrayList();
        DatPersistenceScheduler saves = new DatPersistenceScheduler((target, snapshot) -> {
            entered.countDown();
            await(resume);
            observed.add(snapshot == null ? -1 : snapshot.getInteger("version"));
        });
        UUID grid = UUID.randomUUID();
        try {
            saves.saveGrid(grid, 1, file, data(1));
            await(entered);
            saves.saveGrid(grid, 2, file, data(2));
            saves.retireGrid(file);
        } finally {
            resume.countDown();
            assertTrue(saves.finishWrites());
        }
        assertArrayEquals(new int[]{1, -1}, observed.toIntArray());
    }

    @Test void stopRetriesTransientIoAndRestoresCallerInterruptStatus() {
        AtomicInteger calls = new AtomicInteger();
        DatPersistenceScheduler saves = new DatPersistenceScheduler((target, snapshot) -> {
            if (calls.incrementAndGet() == 1) throw new IOException("transient write failure");
        });
        saves.markDirty(HUB_CHANNEL);
        saves.save(HUB_CHANNEL, saves.revision(HUB_CHANNEL), file, data(1));
        try {
            Thread.currentThread().interrupt();
            assertTrue(saves.finishWrites());
            assertTrue(Thread.interrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals(2, calls.get());
        assertFalse(saves.dirty(HUB_CHANNEL));
    }

    @Test void permanentWriteFailureIsReportedAndNeverAcknowledged() {
        AtomicInteger calls = new AtomicInteger();
        DatPersistenceScheduler saves = new DatPersistenceScheduler((target, snapshot) -> {
            calls.incrementAndGet();
            throw new IOException("unavailable disk");
        });
        saves.markDirty(HUB_CHANNEL);
        saves.save(HUB_CHANNEL, saves.revision(HUB_CHANNEL), file, data(1));
        assertFalse(saves.finishWrites());
        assertTrue(saves.dirty(HUB_CHANNEL));
        assertEquals(2, calls.get());
        saves.reset();
    }

    @Test void legacyNbtLoadsAfterReplacementAndCorruptCurrentFileRecoversFromBackup() throws Exception {
        Path path = file.toPath();
        try {
            CompressedStreamTools.write(data(71), file);
            DatFileStore.write(file, data(72));
            assertEquals(72, CompressedStreamTools.read(file).getInteger("version"));
            assertEquals(71, CompressedStreamTools.read(new File(path + ".bak")).getInteger("version"));
            Files.write(path, new byte[]{10, 0, 0, 3});
            assertEquals(71, DatFileStore.read(file, "test grid").getInteger("version"));
            assertEquals(71, CompressedStreamTools.read(file).getInteger("version"));
        } finally {
            DatFileStore.write(file, null);
        }
        assertFalse(file.exists());
        assertFalse(new File(path + ".bak").exists());
        assertFalse(new File(path + ".pending").exists());
    }

    @Test void interruptedFirstSaveIsDiscoverableAndRetiredGridNeverResurrects() throws Exception {
        File pending = new File(file + ".pending");
        File backup = new File(file + ".bak");
        try {
            CompressedStreamTools.write(data(3), backup);
            CompressedStreamTools.write(data(4), pending);
            DatFileStore.recoverMissing(file.getParentFile());
            assertEquals(4, CompressedStreamTools.read(file).getInteger("version"));
            assertFalse(pending.exists());
        } finally {
            DatFileStore.write(file, null);
        }
        DatFileStore.recoverMissing(file.getParentFile());
        assertFalse(file.exists());
        assertFalse(backup.exists());
    }

    @Test void lastSnapshotIsRepeatedIfSerializationItselfDirtiesThatGrid() throws Exception {
        var saves = DatPersistenceScheduler.INSTANCE;
        var networks = NetworkManager.INSTANCE;
        var folder = NetworkManager.class.getDeclaredField("saveFile");
        folder.setAccessible(true);
        Object original = folder.get(null);
        UUID id = UUID.randomUUID();
        File path = new File(file.getParentFile(), id + ".dat");
        var grid = mock(IGrid.class);
        when(grid.getId()).thenReturn(id);
        AtomicInteger captures = new AtomicInteger();
        when(grid.serialize()).thenAnswer(call -> {
            int version = captures.incrementAndGet();
            assertTrue(networks.deferringMutations());
            if (version == 1) networks.markGridDirty(grid);
            if (version == 2) networks.deferMutation(() -> networks.markGridDirty(grid));
            return data(version);
        });
        try {
            saves.reset();
            folder.set(null, file.getParentFile());
            networks.markGridDirty(grid);
            assertTrue(saves.saveAndStop());
            assertFalse(networks.deferringMutations());
            assertEquals(3, captures.get());
            assertEquals(3, CompressedStreamTools.read(path).getInteger("version"));
            assertThrows(IllegalStateException.class, () -> saves.retireGrid(path));
        } finally {
            networks.onServerStop();
            folder.set(null, original);
            saves.reset();
            DatFileStore.write(path, null);
        }
    }

    @Test void closedSessionRejectsWritesAndNextSessionStartsWithFreshRevisions() {
        AtomicInteger calls = new AtomicInteger();
        var saves = new DatPersistenceScheduler((target, snapshot) -> calls.incrementAndGet());
        saves.markDirty(HUB_CHANNEL);
        saves.save(HUB_CHANNEL, saves.revision(HUB_CHANNEL), file, data(1));
        saves.closeSession();
        assertEquals(1, calls.get());
        saves.markDirty(HUB_CHANNEL);
        assertThrows(IllegalStateException.class, () -> saves.save(HUB_CHANNEL, 2, file, data(2)));
        saves.reset();
        assertEquals(0, saves.revision(HUB_CHANNEL));
        saves.markDirty(HUB_CHANNEL);
        saves.save(HUB_CHANNEL, 1, file, data(3));
        assertTrue(saves.finishWrites());
        assertEquals(2, calls.get());
        assertFalse(saves.dirty(HUB_CHANNEL));
    }

    @Test void unavailableOrConflictingNodesLeaveTheFileAndAllIndexesUntouched() throws Exception {
        var saves = DatPersistenceScheduler.INSTANCE;
        var networks = NetworkManager.INSTANCE;
        var folder = NetworkManager.class.getDeclaredField("saveFile");
        folder.setAccessible(true);
        Object original = folder.get(null);
        var tracking = MachineBindingIndex.class.getDeclaredField("nodes");
        tracking.setAccessible(true);
        var tracked = (java.util.Map<?, ?>) tracking.get(MachineBindingIndex.INSTANCE);
        NBTTagCompound grid = new NBTTagCompound();
        grid.setUniqueId("id", UUID.randomUUID());
        grid.setInteger("dim", 0);
        NBTTagList nodes = new NBTTagList();
        grid.setTag("nodes", nodes);
        NBTTagCompound first = new NBTTagCompound();
        first.setInteger("dim", 0);
        first.setString("type", "relay_node");
        first.setLong("pos", 3L);
        nodes.appendTag(first);
        NBTTagCompound second = first.copy();
        nodes.appendTag(second);
        int before = tracked.size();
        try {
            for (int scenario = 0; scenario < 3; ++scenario) {
                if (scenario == 1) {
                    second.setLong("pos", 4L);
                    second.setString("type", "missing.optional.node");
                } else if (scenario == 2) {
                    second.setString("type", "relay_node");
                    second.setInteger("dim", -1);
                }
                saves.reset();
                folder.set(null, file.getParentFile());
                CompressedStreamTools.write(grid, file);
                networks.initGrid();
                assertTrue(networks.getAllGrids().isEmpty());
                assertTrue(networks.getActiveNodes().isEmpty());
                assertEquals(before, tracked.size());
                assertTrue(saves.saveAndStop());
                assertEquals(grid, CompressedStreamTools.read(file));
                networks.onServerStop();
            }
        } finally {
            networks.onServerStop();
            MachineBindingIndex.INSTANCE.onServerStop();
            folder.set(null, original);
            saves.reset();
            DatFileStore.write(file, null);
        }
    }

    @Test void finalSerializerCanChangeTopologyWithoutReopeningTheMachineSession() throws Exception {
        var mod = new CirculationFlowNetworks();
        var networks = NetworkManager.INSTANCE;
        var folder = NetworkManager.class.getDeclaredField("saveFile");
        folder.setAccessible(true);
        Object previousDirectory = folder.get(null);
        var tracking = MachineBindingIndex.class.getDeclaredField("nodes");
        tracking.setAccessible(true);
        var indexed = (java.util.Map<?, ?>) tracking.get(MachineBindingIndex.INSTANCE);
        var loader = Loader.instance();
        var mods = Loader.class.getDeclaredField("namedMods");
        mods.setAccessible(true);
        Object previousMods = mods.get(loader);
        UUID id = UUID.randomUUID();
        File path = new File(file.getParentFile(), id + ".dat");
        var grid = mock(IGrid.class);
        var supply = mock(IEnergySupplyNode.class);
        when(grid.getId()).thenReturn(id);
        when(supply.getPos()).thenReturn(BlockPos.ORIGIN);
        when(supply.isActive()).thenReturn(true);
        AtomicInteger versions = new AtomicInteger();
        when(grid.serialize()).thenAnswer(call -> {
            assertTrue(CirculationFlowNetworks.isStopping());
            int version = versions.incrementAndGet();
            if (version == 1) networks.deferMutation(() -> {
                MachineBindingIndex.INSTANCE.onNodeGridChanged(supply, null, grid);
                EnergyMachineManager.INSTANCE.addNode(supply);
                networks.markGridDirty(grid);
            });
            return data(version);
        });
        try {
            mods.set(loader, java.util.Collections.emptyMap());
            mod.serverAboutToStart(null);
            folder.set(null, file.getParentFile());
            networks.markGridDirty(grid);
            mod.serverStopping(null);
            mod.serverStopped(null);
            assertEquals(2, versions.get());
            assertEquals(2, CompressedStreamTools.read(path).getInteger("version"));
            assertFalse(indexed.containsKey(supply));
            assertEquals(0, RoutingIndex.INSTANCE.size());
            mod.serverAboutToStart(null);
            MachineBindingIndex.INSTANCE.onNodeGridChanged(supply, null, grid);
            assertTrue(indexed.containsKey(supply));
        } finally {
            mods.set(loader, previousMods);
            if (CirculationFlowNetworks.isStopping()) mod.serverAboutToStart(null);
            EnergyMachineManager.INSTANCE.onServerStop();
            networks.onServerStop();
            folder.set(null, previousDirectory);
            DatPersistenceScheduler.INSTANCE.reset();
            DatFileStore.write(path, null);
        }
    }
}
