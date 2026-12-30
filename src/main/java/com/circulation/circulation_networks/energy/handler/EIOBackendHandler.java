package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import crazypants.enderio.base.power.IPowerStorage;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public final class EIOBackendHandler implements IEnergyHandler.OnDemandCleanCheck {

    private static final HandlerBindingPolicy POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.STATIC,
        HandlerBindingPolicy.RoleScope.FIXED,
        HandlerBindingPolicy.MappingScope.NONE,
        HandlerBindingPolicy.PairMatching.NONE
    );
    private final IPowerStorage storage;
    private int endpoints;
    private long sampledEnergy;
    private int sampledOutput = -1, sampledInput;

    public EIOBackendHandler(IPowerStorage storage) {
        this.storage = Objects.requireNonNull(storage, "storage");
    }

    public IPowerStorage backendIdentity() {
        return storage;
    }

    /** Only the manager changes endpoint ownership, on the server thread. */
    public void retainEndpoint() {
        endpoints = Math.incrementExact(endpoints);
    }

    public boolean releaseEndpoint() {
        if (endpoints == 0) throw new IllegalStateException("Ender IO backend has no endpoints");
        return --endpoints == 0;
    }

    private static UnsupportedOperationException owned() {
        return new UnsupportedOperationException("Ender IO shared backend is manager-owned");
    }

    private static int clamp(long value, long firstLimit, long secondLimit) {
        if (value <= 0L || firstLimit <= 0L || secondLimit <= 0L) return 0;
        long result = Math.min(value, Math.min(firstLimit, secondLimit));
        return result >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) result;
    }

    @Override
    public boolean hasReadOnlyLimits() { return true; }

    @Override
    public boolean isClean() {
        // Storage is usable if either direction works. Reuse this long-valued
        // balance for the first limit, even if that route requests input.
        sampledOutput = -1;
        long energy = storage.getEnergyStoredL();
        int output = clamp(Integer.MAX_VALUE, energy, storage.getMaxOutput());
        sampledInput = output > 0 ? -1 : inputLimit(energy);
        if (sampledInput == 0) return true;
        sampledEnergy = energy;
        sampledOutput = output;
        return false;
    }

    private int inputLimit(long energy) {
        return clamp(Integer.MAX_VALUE, storage.getMaxEnergyStoredL() - energy, storage.getMaxInput());
    }

    @Override
    public HandlerBindingPolicy bindingPolicy() {
        return POLICY;
    }

    @Override
    public void bindBlockEntity(TileEntity value, HandlerInvalidationSink sink) {
        throw owned();
    }

    @Override
    public void unbindBlockEntity() {
        throw owned();
    }

    @Override
    public void bindItem(ItemStack value, @Nullable HubMetadata metadata) {
        throw owned();
    }

    @Override
    public void unbindItem() {
        throw owned();
    }

    @Override
    public HandlerTickResult beginServerTick(long epoch) {
        throw new IllegalStateException("Ender IO shared backend uses a static tick lifecycle");
    }

    @Override
    public void endServerTick(long epoch) {
        throw new IllegalStateException("Ender IO shared backend uses a static tick lifecycle");
    }

    @Override
    public EnergyNumericType getNumericType(@Nullable HubMetadata metadata) {
        // The shared storage may hold long-sized amounts, but each physical transfer is int-sized.
        return EnergyNumericType.INT;
    }

    @Override
    public int receiveInt(int maximum, @Nullable HubMetadata metadata) {
        sampledOutput = -1;
        long before = storage.getEnergyStoredL();
        int requested = clamp(maximum, storage.getMaxEnergyStoredL() - before, storage.getMaxInput());
        if (requested <= 0) return 0;
        storage.addEnergy(requested);
        long after = storage.getEnergyStoredL();
        return (int) Math.min(requested, Math.max(0L, after - before));
    }

    @Override
    public int extractInt(int maximum, @Nullable HubMetadata metadata) {
        sampledOutput = -1;
        long before = storage.getEnergyStoredL();
        int requested = clamp(maximum, before, storage.getMaxOutput());
        if (requested <= 0) return 0;
        storage.addEnergy(-requested);
        if (storage.isCreative()) return requested;
        long after = storage.getEnergyStoredL();
        return (int) Math.min(requested, Math.max(0L, before - after));
    }

    @Override
    public int canExtractInt(@Nullable HubMetadata metadata) {
        if (sampledOutput >= 0) {
            int result = sampledOutput;
            sampledOutput = -1;
            return result;
        }
        return clamp(Integer.MAX_VALUE, storage.getEnergyStoredL(), storage.getMaxOutput());
    }

    @Override
    public int canReceiveInt(@Nullable HubMetadata metadata) {
        if (sampledOutput < 0) return inputLimit(storage.getEnergyStoredL());
        sampledOutput = -1;
        return sampledInput < 0 ? inputLimit(sampledEnergy) : sampledInput;
    }

    @Override
    public long receiveLong(long maximum, @Nullable HubMetadata metadata) {
        return receiveInt(clampMaximum(maximum), metadata);
    }

    @Override
    public long extractLong(long maximum, @Nullable HubMetadata metadata) {
        return extractInt(clampMaximum(maximum), metadata);
    }

    @Override
    public long canExtractLong(@Nullable HubMetadata metadata) {
        return canExtractInt(metadata);
    }

    @Override
    public long canReceiveLong(@Nullable HubMetadata metadata) {
        return canReceiveInt(metadata);
    }

    @Override
    public EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata metadata) {
        return EnergyAmount.obtain(receiveInt(maximum.intValue(), metadata));
    }

    @Override
    public EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata metadata) {
        return EnergyAmount.obtain(extractInt(maximum.intValue(), metadata));
    }

    @Override
    public EnergyAmount canExtractBig(@Nullable HubMetadata metadata) {
        return EnergyAmount.obtain(canExtractInt(metadata));
    }

    @Override
    public EnergyAmount canReceiveBig(@Nullable HubMetadata metadata) {
        return EnergyAmount.obtain(canReceiveInt(metadata));
    }

    private static int clampMaximum(long maximum) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, maximum));
    }

    @Override
    public boolean canExtract(IEnergyHandler value, @Nullable HubMetadata metadata) {
        return canExtractInt(metadata) > 0;
    }

    @Override
    public boolean canReceive(IEnergyHandler value, @Nullable HubMetadata metadata) {
        return canReceiveInt(metadata) > 0;
    }

    @Override
    public EnergyType getType(@Nullable HubMetadata metadata) {
        return EnergyType.STORAGE;
    }
}
