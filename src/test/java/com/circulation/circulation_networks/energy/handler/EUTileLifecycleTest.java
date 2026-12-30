package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.energy.manager.EUHandlerManager;
import com.circulation.circulation_networks.manager.EnergyMachineManager;
import ic2.api.energy.EnergyNet;
import ic2.api.energy.IEnergyNet;
import ic2.api.energy.event.EnergyTileLoadEvent;
import ic2.api.energy.event.EnergyTileUnloadEvent;
import ic2.api.energy.tile.IEnergyTile;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.event.world.WorldEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EUTileLifecycleTest {
    private final EUHandlerManager manager = EUHandlerManager.INSTANCE;
    private final IEnergyNet previousNet = EnergyNet.instance;
    private final IEnergyNet net = mock(IEnergyNet.class);
    private final WorldServer world = mock(WorldServer.class);
    private final IEnergyTile tile = mock(IEnergyTile.class);
    private final ObjectArrayList<Runnable> jobs = new ObjectArrayList<>();
    private final BlockPos pos = new BlockPos(-17, 79, -35);
    private Int2ObjectMap<WorldServer> worlds;
    private WorldServer previous;
    private Reference2ObjectMap<World, Long2ObjectMap<?>> inbox;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        var provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, mock(WorldProvider.class));
        var field = DimensionManager.class.getDeclaredField("worlds");
        field.setAccessible(true);
        worlds = (Int2ObjectMap<WorldServer>) field.get(null);
        previous = worlds.put(0, world);
        var positions = EnergyMachineManager.class.getDeclaredField("positionLifecycleInbox");
        positions.setAccessible(true);
        inbox = (Reference2ObjectMap<World, Long2ObjectMap<?>>) positions.get(EnergyMachineManager.INSTANCE);
        Thread server = Thread.currentThread();
        when(world.isCallingFromMinecraftThread()).thenAnswer(call -> Thread.currentThread() == server);
        doAnswer(call -> { jobs.add((Runnable) call.getArgument(0)); return null; })
            .when(world).addScheduledTask(any(Runnable.class));
        EnergyNet.instance = net;
        when(net.getWorld(any())).thenReturn(world);
        when(net.getPos(any())).thenReturn(pos);
    }

    @AfterEach void restore() {
        EnergyNet.instance = previousNet;
        manager.onServerStop();
        EnergyMachineManager.INSTANCE.onServerStop();
        if (previous != null) worlds.put(0, previous);
        else worlds.remove(0);
    }

    private Object ownerAt(BlockPos position) throws Exception {
        var notice = inbox.get(world).get(position.toLong());
        assertNotNull(notice);
        var owner = notice.getClass().getDeclaredField("excluded");
        owner.setAccessible(true);
        return owner.get(notice);
    }

    @Test void removingOneOfTwoAliasesDoesNotInvalidateTheSharedPosition() throws Exception {
        var alias = mock(IEnergyTile.class);
        manager.onEnergyTileLoad(new EnergyTileLoadEvent(tile));
        manager.onEnergyTileLoad(new EnergyTileLoadEvent(tile));
        manager.onEnergyTileLoad(new EnergyTileLoadEvent(alias));
        assertNull(ownerAt(pos));
        inbox.clear();
        when(net.getPos(any())).thenThrow(new IllegalStateException("tile no longer locatable"));
        manager.onEnergyTileUnload(new EnergyTileUnloadEvent(tile));
        assertTrue(inbox.isEmpty());
        manager.onEnergyTileUnload(new EnergyTileUnloadEvent(alias));
        assertSame(manager, ownerAt(pos));
    }

    @Test void relocatingOneTileReleasesTheOldPositionAndAnnouncesTheNewOne() throws Exception {
        manager.onEnergyTileLoad(new EnergyTileLoadEvent(tile));
        BlockPos moved = pos.add(32, 0, 32);
        when(net.getPos(tile)).thenReturn(moved);
        manager.onEnergyTileLoad(new EnergyTileLoadEvent(tile));
        assertSame(manager, ownerAt(pos));
        assertNull(ownerAt(moved));
    }

    @Test void asyncEventsCannotQueryIc2OrOvertakeANewerBinding() throws Exception {
        var load = new EnergyTileLoadEvent(tile);
        var unload = new EnergyTileUnloadEvent(tile);
        clearInvocations(net);
        Thread background = new Thread(() -> {
            manager.onEnergyTileLoad(load);
            manager.onEnergyTileUnload(unload);
            manager.onEnergyTileLoad(load);
        });
        background.start();
        background.join(5000);
        assertFalse(background.isAlive());
        assertEquals(3, jobs.size());
        verifyNoInteractions(net);
        jobs.get(2).run();
        jobs.get(0).run();
        jobs.get(1).run();
        verify(net, times(1)).getPos(tile);
        assertNull(ownerAt(pos));
    }

    @Test void pendingTasksCannotCrossAWorldUnloadOrSessionClose() throws Exception {
        var load = new EnergyTileLoadEvent(tile);
        when(world.isCallingFromMinecraftThread()).thenReturn(false);
        manager.onEnergyTileLoad(load);
        manager.onWorldUnload(new WorldEvent.Unload(world));
        manager.onEnergyTileLoad(load);
        manager.onServerStop();
        manager.onEnergyTileLoad(load);
        jobs.get(0).run();
        jobs.get(1).run();
        assertTrue(inbox.isEmpty());
        jobs.get(2).run();
        assertNull(ownerAt(pos));
        verify(net, times(1)).getPos(tile);
    }
}
