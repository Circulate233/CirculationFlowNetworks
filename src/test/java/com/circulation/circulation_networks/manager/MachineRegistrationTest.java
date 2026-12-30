package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.ICirculationShielderBlockEntity;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.IMachineNodeBlockEntity;
import com.circulation.circulation_networks.api.node.IEnergySupplyNode;
import com.circulation.circulation_networks.api.node.IMachineNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.network.nodes.HubNode;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.DimensionManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MachineRegistrationTest {
    private final EnergyMachineManager manager = EnergyMachineManager.INSTANCE;
    private final Grid grid = new Grid(UUID.randomUUID());
    private final WorldServer world = mock(WorldServer.class);
    private final BlockPos pos = new BlockPos(1, 64, 1);

    private MachineRuntimeAccess machine;
    private IEnergyHandlerManager owner;
    private IEnergyHandler handler;

    @AfterEach
    void stop() {
        manager.onServerStop();
    }

    @BeforeEach
    void loadMachine() throws Exception {
        var provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, mock(WorldProvider.class));
        var chunks = mock(ChunkProviderServer.class);
        var chunk = mock(Chunk.class);
        when(world.getChunkProvider()).thenReturn(chunks);
        when(chunks.getLoadedChunk(0, 0)).thenReturn(chunk);
        var tile = mock(TileEntity.class, withSettings().extraInterfaces(MachineRuntimeAccess.class));
        when(chunk.getTileEntityMap()).thenReturn(Collections.singletonMap(pos, tile));
        when(world.getTileEntity(pos)).thenReturn(tile);
        machine = (MachineRuntimeAccess) tile;
        owner = mock(IEnergyHandlerManager.class);
        handler = mock(IEnergyHandler.class);
        when(owner.newBlockEntityInstance()).thenReturn(handler);
        when(handler.bindingPolicy()).thenReturn(HandlerBindingPolicy.DEFAULT);
        when(handler.getType(null)).thenReturn(IEnergyHandler.EnergyType.SEND);
        withRuntime(machine);
    }

    private void withRuntime(MachineRuntimeAccess machine) {
        when(machine.cfn_getWorld()).thenReturn(world);
        when(machine.cfn_getBlockPos()).thenReturn(pos);
        when(machine.cfn_getEnergyManager(null)).thenReturn(owner);
        int[] throttle = new int[2];
        when(machine.cfn_getEnergyThrottleTimer()).thenAnswer(call -> throttle[0]);
        when(machine.cfn_getEnergyLastThrottleTimer()).thenAnswer(call -> throttle[1]);
        doAnswer(call -> { throttle[0] = call.getArgument(0); return null; })
            .when(machine).cfn_setEnergyThrottleTimer(anyInt());
        doAnswer(call -> { throttle[1] = call.getArgument(0); return null; })
            .when(machine).cfn_setEnergyLastThrottleTimer(anyInt());
        var runtime = new AtomicReference<EnergyMachineManager.MachineState>();
        when(machine.cfn_getMachineState()).thenAnswer(call -> runtime.get());
        when(machine.cfn_removeMachineState()).thenAnswer(call -> runtime.getAndSet(null));
        doAnswer(call -> { runtime.set(call.getArgument(0)); return null; })
            .when(machine).cfn_installMachineState(any());
    }

    @Test
    void reloadWithoutAReplacementCannotLeaveTheOldMachineInTheChannel() throws Exception {
        // Some mod capabilities keep accepting energy even after their tile has left the world.
        when(handler.getType(null)).thenReturn(IEnergyHandler.EnergyType.RECEIVE);
        when(handler.hasReadOnlyLimits()).thenReturn(true);
        when(handler.getNumericType(any())).thenReturn(EnergyNumericType.BIG);
        when(handler.canReceiveBig(null)).thenAnswer(call -> EnergyAmount.obtain(80L));
        long[] transferred = new long[2];
        when(handler.receiveBig(any(), any())).thenAnswer(call -> {
            long accepted = ((EnergyAmount) call.getArgument(0)).asLongExact();
            transferred[1] += accepted;
            return EnergyAmount.obtain(accepted);
        });
        addSupply(2);
        UUID channel = UUID.randomUUID();
        RoutingIndex.INSTANCE.migrateGrid(grid, HubNode.EMPTY, channel);
        var members = RoutingIndex.INSTANCE.channel(channel);
        assertEquals(1, members.receive().size());
        manager.markChunkUnloaded(machine.cfn_getDimensionId(), 0, 0);
        manager.markChunkLoaded(machine.cfn_getDimensionId(), 0, 0);
        when(world.getTileEntity(pos)).thenReturn(null);
        var reconcile = EnergyMachineManager.class.getDeclaredMethod("reconcileMachineChunkResidency");
        reconcile.setAccessible(true);
        reconcile.invoke(manager);

        Grid other = new Grid(UUID.randomUUID());
        RoutingIndex.INSTANCE.migrateGrid(other, HubNode.EMPTY, channel);
        var sender = mock(IEnergyHandler.class);
        when(sender.bindingPolicy()).thenReturn(HandlerBindingPolicy.DEFAULT);
        when(sender.hasReadOnlyLimits()).thenReturn(true);
        when(sender.getNumericType(any())).thenReturn(EnergyNumericType.BIG);
        when(sender.canExtractBig(null)).thenAnswer(call -> EnergyAmount.obtain(80L));
        when(sender.extractBig(any(), any())).thenAnswer(call -> {
            long extracted = ((EnergyAmount) call.getArgument(0)).asLongExact();
            transferred[0] += extracted;
            return EnergyAmount.obtain(extracted);
        });
        var entity = mock(CFNBlockEntityEx.class);
        var bindings = MachineBindingIndex.INSTANCE;
        var account = bindings.bindBlockEntity(entity, sender, null).account();
        var slot = new EnergyMachineManager.MachineMembership(entity, 1L, new EnergyMachineManager.Interaction());
        slot.attachGridTracking(other, other.getInteraction());
        slot.configure(other, account, HandlerBindingPolicy.DEFAULT, null, other.getInteraction(),
            IEnergyHandler.EnergyType.SEND, 0, EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        try {
            bindings.beginServerTick(1);
            try {
                EnergyScheduler.transferEnergy(members.send(), members.receive(),
                    EnergyMachineManager.Status.INTERACTION, 1);
            } finally {
                bindings.endServerTick(1);
            }
            assertEquals(0L, transferred[0], "Source drained for an unloaded tile");
            assertEquals(0L, transferred[1], "Stale tile received energy");
        } finally {
            slot.detachGrid();
        }
        assertTrue(members.receive().isEmpty());
        assertNull(MachineBindingIndex.INSTANCE.binding(machine));
        verify(handler).unbindBlockEntity();
    }

    @Test
    void cleanStaticMachineDefersQueuedRoleQueriesButKeptMembershipWakesOnTheNextTick() throws Exception {
        addSupply(2);
        var index = MachineBindingIndex.INSTANCE;
        var binding = index.binding(machine);
        assertNotNull(binding);
        var original = binding.account();
        when(handler.isClean()).thenReturn(true, true, false);
        when(handler.getType(null)).thenReturn(IEnergyHandler.EnergyType.RECEIVE);
        clearInvocations(handler);
        binding.enqueueBlockEntityRouteRefresh();
        for (int round = 1; round <= 2; ++round) {
            MachineFixture.tick(round);
            verify(handler, never()).getType(any());
            assertEquals(1, grid.getParticipantIndex().send().size());
            assertTrue(grid.getParticipantIndex().receive().isEmpty());
            assertSame(original, binding.account());
            assertEquals(0, machine.cfn_getEnergyThrottleTimer());
        }
        MachineFixture.tick(3);
        verify(handler, times(3)).isClean();
        verify(handler).getType(null);
        verify(handler, never()).beginServerTick(anyLong());
        verify(handler, never()).endServerTick(anyLong());
        verify(handler, never()).unbindBlockEntity();
        assertSame(original, binding.account());
        assertTrue(grid.getParticipantIndex().send().isEmpty());
        assertEquals(1, grid.getParticipantIndex().receive().size());
    }

    @Test
    void expandingCoverageKeepsTheAccountAndOnlyUnbindsAfterTheLastSupplyIsRemoved() throws Exception {
        IEnergySupplyNode first = addSupply(2);
        var original = MachineBindingIndex.INSTANCE.binding(machine);
        assertNotNull(original);
        var account = original.account();
        assertEquals(1, grid.getParticipantIndex().send().size());
        IEnergySupplyNode second = addSupply(3);
        assertSame(account, MachineBindingIndex.INSTANCE.binding(machine).account());
        assertEquals(1, grid.getParticipantIndex().send().size());
        assertTrue(manager.getMachinesSuppliedBy(second).contains(machine));
        manager.removeNode(first);
        assertSame(original, MachineBindingIndex.INSTANCE.binding(machine));
        assertEquals(1, grid.getParticipantIndex().send().size());
        verify(owner, times(1)).newBlockEntityInstance();
        verify(handler, never()).unbindBlockEntity();
        manager.removeNode(second);
        assertNull(MachineBindingIndex.INSTANCE.binding(machine));
        assertTrue(grid.getParticipantIndex().send().isEmpty());
        verify(handler).unbindBlockEntity();
    }

    private IEnergySupplyNode addSupply(int x) throws Exception {
        var node = mock(IEnergySupplyNode.class);
        when(node.getPos()).thenReturn(new BlockPos(x, 64, 1));
        when(node.getGrid()).thenReturn(grid);
        when(node.getWorld()).thenReturn(world);
        when(node.isActive()).thenReturn(true);
        when(node.supplyScopeCheck(pos)).thenReturn(true);
        manager.addNode(node);
        drainDiscovery();
        return node;
    }

    private void drainDiscovery() throws Exception {
        var load = EnergyMachineManager.class.getDeclaredMethod("loadCache");
        load.setAccessible(true);
        load.invoke(manager);
        MachineBindingIndex.INSTANCE.commitPendingUpdates();
    }

    @Test
    void movingOneSupplyWhileShieldedRestoresTwoMembershipsOnTheOriginalAccount() throws Exception {
        var first = addSupply(2);
        var second = addSupply(3);
        var index = MachineBindingIndex.INSTANCE;
        var original = index.binding(machine).account();
        var other = new Grid(UUID.randomUUID());
        var view = grid.getMachineInteractions();
        var shield = mock(ICirculationShielderBlockEntity.class);
        when(shield.getBEPos()).thenReturn(pos);
        when(shield.getScope()).thenReturn(8);
        when(shield.isActive()).thenReturn(true);
        var shields = CirculationShielderManager.INSTANCE;
        try {
            assertEquals(1, view.size());
            shields.register(shield, 0);
            index.commitPendingUpdates();
            assertTrue(grid.getParticipantIndex().send().isEmpty());
            assertTrue(view.isEmpty());
            when(second.getGrid()).thenReturn(other);
            index.onNodeGridChanged(second, grid, other);
            index.commitPendingUpdates();
            assertTrue(other.getMachineInteractions().isEmpty());
            when(shield.isActive()).thenReturn(false);
            shields.refreshActiveState(shield, 0);
            index.commitPendingUpdates();
            assertEquals(1, view.size());
            assertEquals(1, other.getMachineInteractions().size());
            assertEquals(1, grid.getParticipantIndex().send().size());
            assertEquals(1, other.getParticipantIndex().send().size());
            manager.removeNode(first);
            assertTrue(view.isEmpty());
            assertEquals(1, other.getParticipantIndex().send().size());
            assertSame(original, index.binding(machine).account());
            verify(owner).newBlockEntityInstance();
            verify(handler, never()).unbindBlockEntity();
            manager.removeNode(second);
            assertTrue(other.getMachineInteractions().isEmpty());
            assertNull(index.binding(machine));
            verify(handler).unbindBlockEntity();
        } finally {
            shields.unregister(shield, 0);
        }
    }

    @Test
    void overlappingShieldersRetireOnlyTheirOwnCoverageAndWorld() {
        var shields = CirculationShielderManager.INSTANCE;
        var a = mock(ICirculationShielderBlockEntity.class);
        var b = mock(ICirculationShielderBlockEntity.class);
        var c = mock(ICirculationShielderBlockEntity.class);
        for (var shield : new ICirculationShielderBlockEntity[]{a, b, c}) {
            when(shield.getBEPos()).thenReturn(pos);
            when(shield.getScope()).thenReturn(17);
            when(shield.isActive()).thenReturn(true);
        }
        try {
            shields.register(a, 0);
            shields.register(b, 0);
            shields.register(c, 4);
            var negativeChunk = new BlockPos(-16, 63, -16);
            assertTrue(shields.isBlockedByShielder(0, negativeChunk));
            when(a.getScope()).thenReturn(0);
            shields.refreshActiveState(a, 0);
            assertTrue(shields.isBlockedByShielder(0, negativeChunk));
            shields.unregister(b, 0);
            assertFalse(shields.isBlockedByShielder(0, negativeChunk));
            assertTrue(shields.isBlockedByShielder(0, pos));
            shields.clearDimension(0);
            shields.unregister(a, 0);
            assertFalse(shields.isBlockedByShielder(0, pos));
            assertTrue(shields.isBlockedByShielder(4, negativeChunk));
        } finally {
            shields.onServerStop();
        }
        shields.unregister(c, 4);
        assertTrue(shields.getDimShielders().isEmpty());
        assertFalse(shields.isBlockedByShielder(4, pos));
    }

    @Test void directNodeKeepsItsDisplayLinkWithoutTakingAnotherSupplyContribution() throws Exception {
        var tile = mock(TileEntity.class,
            withSettings().extraInterfaces(MachineRuntimeAccess.class, IMachineNodeBlockEntity.class));
        var access = (MachineRuntimeAccess) tile;
        var direct = (IMachineNodeBlockEntity) tile;
        var own = mock(IMachineNode.class);
        var neighbor = mock(IEnergySupplyNode.class);
        withRuntime(access);
        when(world.getTileEntity(pos)).thenReturn(tile);
        when(direct.getEnergyHandler()).thenReturn(handler);
        when(direct.getNode()).thenReturn(own);
        when(own.isActive()).thenReturn(true);
        when(own.getGrid()).thenReturn(grid);
        when(neighbor.getPos()).thenReturn(new BlockPos(3, 64, 1));
        when(neighbor.getSerializedDimensionKey()).thenReturn("0");
        when(neighbor.linkScopeCheck(own)).thenReturn(INode.LinkType.DOUBLY);
        when(neighbor.isActive()).thenReturn(true);
        Grid other = new Grid(UUID.randomUUID());
        when(neighbor.getGrid()).thenReturn(other);
        var network = NetworkManager.INSTANCE;
        var register = NetworkManager.class.getDeclaredMethod("registerNodeIndices", int.class, INode.class);
        register.setAccessible(true);
        try {
            assertTrue(network.getNodesCoveringPosition(world, pos).isEmpty());
            register.invoke(network, 0, neighbor);
            assertEquals(EnergyMachineManager.RegistrationResult.REGISTERED, manager.addMachineNode(access));
            MachineBindingIndex.INSTANCE.commitPendingUpdates();
            assertTrue(manager.getMachinesSuppliedBy(neighbor).contains(access));
            assertTrue(manager.getMachineGridMap().get(access).contains(neighbor));
            assertEquals(1, grid.getParticipantIndex().send().size());
            assertTrue(other.getParticipantIndex().send().isEmpty());
            assertEquals(EnergyMachineManager.RegistrationResult.ALREADY_REGISTERED, manager.addMachineNode(access));
            assertEquals(1, manager.getMachinesSuppliedBy(neighbor).size());
            manager.removeNode(neighbor);
            assertFalse(manager.getMachineGridMap().containsKey(access));
            assertEquals(1, grid.getParticipantIndex().send().size());
            verify(handler, never()).unbindBlockEntity();
            manager.removeMachine(access);
            assertTrue(grid.getParticipantIndex().send().isEmpty());
            verify(handler).unbindBlockEntity();
        } finally {
            network.onServerStop();
        }
    }

    @Test
    void stalePrioritySubmissionCannotModifyReplacementAtTheSamePosition() throws Exception {
        addSupply(2);
        var first = manager.getConnectedMachinePriority(machine);
        assertNotNull(first);
        var original = machine.cfn_getMachineState();
        assertSame(pos, original.position);
        assertEquals(original.context.bindingGeneration, first.bindingGeneration());

        var tile = mock(TileEntity.class, withSettings().extraInterfaces(MachineRuntimeAccess.class));
        var replacement = (MachineRuntimeAccess) tile;
        withRuntime(replacement);
        var next = mock(IEnergyHandler.class);
        when(owner.newBlockEntityInstance()).thenReturn(next);
        when(next.bindingPolicy()).thenReturn(HandlerBindingPolicy.DEFAULT);
        when(next.getType(null)).thenReturn(IEnergyHandler.EnergyType.SEND);
        when(world.getTileEntity(pos)).thenReturn(tile);
        manager.onBlockEntityReady(replacement);
        drainDiscovery();

        var current = manager.getConnectedMachinePriority(replacement);
        assertNotNull(current);
        assertNotEquals(first.bindingGeneration(), current.bindingGeneration());
        assertFalse(original.isActive());
        assertNull(manager.getConnectedMachinePriority(machine));
        assertFalse(manager.setConnectedMachinePriority(machine, first.bindingGeneration(), 41));
        assertFalse(manager.setConnectedMachinePriority(replacement, first.bindingGeneration(), 42));
        verify(replacement, never()).cfn_setEnergyPriority(anyInt());
        assertTrue(manager.setConnectedMachinePriority(replacement, current.bindingGeneration(), Integer.MIN_VALUE));
        MachineBindingIndex.INSTANCE.commitPendingUpdates();
        verify(replacement).cfn_setEnergyPriority(Integer.MIN_VALUE);
        assertEquals(1, grid.getParticipantIndex().send().size());
        verify(handler).unbindBlockEntity();
    }

    @Test
    void bindingCopiesMutableCoordinatesBeforeTheyCanBeReused() throws Exception {
        var mutable = new BlockPos.MutableBlockPos(pos.getX(), pos.getY(), pos.getZ());
        when(machine.cfn_getBlockPos()).thenReturn(mutable);
        addSupply(2);
        var state = machine.cfn_getMachineState();
        assertNotNull(state);
        assertNotSame(mutable, state.position);
        mutable.setPos(90, 80, 70);
        assertEquals(pos, state.position);
        assertEquals(pos.toLong(), state.packedPosition);
        assertSame(state, MachineBindingIndex.INSTANCE.machineRoute(0, pos.toLong()));
    }

    @SuppressWarnings("unchecked")
    private void drainPositionSignals() throws Exception {
        var field = DimensionManager.class.getDeclaredField("worlds");
        field.setAccessible(true);
        var worlds = (Int2ObjectMap<WorldServer>) field.get(null);
        WorldServer previous = worlds.put(0, world);
        try {
            var drain = EnergyMachineManager.class.getDeclaredMethod("loadPositionLifecycle");
            drain.setAccessible(true);
            drain.invoke(manager);
            drainDiscovery();
        } finally {
            if (previous != null) worlds.put(0, previous);
            else worlds.remove(0);
        }
    }

    @Test
    void lastPositionSignalWinsAndOldWorldCannotOverwriteIt() throws Exception {
        addSupply(2);
        var before = machine.cfn_getMachineState();
        var oldWorld = mock(WorldServer.class);
        var provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(oldWorld, mock(WorldProvider.class));

        manager.onManagerUnavailableAtPosition(world, pos, owner);
        manager.onBlockPositionReady(world, pos);
        manager.onManagerUnavailableAtPosition(oldWorld, pos, owner);
        drainPositionSignals();
        assertSame(before, machine.cfn_getMachineState());
        verify(machine, never()).cfn_getEnergyManager(owner);
        verify(oldWorld, never()).getChunkProvider();

        manager.onBlockPositionReady(world, pos);
        manager.onManagerUnavailableAtPosition(world, pos, owner);
        drainPositionSignals();
        assertNull(machine.cfn_getMachineState());
        verify(handler).unbindBlockEntity();
        verify(machine).cfn_getEnergyManager(owner);
        assertEquals(20, machine.cfn_getEnergyThrottleTimer());
        manager.onBlockPositionReady(world, pos);
        drainPositionSignals();
        assertEquals(0, machine.cfn_getEnergyThrottleTimer());
        assertNotNull(machine.cfn_getMachineState());
        for (int i = 0; i < 20; ++i) manager.advanceDiscoveryThrottleWheel();
        drainDiscovery();
        verify(owner, times(2)).newBlockEntityInstance();
    }

    @Test
    void readyRetryCannotOverrideAnUnloadThatArrivedDuringLookup() throws Exception {
        addSupply(2);
        var current = (TileEntity) machine;
        doAnswer(call -> {
            manager.onManagerUnavailableAtPosition(world, pos, owner);
            return null;
        }).doReturn(current).when(world).getTileEntity(pos);
        manager.onBlockPositionReady(world, pos);
        drainPositionSignals();
        assertNotNull(machine.cfn_getMachineState());
        drainPositionSignals();
        assertNull(machine.cfn_getMachineState());
        verify(handler).unbindBlockEntity();
    }

    @Test
    void notificationFromRetiredManagerCannotCancelNewTileDiscovery() throws Exception {
        addSupply(2);
        var tile = mock(TileEntity.class, withSettings().extraInterfaces(MachineRuntimeAccess.class));
        var replacement = (MachineRuntimeAccess) tile;
        withRuntime(replacement);
        when(world.getTileEntity(pos)).thenReturn(tile);
        manager.onBlockEntityReady(replacement);
        manager.onManagerUnavailableAtPosition(world, pos, owner);
        drainPositionSignals();
        assertNotNull(replacement.cfn_getMachineState());
        assertNull(machine.cfn_getMachineState());
        assertEquals(1, grid.getParticipantIndex().send().size());
    }

    @Test
    void shortRegistrationRetryExpiresAndCanBeCancelled() throws Exception {
        addSupply(2);
        manager.onManagerUnavailableAtPosition(world, pos, owner);
        drainPositionSignals();
        assertNull(machine.cfn_getMachineState());
        int delay = machine.cfn_getEnergyThrottleTimer();
        assertTrue(delay >= 20 && delay < 120);
        for (int tick = 1; tick < delay; ++tick) manager.advanceDiscoveryThrottleWheel();
        drainDiscovery();
        assertNull(machine.cfn_getMachineState());
        manager.advanceDiscoveryThrottleWheel();
        drainDiscovery();
        assertEquals(0, machine.cfn_getEnergyThrottleTimer());
        assertNotNull(machine.cfn_getMachineState());

        manager.onManagerUnavailableAtPosition(world, pos, owner);
        drainPositionSignals();
        assertTrue(machine.cfn_getEnergyThrottleTimer() > 0);
        manager.cancelDiscoveryThrottle(machine);
        assertEquals(0, machine.cfn_getEnergyThrottleTimer());
        for (int tick = 0; tick < 120; ++tick) manager.advanceDiscoveryThrottleWheel();
        drainDiscovery();
        assertNull(machine.cfn_getMachineState());
    }
}
