package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import appeng.api.config.Actionable;
import appeng.api.config.PowerUnits;
import appeng.api.networking.energy.IEnergyGrid;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyAmounts;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.manager.DeferredReceiveCommit;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.utils.EnergyAmountConversionUtils;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Objects;

public final class AE2BackendHandler implements IEnergyHandler.OnDemandCleanCheck, DeferredReceiveCommit {

    private static final HandlerBindingPolicy BINDING_POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK,
        HandlerBindingPolicy.RoleScope.FIXED,
        HandlerBindingPolicy.MappingScope.NONE,
        HandlerBindingPolicy.PairMatching.NONE
    );

    private final IEnergyGrid energyGrid;
    // Endpoints reuse their traversal sets. Keep an immutable identity snapshot only for bridged grids.
    @Nullable private final IEnergyGrid[] component;
    private int endpoints;
    private long initialDemand;
    private long pendingReceive;
    private long rejectedReceive;
    @Nullable private BigInteger largeDemand;
    @Nullable private BigInteger largePending;
    @Nullable private BigInteger largeRejected;
    private long activeEpoch = Long.MIN_VALUE;
    private boolean demandInitialized;
    private RuntimeException demandInitializationFailure;
    private boolean closed;

    public AE2BackendHandler(IEnergyGrid energyGrid) {
        this(energyGrid, null);
    }

    public AE2BackendHandler(IEnergyGrid energyGrid, @Nullable ReferenceSet<IEnergyGrid> grids) {
        this.energyGrid = Objects.requireNonNull(energyGrid, "energyGrid");
        component = grids == null || grids.size() == 1 ? null : grids.toArray(new IEnergyGrid[grids.size()]);
    }

    public int gridCount() {
        return component == null ? 1 : component.length;
    }

    public IEnergyGrid gridAt(int index) {
        if (component != null) return component[index];
        if (index != 0) throw new IndexOutOfBoundsException();
        return energyGrid;
    }

    /** Only the manager changes endpoint ownership, on the server thread. */
    public void retainEndpoint() {
        requireOpen();
        endpoints = Math.incrementExact(endpoints);
    }

    public boolean releaseEndpoint() {
        if (endpoints == 0) throw new IllegalStateException("AE2 backend has no endpoints");
        return --endpoints == 0;
    }

    @Override
    public boolean hasReadOnlyLimits() { return true; }

    @Override
    public boolean isClean() {
        // Check the component once, after every controller has resolved its
        // current grid. The same demand selects the numeric type and budget.
        if (activeEpoch == Long.MIN_VALUE) return false;
        ensureDemandInitialized();
        return initialDemand == 0 && largeDemand == null;
    }

    @Override
    public HandlerBindingPolicy bindingPolicy() {
        return BINDING_POLICY;
    }

    @Override
    public void bindBlockEntity(TileEntity blockEntity, HandlerInvalidationSink invalidationSink) {
        throw new UnsupportedOperationException("AE2 shared backend is manager-owned");
    }

    @Override
    public HandlerTickResult beginServerTick(long epoch) {
        requireOpen();
        if (activeEpoch != Long.MIN_VALUE) {
            throw new IllegalStateException("AE2 backend tick already active for epoch " + activeEpoch);
        }
        initialDemand = pendingReceive = rejectedReceive = 0;
        largeDemand = largePending = largeRejected = null;
        demandInitialized = false;
        demandInitializationFailure = null;
        activeEpoch = epoch;
        return HandlerTickResult.UNCHANGED;
    }

    @Override
    public void endServerTick(long epoch) {
        if (activeEpoch != epoch) {
            throw new IllegalStateException("AE2 backend tick epoch mismatch: expected " + activeEpoch + ", got " + epoch);
        }
        commitPendingReceive();
    }

    @Override
    public void unbindBlockEntity() {
        throw new UnsupportedOperationException("AE2 shared backend is manager-owned");
    }

    @Override
    public void bindItem(ItemStack itemStack, @Nullable HubMetadata hubMetadata) {
        throw new UnsupportedOperationException("AE2 shared backend does not support item bindings");
    }

    @Override
    public void unbindItem() {
        throw new UnsupportedOperationException("AE2 shared backend does not support item bindings");
    }

    @Override
    public EnergyNumericType getNumericType(@Nullable HubMetadata hubMetadata) {
        if (activeEpoch != Long.MIN_VALUE) ensureDemandInitialized();
        if (largeDemand != null) return EnergyNumericType.BIG;
        return initialDemand > Integer.MAX_VALUE ? EnergyNumericType.LONG : EnergyNumericType.INT;
    }

    @Override
    public int canExtractInt(@Nullable HubMetadata hubMetadata) {
        return 0;
    }

    @Override
    public int canReceiveInt(@Nullable HubMetadata hubMetadata) {
        if (activeEpoch != Long.MIN_VALUE) {
            ensureDemandInitialized();
        }
        return (int) Math.min(Integer.MAX_VALUE, initialDemand);
    }

    @Override
    public int extractInt(int maximum, @Nullable HubMetadata hubMetadata) {
        return 0;
    }

    @Override
    public int receiveInt(int maximum, @Nullable HubMetadata hubMetadata) {
        return (int) receiveLong(maximum, hubMetadata);
    }

    @Override
    public long canExtractLong(@Nullable HubMetadata hubMetadata) {
        return 0L;
    }

    @Override
    public long canReceiveLong(@Nullable HubMetadata hubMetadata) {
        if (activeEpoch != Long.MIN_VALUE) {
            ensureDemandInitialized();
        }
        return initialDemand;
    }

    @Override
    public long extractLong(long maximum, @Nullable HubMetadata hubMetadata) {
        return 0L;
    }

    @Override
    public long receiveLong(long maximum, @Nullable HubMetadata hubMetadata) {
        requireActiveDemand();
        if (maximum <= 0L) {
            return 0L;
        }
        if (largeDemand == null) {
            if (maximum > initialDemand - pendingReceive) throw excessiveReceive();
            pendingReceive += maximum;
        } else {
            queueLarge(BigInteger.valueOf(maximum));
        }
        return maximum;
    }

    @Override
    public EnergyAmount canExtractBig(@Nullable HubMetadata hubMetadata) {
        return EnergyAmounts.ZERO;
    }

    @Override
    public EnergyAmount canReceiveBig(@Nullable HubMetadata hubMetadata) {
        if (activeEpoch != Long.MIN_VALUE) {
            ensureDemandInitialized();
        }
        return largeDemand == null ? EnergyAmount.obtain(initialDemand) : EnergyAmount.obtain(largeDemand);
    }

    @Override
    public EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        return EnergyAmounts.ZERO;
    }

    @Override
    public EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        requireActiveDemand();
        if (!maximum.isPositive()) {
            return EnergyAmounts.ZERO;
        }
        if (maximum.fitsLong()) receiveLong(maximum.asLongExact(), hubMetadata);
        else queueLarge(maximum.asBigInteger());
        return EnergyAmount.obtain(maximum);
    }

    @Override
    public boolean canExtract(IEnergyHandler receiveHandler, @Nullable HubMetadata hubMetadata) {
        return false;
    }

    @Override
    public boolean canReceive(IEnergyHandler sendHandler, @Nullable HubMetadata hubMetadata) {
        if (activeEpoch == Long.MIN_VALUE) {
            return false;
        }
        ensureDemandInitialized();
        return initialDemand > 0;
    }

    @Override
    public EnergyType getType(@Nullable HubMetadata hubMetadata) {
        return closed ? EnergyType.INVALID : EnergyType.RECEIVE;
    }

    public void close() {
        requireOpen();
        if (activeEpoch != Long.MIN_VALUE) {
            endServerTick(activeEpoch);
        }
        closed = true;
    }

    @Override
    public boolean pollWhenFull() {
        return demandInitialized;
    }

    @Override
    public boolean hasUnmetReceiveDemand() {
        requireOpen();
        // Recheck live demand after commit; rounded-up refunds are accounting, not a power shortage.
        double minimumAe = PowerUnits.RF.convertTo(PowerUnits.AE, 1.0D);
        double demandAe = energyGrid.getEnergyDemand(minimumAe);
        if (!Double.isFinite(demandAe) || demandAe < 0.0D) {
            throw new IllegalStateException("AE2 energy grid returned invalid demand " + demandAe);
        }
        return demandAe >= minimumAe;
    }

    @Override
    public EnergyAmount drainRejectedReceive() {
        if (largeRejected != null) {
            EnergyAmount result = EnergyAmount.obtain(largeRejected);
            largeRejected = null;
            return result;
        }
        if (rejectedReceive == 0) return EnergyAmounts.ZERO;
        EnergyAmount result = EnergyAmount.obtain(rejectedReceive);
        rejectedReceive = 0;
        return result;
    }

    @Override
    public void rollbackPendingReceive(EnergyAmount amount) {
        Objects.requireNonNull(amount, "amount");
        if (amount.isNegative() || (largePending == null ? amount.compareTo(pendingReceive) > 0
            : amount.asBigInteger().compareTo(largePending) > 0)) {
            throw new IllegalArgumentException("AE2 pending receive rollback exceeds the queued amount");
        }
        if (largePending == null) pendingReceive -= amount.asLongExact();
        else largePending = largePending.subtract(amount.asBigInteger());
    }

    private void queueLarge(BigInteger amount) {
        if (largeDemand == null) throw excessiveReceive();
        BigInteger total = largePending == null ? amount : largePending.add(amount);
        if (total.compareTo(largeDemand) > 0) throw excessiveReceive();
        largePending = total;
    }

    private static IllegalStateException excessiveReceive() {
        return new IllegalStateException("AE2 pending receive exceeds initial demand");
    }

    private void requireActiveDemand() {
        if (activeEpoch == Long.MIN_VALUE) {
            throw new IllegalStateException("AE2 backend transfer attempted outside an active epoch");
        }
        ensureDemandInitialized();
    }

    private void ensureDemandInitialized() {
        if (demandInitialized) {
            return;
        }
        if (demandInitializationFailure != null) {
            throw demandInitializationFailure;
        }
        try {
            double demandAe = energyGrid.getEnergyDemand(Double.MAX_VALUE);
            if (!Double.isFinite(demandAe) || demandAe < 0.0D) {
                throw new IllegalStateException("AE2 energy grid returned invalid demand " + demandAe);
            }
            double demandRf = PowerUnits.AE.convertTo(PowerUnits.RF, demandAe);
            if (!Double.isFinite(demandRf)) {
                throw new IllegalStateException("AE2 energy demand exceeds the supported conversion range: " + demandAe);
            }
            initialDemand = (long) demandRf;
            if (demandRf >= 0x1.0p63) largeDemand = EnergyAmountConversionUtils.largeInteger(demandRf);
            demandInitialized = true;
        } catch (RuntimeException exception) {
            demandInitializationFailure = exception;
            throw exception;
        }
    }

    private void commitPendingReceive() {
        rejectedReceive = 0;
        largeRejected = null;
        try {
            if (largePending != null ? largePending.signum() > 0 : pendingReceive > 0) {
                double receivedRf = largePending != null ? largePending.doubleValue() : pendingReceive;
                if (!Double.isFinite(receivedRf) || receivedRf < 0.0D) {
                    throw new IllegalStateException("AE2 pending receive exceeds the supported commit range");
                }
                double requestedAe = PowerUnits.RF.convertTo(PowerUnits.AE, receivedRf);
                if (!Double.isFinite(requestedAe) || requestedAe < 0.0D) {
                    throw new IllegalStateException("AE2 pending receive produced invalid AE commit " + requestedAe);
                }
                double overflowAe = energyGrid.injectPower(requestedAe, Actionable.MODULATE);
                if (!Double.isFinite(overflowAe) || overflowAe < 0.0D) {
                    throw new IllegalStateException("AE2 energy grid returned invalid injection overflow " + overflowAe);
                }
                if (overflowAe > requestedAe) {
                    // Some AE2 providers report an oversized remainder. Its accepted portion is unknowable, so
                    // conservatively reject this deferred receive and let the normal escrow settlement restore it.
                    rejectPending();
                    return;
                }
                double rejectedRf = PowerUnits.AE.convertTo(PowerUnits.RF, overflowAe);
                if (!Double.isFinite(rejectedRf)) {
                    throw new IllegalStateException("AE2 injection overflow exceeds the supported feedback range");
                }
                if (rejectedRf >= 0x1.0p63) {
                    largeRejected = EnergyAmountConversionUtils.largeInteger(rejectedRf);
                    if (largePending == null || largeRejected.compareTo(largePending) > 0) throw excessiveRejection();
                } else {
                    rejectedReceive = (long) Math.ceil(rejectedRf);
                    if (largePending == null ? rejectedReceive > pendingReceive
                        : largePending.compareTo(BigInteger.valueOf(rejectedReceive)) < 0) throw excessiveRejection();
                }
            }
        } catch (RuntimeException exception) {
            rejectPending();
            throw exception;
        } finally {
            initialDemand = pendingReceive = 0;
            largeDemand = largePending = null;
            demandInitialized = false;
            demandInitializationFailure = null;
            activeEpoch = Long.MIN_VALUE;
        }
    }

    private void rejectPending() {
        largeRejected = largePending;
        rejectedReceive = pendingReceive;
    }

    private static IllegalStateException excessiveRejection() {
        return new IllegalStateException("AE2 rejected receive exceeds pending receive");
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("AE2 backend is closed");
        }
    }
}
