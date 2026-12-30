package com.circulation.circulation_networks.utils;

import com.circulation.circulation_networks.api.EnergyAmount;

import java.math.BigDecimal;
import java.math.BigInteger;

public final class EnergyAmountConversionUtils {

    private static final BigDecimal DOUBLE_MAX = BigDecimal.valueOf(Double.MAX_VALUE);
    private static final BigInteger POSITIVE_UNBOUNDED = DOUBLE_MAX.toBigInteger().shiftLeft(8);
    private static final BigInteger NEGATIVE_UNBOUNDED = POSITIVE_UNBOUNDED.negate();

    private EnergyAmountConversionUtils() {
    }

    public static EnergyAmount obtainFromDoubleFloor(double value) {
        return setFromDoubleFloor(EnergyAmount.obtain(0L), value);
    }

    public static EnergyAmount setFromDoubleFloor(EnergyAmount target, double value) {
        if (Double.isNaN(value)) {
            return target.setZero();
        }
        if (value == Double.POSITIVE_INFINITY) {
            return target.init(POSITIVE_UNBOUNDED);
        }
        if (value == Double.NEGATIVE_INFINITY) {
            return target.init(NEGATIVE_UNBOUNDED);
        }
        if (value >= Long.MIN_VALUE && value < 0x1.0p63) {
            return target.init((long) value);
        }
        return target.init(largeInteger(value));
    }

    public static EnergyAmount setFromDoubleCeiling(EnergyAmount target, double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Energy amount conversion requires a finite value");
        }
        if (value >= Long.MIN_VALUE && value < 0x1.0p63) {
            return target.init((long) Math.ceil(value));
        }
        return target.init(largeInteger(value));
    }

    /** Preserve the adapters' decimal rounding. The double immediately above Long.MAX_VALUE is exactly 2^63. */
    public static BigInteger largeInteger(double value) {
        return value == 0x1.0p63 ? BigInteger.ONE.shiftLeft(63) : BigDecimal.valueOf(value).toBigInteger();
    }

    public static double toDoubleClamped(EnergyAmount amount) {
        if (amount == null || !amount.isInitialized() || amount.isZero()) {
            return 0.0D;
        }
        if (amount.fitsLong()) {
            return amount.asLongExact();
        }
        double d = amount.asBigInteger().doubleValue();
        return Double.isInfinite(d) ? Math.copySign(Double.MAX_VALUE, d) : d;
    }
}
