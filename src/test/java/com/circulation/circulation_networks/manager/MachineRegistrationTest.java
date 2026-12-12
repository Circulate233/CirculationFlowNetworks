package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.node.IEnergySupplyNode;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.network.nodes.HubNode;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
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
    private Level world;
    private final BlockPos pos = new BlockPos(1, 64, 1);

    private CFNBlockEntityEx machine;
    private IEnergyHandlerManager owner;
    private IEnergyHandler handler;

    @org.junit.jupiter.api.BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    @AfterEach
    void stop() {
        manager.onServerStop();
    }

    @BeforeEach
    void loadMachine() throws Exception {
        world = mock(Level.class);
        when(world.dimension()).thenReturn(Level.OVERWORLD);
        var chunks = mock(ChunkSource.class);
        var chunk = mock(LevelChunk.class);
        when(world.getChunkSource()).thenReturn(chunks);
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        when(chunks.hasChunk(0, 0)).thenReturn(true);
        var tile = mock(BlockEntity.class, withSettings().extraInterfaces(CFNBlockEntityEx.class));
        when(chunk.getBlockEntities()).thenReturn(Collections.singletonMap(pos, tile));
        when(world.getBlockEntity(pos)).thenReturn(tile);
        machine = CFNBlockEntityEx.cfn_cast(tile);
        owner = mock(IEnergyHandlerManager.class);
        handler = mock(IEnergyHandler.class);
        when(owner.newBlockEntityInstance()).thenReturn(handler);
        when(handler.bindingPolicy()).thenReturn(HandlerBindingPolicy.DEFAULT);
        when(handler.getType(null)).thenReturn(IEnergyHandler.EnergyType.SEND);
        when(machine.cfn_getWorld()).thenReturn(world);
        when(machine.cfn_getDimensionId()).thenReturn(Level.OVERWORLD.identifier().hashCode());
        when(machine.cfn_getBlockPos()).thenReturn(pos);
        when(machine.cfn_getEnergyManager(null)).thenReturn(owner);
        var runtime = new AtomicReference<EnergyMachineManager.MachineHandlerRuntime>();
        when(machine.cfn_getMachineHandlerRuntime()).thenAnswer(call -> runtime.get());
        when(machine.cfn_removeMachineHandlerRuntime()).thenAnswer(call -> runtime.getAndSet(null));
        doAnswer(call -> { runtime.set(call.getArgument(0)); return null; })
            .when(machine).cfn_installMachineHandlerRuntime(any());
    }

    @Test
    void reloadWithoutAReplacementCannotLeaveTheOldMachineInTheChannel() throws Exception {
        // Some mod capabilities keep accepting energy even after their tile has left the world.
        when(handler.getType(null)).thenReturn(IEnergyHandler.EnergyType.RECEIVE);
        when(handler.canReceiveValue(null)).thenAnswer(call -> EnergyAmount.obtain(80L));
        long[] transferred = new long[2];
        when(handler.receiveEnergy(any(), any())).thenAnswer(call -> {
            long accepted = ((EnergyAmount) call.getArgument(0)).asLongExact();
            transferred[1] += accepted;
            return EnergyAmount.obtain(accepted);
        });
        addSupply(2);
        UUID channel = UUID.randomUUID();
        ChannelParticipantIndex.INSTANCE.migrateGrid(grid, HubNode.EMPTY, channel);
        var members = ChannelParticipantIndex.INSTANCE.channel(channel);
        assertEquals(1, members.receive().size());
        manager.markChunkUnloaded(machine.cfn_getDimensionId(), 0, 0);
        manager.markChunkLoaded(machine.cfn_getDimensionId(), 0, 0);
        when(world.getBlockEntity(pos)).thenReturn(null);
        var reconcile = EnergyMachineManager.class.getDeclaredMethod("reconcileMachineChunkResidency");
        reconcile.setAccessible(true);
        reconcile.invoke(manager);

        Grid other = new Grid(UUID.randomUUID());
        ChannelParticipantIndex.INSTANCE.migrateGrid(other, HubNode.EMPTY, channel);
        var sender = mock(IEnergyHandler.class);
        when(sender.bindingPolicy()).thenReturn(HandlerBindingPolicy.DEFAULT);
        when(sender.canExtractValue(null)).thenAnswer(call -> EnergyAmount.obtain(80L));
        when(sender.extractEnergy(any(), any())).thenAnswer(call -> {
            long extracted = ((EnergyAmount) call.getArgument(0)).asLongExact();
            transferred[0] += extracted;
            return EnergyAmount.obtain(extracted);
        });
        var entity = mock(CFNBlockEntityEx.class);
        var bindings = MachineBindingIndex.INSTANCE;
        var account = bindings.bindBlockEntity(entity, sender, null).account();
        var slot = new EnergyMachineManager.MachineTransferSlot(entity, 1L, new EnergyMachineManager.Interaction());
        slot.attachGridTracking(other, other.getInteraction());
        slot.configure(other, account, HandlerBindingPolicy.DEFAULT, null, other.getInteraction(),
            IEnergyHandler.EnergyType.SEND, 0, EnergyHandlerRuntime.FailureContext.UNKNOWN, null, 0L);
        try {
            bindings.beginServerTick(1);
            try {
                EnergyMachineManager.transferEnergy(members.send(), members.receive(),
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
        when(node.getDimensionId()).thenReturn(Level.OVERWORLD.identifier().toString());
        when(node.isActive()).thenReturn(true);
        when(node.supplyScopeCheck(pos)).thenReturn(true);
        manager.addNode(node);
        var load = EnergyMachineManager.class.getDeclaredMethod("loadCache");
        load.setAccessible(true);
        load.invoke(manager);
        MachineBindingIndex.INSTANCE.commitPendingUpdates();
        return node;
    }
}
