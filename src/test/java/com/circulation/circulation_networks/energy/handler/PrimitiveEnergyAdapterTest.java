package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.energy.manager.EIOHandlerManager;
import crazypants.enderio.base.machine.baselegacy.AbstractGeneratorEntity;
import crazypants.enderio.base.power.IPowerStorage;
import crazypants.enderio.powertools.machine.capbank.TileCapBank;
import crazypants.enderio.powertools.machine.capbank.network.ICapBankNetwork;
import hellfirepvp.modularmachinery.common.util.IEnergyHandlerAsync;
import hellfirepvp.modularmachinery.common.tiles.TileEnergyInputHatch;
import hellfirepvp.modularmachinery.common.tiles.TileEnergyOutputHatch;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.energy.EnergyStorage;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class PrimitiveEnergyAdapterTest {

    @Test
    void cleanHatchesUseCurrentCapacityWithoutTrialTransfersAndRefreshEveryTick() {
        var output = mock(TileEnergyOutputHatch.class);
        var input = mock(TileEnergyInputHatch.class);
        long full = 1L << 42;
        when(input.getMaxEnergy()).thenReturn(full);
        when(input.getCurrentEnergy()).thenReturn(full, 50L, full);
        when(output.getCurrentEnergy()).thenReturn(0L, full, 0L);
        var sender = new MMCEHandler();
        var receiver = new MMCEHandler();
        sender.bindBlockEntity(output, mock(HandlerInvalidationSink.class));
        receiver.bindBlockEntity(input, mock(HandlerInvalidationSink.class));
        for (int epoch = 1; epoch <= 3; ++epoch) {
            sender.beginServerTick(epoch);
            receiver.beginServerTick(epoch);
            assertEquals(epoch != 2, sender.isClean());
            assertEquals(epoch != 2, receiver.isClean());
            if (epoch == 2) {
                assertEquals(full, sender.canExtractLong(null));
                assertEquals(full - 50, receiver.canReceiveLong(null));
            }
        }
        verify(input, times(3)).getCurrentEnergy();
        verify(output, times(3)).getCurrentEnergy();
        verify(input, never()).receiveEnergy(anyLong());
        verify(output, never()).extractEnergy(anyLong());
        sender.unbindBlockEntity();
        receiver.unbindBlockEntity();
    }

    @Test
    void sharedCapBankOnlySkipsWhenBothDirectionsAreUnavailable() {
        IPowerStorage storage = mock(IPowerStorage.class);
        long full = 1L << 42;
        when(storage.getMaxEnergyStoredL()).thenReturn(full);
        when(storage.getEnergyStoredL()).thenReturn(full, full, 0L, 0L);
        when(storage.getMaxOutput()).thenReturn(0, 100, 100, 100);
        when(storage.getMaxInput()).thenReturn(100, 0, 100);
        var handler = new EIOBackendHandler(storage);
        assertTrue(handler.isClean());
        assertFalse(handler.isClean());
        assertEquals(100, handler.canExtractInt(null));
        assertTrue(handler.isClean());
        assertFalse(handler.isClean());
        assertEquals(100, handler.canReceiveInt(null));
        verify(storage, times(4)).getEnergyStoredL();
        verify(storage, times(3)).getMaxInput();
        verify(storage, times(3)).getMaxEnergyStoredL();
        verify(storage, never()).addEnergy(anyInt());
    }

    @Test
    void mmceUsesOneAtomicOperationEvenWhenRecipesChangeTheBalance() {
        var hatch = mock(IEnergyHandlerAsync.class);
        long amount = (long) Integer.MAX_VALUE + 1L;
        when(hatch.extractEnergy(amount)).thenReturn(true);
        when(hatch.receiveEnergy(amount)).thenReturn(true);
        assertEquals(0L, MMCEHandler.transfer(hatch, 0L, false));
        assertEquals(0L, MMCEHandler.transfer(hatch, -1L, true));
        verifyNoInteractions(hatch);
        assertEquals(amount, MMCEHandler.transfer(hatch, amount, true));
        assertEquals(amount, MMCEHandler.transfer(hatch, amount, false));
        verify(hatch).extractEnergy(amount);
        verify(hatch).receiveEnergy(amount);
        verifyNoMoreInteractions(hatch);

        assertEquals(0L, MMCEHandler.transfer(hatch, 100L, true));
        assertEquals(0L, MMCEHandler.transfer(hatch, 100L, false));
        verify(hatch).extractEnergy(100L);
        verify(hatch).receiveEnergy(100L);
        verifyNoMoreInteractions(hatch);

        when(hatch.extractEnergy(75L)).thenReturn(true);
        when(hatch.receiveEnergy(20L)).thenReturn(true);
        assertEquals(75L, MMCEHandler.transfer(hatch, 75L, true));
        assertEquals(20L, MMCEHandler.transfer(hatch, 20L, false));
        verify(hatch).extractEnergy(75L);
        verify(hatch).receiveEnergy(20L);
        verifyNoMoreInteractions(hatch);
    }

    @Test
    void feDiscoveryStopsAtTheFirstCompleteMatchAndRevalidatesAtFirstAccess() {
        class Tile extends TileEntity {
            EnumFacing face = EnumFacing.DOWN;
            EnergyStorage storage = new EnergyStorage(100, 100, 100, 25);
            int reads;

            @Override
            @SuppressWarnings("unchecked")
            public <T> T getCapability(Capability<T> capability, EnumFacing side) {
                ++reads;
                return side == face ? (T) storage : null;
            }
        }
        Tile tile = new Tile();
        FEHandler handler = new FEHandler();
        handler.bindBlockEntity(tile, mock(HandlerInvalidationSink.class));
        assertEquals(1, tile.reads);
        handler.beginServerTick(1L);
        assertEquals(2, tile.reads);
        EnergyStorage old = tile.storage;
        tile.storage = new EnergyStorage(100, 100, 100, 85);
        assertEquals(85, handler.canExtractInt(null));
        assertEquals(15, handler.canReceiveInt(null));
        assertEquals(3, tile.reads);
        assertEquals(20, handler.extractInt(20, null));
        assertEquals(25, old.getEnergyStored());

        handler.beginServerTick(2L);
        tile.face = EnumFacing.UP;
        assertEquals(65, handler.canExtractInt(null));
        assertEquals(6, tile.reads); // cached DOWN, then DOWN and UP in the fallback scan
        handler.beginServerTick(3L);
        tile.face = null;
        assertEquals(35, handler.canReceiveInt(null));
        assertEquals(14, tile.reads); // cached UP, all six sides, then unsided
        handler.beginServerTick(4L);
        tile.storage = null;
        assertEquals(0, handler.canExtractInt(null));
        assertEquals(0, handler.canReceiveInt(null));
        assertEquals(HandlerTickResult.RETRY_BINDING, handler.beginServerTick(5L));
        handler.unbindBlockEntity();
    }

    @Test
    void firstActualTransferCanRefreshEitherDirectionAndCannotUseAStaleFace() {
        class Tile extends TileEntity {
            int probes;
            EnergyStorage storage = new EnergyStorage(100, 100, 100, 50);

            @Override
            @SuppressWarnings("unchecked")
            public <T> T getCapability(Capability<T> capability, EnumFacing side) {
                ++probes;
                return side == EnumFacing.DOWN ? (T) storage : null;
            }
        }
        Tile tile = new Tile();
        FEHandler handler = new FEHandler();
        handler.bindBlockEntity(tile, mock(HandlerInvalidationSink.class));
        handler.beginServerTick(1L);
        int probes = tile.probes;
        EnergyStorage original = tile.storage;
        tile.storage = new EnergyStorage(100, 100, 100, 80);
        assertEquals(20, handler.receiveInt(50, null));
        assertEquals(50, original.getEnergyStored());
        assertEquals(100, handler.canExtractInt(null));
        assertEquals(15, handler.extractInt(15, null));
        assertEquals(probes + 1, tile.probes);

        handler.beginServerTick(2L);
        EnergyStorage previous = tile.storage;
        tile.storage = new EnergyStorage(100, 100, 100, 5);
        assertEquals(5, handler.extractInt(80, null));
        assertEquals(85, previous.getEnergyStored());
        assertEquals(100, handler.canReceiveInt(null));
        assertEquals(probes + 2, tile.probes);

        handler.beginServerTick(3L);
        tile.storage = null;
        assertEquals(0, handler.receiveInt(20, null));
        int failed = tile.probes;
        tile.storage = original;
        assertEquals(0, handler.canReceiveInt(null));
        assertEquals(0, handler.extractInt(10, null));
        assertEquals(failed, tile.probes);
        assertEquals(HandlerTickResult.RETRY_BINDING, handler.beginServerTick(4L));
        handler.unbindBlockEntity();
    }

    @Test
    void feUsesSelectedFaceAcrossAllNumericFamilies() {
        EnergyStorage first = new EnergyStorage(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);
        EnergyStorage second = new EnergyStorage(100, 100, 100, 0);
        TileEntity tile = new TileEntity() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> T getCapability(Capability<T> capability, EnumFacing side) {
                return (T) (side == EnumFacing.DOWN ? first : side == EnumFacing.UP ? second : null);
            }
        };
        FEHandler handler = new FEHandler();
        handler.bindBlockEntity(tile, mock(HandlerInvalidationSink.class));
        handler.beginServerTick(1L);

        assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
        assertEquals(100, handler.canReceiveInt(null));
        assertEquals(40, handler.receiveInt(40, null));
        assertEquals(60L, handler.canReceiveLong(null));
        assertEquals(60L, handler.receiveLong(Long.MAX_VALUE, null));
        assertEquals(100, second.getEnergyStored());
        assertEquals(0, handler.receiveInt(1, null));

        BigInteger wideValue = BigInteger.ONE.shiftLeft(70);
        EnergyAmount wideMaximum = EnergyAmount.obtain(wideValue);
        EnergyAmount budget = handler.canExtractBig(null);
        EnergyAmount extracted = handler.extractBig(wideMaximum, null);
        try {
            assertEquals(Integer.MAX_VALUE, budget.asLongExact());
            assertEquals(Integer.MAX_VALUE, extracted.asLongExact());
            assertNotSame(wideMaximum, extracted);
            assertEquals(wideValue, wideMaximum.asBigInteger());
        } finally {
            wideMaximum.recycle();
            budget.recycle();
            extracted.recycle();
        }
        assertEquals(100, handler.canExtractInt(null));
        assertEquals(100L, handler.extractLong(Long.MAX_VALUE, null));
        assertEquals(0, first.getEnergyStored());
        assertEquals(0, second.getEnergyStored());
        handler.unbindBlockEntity();
    }

    @Test
    void emptyLegacyGeneratorKeepsItsConnectedOutputButDisconnectStillRetries() {
        var generator = mock(AbstractGeneratorEntity.class);
        when(generator.canConnectEnergy(EnumFacing.DOWN)).thenReturn(true);
        when(generator.getMaxEnergySent()).thenReturn(100);
        when(generator.getEnergyStored()).thenReturn(100);
        var handler = new EIOHandler();
        handler.bindBlockEntity(generator, mock(HandlerInvalidationSink.class));
        when(generator.getMaxEnergySent()).thenReturn(0);
        when(generator.getEnergyStored()).thenReturn(0);
        clearInvocations(generator);
        assertEquals(HandlerTickResult.UNCHANGED, handler.beginServerTick(1));
        assertTrue(handler.isClean());
        assertEquals(0, handler.canExtractInt(null));
        verify(generator).canConnectEnergy(EnumFacing.DOWN);
        verify(generator).getMaxEnergySent();

        when(generator.getMaxEnergySent()).thenReturn(15);
        when(generator.getEnergyStored()).thenReturn(100);
        assertEquals(HandlerTickResult.UNCHANGED, handler.beginServerTick(2));
        assertFalse(handler.isClean());
        assertEquals(15, handler.canExtractInt(null));
        assertEquals(15, handler.extractInt(35, null));
        verify(generator).setEnergyStored(85);

        when(generator.canConnectEnergy(EnumFacing.DOWN)).thenReturn(false);
        assertEquals(HandlerTickResult.UNCHANGED, handler.beginServerTick(3));
        assertFalse(handler.isClean());
        assertEquals(0, handler.canExtractInt(null));
        assertEquals(HandlerTickResult.RETRY_BINDING, handler.beginServerTick(4));
        handler.unbindBlockEntity();
    }

    @Test
    void capBankReleasesOriginalStorageAfterEndpointChangesNetwork() {
        var first = mock(ICapBankNetwork.class);
        var second = mock(ICapBankNetwork.class);
        TileCapBank bank = mock(TileCapBank.class);
        when(bank.getNetwork()).thenReturn(first, second);
        when(bank.isInputEnabled(any(EnumFacing.class))).thenReturn(true);
        EIOHandler a = new EIOHandler();
        a.bindBlockEntity(bank, mock(HandlerInvalidationSink.class));
        var provider = EIOHandlerManager.INSTANCE;
        var original = provider.acquireSharedBackend(a);
        var alias = provider.acquireSharedBackend(a);
        assertSame(original, alias);
        assertEquals(HandlerTickResult.STATE_CHANGED, a.beginServerTick(1));
        var replacement = provider.acquireSharedBackend(a);
        assertNotSame(original, replacement);
        provider.releaseSharedBackend(a, original);
        provider.releaseSharedBackend(a, alias);
        assertThrows(IllegalStateException.class, () -> provider.releaseSharedBackend(a, alias));
        var current = provider.acquireSharedBackend(a);
        assertSame(replacement, current);
        provider.releaseSharedBackend(a, current);
        when(bank.getNetwork()).thenReturn(first);
        assertEquals(HandlerTickResult.STATE_CHANGED, a.beginServerTick(2));
        var next = provider.acquireSharedBackend(a);
        assertNotSame(original, next);
        a.unbindBlockEntity();
        provider.releaseSharedBackend(a, replacement);
        provider.releaseSharedBackend(a, next);
    }

    @Test
    void sharedCapBankPreservesIntTransferBoundWithLongCapacity() {
        IPowerStorage storage = mock(IPowerStorage.class);
        long initialEnergy = 5L * Integer.MAX_VALUE;
        AtomicLong energy = new AtomicLong(initialEnergy);
        when(storage.getEnergyStoredL()).thenAnswer(invocation -> energy.get());
        when(storage.getMaxEnergyStoredL()).thenReturn(Long.MAX_VALUE);
        when(storage.getMaxOutput()).thenReturn(Integer.MAX_VALUE);
        when(storage.getMaxInput()).thenReturn(Integer.MAX_VALUE);
        when(storage.addEnergy(anyInt())).thenAnswer(invocation -> {
            int requested = invocation.getArgument(0);
            int accepted = Math.min(100, Math.max(-100, requested));
            energy.addAndGet(accepted);
            return accepted;
        });
        EIOBackendHandler handler = new EIOBackendHandler(storage);

        assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
        assertEquals(Integer.MAX_VALUE, handler.canReceiveInt(null));
        assertEquals((long) Integer.MAX_VALUE, handler.canExtractLong(null));
        assertEquals(0, handler.receiveInt(0, null));
        verify(storage, never()).addEnergy(anyInt());
        assertEquals(100L, handler.receiveLong(Long.MAX_VALUE, null));
        verify(storage).addEnergy(Integer.MAX_VALUE);
        assertEquals(initialEnergy + 100L, energy.get());

        EnergyAmount maximum = EnergyAmount.obtain(BigInteger.ONE.shiftLeft(70));
        EnergyAmount extracted = handler.extractBig(maximum, null);
        try {
            assertEquals(BigInteger.ONE.shiftLeft(70), maximum.asBigInteger());
            assertEquals(100L, extracted.asLongExact());
            assertNotSame(maximum, extracted);
        } finally {
            maximum.recycle();
            extracted.recycle();
        }
        verify(storage).addEnergy(-Integer.MAX_VALUE);
        assertEquals(initialEnergy, energy.get());

        when(storage.isCreative()).thenReturn(true);
        when(storage.addEnergy(anyInt())).thenReturn(0);
        assertEquals(200, handler.extractInt(200, null));
        assertEquals(0, handler.receiveInt(200, null));
        assertEquals(initialEnergy, energy.get());
    }
}
