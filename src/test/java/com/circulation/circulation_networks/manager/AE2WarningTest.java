package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import appeng.api.config.Actionable;

import appeng.api.config.PowerUnits;
import appeng.api.networking.energy.IEnergyGrid;
import appeng.api.networking.energy.IEnergyGridProvider;
import appeng.api.networking.IGridNode;
import appeng.me.helpers.AENetworkProxy;
import appeng.tile.networking.TileController;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.network.nodes.HubNode;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerList;
import net.minecraft.util.math.BlockPos;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandler.EnergyType;
import com.circulation.circulation_networks.energy.handler.AE2BackendHandler;
import com.circulation.circulation_networks.energy.handler.AE2Handler;
import com.circulation.circulation_networks.energy.manager.AE2HandlerManager;
import com.circulation.circulation_networks.network.Grid;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AE2WarningTest {
    private final MachineBindingIndex index = MachineBindingIndex.INSTANCE;
    private final Grid grid = new Grid(UUID.randomUUID());
    private final ObjectArrayList<EnergyMachineManager.MachineMembership> slots = new ObjectArrayList<>();
    private final Object2ObjectOpenHashMap<String, LongSet> observers = new Object2ObjectOpenHashMap<>();

    private final IEnergyGrid energy = mock(IEnergyGrid.class);
    private final double unitsPerAe = PowerUnits.AE.convertTo(PowerUnits.RF, 1.0D);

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
        Object[] members = slots.elements();
        for (int i = 0, n = slots.size(); i < n; ++i) {
            ((EnergyMachineManager.MachineMembership) members[i]).detachGrid();
        }
        index.onServerStop();
    }

    @Test
    void endpointFollowsReplacedProxyNodeEvenWhenOldGridIsStillLive() {
        TileController controller = mock(TileController.class);
        AENetworkProxy proxy = mock(AENetworkProxy.class);
        IGridNode oldNode = mock(IGridNode.class);
        IGridNode newNode = mock(IGridNode.class);
        var oldGrid = mock(appeng.api.networking.IGrid.class);
        var newGrid = mock(appeng.api.networking.IGrid.class);
        IEnergyGrid replacement = mock(IEnergyGrid.class);
        when(controller.getProxy()).thenReturn(proxy);
        when(proxy.getNode()).thenReturn(oldNode, newNode);
        when(oldNode.getGrid()).thenReturn(oldGrid);
        when(newNode.getGrid()).thenReturn(newGrid);
        when(oldGrid.getCache(IEnergyGrid.class)).thenReturn(energy);
        when(newGrid.getCache(IEnergyGrid.class)).thenReturn(replacement);
        var sink = mock(HandlerInvalidationSink.class);
        var handler = new AE2Handler();
        handler.bindBlockEntity(controller, sink);
        assertSame(energy, handler.backendIdentity());
        assertEquals(HandlerTickResult.STATE_CHANGED, handler.beginServerTick(1));
        assertSame(replacement, handler.backendIdentity());
        assertEquals(HandlerTickResult.UNCHANGED, handler.beginServerTick(2));
        verify(sink).backendChanged();
        handler.unbindBlockEntity();
    }

    @Test
    void energyBridgeSplitAndRejoinReplaceTheSharedBackendEvenWithUnchangedNodes() {
        IEnergyGrid remote = mock(IEnergyGrid.class);
        List<IEnergyGridProvider> localLinks = new ObjectArrayList<>(), remoteLinks = new ObjectArrayList<>();
        when(energy.providers()).thenReturn(localLinks);
        when(remote.providers()).thenReturn(remoteLinks);
        localLinks.add(remote);
        remoteLinks.add(energy);
        AE2Handler localEndpoint = endpoint(energy);
        AE2Handler remoteEndpoint = endpoint(remote);
        var provider = AE2HandlerManager.INSTANCE;
        var localBackend = provider.acquireSharedBackend(localEndpoint);
        var remoteBackend = provider.acquireSharedBackend(remoteEndpoint);
        try {
            assertSame(localBackend, remoteBackend);
            assertEquals(HandlerTickResult.UNCHANGED, remoteEndpoint.beginServerTick(1));
            localLinks.clear();
            remoteLinks.clear();
            assertEquals(HandlerTickResult.STATE_CHANGED, localEndpoint.beginServerTick(2));
            assertEquals(HandlerTickResult.STATE_CHANGED, remoteEndpoint.beginServerTick(2));
            var splitLocal = provider.acquireSharedBackend(localEndpoint);
            var splitRemote = provider.acquireSharedBackend(remoteEndpoint);
            provider.releaseSharedBackend(localEndpoint, localBackend);
            provider.releaseSharedBackend(remoteEndpoint, remoteBackend);
            localBackend = splitLocal;
            remoteBackend = splitRemote;
            assertNotSame(localBackend, remoteBackend);
            var repeated = provider.acquireSharedBackend(localEndpoint);
            assertSame(localBackend, repeated);
            provider.releaseSharedBackend(localEndpoint, repeated);

            localLinks.add(remote);
            remoteLinks.add(energy);
            assertEquals(HandlerTickResult.STATE_CHANGED, localEndpoint.beginServerTick(3));
            assertEquals(HandlerTickResult.STATE_CHANGED, remoteEndpoint.beginServerTick(3));
            var joined = provider.acquireSharedBackend(localEndpoint);
            var other = provider.acquireSharedBackend(remoteEndpoint);
            assertSame(joined, other);
            provider.releaseSharedBackend(localEndpoint, joined);
            provider.releaseSharedBackend(remoteEndpoint, other);
        } finally {
            provider.releaseSharedBackend(localEndpoint, localBackend);
            provider.releaseSharedBackend(remoteEndpoint, remoteBackend);
            localEndpoint.unbindBlockEntity();
            remoteEndpoint.unbindBlockEntity();
        }
    }

    @Test
    void rejoinedComponentOwnsEveryGridBeforeOlderEndpointsRetire() {
        var other = mock(IEnergyGrid.class);
        List<IEnergyGridProvider> localLinks = new ObjectArrayList<>(), remoteLinks = new ObjectArrayList<>();
        when(energy.providers()).thenReturn(localLinks);
        when(other.providers()).thenReturn(remoteLinks);
        localLinks.add(other);
        remoteLinks.add(energy);
        AE2Handler a = endpoint(energy), b = endpoint(other);
        var provider = AE2HandlerManager.INSTANCE;
        var initial = provider.acquireSharedBackend(a);

        // Only the remote endpoint has published its split when the bridge reconnects.
        localLinks.clear();
        remoteLinks.clear();
        assertEquals(HandlerTickResult.STATE_CHANGED, b.beginServerTick(1));
        var isolated = provider.acquireSharedBackend(b);
        assertNotSame(initial, isolated);
        localLinks.add(other);
        remoteLinks.add(energy);
        assertEquals(HandlerTickResult.STATE_CHANGED, b.beginServerTick(2));
        var joined = provider.acquireSharedBackend(a);
        var alias = provider.acquireSharedBackend(b);
        assertSame(joined, alias);

        provider.releaseSharedBackend(a, initial);
        provider.releaseSharedBackend(b, isolated);
        var check = provider.acquireSharedBackend(b);
        assertSame(joined, check);
        provider.releaseSharedBackend(b, check);
        provider.releaseSharedBackend(b, alias);
        provider.releaseSharedBackend(a, joined);
        assertThrows(IllegalStateException.class, () -> provider.releaseSharedBackend(a, joined));
        var next = provider.acquireSharedBackend(a);
        assertNotSame(joined, next);
        provider.releaseSharedBackend(a, next);
        a.unbindBlockEntity();
        b.unbindBlockEntity();
    }

    private static AE2Handler endpoint(IEnergyGrid energy) {
        TileController controller = mock(TileController.class);
        AENetworkProxy proxy = mock(AENetworkProxy.class);
        IGridNode node = mock(IGridNode.class);
        var grid = mock(appeng.api.networking.IGrid.class);
        when(controller.getProxy()).thenReturn(proxy);
        when(proxy.getNode()).thenReturn(node);
        when(node.getGrid()).thenReturn(grid);
        when(grid.getCache(IEnergyGrid.class)).thenReturn(energy);
        AE2Handler handler = new AE2Handler();
        handler.bindBlockEntity(controller, mock(HandlerInvalidationSink.class));
        return handler;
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
        verify(source, times(1)).extractBig(any(), any());
        verify(source, never()).receiveBig(any(), any());

        demandUnits = 100.0D;
        rejectedUnits = 0.0D;
        tick(() -> transferChannel(channelId));
        assertEquals(0L, supply);
        verify(energy, times(2)).injectPower(eq(100.0D / unitsPerAe), eq(Actionable.MODULATE));
        verify(source, times(1)).extractBig(any(), any());
        verify(source, never()).receiveBig(any(), any());
    }

    private void transferChannel(UUID channelId) {
        var channel = RoutingIndex.INSTANCE.channel(channelId);
        EnergyScheduler.transferEnergy(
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
        when(next.hasReadOnlyLimits()).thenReturn(true);
        when(next.getNumericType(any())).thenReturn(EnergyNumericType.BIG);
        when(next.canReceiveBig(any())).thenAnswer(call -> EnergyAmount.obtain(100L));
        when(next.receiveBig(any(), any())).thenAnswer(call -> {
            EnergyAmount amount = EnergyAmount.obtain((EnergyAmount) call.getArgument(0));
            accepted[0] += amount.asLongExact();
            return amount;
        });
        bindImmediate(next, EnergyType.RECEIVE);
        observers.clear();
        tick(this::transfer);
        verify(source, times(1)).extractBig(any(), any());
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
        when(source.hasReadOnlyLimits()).thenReturn(true);
        when(source.getNumericType(any())).thenReturn(EnergyNumericType.BIG);
        when(source.canExtractBig(any())).thenAnswer(call -> EnergyAmount.obtain(supply));
        when(source.extractBig(any(), any())).thenAnswer(call -> {
            long amount = Math.min(supply, ((EnergyAmount) call.getArgument(0)).asLongExact());
            supply -= amount;
            return EnergyAmount.obtain(amount);
        });
        when(source.receiveBig(any(), any())).thenAnswer(call -> {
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

    private void slot(Grid grid, CFNBlockEntityEx entity, MachineBindingIndex.Binding binding, EnergyType role) {
        long pos = ++position;
        var slot = new EnergyMachineManager.MachineMembership(entity, pos, new EnergyMachineManager.Interaction());
        slot.attachGridTracking(grid, grid.getInteraction());
        slot.configure(grid, binding.account(), binding.account().handler().bindingPolicy(), null,
            grid.getInteraction(), role, 0, EnergyHandlerRuntime.FailureContext.UNKNOWN,
            role == EnergyType.RECEIVE ? "test" : null);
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

    @Test
    void channelFromOverworldStorageToEndAeSettlesOnceAndSurvivesRebinding() throws Exception {
        MinecraftServer server = mock(MinecraftServer.class);
        PlayerList players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        var init = NetworkManager.class.getDeclaredField("init");
        init.setAccessible(true);
        init.setBoolean(NetworkManager.INSTANCE, true);
        CirculationFlowNetworks.server = server;
        try {
            Grid overworld = new Grid(UUID.randomUUID());
            UUID channel = UUID.randomUUID();
            bindSource(overworld, EnergyType.STORAGE);
            join(overworld, 0, channel);
            IHubNode endHub = join(grid, 1, channel);
            EnergyMachineManager.INSTANCE.onServerTick();
            bindAe(); // End machines finish loading after the channel was already joined.
            rejectedUnits = 30;
            EnergyMachineManager.INSTANCE.onServerTick();
            verify(energy).injectPower(eq(100.0 / unitsPerAe), eq(Actionable.MODULATE));
            assertEquals("70", overworld.getInteraction().getOutputString());
            assertEquals("70", grid.getInteraction().getInputString());
            assertEquals(0, RoutingIndex.INSTANCE.routingGridCount());

            index.onHubChannelBindingChanged(endHub, channel, HubNode.EMPTY);
            demandUnits = 30;
            rejectedUnits = 0;
            EnergyMachineManager.INSTANCE.onServerTick();
            assertEquals(1, RoutingIndex.INSTANCE.routingGridCount());
            assertEquals("0", grid.getInteraction().getInputString());
            index.onHubChannelBindingChanged(endHub, HubNode.EMPTY, channel);
            EnergyMachineManager.INSTANCE.onServerTick();
            assertEquals("30", grid.getInteraction().getInputString());
            verify(energy).injectPower(eq(30.0 / unitsPerAe), eq(Actionable.MODULATE));
            verify(source, times(1)).extractBig(any(), any());
        } finally {
            init.setBoolean(NetworkManager.INSTANCE, false);
            CirculationFlowNetworks.server = null;
            ChargingManager.INSTANCE.onServerStop();
        }
    }

    private IHubNode join(Grid owner, int dimension, UUID channel) {
        IHubNode hub = mock(IHubNode.class);
        when(hub.getDimensionId()).thenReturn(dimension);
        when(hub.getPos()).thenReturn(new BlockPos(0, 64, 0));
        when(hub.getGrid()).thenReturn(owner);
        when(hub.isActive()).thenReturn(true);
        owner.setHubNode(hub);
        index.onHubChannelBindingChanged(hub, HubNode.EMPTY, channel);
        return hub;
    }

    private void transfer() {
        EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(),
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
