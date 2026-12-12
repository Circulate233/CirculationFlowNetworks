package com.circulation.circulation_networks.manager;

import appeng.api.config.Actionable;

import appeng.api.networking.energy.IEnergyService;

import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandler.EnergyType;
import com.circulation.circulation_networks.energy.handler.AE2BackendHandler;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.network.nodes.HubNode;
import net.minecraft.core.BlockPos;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AE2WarningTest {
    private final MachineBindingIndex index = MachineBindingIndex.INSTANCE;
    private final Grid grid = new Grid(UUID.randomUUID());
    private final List<EnergyMachineManager.MachineTransferSlot> slots = new ArrayList<>();
    private final Object2ObjectOpenHashMap<String, LongSet> observers = new Object2ObjectOpenHashMap<>();

    private final IEnergyService energy = mock(IEnergyService.class);
    private final double unitsPerAe = 2.0D;

    private long epoch;
    private long position;
    private double demandUnits = 100.0D;
    private double demandAfterCommit;
    private double rejectedUnits;
    private long supply = 100L;
    private MachineBindingIndex.Binding aeBinding;
    private IEnergyHandler source;

    @AfterEach
    void close() {
        for (var slot : slots) slot.detachGrid();
        index.onServerStop();
    }

    @Test
    void fullNetworkCanDrawAgainOnTheVeryNextTick() {
        demandUnits = 0;
        bindAe();
        bindSource();
        tick(this::transfer);
        assertEquals(100, supply);
        demandUnits = 60;
        tick(this::transfer);
        assertEquals(40, supply);
        verify(energy).injectPower(eq(60.0 / unitsPerAe), eq(Actionable.MODULATE));
        verify(energy, times(2)).getEnergyDemand(anyDouble());
    }

    @Test
    void crossDimensionAeRetriesWithoutLosingPowerWhenAeAcceptsNothing() {
        Grid overworld = new Grid(UUID.randomUUID());
        UUID channelId = UUID.randomUUID();
        bindSource(overworld, EnergyType.STORAGE);
        joinChannelHub(overworld, 0, channelId);
        joinChannelHub(grid, 1, channelId);
        bindAe();

        demandUnits = 0.0D;
        tick(() -> transferChannel(channelId));
        assertEquals(100L, supply);
        verify(energy, never()).injectPower(anyDouble(), any());

        demandUnits = 100.0D;
        rejectedUnits = 100.0D;
        tick(() -> transferChannel(channelId));
        assertEquals(0L, supply); // The source credit is held for a retry after AE2 rejects the commit.
        verify(source, times(1)).extractEnergy(any(), any());
        verify(source, never()).receiveEnergy(any(), any());

        demandUnits = 100.0D;
        rejectedUnits = 0.0D;
        tick(() -> transferChannel(channelId));
        assertEquals(0L, supply);
        verify(energy, times(2)).injectPower(eq(100.0D / unitsPerAe), eq(Actionable.MODULATE));
        verify(source, times(1)).extractEnergy(any(), any());
        verify(source, never()).receiveEnergy(any(), any());
    }

    private void transferChannel(UUID channelId) {
        var channel = ChannelParticipantIndex.INSTANCE.channel(channelId);
        EnergyMachineManager.transferEnergy(
            channel.storage(), channel.receive(), EnergyMachineManager.Status.EXTRACT, epoch
        );
    }

    private IHubNode joinChannelHub(Grid owner, int dimension, UUID channelId) {
        IHubNode hub = mock(IHubNode.class);
        when(hub.getDimensionId()).thenReturn(dimension);
        when(hub.getPos()).thenReturn(new BlockPos(0, 64, 0));
        when(hub.getGrid()).thenReturn(owner);
        when(hub.isActive()).thenReturn(true);
        owner.setHubNode(hub);
        index.onHubChannelBindingChanged(hub, HubNode.EMPTY, channelId);
        return hub;
    }

    @Test
    void alreadyFullNetworkDoesNotWarnOrInject() {
        demandUnits = 0.0D;
        bindAe();
        tick(() -> {});
        assertTrue(warnings().isEmpty());
        verify(energy, never()).injectPower(anyDouble(), any());
        verify(energy, times(1)).getEnergyDemand(anyDouble());
    }

    @Test
    void roundingRefundDoesNotWarnWhenOnlySubunitDemandRemains() {
        bindAe();
        bindSource();
        rejectedUnits = 0.25D;
        // At the screenshot's storage scale, subtraction can leave floating-point dust after filling.
        demandAfterCommit = Math.ulp(240_450_000.0D) * unitsPerAe;
        tick(this::transfer);
        assertEquals(1L, remainingBudget()); // Conservative energy refund must remain intact.
        assertTrue(warnings().isEmpty());
        verify(energy, times(2)).getEnergyDemand(anyDouble()); // One verdict shared by all controller aliases.
    }

    @Test
    void fullNetworkRejectsCommitWithoutWarningAndSourceEscrowIsReusable() {
        bindAe();
        bindSource();
        rejectedUnits = 100.0D;
        tick(this::transfer);
        assertEquals(100L, remainingBudget());
        assertTrue(warnings().isEmpty());
        for (var slot : slots) if (slot.handler() instanceof AE2BackendHandler) slot.detachGrid();

        IEnergyHandler next = mock(IEnergyHandler.class);
        long[] accepted = {0L};
        when(next.bindingPolicy()).thenReturn(immediatePolicy());
        when(next.beginServerTick(anyLong())).thenReturn(HandlerTickResult.UNCHANGED);
        when(next.canReceiveValue(any())).thenAnswer(call -> EnergyAmount.obtain(100L));
        when(next.receiveEnergy(any(), any())).thenAnswer(call -> {
            EnergyAmount amount = EnergyAmount.obtain((EnergyAmount) call.getArgument(0));
            accepted[0] += amount.asLongExact();
            return amount;
        });
        bindImmediate(next, EnergyType.RECEIVE);
        observers.clear();
        tick(this::transfer);
        verify(source, times(1)).extractEnergy(any(), any());
        assertEquals(100L, accepted[0]);
    }

    @Test
    void anotherPowerSourceFillingTheNetworkAfterSamplingClearsWarning() {
        bindAe();
        tick(() -> demandUnits = 0.0D);
        assertEquals(100L, remainingBudget());
        assertTrue(warnings().isEmpty());
        verify(energy, never()).injectPower(anyDouble(), any());
    }

    @Test
    void realShortfallStillWarnsOncePerSharedBackend() {
        bindAe();
        bindSource();
        supply = 60L;
        demandAfterCommit = 40.0D;
        tick(this::transfer);
        assertEquals(40L, remainingBudget());
        assertEquals(3, warnings().get("test").size());
        // Repeated collection in this epoch must reuse the same physical verdict.
        assertEquals(3, warnings().get("test").size());
        verify(energy, times(2)).getEnergyDemand(anyDouble());
    }

    @Test
    void oneWholeUnitOfRemainingDemandStillWarns() {
        bindAe();
        bindSource();
        supply = 99L;
        demandAfterCommit = 1.0D;
        tick(this::transfer);
        assertEquals(1L, remainingBudget());
        assertEquals(3, warnings().get("test").size());
    }

    @Test
    void nextEpochReplacesPreviousShortfallVerdictWhenNetworkBecomesFull() {
        bindAe();
        bindSource();
        supply = 60L;
        demandAfterCommit = 40.0D;
        tick(this::transfer);
        assertEquals(3, warnings().get("test").size());
        tick(() -> demandUnits = 0.0D);
        assertTrue(warnings().isEmpty());
        assertFalse(aeBinding.account().hasCachedWarning());
    }

    @Test
    void unobservedNetworkDoesNotQueryPostCommitDemand() {
        bindAe();
        bindSource();
        supply = 60L;
        demandAfterCommit = 40.0D;
        observers.clear();
        tick(this::transfer);
        assertTrue(warnings().isEmpty());
        verify(energy, times(1)).getEnergyDemand(anyDouble());
    }

    private void bindAe() {
        when(energy.getEnergyDemand(anyDouble())).thenAnswer(call -> demandUnits / unitsPerAe);
        when(energy.injectPower(anyDouble(), eq(Actionable.MODULATE))).thenAnswer(call -> {
            demandUnits = demandAfterCommit;
            return rejectedUnits / unitsPerAe;
        });
        IEnergyHandler endpoint = mock(IEnergyHandler.class);
        when(endpoint.bindingPolicy()).thenReturn(HandlerBindingPolicy.of(
            HandlerBindingPolicy.TickLifecycle.STATIC, HandlerBindingPolicy.RoleScope.FIXED,
            HandlerBindingPolicy.MappingScope.SHARED_BACKEND, HandlerBindingPolicy.PairMatching.NONE));
        MappedEnergyHandlerProvider provider = mock(MappedEnergyHandlerProvider.class);
        when(provider.acquireSharedBackend(endpoint)).thenReturn(new AE2BackendHandler(energy));
        CFNBlockEntityEx entity = mock(CFNBlockEntityEx.class);
        int[] throttle = new int[2];
        when(entity.cfn_getEnergyThrottleTimer()).thenAnswer(call -> throttle[0]);
        when(entity.cfn_getEnergyLastThrottleTimer()).thenAnswer(call -> throttle[1]);
        doAnswer(call -> { throttle[0] = call.getArgument(0); return null; })
            .when(entity).cfn_setEnergyThrottleTimer(anyInt());
        doAnswer(call -> { throttle[1] = call.getArgument(0); return null; })
            .when(entity).cfn_setEnergyLastThrottleTimer(anyInt());
        aeBinding = index.bindBlockEntity(entity, endpoint, provider);
        for (int alias = 0; alias < 3; alias++) {
            slot(entity, aeBinding, EnergyType.RECEIVE);
        }
        observers.put("test", new LongOpenHashSet(new long[]{0L}));
    }

    private void bindSource() {
        bindSource(grid, EnergyType.SEND);
    }

    private void bindSource(Grid sourceGrid, EnergyType role) {
        source = mock(IEnergyHandler.class);
        when(source.bindingPolicy()).thenReturn(immediatePolicy());
        when(source.beginServerTick(anyLong())).thenReturn(HandlerTickResult.UNCHANGED);
        when(source.canExtractValue(any())).thenAnswer(call -> EnergyAmount.obtain(supply));
        when(source.canReceiveValue(any())).thenAnswer(call -> EnergyAmount.obtain(0L));
        when(source.extractEnergy(any(), any())).thenAnswer(call -> {
            long amount = Math.min(supply, ((EnergyAmount) call.getArgument(0)).asLongExact());
            supply -= amount;
            return EnergyAmount.obtain(amount);
        });
        when(source.receiveEnergy(any(), any())).thenAnswer(call -> {
            EnergyAmount amount = EnergyAmount.obtain((EnergyAmount) call.getArgument(0));
            supply += amount.asLongExact();
            return amount;
        });
        CFNBlockEntityEx entity = mock(CFNBlockEntityEx.class);
        slot(sourceGrid, entity, index.bindBlockEntity(entity, source, null), role);
    }

    private static HandlerBindingPolicy immediatePolicy() {
        return HandlerBindingPolicy.of(HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
            HandlerBindingPolicy.RoleScope.FIXED, HandlerBindingPolicy.MappingScope.NONE,
            HandlerBindingPolicy.PairMatching.NONE);
    }

    private void bindImmediate(IEnergyHandler handler, EnergyType role) {
        CFNBlockEntityEx entity = mock(CFNBlockEntityEx.class);
        slot(entity, index.bindBlockEntity(entity, handler, null), role);
    }

    private void slot(CFNBlockEntityEx entity, MachineBindingIndex.Binding binding, EnergyType role) {
        slot(grid, entity, binding, role);
    }

    private void slot(Grid owner, CFNBlockEntityEx entity,
                      MachineBindingIndex.Binding binding, EnergyType role) {
        long pos = ++position;
        var slot = new EnergyMachineManager.MachineTransferSlot(entity, pos, new EnergyMachineManager.Interaction());
        slot.attachGridTracking(owner, owner.getInteraction());
        slot.configure(owner, binding.account(), binding.account().handler().bindingPolicy(), null,
            owner.getInteraction(), role, 0, EnergyHandlerRuntime.FailureContext.UNKNOWN,
            role == EnergyType.RECEIVE ? "test" : null, pos);
        slots.add(slot);
    }

    private void tick(Runnable action) {
        index.beginServerTick(++epoch);
        try {
            for (var slot : slots) slot.prepareWarning(epoch, observers);
            action.run();
        } finally {
            index.endServerTick(epoch);
        }
    }

    private void transfer() {
        EnergyMachineManager.transferEnergy(grid.getParticipantIndex().send(),
            grid.getParticipantIndex().receive(), EnergyMachineManager.Status.INTERACTION, epoch);
    }

    private long remainingBudget() {
        EnergyAmount amount = aeBinding.account().remainingReceive(epoch, null);
        try { return amount.asLongExact(); } finally { amount.recycle(); }
    }

    private Object2ObjectOpenHashMap<String, LongSet> warnings() {
        var result = new Object2ObjectOpenHashMap<String, LongSet>();
        for (var slot : slots) slot.collectWarning(result, epoch, observers);
        return result;
    }
}
