package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.api.*;
import com.circulation.circulation_networks.energy.handler.FEHandler;
import com.circulation.circulation_networks.energy.handler.EUHandler;
import com.circulation.circulation_networks.network.Grid;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.energy.IEnergyStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class EnergyRoutingRecoveryTest {
    private static long epoch;
    private static int position;
    private final MachineBindingIndex index = MachineBindingIndex.INSTANCE;

    @AfterEach
    void closeBindings() { index.onServerStop(); }

    @Test
    void ambiguousPortProbesOnlyTheUnconfirmedDirectionThenStops() {
        class Port extends TileEntity implements IEnergyStorage {
            int stored, inputProbes, outputProbes;
            public boolean canReceive() { return true; }
            public boolean canExtract() { return true; }
            public int getMaxEnergyStored() { return 100; }
            public int getEnergyStored() { return stored; }
            public int receiveEnergy(int amount, boolean simulate) {
                int actual = Math.min(amount, 100 - stored);
                if (simulate) ++inputProbes;
                else stored += actual;
                return actual;
            }
            public int extractEnergy(int amount, boolean simulate) {
                int actual = Math.min(amount, stored);
                if (simulate) ++outputProbes;
                else stored -= actual;
                return actual;
            }
        }
        // Physical confirmation before the delayed check also ends role probing.
        for (int initial : new int[]{0, 100}) {
            Port port = new Port();
            port.stored = initial;
            FEHandler handler = new FEHandler();
            handler.bindBlockEntity(port, org.mockito.Mockito.mock(HandlerInvalidationSink.class));
            handler.beginServerTick(1);
            port.stored = 50;
            assertEquals(10, initial == 0 ? handler.extractInt(10, null) : handler.receiveInt(10, null));
            for (int i = 2; i <= 120; ++i) handler.beginServerTick(i);
            assertEquals(1, port.inputProbes);
            assertEquals(1, port.outputProbes);
            assertEquals(IEnergyHandler.EnergyType.STORAGE, handler.getType(null));
            handler.unbindBlockEntity();
        }
        for (int initial : new int[]{0, 50, 100}) {
            Port port = new Port();
            port.stored = initial;
            FEHandler handler = new FEHandler();
            handler.bindBlockEntity(port, org.mockito.Mockito.mock(HandlerInvalidationSink.class));
            assertEquals(IEnergyHandler.EnergyType.STORAGE, handler.getType(null));
            assertEquals(1, port.inputProbes);
            assertEquals(1, port.outputProbes);
            handler.beginServerTick(1);
            assertEquals(initial, handler.canExtractInt(null));
            assertEquals(100 - initial, handler.canReceiveInt(null));
            if (initial == 0) assertEquals(50, handler.receiveInt(50, null));
            if (initial == 100) assertEquals(50, handler.extractInt(50, null));
            for (int i = 2; i <= 120; ++i) {
                handler.beginServerTick(i);
                assertEquals(50, handler.canExtractInt(null));
                assertEquals(50, handler.canReceiveInt(null));
                assertTrue(handler.canReceive(handler, null));
                assertTrue(handler.canExtract(handler, null));
                assertEquals(IEnergyHandler.EnergyType.STORAGE, handler.getType(null));
                assertEquals(initial == 100 && i >= 21 ? 2 : 1, port.inputProbes);
                assertEquals(initial == 0 && i >= 21 ? 2 : 1, port.outputProbes);
            }
            handler.unbindBlockEntity();
        }
    }

    @Test
    void aDisabledDualPortCannotHideASingleDirectionOnAnotherFace() {
        for (boolean output : new boolean[]{false, true}) {
            Input first = new Input();
            first.output = true;
            first.capacity = 0;
            Input other = new Input() {
                public boolean canReceive() { return !output; }
                public int getEnergyStored() { return output ? 100 : 0; }
                public int extractEnergy(int amount, boolean simulate) {
                    assertFalse(simulate);
                    return amount;
                }
            };
            other.output = output;
            TileEntity tile = new TileEntity() {
                @Override @SuppressWarnings("unchecked")
                public <T> T getCapability(Capability<T> capability, EnumFacing side) {
                    return (T) (side == null ? other : first);
                }
            };
            FEHandler handler = new FEHandler();
            handler.bindBlockEntity(tile, org.mockito.Mockito.mock(HandlerInvalidationSink.class));
            for (int i = 1; i <= 41; ++i) {
                handler.beginServerTick(i);
                assertEquals(output ? IEnergyHandler.EnergyType.SEND : IEnergyHandler.EnergyType.RECEIVE, handler.getType(null));
                assertEquals(100, output ? handler.canExtractInt(null) : handler.canReceiveInt(null));
                assertEquals(5, output ? handler.extractInt(5, null) : handler.receiveInt(5, null));
                assertEquals(output ? 1 + (i - 1) / 20 : 1, first.inputProbes);
                assertEquals(output ? 1 : 1 + (i - 1) / 20, first.outputProbes);
                assertEquals(0, other.inputProbes + other.outputProbes);
            }
            other.output = !output;
            assertEquals(HandlerTickResult.STATE_CHANGED, handler.beginServerTick(61));
            assertEquals(output ? IEnergyHandler.EnergyType.RECEIVE : IEnergyHandler.EnergyType.SEND, handler.getType(null));
            assertEquals(100, output ? handler.canReceiveInt(null) : handler.canExtractInt(null));
            assertEquals(0, other.inputProbes + other.outputProbes);
            handler.unbindBlockEntity();
        }
    }

    @Test
    void aSecondAmbiguousPortIsCheckedOncePerIdentityAndOnlyWhileUnconfirmed() {
        Input first = new Input();
        first.capacity = 0;
        first.output = true;
        Input other = new Input() {
            @Override public int extractEnergy(int amount, boolean simulate) {
                if (simulate) ++outputProbes;
                return outputProbes > 1 ? Math.min(10, amount) : 0;
            }
        };
        other.output = true;
        TileEntity tile = new TileEntity() {
            @Override @SuppressWarnings("unchecked")
            public <T> T getCapability(Capability<T> capability, EnumFacing side) {
                return (T) (side == EnumFacing.DOWN ? first : other);
            }
        };
        FEHandler handler = new FEHandler();
        handler.bindBlockEntity(tile, org.mockito.Mockito.mock(HandlerInvalidationSink.class));
        for (int i = 1; i <= 61; ++i) {
            handler.beginServerTick(i);
            assertEquals(IEnergyHandler.EnergyType.STORAGE, handler.getType(null));
            assertEquals(100, handler.canReceiveInt(null));
            assertEquals(1, first.inputProbes);
            assertEquals(1, first.outputProbes);
            assertEquals(1, other.inputProbes);
            assertEquals(i < 21 ? 1 : 2, other.outputProbes);
        }
        handler.unbindBlockEntity();
    }

    @Test
    void unresolvedPortUsesDelayedBindingRetryUntilItCanDeclareItsRole() {
        Tile tile = new Tile();
        tile.first.output = true;
        tile.first.capacity = 0;
        Entity owner = new Entity(tile);
        FEHandler handler = new FEHandler();
        var binding = index.bindBlockEntity(owner.proxy, handler, null);
        assertEquals(IEnergyHandler.EnergyType.INVALID, handler.getType(null));
        for (int i = 0; i < 80; ++i) tick(() -> {});
        assertTrue(tile.first.inputProbes > 1 && tile.first.inputProbes < 40);
        assertEquals(tile.first.inputProbes, tile.first.outputProbes);
        tile.first.output = false;
        tile.first.capacity = 100;
        for (int i = 0; i < 100; ++i) tick(() -> {});
        assertSame(binding, index.binding(owner.proxy));
        assertTrue(binding.isActive());
        assertEquals(IEnergyHandler.EnergyType.RECEIVE, handler.getType(null));
        int probes = tile.first.inputProbes;
        tick(() -> assertEquals(50, handler.receiveInt(50, null)));
        assertEquals(probes, tile.first.inputProbes);
    }

    @Test
    void pureReceiverRecoversAfterTransientCapabilityLoss() {
        Tile tile = new Tile();
        Entity entity = new Entity(tile);
        FEHandler handler = new FEHandler();
        MachineBindingIndex.Binding binding = index.bindBlockEntity(entity.proxy, handler, null);
        tick(() -> assertEquals(100, handler.canReceiveBig(null).asLongExact()));
        tile.visible = false;
        tick(() -> assertTrue(handler.canReceiveBig(null).isZero()));
        tile.visible = true;
        for (int i = 0; i < 200; i++) tick(() -> {});
        assertSame(binding, index.binding(entity.proxy));
        assertTrue(binding.isActive());
        tick(() -> assertEquals(100, handler.canReceiveBig(null).asLongExact()));
    }

    @Test
    void failedRebindDoesNotAbortOtherBindingsAndContinuesRetrying() {
        Entity entity = new Entity(null);
        Handler handler = new Handler(IEnergyHandler.EnergyType.RECEIVE);
        MachineBindingIndex.Binding binding = index.bindBlockEntity(entity.proxy, handler, null);
        handler.failBinds = 3;
        entity.sink.invalidate();
        for (int i = 0; i < 200; i++) tick(() -> {});
        assertTrue(binding.isActive());
        assertEquals(0, handler.failBinds);
        assertEquals(5, handler.binds);
    }

    @Test
    void pureReceiverUsesAnotherFaceAndSupportsUnsidedCapability() {
        Tile tile = new Tile();
        tile.sided = true;
        tile.first.capacity = 0;
        FEHandler handler = new FEHandler();
        index.bindBlockEntity(new Entity(tile).proxy, handler, null);
        tick(() -> {
            assertEquals(IEnergyHandler.EnergyType.RECEIVE, handler.getType(null));
            assertEquals(100, handler.canReceiveBig(null).asLongExact());
            assertEquals(40, handler.receiveBig(EnergyAmount.obtain(40), null).asLongExact());
            assertEquals(40, tile.second.accepted);
        });
        Tile unsided = new Tile();
        unsided.unsided = true;
        assertTrue(FEHandler.supports(unsided));
    }

    @Test
    void optimisticFacesRotateOnLaterTicksAndKeepTheWorkingFaceAcrossRoleChecks() {
        for (boolean input : new boolean[]{true, false}) {
            class Port implements IEnergyStorage {
                int calls;
                boolean working;
                public boolean canExtract() { return !input; }
                public boolean canReceive() { return input; }
                public int getEnergyStored() { return input ? 0 : 100; }
                public int getMaxEnergyStored() { return 100; }
                public int extractEnergy(int amount, boolean simulate) {
                    assertFalse(input || simulate);
                    ++calls;
                    return working ? amount : 0;
                }
                public int receiveEnergy(int amount, boolean simulate) {
                    assertTrue(input && !simulate);
                    ++calls;
                    return working ? amount : 0;
                }
            }
            Port first = new Port(), second = new Port(), last = new Port();
            last.working = true;
            TileEntity tile = new TileEntity() {
                @Override @SuppressWarnings("unchecked")
                public <T> T getCapability(Capability<T> capability, EnumFacing side) {
                    return (T) (side == EnumFacing.DOWN ? first : side == EnumFacing.UP ? second : side == null ? last : null);
                }
            };
            Grid grid = new Grid(UUID.randomUUID());
            var side = input ? IEnergyHandler.EnergyType.RECEIVE : IEnergyHandler.EnergyType.SEND;
            var other = input ? IEnergyHandler.EnergyType.SEND : IEnergyHandler.EnergyType.RECEIVE;
            var owner = new MachineFixture(1, side, false) {
                @Override public void cfn_bindEnergyHandler(IEnergyHandler handler, HandlerInvalidationSink invalidation) {
                    handler.bindBlockEntity(tile, invalidation);
                }
            };
            FEHandler handler = new FEHandler();
            owner.policy = handler.bindingPolicy();
            owner.binding = index.bindBlockEntity(owner, handler, null);
            owner.slot = owner.join(grid, owner.binding.account(), 0);
            var peer = new MachineFixture(2, other, false).attach(grid, 1);
            var spare = new MachineFixture(3, other, false).attach(grid, 0);
            for (int i = 1; i <= 65; ++i) {
                route(grid);
                assertEquals(i, first.calls + second.calls + last.calls);
                assertEquals(1, first.calls);
                assertEquals(i >= 2 ? 1 : 0, second.calls);
                assertEquals(Math.max(0, i - 2), last.calls);
                assertEquals(100L * Math.max(0, i - 2), input
                    ? peer.sent - peer.binding.account().reservedAmount().longValueExact() : peer.received);
                assertEquals(0, spare.sent + spare.received);
            }
            index.onServerStop();
        }
    }

    @Test
    void aSingleRejectingPortDoesNotTriggerAnAllFaceScanEveryTick() {
        class Single extends TileEntity implements IEnergyStorage {
            int reads;
            @Override @SuppressWarnings("unchecked")
            public <T> T getCapability(Capability<T> capability, EnumFacing side) {
                ++reads;
                return (T) this;
            }
            public boolean canExtract() { return false; }
            public boolean canReceive() { return true; }
            public int getEnergyStored() { return 0; }
            public int getMaxEnergyStored() { return 100; }
            public int extractEnergy(int amount, boolean simulate) { throw new AssertionError(); }
            public int receiveEnergy(int amount, boolean simulate) { assertFalse(simulate); return 0; }
        }
        var port = new Single();
        FEHandler handler = new FEHandler();
        handler.bindBlockEntity(port, org.mockito.Mockito.mock(HandlerInvalidationSink.class));
        for (int i = 1; i <= 20; ++i) {
            int reads = port.reads;
            handler.beginServerTick(i);
            assertEquals(100, handler.canReceiveInt(null));
            assertEquals(0, handler.receiveInt(50, null));
            if (i >= 3) assertEquals(reads + 1, port.reads);
        }
        handler.unbindBlockEntity();
    }

    @Test
    void fallbackDoesNotCreateFalseFeWarningsEvenIfTheRealLimitMatchesIt() {
        Tile tile = new Tile();
        int fallback = com.circulation.circulation_networks.CFNConfig.energyUnknownLimit;
        EnergyAccount account = index.bindBlockEntity(new Entity(tile).proxy, new FEHandler(), null).account();
        for (int capacity : new int[]{0, fallback, -1, 100}) {
            tile.first.capacity = capacity;
            tick(() -> {
                account.activate(epoch);
                assertTrue(account.hasRemainingReceive(epoch, null));
                assertEquals(capacity > 0 ? capacity : fallback, account.demand(epoch, null).limit());
            });
            account.recordWarning(epoch, null);
            assertEquals(capacity > 0, account.hasCachedWarning());
        }
        assertEquals(0, tile.first.inputProbes + tile.first.outputProbes);
    }

    @Test
    void fixedOrderRemainsUnchanged() {
        Grid grid = new Grid(UUID.randomUUID());
        Handler source = new Handler(IEnergyHandler.EnergyType.SEND);
        Handler first = new Handler(IEnergyHandler.EnergyType.RECEIVE);
        Handler second = new Handler(IEnergyHandler.EnergyType.RECEIVE);
        slot(grid, source); slot(grid, first); slot(grid, second);
        for (int i = 0; i < 200; i++) {
            source.extract = 100; first.receive = 100; second.receive = 100;
            route(grid);
        }
        assertEquals(20000, first.accepted);
        assertEquals(0, second.accepted);
    }

    @Test
    void aRefusedSmallPacketCanJoinTheNextTicksSupplyWithoutRetryingTheReceiver() {
        Grid grid = new Grid(UUID.randomUUID());
        Handler tiny = new Handler(IEnergyHandler.EnergyType.SEND);
        Handler large = new Handler(IEnergyHandler.EnergyType.SEND);
        Handler receiver = new Handler(IEnergyHandler.EnergyType.RECEIVE);
        receiver.quantum = 4;
        slot(grid, tiny); slot(grid, large); slot(grid, receiver);
        for (int i = 0; i < 200; i++) {
            tiny.extract = 1; large.extract = 1000; receiver.receive = 100;
            route(grid);
            assertEquals(i * 100, receiver.accepted);
            assertEquals(i == 0 ? 0 : i * 99 - 1, large.sent);
        }
        assertEquals(19900, receiver.accepted);
        assertEquals(tiny.sent + large.sent, receiver.accepted);
        assertEquals(200, tiny.sent);
    }

    @Test
    void clearingOverrideReadsPhysicalRole() {
        Handler handler = new Handler(IEnergyHandler.EnergyType.SEND);
        EnergyMachineManager.MachineMembership slot = slot(new Grid(UUID.randomUUID()), handler);
        handler.role = IEnergyHandler.EnergyType.RECEIVE;
        assertEquals(IEnergyHandler.EnergyType.RECEIVE, slot.resolveRole(handler,
            null, null, EnergyHandlerRuntime.FailureContext.UNKNOWN));
    }

    @Test
    void feRoleDiscoverySurvivesTicksSkippedByBudgetBackoff() {
        Tile tile = new Tile();
        FEHandler handler = new FEHandler();
        handler.bindBlockEntity(tile, org.mockito.Mockito.mock(HandlerInvalidationSink.class));
        handler.beginServerTick(1);
        tile.first.output = true;
        handler.beginServerTick(41);
        assertEquals(IEnergyHandler.EnergyType.STORAGE, handler.getType(null));
        handler.unbindBlockEntity();
    }

    @Test
    void shielderRefreshesMachineOnlyCoverage() {
        final int[] refreshed = {0};
        final boolean[] active = {true};
        final BlockPos pos = new BlockPos(100, 64, 100);
        index.registerMachineRoute(17, pos.toLong(), new MachineBindingIndex.Binding(index, new Entity(null).proxy,
            new Handler(IEnergyHandler.EnergyType.SEND), null, 17, pos.toLong()) {
            public void close() {} public void revoke() {} public void updateMachinePriority(int priority) {}
            public void refresh() { refreshed[0]++; }
        });
        index.commitPendingUpdates();
        ICirculationShielderBlockEntity shield = (ICirculationShielderBlockEntity) Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{ICirculationShielderBlockEntity.class}, (p, m, a) -> {
                switch (m.getName()) {
                    case "getBEPos": return pos;
                    case "getMaxScope": case "getScope": return 8;
                    case "isActive": return active[0];
                    default: throw new AssertionError(m.getName());
                }
            });
        CirculationShielderManager.INSTANCE.register(shield, 17);
        index.commitPendingUpdates();
        active[0] = false;
        CirculationShielderManager.INSTANCE.refreshActiveState(shield, 17);
        index.commitPendingUpdates();
        assertEquals(3, refreshed[0]);
        CirculationShielderManager.INSTANCE.unregister(shield, 17);
    }

    @Test
    @SuppressWarnings("unchecked")
    void unloadedMachinesWithoutResidencyRecordsReleaseLifecycleIdentity() throws Exception {
        EnergyMachineManager manager = EnergyMachineManager.INSTANCE;
        Field field = EnergyMachineManager.class.getDeclaredField("lifecyclePositions");
        field.setAccessible(true);
        MachineLifecyclePositionIndex<CFNBlockEntityEx> states =
            (MachineLifecyclePositionIndex<CFNBlockEntityEx>) field.get(manager);
        Entity entity = new Entity(null);
        int before = states.size();
        long generation = states.submit(91, entity.pos.toLong(), entity.proxy, MachineLifecyclePositionIndex.Action.DISCOVERED);
        states.markDeferred(91, entity.pos.toLong(), entity.proxy, generation, MachineLifecyclePositionIndex.Action.DISCOVERED);
        manager.scheduleDiscoveryThrottle(entity.proxy);
        manager.markChunkLoaded(91, entity.pos.getX() >> 4, 0);
        manager.markChunkUnloaded(91, entity.pos.getX() >> 4, 0);
        assertEquals(before, states.size());
        Method reconcile = EnergyMachineManager.class.getDeclaredMethod("reconcileMachineChunkResidency");
        reconcile.setAccessible(true);
        reconcile.invoke(manager);
        assertEquals(0, entity.timer);
    }

    @Test
    @SuppressWarnings("unchecked")
    void staleLifecycleCancelsDiscoveryRetryWithoutAnUnloadEvent() throws Exception {
        EnergyMachineManager manager = EnergyMachineManager.INSTANCE;
        Field field = EnergyMachineManager.class.getDeclaredField("lifecyclePositions");
        field.setAccessible(true);
        MachineLifecyclePositionIndex<CFNBlockEntityEx> states =
            (MachineLifecyclePositionIndex<CFNBlockEntityEx>) field.get(manager);
        Entity entity = new Entity(null);
        int before = states.size();
        long generation = states.submit(0, entity.pos.toLong(), entity.proxy, MachineLifecyclePositionIndex.Action.READY);
        manager.scheduleDiscoveryThrottle(entity.proxy);
        Method apply = EnergyMachineManager.class.getDeclaredMethod("applyLifecycleCommand", EnergyMachineManager.LifecycleCommand.class);
        apply.setAccessible(true);
        apply.invoke(manager, new EnergyMachineManager.LifecycleCommand(0, entity.pos.toLong(), entity.proxy,
            generation, MachineLifecyclePositionIndex.Action.READY, null));
        assertEquals(before, states.size());
        assertEquals(0, entity.timer);
    }

    @Test
    void failedManagerProbeDoesNotPreventCompatibleFallback() throws Exception {
        IEnergyHandlerManager broken = (IEnergyHandlerManager) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{IEnergyHandlerManager.class}, (p, m, a) -> { throw new IllegalStateException("not ready"); });
        IEnergyHandlerManager fallback = (IEnergyHandlerManager) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{IEnergyHandlerManager.class}, (p, m, a) -> {
                if (m.getName().equals("isAvailable")) return true;
                throw new AssertionError(m.getName());
            });
        Method select = com.circulation.circulation_networks.registry.RegistryEnergyHandler.class.getDeclaredMethod(
            "selectEnergyManagerExcluding", TileEntity.class, IEnergyHandlerManager[].class, IEnergyHandlerManager.class);
        select.setAccessible(true);
        assertSame(fallback, select.invoke(null, new Tile(), new IEnergyHandlerManager[]{broken, fallback}, null));
    }

    @Test
    void ic2TransfersFractionalEuWithoutIncorrectFeAccounting() throws Exception {
        EUHandler handler = new EUHandler();
        final double[] drawn = {0};
        Object source = Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{ic2.api.energy.tile.IEnergySource.class}, (p, m, a) -> {
                if (m.getName().equals("getOfferedEnergy")) return 3.75D - drawn[0];
                if (m.getName().equals("drawEnergy")) { drawn[0] += (double) a[0]; return null; }
                throw new AssertionError(m.getName());
            });
        Field send = EUHandler.class.getDeclaredField("send");
        send.setAccessible(true); send.set(handler, source);
        for (int amount = 1; amount <= 5; amount++) {
            assertEquals(amount, handler.extractBig(EnergyAmount.obtain(amount), null).asLongExact());
        }
        assertEquals(15 / 4.0, drawn[0]);
        assertEquals(0L, handler.extractLong(Long.MAX_VALUE, null));
        assertEquals(3.75D, drawn[0]);
        Object sink = Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{ic2.api.energy.tile.IEnergySink.class}, (p, m, a) -> {
                if (m.getName().equals("injectEnergy")) return Math.max(0.0, (double) a[1] - 0.5);
                if (m.getName().equals("getDemandedEnergy")) return 0.5;
                throw new AssertionError(m.getName());
            });
        Field receive = EUHandler.class.getDeclaredField("receive");
        receive.setAccessible(true); receive.set(handler, sink);
        assertEquals(2, handler.canReceiveBig(null).asLongExact());
        assertEquals(2, handler.receiveBig(EnergyAmount.obtain(4), null).asLongExact());
        assertEquals(1, handler.receiveBig(EnergyAmount.obtain(1), null).asLongExact());
    }

    private void tick(Runnable action) {
        index.beginServerTick(++epoch);
        try { action.run(); } finally { index.endServerTick(epoch); }
    }

    private void route(Grid grid) {
        tick(() -> EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(),
            grid.getParticipantIndex().receive(), EnergyMachineManager.Status.INTERACTION, epoch));
    }

    private EnergyMachineManager.MachineMembership slot(Grid grid, Handler handler) {
        Entity entity = new Entity(null);
        MachineBindingIndex.Binding binding = index.bindBlockEntity(entity.proxy, handler, null);
        EnergyMachineManager.MachineMembership slot = new EnergyMachineManager.MachineMembership(
            entity.proxy, entity.pos.toLong(), new EnergyMachineManager.Interaction());
        slot.attachGridTracking(grid, grid.getInteraction());
        slot.configure(grid, binding.account(), handler.bindingPolicy(), null, grid.getInteraction(), handler.role, 0,
            EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        return slot;
    }

    private static class Entity {
        int timer, stage;
        HandlerInvalidationSink sink;
        final BlockPos pos = new BlockPos(position++, 64, 0);
        final CFNBlockEntityEx proxy;
        Entity(TileEntity tile) {
            proxy = (CFNBlockEntityEx) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{CFNBlockEntityEx.class}, (p, m, a) -> {
                    switch (m.getName()) {
                        case "cfn_getWorld": return null;
                        case "cfn_removeMachineState": return null;
                        case "cfn_getDimensionId": return 0;
                        case "cfn_getBlockPos": return pos;
                        case "cfn_getTypeName": return "TestMachine";
                        case "cfn_bindEnergyHandler": sink = (HandlerInvalidationSink) a[1]; ((IEnergyHandler) a[0]).bindBlockEntity(tile, sink); return null;
                        case "cfn_getEnergyThrottleTimer": return timer;
                        case "cfn_setEnergyThrottleTimer": timer = (int) a[0]; return null;
                        case "cfn_getEnergyLastThrottleTimer": return stage;
                        case "cfn_setEnergyLastThrottleTimer": stage = (int) a[0]; return null;
                        case "cfn_getEnergyPriority": return 0;
                        case "cfn_isRemoved": case "cfn_isEnergyBlacklisted": case "cfn_isSupplyBlacklisted": return false;
                        case "hashCode": return System.identityHashCode(p);
                        case "equals": return p == a[0];
                        case "toString": return "TestMachine";
                        default: throw new AssertionError(m.getName());
                    }
                });
        }
    }

    private static class Input implements IEnergyStorage {
        int capacity = 100, accepted, inputProbes, outputProbes;
        boolean output;
        public boolean canExtract() { return output; }
        public boolean canReceive() { return true; }
        public int getEnergyStored() { return 0; }
        public int getMaxEnergyStored() { return capacity; }
        public int extractEnergy(int amount, boolean simulate) {
            if (simulate) ++outputProbes;
            return 0;
        }
        public int receiveEnergy(int amount, boolean simulate) {
            int result = Math.min(capacity, amount);
            if (simulate) ++inputProbes;
            else accepted += result;
            return result;
        }
    }

    private static class Tile extends TileEntity {
        boolean visible = true, sided, unsided;
        final Input first = new Input(), second = new Input();
        @Override @SuppressWarnings("unchecked")
        public <T> T getCapability(Capability<T> capability, EnumFacing side) {
            if (!visible || unsided && side != null) return null;
            return (T) (sided ? side == EnumFacing.DOWN ? first : side == EnumFacing.UP ? second : null : first);
        }
    }

    private static class Handler implements IEnergyHandler {
        long extract, receive, accepted, sent;
        int quantum = 1, failBinds, binds;
        EnergyType role;
        Handler(EnergyType role) { this.role = role; }
        public HandlerBindingPolicy bindingPolicy() { return HandlerBindingPolicy.DEFAULT; }
        public void bindBlockEntity(TileEntity tile, HandlerInvalidationSink sink) {
            binds++;
            if (failBinds > 0) { failBinds--; throw new IllegalStateException("temporarily unavailable"); }
        }
        public void unbindBlockEntity() {}
        public HandlerTickResult beginServerTick(long epoch) { return HandlerTickResult.UNCHANGED; }
        public void endServerTick(long epoch) {}
        public void bindItem(ItemStack stack, HubMetadata metadata) {}
        public void unbindItem() {}
        public EnergyType getType(HubMetadata metadata) { return role; }
        public boolean canExtract(IEnergyHandler handler, HubMetadata metadata) { return true; }
        public boolean canReceive(IEnergyHandler handler, HubMetadata metadata) { return true; }
        public EnergyNumericType getNumericType(HubMetadata metadata) { return EnergyNumericType.LONG; }
        public boolean hasReadOnlyLimits() { return true; }
        public int canExtractInt(HubMetadata m) { return Math.toIntExact(extract); }
        public int canReceiveInt(HubMetadata m) { return Math.toIntExact(receive); }
        public int extractInt(int amount, HubMetadata m) { return (int) extractLong(amount, m); }
        public int receiveInt(int amount, HubMetadata m) { return (int) receiveLong(amount, m); }
        public long canExtractLong(HubMetadata m) { return extract; }
        public long canReceiveLong(HubMetadata m) { return receive; }
        public long extractLong(long amount, HubMetadata m) {
            long result = Math.min(extract, amount); extract -= result; sent += result;
            return result;
        }
        public long receiveLong(long amount, HubMetadata m) {
            long result = Math.min(receive, amount) / quantum * quantum;
            receive -= result; accepted += result;
            return result;
        }
        public EnergyAmount canExtractBig(HubMetadata metadata) { return EnergyAmount.obtain(extract); }
        public EnergyAmount canReceiveBig(HubMetadata metadata) { return EnergyAmount.obtain(receive); }
        public EnergyAmount extractBig(EnergyAmount amount, HubMetadata metadata) {
            long result = Math.min(extract, amount.asLongExact()); extract -= result; sent += result;
            return EnergyAmount.obtain(result);
        }
        public EnergyAmount receiveBig(EnergyAmount amount, HubMetadata metadata) {
            long result = Math.min(receive, amount.asLongExact()) / quantum * quantum;
            receive -= result; accepted += result;
            return EnergyAmount.obtain(result);
        }
    }
}
