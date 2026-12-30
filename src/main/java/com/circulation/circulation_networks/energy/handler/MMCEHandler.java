package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import hellfirepvp.modularmachinery.common.tiles.TileEnergyInputHatch;
import hellfirepvp.modularmachinery.common.tiles.TileEnergyOutputHatch;
import hellfirepvp.modularmachinery.common.tiles.base.TileEnergyHatch;
import hellfirepvp.modularmachinery.common.util.IEnergyHandlerAsync;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public class MMCEHandler implements IEnergyHandler.OnDemandCleanCheck {

    private static final HandlerBindingPolicy BINDING_POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
        HandlerBindingPolicy.RoleScope.FIXED,
        HandlerBindingPolicy.MappingScope.NONE,
        HandlerBindingPolicy.PairMatching.NONE
    );

    @Nullable
    private TileEnergyHatch hatch;
    private long remainingExtractBudget;
    private long remainingReceiveBudget;
    private long sampledLimit = -1;
    private EnergyType energyType = EnergyType.INVALID;
    private EnergyNumericType numericType = EnergyNumericType.INT;
    private long activeEpoch = Long.MIN_VALUE;

    public MMCEHandler() {
    }

    private static long getTransferLimit(TileEnergyHatch hatch) {
        var tier = hatch.getTier();
        if (tier == null) {
            return Long.MAX_VALUE;
        }
        long transferLimit = tier.transferLimit;
        return transferLimit > 0L ? transferLimit : Long.MAX_VALUE;
    }

    private static long getCurrentEnergy(TileEnergyHatch hatch) {
        return Math.max(0L, hatch.getCurrentEnergy());
    }

    private static long getRemainingCapacity(TileEnergyHatch hatch) {
        return Math.max(0L, Math.max(0L, hatch.getMaxEnergy()) - getCurrentEnergy(hatch));
    }

    private void clearTickState() {
        sampledLimit = -1;
        remainingExtractBudget = 0L;
        remainingReceiveBudget = 0L;
    }

    private void bindHatch(TileEntity tileEntity) {
        hatch = null;
        energyType = EnergyType.INVALID;
        if (tileEntity instanceof TileEnergyInputHatch inputHatch) {
            hatch = inputHatch;
            energyType = EnergyType.RECEIVE;
            return;
        }
        if (tileEntity instanceof TileEnergyOutputHatch outputHatch) {
            hatch = outputHatch;
            energyType = EnergyType.SEND;
        }
    }

    @Override
    public boolean hasReadOnlyLimits() { return true; }

    @Override
    public boolean isClean() {
        if (hatch == null) return false;
        // A hatch has exactly one direction. Consume this snapshot once.
        // The subsequent mutation still uses MMCE's atomic hatch operation.
        sampledLimit = energyType == EnergyType.SEND ? getCurrentEnergy(hatch) : getRemainingCapacity(hatch);
        return sampledLimit == 0;
    }

    private long takeLimit() {
        long value = sampledLimit;
        sampledLimit = -1;
        return value;
    }

    @Override
    public HandlerBindingPolicy bindingPolicy() {
        return BINDING_POLICY;
    }

    @Override
    public void bindBlockEntity(TileEntity tileEntity, HandlerInvalidationSink invalidationSink) {
        if (hatch != null) {
            throw new IllegalStateException("MMCE handler is already bound");
        }
        Objects.requireNonNull(invalidationSink, "invalidationSink");
        bindHatch(Objects.requireNonNull(tileEntity, "tileEntity"));
        if (hatch == null) {
            throw new IllegalArgumentException("MMCE handler requires an energy input or output hatch");
        }
        numericType = numericTypeForLimit(getTransferLimit(hatch));
    }

    @Override
    public HandlerTickResult beginServerTick(long epoch) {
        if (hatch == null) {
            throw new IllegalStateException("MMCE handler has no block-entity binding");
        }
        if (epoch <= activeEpoch) {
            throw new IllegalArgumentException("MMCE handler epoch must increase: previous " + activeEpoch + ", got " + epoch);
        }
        activeEpoch = epoch;
        sampledLimit = -1;
        long transferLimit = getTransferLimit(hatch);
        if (hatch instanceof TileEnergyInputHatch) {
            remainingReceiveBudget = transferLimit;
        } else if (hatch instanceof TileEnergyOutputHatch) {
            remainingExtractBudget = transferLimit;
        } else {
            throw new IllegalStateException("MMCE handler bound to an unsupported hatch type");
        }
        numericType = numericTypeForLimit(transferLimit);
        return HandlerTickResult.UNCHANGED;
    }

    @Override
    public void endServerTick(long epoch) {
        throw new IllegalStateException("MMCE handler uses begin-only tick lifecycle");
    }

    @Override
    public void unbindBlockEntity() {
        clearTickState();
        activeEpoch = Long.MIN_VALUE;
        hatch = null;
        energyType = EnergyType.INVALID;
        numericType = EnergyNumericType.INT;
    }

    @Override
    public void bindItem(ItemStack itemStack, @Nullable HubMetadata hubMetadata) {
        throw new IllegalStateException("MMCE does not support item energy bindings");
    }

    @Override
    public void unbindItem() {
        throw new UnsupportedOperationException("MMCE does not support item energy bindings");
    }

    @Override
    public EnergyNumericType getNumericType(@Nullable HubMetadata hubMetadata) {
        return numericType;
    }

    private static EnergyNumericType numericTypeForLimit(long transferLimit) {
        return transferLimit <= Integer.MAX_VALUE ? EnergyNumericType.INT : EnergyNumericType.LONG;
    }

    @Override
    public long extractLong(long maximum, @Nullable HubMetadata hubMetadata) {
        if (hatch == null || remainingExtractBudget <= 0L) {
            return 0L;
        }
        sampledLimit = -1;
        long transferred = transfer(hatch, Math.min(maximum, remainingExtractBudget), true);
        remainingExtractBudget -= transferred;
        return transferred;
    }

    @Override
    public long receiveLong(long maximum, @Nullable HubMetadata hubMetadata) {
        if (hatch == null || remainingReceiveBudget <= 0L) {
            return 0L;
        }
        sampledLimit = -1;
        long transferred = transfer(hatch, Math.min(maximum, remainingReceiveBudget), false);
        remainingReceiveBudget -= transferred;
        return transferred;
    }

    // MMCE can run recipes concurrently. Each delta is checked and applied under the hatch's own lock.
    static long transfer(IEnergyHandlerAsync storage, long maximum, boolean extract) {
        if (maximum <= 0L) return 0L;
        // A recipe may have changed the balance since the read-only limit was sampled.
        // The hatch's atomic result closes this direction on failure, just like a real FE zero.
        return (extract ? storage.extractEnergy(maximum) : storage.receiveEnergy(maximum)) ? maximum : 0L;
    }

    @Override
    public long canExtractLong(@Nullable HubMetadata hubMetadata) {
        if (hatch == null || remainingExtractBudget <= 0L) {
            return 0L;
        }
        return Math.min(sampledLimit >= 0 ? takeLimit() : getCurrentEnergy(hatch), remainingExtractBudget);
    }

    @Override
    public long canReceiveLong(@Nullable HubMetadata hubMetadata) {
        if (hatch == null || remainingReceiveBudget <= 0L) {
            return 0L;
        }
        return Math.min(sampledLimit >= 0 ? takeLimit() : getRemainingCapacity(hatch), remainingReceiveBudget);
    }

    @Override
    public int extractInt(int maximum, @Nullable HubMetadata hubMetadata) {
        return (int) extractLong(maximum, hubMetadata);
    }

    @Override
    public int receiveInt(int maximum, @Nullable HubMetadata hubMetadata) {
        return (int) receiveLong(maximum, hubMetadata);
    }

    @Override
    public int canExtractInt(@Nullable HubMetadata hubMetadata) {
        return (int) Math.min(Integer.MAX_VALUE, canExtractLong(hubMetadata));
    }

    @Override
    public int canReceiveInt(@Nullable HubMetadata hubMetadata) {
        return (int) Math.min(Integer.MAX_VALUE, canReceiveLong(hubMetadata));
    }

    @Override
    public EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(extractLong(maximum.asLongClamped(), hubMetadata));
    }

    @Override
    public EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(receiveLong(maximum.asLongClamped(), hubMetadata));
    }

    @Override
    public EnergyAmount canExtractBig(@Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(canExtractLong(hubMetadata));
    }

    @Override
    public EnergyAmount canReceiveBig(@Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(canReceiveLong(hubMetadata));
    }

    @Override
    public EnergyType getType(@Nullable HubMetadata hubMetadata) {
        return energyType;
    }

    @Override
    public boolean canExtract(IEnergyHandler receiveHandler, @Nullable HubMetadata hubMetadata) {
        return hatch != null && remainingExtractBudget > 0L && getCurrentEnergy(hatch) > 0L;
    }

    @Override
    public boolean canReceive(IEnergyHandler sendHandler, @Nullable HubMetadata hubMetadata) {
        return hatch != null && remainingReceiveBudget > 0L && getRemainingCapacity(hatch) > 0L;
    }
}
