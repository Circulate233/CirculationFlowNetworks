package com.circulation.circulation_networks.energy.handler;

import appeng.api.config.Actionable;
import appeng.api.config.PowerUnits;
import appeng.api.networking.energy.IEnergyGrid;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AE2BackendNumericTest {

    @Test
    void numericFamiliesShareDeferredReceiveBeyondLongRange() {
        IEnergyGrid grid = mock(IEnergyGrid.class);
        when(grid.getEnergyDemand(anyDouble())).thenReturn(PowerUnits.RF.convertTo(PowerUnits.AE, 1.0E22D));
        when(grid.injectPower(anyDouble(), eq(Actionable.MODULATE))).thenReturn(Double.MAX_VALUE);
        AE2BackendHandler backend = new AE2BackendHandler(grid);
        backend.beginServerTick(1L);

        assertEquals(EnergyNumericType.BIG, backend.getNumericType(null));
        assertEquals(Integer.MAX_VALUE, backend.canReceiveInt(null));
        assertEquals(Long.MAX_VALUE, backend.canReceiveLong(null));

        EnergyAmount demand = backend.canReceiveBig(null);
        EnergyAmount bigMaximum = EnergyAmount.obtain(BigInteger.ONE.shiftLeft(64));
        EnergyAmount rollback = EnergyAmount.obtain(123L);
        try {
            assertTrue(demand.compareTo(Long.MAX_VALUE) > 0);
            assertEquals(Integer.MAX_VALUE, backend.receiveInt(Integer.MAX_VALUE, null));
            assertEquals(Long.MAX_VALUE, backend.receiveLong(Long.MAX_VALUE, null));
            EnergyAmount accepted = backend.receiveBig(bigMaximum, null);
            try {
                assertNotSame(bigMaximum, accepted);
                assertEquals(BigInteger.ONE.shiftLeft(64), accepted.asBigInteger());
                assertEquals(accepted.asBigInteger(), bigMaximum.asBigInteger());
            } finally {
                accepted.recycle();
            }
            assertThrows(IllegalStateException.class, () -> backend.receiveBig(demand, null));
            backend.rollbackPendingReceive(rollback);
            verify(grid, never()).injectPower(anyDouble(), any(Actionable.class));
            verify(grid).getEnergyDemand(anyDouble());

            backend.endServerTick(1L);
            BigInteger expectedRejected = BigInteger.ONE.shiftLeft(64)
                .add(BigInteger.valueOf(Long.MAX_VALUE))
                .add(BigInteger.valueOf(Integer.MAX_VALUE))
                .subtract(BigInteger.valueOf(123L));
            verify(grid).injectPower(eq(PowerUnits.RF.convertTo(PowerUnits.AE, expectedRejected.doubleValue())),
                eq(Actionable.MODULATE));
            EnergyAmount rejected = backend.drainRejectedReceive();
            try {
                assertEquals(expectedRejected, rejected.asBigInteger());
            } finally {
                rejected.recycle();
            }
            EnergyAmount drained = backend.drainRejectedReceive();
            try {
                assertTrue(drained.isZero());
            } finally {
                drained.recycle();
            }
        } finally {
            demand.recycle();
            bigMaximum.recycle();
            rollback.recycle();
        }
    }

    @Test
    void modeTracksConvertedDemandAndCommitsNativeAmountsOnlyAtEnd() {
        IEnergyGrid grid = mock(IEnergyGrid.class);
        when(grid.getEnergyDemand(anyDouble())).thenReturn(
            PowerUnits.RF.convertTo(PowerUnits.AE, 123.75),
            PowerUnits.RF.convertTo(PowerUnits.AE, 0x1.0p40),
            PowerUnits.RF.convertTo(PowerUnits.AE, 0x1.0p63));
        when(grid.injectPower(anyDouble(), eq(Actionable.MODULATE)))
            .thenReturn(PowerUnits.RF.convertTo(PowerUnits.AE, 2.25), 0.0);
        AE2BackendHandler backend = new AE2BackendHandler(grid);
        backend.beginServerTick(1);
        verifyNoInteractions(grid);
        assertEquals(EnergyNumericType.INT, backend.getNumericType(null));
        assertEquals(123, backend.canReceiveInt(null));
        assertEquals(123, backend.receiveInt(123, null));
        assertThrows(IllegalStateException.class, () -> backend.receiveInt(1, null));
        verify(grid, never()).injectPower(anyDouble(), any(Actionable.class));
        backend.endServerTick(1);
        EnergyAmount rejected = backend.drainRejectedReceive();
        try { assertEquals(3, rejected.asLongExact()); }
        finally { rejected.recycle(); }

        backend.beginServerTick(2);
        assertEquals(EnergyNumericType.LONG, backend.getNumericType(null));
        assertEquals(1L << 40, backend.canReceiveLong(null));
        assertEquals(1L << 40, backend.receiveLong(1L << 40, null));
        backend.endServerTick(2);
        assertTrue(backend.drainRejectedReceive().isZero());
        backend.beginServerTick(3);
        assertEquals(EnergyNumericType.BIG, backend.getNumericType(null));
        EnergyAmount huge = backend.canReceiveBig(null);
        try { assertEquals(BigInteger.ONE.shiftLeft(63), huge.asBigInteger()); }
        finally { huge.recycle(); }
        backend.endServerTick(3);
        verify(grid, times(3)).getEnergyDemand(anyDouble());
        verify(grid, times(2)).injectPower(anyDouble(), eq(Actionable.MODULATE));
    }
}
