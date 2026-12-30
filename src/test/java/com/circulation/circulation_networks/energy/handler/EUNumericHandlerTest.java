package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import ic2.api.energy.tile.IEnergySink;
import ic2.api.energy.tile.IEnergySource;
import ic2.api.item.ElectricItem;
import ic2.api.item.IElectricItemManager;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EUNumericHandlerTest {

    @Test
    void cleanNeedsBothEuDirectionsBelowOneFeAndReusesTheFirstReading() throws ReflectiveOperationException {
        var handler = new EUHandler();
        var source = mock(IEnergySource.class);
        var sink = mock(IEnergySink.class);
        setBackend(handler, "send", source);
        setBackend(handler, "receive", sink);
        when(source.getOfferedEnergy()).thenReturn(0.24, 0.0, 0.25, 0.0);
        when(sink.getDemandedEnergy()).thenReturn(0.24, 1.5);
        assertTrue(handler.isClean());
        assertFalse(handler.isClean());
        assertEquals(6, handler.canReceiveLong(null));
        assertFalse(handler.isClean());
        assertEquals(1, handler.canExtractLong(null));
        assertEquals(0, handler.extractLong(1, null), "recheck before calling void drawEnergy");
        verify(source, times(4)).getOfferedEnergy();
        verify(sink, times(2)).getDemandedEnergy();
        verify(source, never()).drawEnergy(anyDouble());
    }

    @Test
    void cleanEuItemSamplesOncePerBindingAndRechecksWhenAnotherGridHasChargedIt() {
        var previous = ElectricItem.manager;
        var manager = mock(IElectricItemManager.class);
        try {
            ElectricItem.manager = manager;
            var stack = ItemStack.EMPTY;
            when(manager.getMaxCharge(stack)).thenReturn(100.0);
            when(manager.getCharge(stack)).thenReturn(100.0, 98.25, 99.25);
            var handler = new EUHandler();
            handler.bindItem(stack, null);
            assertTrue(handler.isClean());
            handler.unbindItem();
            handler.bindItem(stack, null);
            assertFalse(handler.isClean());
            assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
            assertEquals(7, handler.canReceiveInt(null));
            verify(manager, times(2)).getMaxCharge(stack);
            verify(manager, times(2)).getCharge(stack);
            assertEquals(3, handler.canReceiveInt(null));
            verify(manager, times(3)).getCharge(stack);
            handler.unbindItem();
        } finally {
            ElectricItem.manager = previous;
        }
    }

    @Test
    void primitiveFamiliesKeepFractionalEuAndClampOversizedBudgets() throws ReflectiveOperationException {
        EUHandler handler = new EUHandler();
        IEnergySource source = mock(IEnergySource.class);
        when(source.getOfferedEnergy()).thenReturn(Double.MAX_VALUE);
        setBackend(handler, "send", source);

        IEnergySink sink = mock(IEnergySink.class);
        when(sink.getDemandedEnergy()).thenReturn(0.75D);
        when(sink.injectEnergy(any(), anyDouble(), anyDouble())).thenAnswer(invocation ->
            Math.max(0.0D, (double) invocation.getArgument(1) - 0.75D));
        setBackend(handler, "receive", sink);

        assertEquals(EnergyNumericType.LONG, handler.getNumericType(null));
        assertEquals(Integer.MAX_VALUE, handler.canExtractInt(null));
        assertEquals(Long.MAX_VALUE, handler.canExtractLong(null));
        assertEquals(3, handler.canReceiveInt(null));
        assertEquals(3L, handler.canReceiveLong(null));
        assertEquals(1, handler.extractInt(1, null));
        verify(source).drawEnergy(0.25D);
        assertEquals(3L, handler.receiveLong(5L, null));
        assertEquals(2, handler.receiveInt(2, null));
    }

    @Test
    void bigFamilyPreservesCallerMaximumAndNativeExactTransferCap() throws ReflectiveOperationException {
        EUHandler handler = new EUHandler();
        IEnergySource source = mock(IEnergySource.class);
        when(source.getOfferedEnergy()).thenReturn(Double.POSITIVE_INFINITY);
        setBackend(handler, "send", source);

        IEnergySink sink = mock(IEnergySink.class);
        when(sink.getDemandedEnergy()).thenReturn(Double.POSITIVE_INFINITY);
        when(sink.injectEnergy(any(), anyDouble(), anyDouble())).thenAnswer(invocation ->
            (double) invocation.getArgument(1) / 2.0D);
        setBackend(handler, "receive", sink);

        BigInteger huge = BigInteger.ONE.shiftLeft(100);
        EnergyAmount maximum = EnergyAmount.obtain(huge);
        EnergyAmount offered = handler.canExtractBig(null);
        EnergyAmount demanded = handler.canReceiveBig(null);
        EnergyAmount extracted = handler.extractBig(maximum, null);
        EnergyAmount received = handler.receiveBig(maximum, null);
        try {
            assertEquals(Long.MAX_VALUE, offered.asLongExact());
            assertEquals(Long.MAX_VALUE, demanded.asLongExact());
            assertEquals(1L << 52, extracted.asLongExact());
            assertEquals(1L << 51, received.asLongExact());
            assertEquals(huge, maximum.asBigInteger());
            verify(source).drawEnergy((double) (1L << 50));
        } finally {
            received.recycle();
            extracted.recycle();
            demanded.recycle();
            offered.recycle();
            maximum.recycle();
        }
    }

    private static void setBackend(EUHandler handler, String name, Object backend) throws ReflectiveOperationException {
        Field field = EUHandler.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(handler, backend);
    }
}
