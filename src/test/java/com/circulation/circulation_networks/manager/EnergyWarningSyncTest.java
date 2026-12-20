package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CFNConfig;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.UUID;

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
        var revisions = new ArrayList<Long>();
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
        assertEquals(java.util.Arrays.asList(1L, 1L), revisions);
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

    private Object field(String name) throws Exception {
        var field = EnergyMachineManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(manager);
    }
}
