package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.energy.handler.MEKHandler;
import com.circulation.circulation_networks.network.Grid;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import mekanism.api.energy.IStrictEnergyAcceptor;
import mekanism.api.energy.IStrictEnergyStorage;
import mekanism.api.energy.IStrictEnergyOutputter;
import mekanism.api.energy.IEnergizedItem;
import mekanism.common.base.IEnergyWrapper;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MekRecoveryTest {
    private final MachineBindingIndex index = MachineBindingIndex.INSTANCE;
    private long epoch;

    @AfterEach
    void reset() { index.onServerStop(); }

    @Test
    void recoversAutomaticallyAfterRebindingWhileAllInputsAreUnavailable() throws Exception {
        MekTile tile = new MekTile();
        Entity entity = new Entity(tile);
        MEKHandler handler = new MEKHandler();
        MachineBindingIndex.Binding binding = index.bindBlockEntity(entity.proxy, handler, null);
        // A real dimension makes the repeated-failure manager fallback observable.
        entity.world = org.mockito.Mockito.mock(net.minecraft.world.World.class);
        java.lang.reflect.Field provider = net.minecraft.world.World.class.getField("provider");
        provider.setAccessible(true);
        provider.set(entity.world, org.mockito.Mockito.mock(net.minecraft.world.WorldProvider.class));
        assertEquals(IEnergyHandler.EnergyType.RECEIVE, handler.getType(null));
        tick(() -> assertEquals(400, handler.canReceiveInt(null)));

        tile.enabled = false;
        tick(() -> assertEquals(0, handler.canReceiveInt(null)));
        for (int i = 0; i < 1000; i++) tick(() -> {});
        assertFalse(binding.isActive());
        assertEquals(IEnergyHandler.EnergyType.INVALID, handler.getType(null));
        assertTrue(entity.binds <= 16, "failed bindings must back off, not scan every tick");
        assertEquals(0, entity.managerFallbacks, "temporarily unavailable faces must keep their compatible owner");

        tile.enabled = true;
        for (int i = 0; i < 201; i++) tick(() -> {});
        assertTrue(binding.isActive());
        assertEquals(IEnergyHandler.EnergyType.RECEIVE, handler.getType(null));
        tick(() -> assertEquals(400, handler.canReceiveInt(null)));
        tick(() -> {
            assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
            assertEquals(400, handler.receiveInt(400, null));
        });
        assertEquals(1000.0, tile.stored);
    }

    @Test
    void realRefusalClearsWarningEvenWithEmptyStoredEnergyAndNeverSimulates() {
        MekTile tile = new MekTile();
        Entity entity = new Entity(tile);
        MEKHandler handler = new MEKHandler();
        MachineBindingIndex.Binding binding = index.bindBlockEntity(entity.proxy, handler, null);
        Grid grid = new Grid(UUID.randomUUID());
        EnergyMachineManager.MachineMembership slot = new EnergyMachineManager.MachineMembership(
            entity.proxy, entity.pos.toLong(), new EnergyMachineManager.Interaction());
        slot.attachGridTracking(grid, grid.getInteraction());
        slot.configure(grid, binding.account(), handler.bindingPolicy(), null, grid.getInteraction(),
            IEnergyHandler.EnergyType.RECEIVE, 0, EnergyHandlerRuntime.FailureContext.UNKNOWN,
            "legacy:0");
        Object2ObjectOpenHashMap<String, LongSet> observers = new Object2ObjectOpenHashMap<>();
        observers.put("legacy:0", new LongOpenHashSet(new long[] {0L}));
        Object2ObjectOpenHashMap<String, LongSet> warnings = new Object2ObjectOpenHashMap<>();

        tick(() -> slot.prepareWarning(epoch, observers));
        slot.collectWarning(warnings, epoch, observers);
        assertTrue(warnings.get("legacy:0").contains(entity.pos.toLong()));

        warnings.clear();
        tile.accepting = false;
        MachineFixture source = new MachineFixture(310, IEnergyHandler.EnergyType.SEND, false).attach(grid, 0);
        tick(() -> {
            EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(), grid.getParticipantIndex().receive(),
                EnergyMachineManager.Status.INTERACTION, epoch);
            slot.prepareWarning(epoch, observers);
        });
        slot.collectWarning(warnings, epoch, observers);
        assertEquals(0, tile.simulatedTransfers);
        assertEquals(100, source.binding.account().reservedAmount().longValueExact());
        assertEquals(0.0, tile.getEnergy());
        assertTrue(tile.canReceiveEnergy(EnumFacing.DOWN));
        assertTrue(warnings.isEmpty());
        assertFalse(binding.account().hasCachedWarning());
        slot.detachGrid();
    }

    @Test
    void unknownStorageCapacityAllowsBoundedRealInputWithoutAFalseWarning() {
        MekTile tile = new MekTile();
        EnergyAccount account = index.bindBlockEntity(new Entity(tile).proxy, new MEKHandler(), null).account();
        for (double capacity : new double[]{0.0, 250.0, Double.NaN, 1000.0}) {
            tile.capacity = capacity;
            tick(() -> {
                account.activate(epoch);
                assertTrue(account.hasRemainingReceive(epoch, null));
                if (!(capacity > 0)) {
                    assertTrue(account.demand(epoch, null).limit()
                        <= com.circulation.circulation_networks.CFNConfig.energyUnknownLimit);
                }
            });
            account.recordWarning(epoch, null);
            assertEquals(capacity > 0.0, account.hasCachedWarning());
        }
        assertEquals(0, tile.simulatedTransfers);
    }

    private void tick(Runnable action) {
        index.beginServerTick(++epoch);
        try { action.run(); } finally { index.endServerTick(epoch); }
    }

    @Test
    void aFullMekMachineKeepsReceiveRoleAndRecoversAfterItsEnergyIsConsumed() {
        MekTile tile = new MekTile();
        tile.stored = tile.getMaxEnergy();
        Entity entity = new Entity(tile);
        MEKHandler handler = new MEKHandler();
        MachineBindingIndex.Binding binding = index.bindBlockEntity(entity.proxy, handler, null);
        Grid grid = new Grid(UUID.randomUUID());
        EnergyMachineManager.MachineMembership slot = new EnergyMachineManager.MachineMembership(
            entity.proxy, entity.pos.toLong(), new EnergyMachineManager.Interaction());
        slot.attachGridTracking(grid, grid.getInteraction());
        slot.configure(grid, binding.account(), handler.bindingPolicy(), null, grid.getInteraction(),
            IEnergyHandler.EnergyType.RECEIVE, 0, EnergyHandlerRuntime.FailureContext.UNKNOWN,
            "legacy:0");
        Object2ObjectOpenHashMap<String, LongSet> observers = new Object2ObjectOpenHashMap<>();
        observers.put("legacy:0", new LongOpenHashSet(new long[] {0L}));

        Object2ObjectOpenHashMap<String, LongSet> warnings = new Object2ObjectOpenHashMap<>();
        for (int i = 0; i < 200; i++) {
            tick(() -> {
                slot.prepareWarning(epoch, observers);
                assertTrue(binding.account().clean());
                assertFalse(binding.account().available());
            });
            slot.collectWarning(warnings, epoch, observers);
            assertTrue(warnings.isEmpty());
            assertEquals(IEnergyHandler.EnergyType.RECEIVE, handler.getType(null));
            assertTrue(binding.isActive());
        }
        assertEquals(0, entity.stage, "clean is not a failed energy sample");
        assertEquals(0, entity.timer);
        tile.stored = 0;
        tick(() -> {
            slot.prepareWarning(epoch, observers);
            assertFalse(binding.account().clean());
        });
        slot.collectWarning(warnings, epoch, observers);
        assertEquals(IEnergyHandler.EnergyType.RECEIVE, handler.getType(null));
        assertFalse(warnings.isEmpty());
        assertEquals(0, entity.stage);
        tick(() -> assertEquals(400, handler.canReceiveInt(null)));
        assertEquals(1, entity.binds);
        slot.detachGrid();
    }

    @Test
    void cleanUsesOneLiveMekSampleAndNeverHidesAvailableOutputOrUnknownCapacity() {
        BidirectionalTile tile = new BidirectionalTile();
        MEKHandler handler = new MEKHandler();
        index.bindBlockEntity(new Entity(tile).proxy, handler, null);
        tile.stored = tile.capacity;
        tick(() -> {
            assertFalse(handler.isClean(), "full storage can supply a consumer");
            assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
            assertEquals(400, handler.canExtractInt(null));
            assertEquals(1, tile.energyReads);
            assertEquals(1, tile.capacityReads);
        });
        tile.stored = 0;
        tick(() -> {
            assertFalse(handler.isClean(), "empty storage can receive");
            assertEquals(400, handler.canReceiveInt(null));
            assertEquals(2, tile.energyReads);
            assertEquals(2, tile.capacityReads);
        });
        tile.capacity = 2;
        tick(() -> assertTrue(handler.isClean(), "less than one FE is transferable"));
        tile.capacity = Double.NaN;
        tick(() -> {
            assertFalse(handler.isClean());
            assertTrue(handler.canReceiveInt(null) > 0);
        });
        assertEquals(0, tile.simulatedTransfers);
    }

    @Test
    void stableReceiverIsLazyAndRefreshesOnlyOncePerSelectedTick() {
        MekTile tile = new MekTile();
        MEKHandler handler = new MEKHandler();
        index.bindBlockEntity(new Entity(tile).proxy, handler, null);
        tile.faceChecks = 0;
        for (int i = 0; i < 1000; i++) tick(() -> {});
        assertEquals(0, tile.faceChecks, "unselected receivers must not probe faces");
        for (int i = 0; i < 200; i++) tick(() -> {
            for (int read = 0; read < 10; read++) handler.canReceiveInt(null);
        });
        assertEquals(200, tile.faceChecks, "selected receivers reuse the face for the whole tick");
    }

    @Test
    void cachedOrdinaryInterfaceStillRechecksRotatedFacesAndInvalidatesOnFailure() {
        class Rotating extends MekTile {
            EnumFacing input = EnumFacing.DOWN;
            boolean broken;

            @Override public boolean canReceiveEnergy(EnumFacing face) {
                if (broken) throw new IllegalStateException("port unloaded");
                return input == face;
            }

            @Override public double acceptEnergy(EnumFacing face, double amount, boolean simulate) {
                assertSame(input, face);
                return super.acceptEnergy(face, amount, simulate);
            }
        }
        var tile = new Rotating();
        var handler = new MEKHandler();
        handler.bindBlockEntity(tile, org.mockito.Mockito.mock(HandlerInvalidationSink.class));
        tile.stored = tile.capacity;
        handler.beginServerTick(1);
        assertTrue(handler.isClean());
        tile.input = EnumFacing.EAST;
        tile.stored = 0;
        handler.beginServerTick(2);
        assertFalse(handler.isClean());
        assertEquals(400, handler.canReceiveInt(null));
        assertEquals(100, handler.receiveInt(100, null));
        assertEquals(0, tile.simulatedTransfers);
        tile.broken = true;
        handler.beginServerTick(3);
        assertThrows(IllegalStateException.class, handler::isClean);
        assertEquals(IEnergyHandler.EnergyType.INVALID, handler.getType(null));
        assertEquals(HandlerTickResult.RETRY_BINDING, handler.beginServerTick(4));
        handler.unbindBlockEntity();
    }

    @Test
    void ordinaryWrapperRateIsLiveAndNeverSurvivesRebinding() {
        var tile = org.mockito.Mockito.mock(TileEntity.class,
            org.mockito.Mockito.withSettings().extraInterfaces(IEnergyWrapper.class));
        var wrapper = (IEnergyWrapper) tile;
        org.mockito.Mockito.when(tile.getPos()).thenReturn(BlockPos.ORIGIN);
        org.mockito.Mockito.when(wrapper.canReceiveEnergy(EnumFacing.DOWN)).thenReturn(true);
        org.mockito.Mockito.when(wrapper.getMaxEnergy()).thenReturn(1000.0D);
        org.mockito.Mockito.when(wrapper.getMaxOutput()).thenReturn(250.0D, 125.0D, 0.0D, 2.0D);
        var handler = new MEKHandler();
        var invalidation = org.mockito.Mockito.mock(HandlerInvalidationSink.class);
        handler.bindBlockEntity(tile, invalidation);
        assertEquals(100, handler.canReceiveInt(null));
        handler.beginServerTick(1);
        assertFalse(handler.isClean());
        assertEquals(50, handler.canReceiveInt(null));
        handler.beginServerTick(2);
        assertFalse(handler.isClean());
        assertEquals(400, handler.canReceiveInt(null));
        handler.beginServerTick(3);
        assertTrue(handler.isClean());
        handler.unbindBlockEntity();
        handler.bindBlockEntity(new MekTile(), invalidation);
        handler.beginServerTick(4);
        assertEquals(400, handler.canReceiveInt(null));
        org.mockito.Mockito.verify(wrapper, org.mockito.Mockito.times(4)).getMaxOutput();
        handler.unbindBlockEntity();
    }

    @Test
    void discoversNewInputRoleWithoutLosingExistingOutput() {
        BidirectionalTile tile = new BidirectionalTile();
        tile.enabled = false;
        MEKHandler handler = new MEKHandler();
        index.bindBlockEntity(new Entity(tile).proxy, handler, null);
        assertEquals(IEnergyHandler.EnergyType.SEND, handler.getType(null));
        tile.faceChecks = 0;
        for (int i = 0; i < 1000; i++) tick(() -> {});
        assertTrue(tile.faceChecks <= 306, "missing role discovery must be bounded to once per 20 ticks");
        tile.enabled = true;
        for (int i = 0; i < 20; i++) tick(() -> {});
        assertEquals(IEnergyHandler.EnergyType.STORAGE, handler.getType(null));
        tick(() -> {
            assertFalse(handler.isClean());
            assertEquals(400, handler.canReceiveInt(null));
            assertEquals(50, handler.receiveInt(50, null));
        });
        assertEquals(125.0D, tile.stored);
    }

    @Test
    void itemChargingUsesTheSameJouleConversionAsBlocks() {
        net.minecraft.init.Bootstrap.register();
        Battery battery = new Battery();
        ItemStack stack = new ItemStack(battery);
        MEKHandler handler = new MEKHandler();
        handler.bindItem(stack, null);
        assertFalse(handler.isClean());
        assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
        assertEquals(40, handler.canReceiveInt(null));
        assertEquals(30, handler.receiveInt(30, null));
        assertEquals(75.0, battery.stored);
        assertEquals(10, handler.receiveInt(30, null));
        assertEquals(100.0, battery.stored);
        assertTrue(handler.isClean());
        handler.unbindItem();
        battery.stored = battery.capacity;
        handler.bindItem(stack, null);
        assertTrue(handler.isClean());
        handler.unbindItem();
    }

    @Test
    void ordinaryStorageChoosesLargerNumericRangesWithoutExtraTransferSimulations() {
        MekTile tile = new MekTile();
        MEKHandler handler = new MEKHandler();
        index.bindBlockEntity(new Entity(tile).proxy, handler, null);
        tick(() -> {
            assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
            assertEquals(0, tile.simulatedTransfers);
            assertEquals(400, handler.canReceiveInt(null));
        });

        tile.capacity = 5.0E10;
        tick(() -> {
            assertEquals(EnergyNumericType.LONG, handler.getNumericType(null));
            assertEquals(0, tile.simulatedTransfers);
            assertEquals(20_000_000_000L, handler.canReceiveLong(null));
            assertEquals(3_000_000_001L, handler.receiveLong(3_000_000_001L, null));
        });

        tile.stored = 0.0D;
        tile.capacity = 2.5E30;
        tick(() -> {
            assertEquals(EnergyNumericType.BIG, handler.getNumericType(null));
            assertEquals(0, tile.simulatedTransfers);
            EnergyAmount available = handler.canReceiveBig(null);
            try {
                assertEquals(new BigInteger("1000000000000000000000000000000"), available.asBigInteger());
            } finally {
                available.recycle();
            }
            EnergyAmount request = EnergyAmount.obtain(new BigInteger("100000000000000000000"));
            EnergyAmount accepted = handler.receiveBig(request, null);
            try {
                assertEquals(new BigInteger("100000000000000000000"), accepted.asBigInteger());
                assertEquals(new BigInteger("100000000000000000000"), request.asBigInteger());
            } finally {
                accepted.recycle();
                request.recycle();
            }
        });
    }

    @Test
    void senderKeepsLongAndBigJouleConversionWithoutSimulatingReceiveDirection() {
        BidirectionalTile tile = new BidirectionalTile();
        tile.enabled = false;
        tile.capacity = 5.0E10;
        tile.stored = tile.capacity;
        MEKHandler handler = new MEKHandler();
        index.bindBlockEntity(new Entity(tile).proxy, handler, null);

        tick(() -> {
            assertEquals(EnergyNumericType.LONG, handler.getNumericType(null));
            assertEquals(20_000_000_000L, handler.canExtractLong(null));
            assertEquals(3_000_000_001L, handler.extractLong(3_000_000_001L, null));
            assertEquals(5.0E10 - 3_000_000_001L * 2.5D, tile.stored);
        });

        tile.capacity = 2.5E30;
        tile.stored = tile.capacity;
        tick(() -> {
            assertEquals(EnergyNumericType.BIG, handler.getNumericType(null));
            EnergyAmount available = handler.canExtractBig(null);
            EnergyAmount request = EnergyAmount.obtain(new BigInteger("100000000000000000000"));
            EnergyAmount extracted = handler.extractBig(request, null);
            try {
                assertEquals(new BigInteger("1000000000000000000000000000000"), available.asBigInteger());
                assertEquals(request.asBigInteger(), extracted.asBigInteger());
                assertEquals(new BigInteger("100000000000000000000"), request.asBigInteger());
                assertEquals(2.5E30 - request.doubleValue() * 2.5D, tile.stored);
            } finally {
                extracted.recycle();
                request.recycle();
                available.recycle();
            }
        });
        assertEquals(0, tile.simulatedTransfers);
    }

    @Test
    void itemRebindingChoosesNewRangeAndKeepsExactBigRemainingBudget() {
        net.minecraft.init.Bootstrap.register();
        Battery battery = new Battery();
        ItemStack stack = new ItemStack(battery);
        MEKHandler handler = new MEKHandler();
        battery.capacity = 5.0E10;
        battery.transferLimit = 5.0E10;
        handler.bindItem(stack, null);
        assertEquals(EnergyNumericType.LONG, handler.getNumericType(null));
        assertEquals(20_000_000_000L, handler.canReceiveLong(null));
        assertEquals(3_000_000_001L, handler.receiveLong(3_000_000_001L, null));
        handler.unbindItem();

        battery.stored = 0.0D;
        battery.capacity = 2.5E30;
        battery.transferLimit = 2.5E30;
        handler.bindItem(stack, null);
        assertEquals(EnergyNumericType.BIG, handler.getNumericType(null));
        EnergyAmount available = handler.canReceiveBig(null);
        BigInteger transfer = new BigInteger("100000000000000000000");
        EnergyAmount request = EnergyAmount.obtain(transfer);
        EnergyAmount accepted = handler.receiveBig(request, null);
        EnergyAmount remaining = handler.canReceiveBig(null);
        try {
            assertEquals(transfer, accepted.asBigInteger());
            assertEquals(transfer, request.asBigInteger());
            assertEquals(available.asBigInteger().subtract(transfer), remaining.asBigInteger());
            assertEquals(transfer.doubleValue() * 2.5D, battery.stored);
        } finally {
            remaining.recycle();
            accepted.recycle();
            request.recycle();
            available.recycle();
            handler.unbindItem();
        }

        battery.stored = 0.0D;
        battery.capacity = 1000.0D;
        battery.transferLimit = 100.0D;
        handler.bindItem(stack, null);
        assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
        assertEquals(40, handler.canReceiveInt(null));
        handler.unbindItem();
    }

    @Test
    void roleDiscoverySurvivesTicksSkippedByBudgetBackoff() {
        BidirectionalTile tile = new BidirectionalTile();
        tile.enabled = false;
        MEKHandler handler = new MEKHandler();
        index.bindBlockEntity(new Entity(tile).proxy, handler, null);
        index.beginServerTick(1);
        index.endServerTick(1);
        tile.enabled = true;
        // A throttled binding may never be called on the exact periodic tick.
        index.beginServerTick(41);
        index.endServerTick(41);
        assertEquals(IEnergyHandler.EnergyType.STORAGE, handler.getType(null));
    }

    private static class Battery extends Item implements IEnergizedItem {
        double stored;
        double capacity = 1000.0D;
        double transferLimit = 100.0D;
        public double getEnergy(ItemStack stack) { return stored; }
        public void setEnergy(ItemStack stack, double value) { stored = value; }
        public double getMaxEnergy(ItemStack stack) { return capacity; }
        public double getMaxTransfer(ItemStack stack) { return transferLimit; }
        public boolean canReceive(ItemStack stack) { return true; }
        public boolean canSend(ItemStack stack) { return true; }
    }

    private static class BidirectionalTile extends MekTile implements IStrictEnergyOutputter {
        public boolean canOutputEnergy(EnumFacing facing) { return true; }
        public double pullEnergy(EnumFacing facing, double amount, boolean simulate) {
            double extracted = Math.min(stored, amount);
            if (!simulate) stored -= extracted;
            return extracted;
        }
    }

    private static class MekTile extends TileEntity implements IStrictEnergyStorage, IStrictEnergyAcceptor {
        boolean enabled = true;
        boolean accepting = true;
        double stored;
        double capacity = 1000.0D;
        int faceChecks;
        int simulatedTransfers;
        int energyReads, capacityReads;
        public double getEnergy() { ++energyReads; return stored; }
        public void setEnergy(double amount) { stored = amount; }
        public double getMaxEnergy() { ++capacityReads; return capacity; }
        public boolean canReceiveEnergy(EnumFacing facing) { faceChecks++; return enabled; }
        public double acceptEnergy(EnumFacing facing, double amount, boolean simulate) {
            if (simulate) simulatedTransfers++;
            double accepted = enabled && accepting ? Math.min(getMaxEnergy() - stored, amount) : 0.0;
            if (!simulate) stored += accepted;
            return accepted;
        }
    }

    private static class Entity {
        int timer, stage, binds, managerFallbacks;
        net.minecraft.world.World world;
        final BlockPos pos = new BlockPos(1, 64, 1);
        final CFNBlockEntityEx proxy;
        Entity(TileEntity tile) {
            proxy = (CFNBlockEntityEx) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {CFNBlockEntityEx.class}, (p, method, args) -> {
                    switch (method.getName()) {
                        case "cfn_getWorld": return world;
                        case "cfn_removeMachineState": return null;
                        case "cfn_getMachineState": managerFallbacks++; return null;
                        case "cfn_getDimensionId": case "cfn_getEnergyPriority": return 0;
                        case "cfn_getBlockPos": return pos;
                        case "cfn_getTypeName": return "AuditMekReceiver";
                        case "cfn_bindEnergyHandler":
                            binds++;
                            ((IEnergyHandler) args[0]).bindBlockEntity(tile, (HandlerInvalidationSink) args[1]); return null;
                        case "cfn_getEnergyThrottleTimer": return timer;
                        case "cfn_setEnergyThrottleTimer": timer = (int) args[0]; return null;
                        case "cfn_getEnergyLastThrottleTimer": return stage;
                        case "cfn_setEnergyLastThrottleTimer": stage = (int) args[0]; return null;
                        case "cfn_isRemoved": case "cfn_isEnergyBlacklisted": case "cfn_isSupplyBlacklisted": return false;
                        case "hashCode": return System.identityHashCode(p);
                        case "equals": return p == args[0];
                        case "toString": return "AuditMekReceiver";
                        default: throw new AssertionError(method.getName());
                    }
                });
        }
    }
}
