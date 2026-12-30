package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;

/** One directional, single-owner physical budget. Only a consumed sample can affect the tick. */
final class EnergyBudget {
    private long epoch = Long.MIN_VALUE;
    private long remaining;
    @Nullable private BigInteger large;
    private boolean initiallyPositive;
    private boolean estimated;
    private boolean speculative;
    @Nullable private HubMetadata sampledFor;

    void initialize(long epoch, long amount) {
        this.epoch = epoch;
        initiallyPositive = amount > 0;
        estimated = false;
        remaining = Math.max(0, amount);
        large = null;
        speculative = false;
        sampledFor = null;
    }

    void initializeFallback(long epoch, int limit) {
        initialize(epoch, limit);
        estimated = true;
    }

    boolean knownLimit() { return !estimated; }

    void initialize(long epoch, EnergyAmount amount) {
        initialize(epoch, amount.asLongClamped());
        if (amount.isPositive() && !amount.fitsLong()) large = amount.asBigInteger();
    }

    void markSpeculative(@Nullable HubMetadata metadata) {
        speculative = true;
        sampledFor = metadata;
    }

    boolean hasSample(long epoch) {
        return this.epoch == epoch;
    }

    boolean useSample(long epoch, @Nullable HubMetadata metadata) {
        if (this.epoch != epoch) return false;
        if (!speculative) return true;
        if (sampledFor != metadata) return false;
        speculative = false;
        sampledFor = null;
        return true;
    }

    void discardSpeculation() {
        if (speculative) reset();
    }

    boolean isInitialized(long epoch) {
        return this.epoch == epoch && !speculative;
    }

    boolean isPositive(long epoch) {
        requireEpoch(epoch);
        return remaining > 0;
    }

    boolean wasInitiallyPositive(long epoch) {
        requireEpoch(epoch);
        return initiallyPositive;
    }

    long limit() {
        return remaining;
    }

    void cap(long amount, @Nullable BigInteger wide) {
        if (wide == null) {
            remaining = Math.min(remaining, amount);
            large = null;
        } else if (large != null) {
            large = large.min(wide);
        }
    }

    @Nullable
    BigInteger large() {
        return large;
    }

    EnergyAmount snapshot(long epoch) {
        requireEpoch(epoch);
        return large == null ? EnergyAmount.obtain(remaining) : EnergyAmount.obtain(large);
    }

    // A positive transfer always consumes just the actual amount. Even a
    // one-unit partial transfer makes progress. Zero closes only this side.
    void complete(long value) {
        if (value < 0 || value > remaining) throw new IllegalStateException("Physical budget exceeded");
        if (value == 0) exhaust();
        else if (large == null) remaining -= value;
        else set(large.subtract(BigInteger.valueOf(value)));
    }

    void complete(BigInteger value) {
        if (large == null) complete(value.longValueExact());
        else if (value.signum() == 0) exhaust();
        else set(large.subtract(value));
    }

    void restore(EnergyAmount value) {
        if (!value.isPositive()) return;
        if (large == null && value.fitsLong() && Long.MAX_VALUE - remaining >= value.asLongExact()) {
            remaining += value.asLongExact();
        } else {
            set((large == null ? BigInteger.valueOf(remaining) : large).add(value.asBigInteger()));
        }
    }

    private void set(BigInteger value) {
        if (value.signum() < 0) throw new IllegalStateException("Physical budget exceeded");
        if (value.bitLength() <= 63) {
            remaining = value.longValue();
            large = null;
        } else {
            remaining = Long.MAX_VALUE;
            large = value;
        }
    }

    void exhaust() {
        remaining = 0;
        large = null;
    }

    void reset() {
        initialize(Long.MIN_VALUE, 0);
    }

    // The binding index enforces strictly increasing epochs. A previous primitive
    // sample cannot be read in the new epoch. Only clear retained references.
    void expire() {
        if (large != null || speculative) reset();
    }

    private void requireEpoch(long epoch) {
        if (!isInitialized(epoch)) throw new IllegalStateException("No physical budget in epoch " + epoch);
    }
}
