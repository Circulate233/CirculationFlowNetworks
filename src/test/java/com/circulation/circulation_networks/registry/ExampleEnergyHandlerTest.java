package com.circulation.circulation_networks.registry;

import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyAmounts;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Compiled example for both API guides. Register new Manager() during Forge init. */
public final class ExampleEnergyHandlerTest {
    public static final class Generator extends TileEntity {
        long stored;
        private volatile boolean disabled;

        // A machine event can wake a static handler even when its tick callbacks are skipped.
        public void setDisabled(boolean value) { disabled = value; }
    }

    public static final class Manager implements IEnergyHandlerManager {
        public boolean isAvailable(TileEntity tile) { return tile instanceof Generator; }
        public boolean isAvailable(ItemStack item) { return false; }
        public Class<? extends IEnergyHandler> getEnergyHandlerClass() { return Handler.class; }
        public int getPriority() { return 20; }
        public IEnergyHandler newBlockEntityInstance() { return new Handler(); }
        public IEnergyHandler newItemInstance() { throw new UnsupportedOperationException(); }
    }

    public static final class Handler implements IEnergyHandler {
        private Generator generator;

        public HandlerBindingPolicy bindingPolicy() { return HandlerBindingPolicy.DEFAULT; }
        public boolean hasReadOnlyLimits() { return true; }
        public boolean isClean() { return generator.disabled; }

        public void bindBlockEntity(TileEntity tile, HandlerInvalidationSink sink) {
            generator = (Generator) tile;
        }

        public void unbindBlockEntity() { generator = null; }
        public HandlerTickResult beginServerTick(long epoch) { return HandlerTickResult.UNCHANGED; }
        public void endServerTick(long epoch) {}
        public void bindItem(ItemStack item, HubMetadata m) { throw new UnsupportedOperationException(); }
        public void unbindItem() {}
        public EnergyType getType(HubMetadata m) { return EnergyType.SEND; }
        public boolean canExtract(IEnergyHandler other, HubMetadata m) { return true; }
        public boolean canReceive(IEnergyHandler other, HubMetadata m) { return false; }

        public EnergyNumericType getNumericType(HubMetadata m) {
            return generator.stored <= Integer.MAX_VALUE ? EnergyNumericType.INT : EnergyNumericType.LONG;
        }

        public int canExtractInt(HubMetadata m) { return (int) Math.min(Integer.MAX_VALUE, generator.stored); }
        public int canReceiveInt(HubMetadata m) { return 0; }
        public int extractInt(int maximum, HubMetadata m) { return (int) extractLong(maximum, m); }
        public int receiveInt(int maximum, HubMetadata m) { return 0; }

        public long canExtractLong(HubMetadata m) { return generator.stored; }
        public long canReceiveLong(HubMetadata m) { return 0; }
        public long extractLong(long maximum, HubMetadata m) {
            long actual = Math.min(generator.stored, Math.max(0L, maximum));
            generator.stored -= actual;
            if (actual > 0) generator.markDirty();
            return actual;
        }
        public long receiveLong(long maximum, HubMetadata m) { return 0; }

        public EnergyAmount canExtractBig(HubMetadata m) { return EnergyAmount.obtain(generator.stored); }
        public EnergyAmount canReceiveBig(HubMetadata m) { return EnergyAmounts.ZERO; }
        public EnergyAmount extractBig(EnergyAmount maximum, HubMetadata m) {
            return EnergyAmount.obtain(extractLong(maximum.asLongClamped(), m));
        }
        public EnergyAmount receiveBig(EnergyAmount maximum, HubMetadata m) { return EnergyAmounts.ZERO; }
    }

    @Test void cleanFlagFollowsDeviceEventsAndTheCurrentBinding() {
        IEnergyHandler handler = new Manager().newBlockEntityInstance();
        Generator tile = new Generator();
        HandlerInvalidationSink sink = org.mockito.Mockito.mock(HandlerInvalidationSink.class);
        tile.stored = 40;
        handler.bindBlockEntity(tile, sink);
        try {
            tile.setDisabled(true);
            assertTrue(handler.isClean());
            tile.setDisabled(false);
            assertFalse(handler.isClean());
            assertEquals(40, handler.canExtractInt(null));
            tile.setDisabled(true);
        } finally {
            handler.unbindBlockEntity();
        }
        handler.bindBlockEntity(new Generator(), sink);
        try {
            assertFalse(handler.isClean());
        } finally {
            handler.unbindBlockEntity();
        }
    }

    @Test void generatorSelectsItsWidthForEachRound() {
        Manager manager = new Manager();
        RegistryEnergyHandler.validateEnergyHandlerClass(manager.getEnergyHandlerClass());
        IEnergyHandler handler = manager.newBlockEntityInstance();
        Generator tile = new Generator();
        tile.stored = (1L << 35) + 20;
        handler.bindBlockEntity(tile, org.mockito.Mockito.mock(HandlerInvalidationSink.class));
        try {
            assertEquals(EnergyNumericType.LONG, handler.getNumericType(null));
            assertTrue(handler.hasReadOnlyLimits());
            assertEquals(tile.stored, handler.canExtractLong(null));
            assertEquals(1L << 35, handler.extractLong(1L << 35, null));
            assertEquals(EnergyNumericType.INT, handler.getNumericType(null));
            assertEquals(20, handler.canExtractInt(null));
            assertEquals(20, handler.extractInt(50, null));
            assertEquals(0, tile.stored);
        } finally {
            handler.unbindBlockEntity();
        }
    }
}
