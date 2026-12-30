package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.energy.handler.FEHandler;

import com.github.bsideup.jabel.Desugar;

import net.minecraft.util.math.BlockPos;

import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Isolates third-party energy capability failures at every manager-owned call site.
 */
final class EnergyHandlerRuntime {

    private static final long FAILURE_LOG_INTERVAL_EPOCHS = 100L;
    private static final int UNKNOWN_DIMENSION = Integer.MIN_VALUE;
    private static final long UNKNOWN_POSITION = Long.MIN_VALUE;
    // Errors are rare and can be reported by any lane. Never let a worker touch a shared fastutil table.
    private static final ConcurrentHashMap<FailureKey, Long> lastFailureLogEpochs = new ConcurrentHashMap<>();
    private static volatile long currentEpoch = Long.MIN_VALUE;
    private static long nextBindingGeneration = 1L;
    // Classify once at binding. A default STATIC handler must not enter the
    // per-tick work list just because the API gained an optional callback.
    private static final ClassValue<Boolean> CLEAN_OVERRIDE = new ClassValue<Boolean>() {
        @Override protected Boolean computeValue(Class<?> type) {
            try {
                Class<?> implementation = type.getMethod("isClean").getDeclaringClass();
                return implementation != IEnergyHandler.class && implementation != FEHandler.class;
            } catch (ReflectiveOperationException | SecurityException | LinkageError ignored) {
                // Optional mod signatures can fail reflective resolution. Calling
                // the interface method is still safe and respects overrides.
                return true;
            }
        }
    };

    private EnergyHandlerRuntime() {
    }

    static long nextBindingGeneration() {
        if (nextBindingGeneration == Long.MAX_VALUE) {
            throw new IllegalStateException("Energy handler binding generation exhausted");
        }
        return nextBindingGeneration++;
    }

    static FailureContext machineContext(int dimensionId, long packedPosition, long bindingGeneration) {
        return new FailureContext(dimensionId, packedPosition, bindingGeneration);
    }

    static void unbind(MachineBindingIndex.Binding binding) {
        try {
            MachineBindingIndex.INSTANCE.unbind(binding);
        } catch (RuntimeException exception) {
            logIndex("unbindBlockEntity", exception);
        }
    }

    static boolean beginBindings(long epoch) {
        currentEpoch = epoch;
        pruneFailureLogEpochs(epoch);
        try {
            MachineBindingIndex.INSTANCE.beginServerTick(epoch);
            return true;
        } catch (RuntimeException exception) {
            logIndex("beginServerTick", exception);
            return false;
        }
    }

    static void endBindings(long epoch) {
        try {
            MachineBindingIndex.INSTANCE.endServerTick(epoch);
        } catch (RuntimeException exception) {
            logIndex("endServerTick", exception);
        }
    }

    static void stopBindings() {
        try {
            MachineBindingIndex.INSTANCE.onServerStop();
        } catch (RuntimeException exception) {
            logIndex("onServerStop", exception);
        } finally {
            lastFailureLogEpochs.clear();
            currentEpoch = Long.MIN_VALUE;
        }
    }

    static boolean unbindItem(IEnergyHandler handler) {
        try {
            handler.unbindItem();
            return true;
        } catch (RuntimeException exception) {
            log(FailureContext.UNKNOWN, handler, "unbindItem", exception);
            return false;
        }
    }

    static boolean hasCleanCheck(IEnergyHandler handler) {
        return CLEAN_OVERRIDE.get(handler.getClass());
    }

    static boolean isClean(IEnergyHandler handler, FailureContext context) {
        try {
            return handler.isClean();
        } catch (RuntimeException failure) {
            log(context, handler, "isClean", failure);
            // No work has begun. Isolate this round without touching credits or
            // permanently changing a tile's scheduling permissions.
            return true;
        }
    }

    static HandlerBindingPolicy policy(IEnergyHandler handler) {
        HandlerBindingPolicy policy = handler.bindingPolicy();
        if (policy == null) {
            throw new IllegalStateException("Handler returned a null binding policy");
        }
        return policy;
    }

    static IEnergyHandler.EnergyType type(IEnergyHandler handler, @Nullable HubMetadata hubMetadata) {
        return type(handler, hubMetadata, FailureContext.UNKNOWN);
    }

    static IEnergyHandler.EnergyType type(IEnergyHandler handler,
                                          @Nullable HubMetadata hubMetadata,
                                          FailureContext context) {
        try {
            IEnergyHandler.EnergyType type = handler.getType(hubMetadata);
            return type != null ? type : IEnergyHandler.EnergyType.INVALID;
        } catch (RuntimeException exception) {
            log(context, handler, "getType", exception);
            return IEnergyHandler.EnergyType.INVALID;
        }
    }

    @Nullable
    static EnergyNumericType numericType(IEnergyHandler handler, @Nullable HubMetadata metadata, FailureContext context) {
        try {
            return Objects.requireNonNull(handler.getNumericType(metadata), "handler.getNumericType()");
        } catch (RuntimeException failure) {
            log(context, handler, "getNumericType", failure);
            return null;
        }
    }

    /** Reads a limit, never a trial transaction. Only the server commits an actual result. */
    static void sample(IEnergyHandler handler, @Nullable EnergyNumericType type, @Nullable HubMetadata metadata,
                       boolean extract, EnergyBudget result, long epoch, FailureContext context) {
        try {
            if (type == null) {
                result.initialize(epoch, 0);
            } else if (!handler.hasReadOnlyLimits()) {
                result.initializeFallback(epoch, CFNConfig.energyUnknownLimit);
            } else if (type == EnergyNumericType.BIG) {
                sampleBig(handler, metadata, extract, result, epoch);
            } else {
                long value = type == EnergyNumericType.INT
                    ? (extract ? handler.canExtractInt(metadata) : handler.canReceiveInt(metadata))
                    : (extract ? handler.canExtractLong(metadata) : handler.canReceiveLong(metadata));
                if (value < 0) throw new IllegalStateException("Negative physical budget");
                result.initialize(epoch, value);
            }
        } catch (RuntimeException failure) {
            log(context, handler, extract ? "canExtract" : "canReceive", failure);
            result.initialize(epoch, 0);
        }
    }

    private static void sampleBig(IEnergyHandler handler, @Nullable HubMetadata metadata, boolean extract,
                                  EnergyBudget result, long epoch) {
        EnergyAmount value = extract ? handler.canExtractBig(metadata) : handler.canReceiveBig(metadata);
        try {
            if (value == null || !value.isInitialized() || value.isNegative()) {
                throw new IllegalStateException("Invalid BIG budget");
            }
            result.initialize(epoch, value);
        } finally {
            if (value != null) value.recycle();
        }
    }

    static boolean canExtract(IEnergyHandler handler,
                              IEnergyHandler receiver,
                              @Nullable HubMetadata hubMetadata) {
        return canExtract(handler, receiver, hubMetadata, FailureContext.UNKNOWN);
    }

    static boolean canExtract(IEnergyHandler handler,
                              IEnergyHandler receiver,
                              @Nullable HubMetadata hubMetadata,
                              FailureContext context) {
        try {
            return handler.canExtract(receiver, hubMetadata);
        } catch (RuntimeException exception) {
            log(context, handler, "canExtract", exception);
            return false;
        }
    }

    static boolean canReceive(IEnergyHandler handler,
                              IEnergyHandler sender,
                              @Nullable HubMetadata hubMetadata) {
        return canReceive(handler, sender, hubMetadata, FailureContext.UNKNOWN);
    }

    static boolean canReceive(IEnergyHandler handler,
                              IEnergyHandler sender,
                              @Nullable HubMetadata hubMetadata,
                              FailureContext context) {
        try {
            return handler.canReceive(sender, hubMetadata);
        } catch (RuntimeException exception) {
            log(context, handler, "canReceive", exception);
            return false;
        }
    }

    /**
     * Each endpoint is dispatched independently. A BIG peer never widens a primitive handler call.
     * Preserve over-reported amounts for deferred rollback. A result that cannot be represented returns -1.
     */
    static long transfer(IEnergyHandler handler, @Nullable EnergyNumericType type, @Nullable HubMetadata metadata,
                         boolean extract, long maximum, FailureContext context) {
        if (maximum <= 0 || type == null) return 0;
        try {
            if (type == EnergyNumericType.INT) {
                int limit = (int) Math.min(maximum, Integer.MAX_VALUE);
                return extract ? handler.extractInt(limit, metadata) : handler.receiveInt(limit, metadata);
            }
            if (type == EnergyNumericType.LONG) {
                return extract ? handler.extractLong(maximum, metadata) : handler.receiveLong(maximum, metadata);
            }
            return transferBigWithinLong(handler, metadata, extract, maximum, context);
        } catch (RuntimeException failure) {
            log(context, handler, extract ? "extract" : "receive", failure);
            return 0;
        }
    }

    // Keep the borrowed BIG inputs and their cleanup out of the primitive dispatch path.
    private static long transferBigWithinLong(IEnergyHandler handler, @Nullable HubMetadata metadata,
                                              boolean extract, long maximum, FailureContext context) {
        EnergyAmount limit = EnergyAmount.obtain(maximum);
        EnergyAmount result = null;
        try {
            result = extract ? handler.extractBig(limit, metadata) : handler.receiveBig(limit, metadata);
            if (result == null || !result.isInitialized()) return -1;
            if (result.fitsLong()) return result.asLongExact();
            if (!extract && result.isPositive() && handler instanceof DeferredReceiveCommit deferred) {
                try {
                    deferred.rollbackPendingReceive(result);
                } catch (RuntimeException failure) {
                    logContractViolation(handler, "rollbackPendingReceive", context, failure);
                }
            }
            return -1;
        } finally {
            if (result != null && result != limit) result.recycle();
            limit.recycle();
        }
    }

    static BigInteger transferLarge(IEnergyHandler handler, @Nullable EnergyNumericType type,
                                    @Nullable HubMetadata metadata, boolean extract, BigInteger maximum,
                                    FailureContext context) {
        if (type != EnergyNumericType.BIG || maximum.bitLength() <= 63) {
            long limit = maximum.bitLength() <= 63 ? maximum.longValue() : Long.MAX_VALUE;
            long result = transfer(handler, type, metadata, extract, limit, context);
            return BigInteger.valueOf(result);
        }
        EnergyAmount limit = EnergyAmount.obtain(maximum);
        EnergyAmount result = null;
        try {
            result = extract ? handler.extractBig(limit, metadata) : handler.receiveBig(limit, metadata);
            return result != null && result.isInitialized() ? result.asBigInteger() : BigInteger.valueOf(-1);
        } catch (RuntimeException failure) {
            log(context, handler, extract ? "extractBig" : "receiveBig", failure);
            return BigInteger.ZERO;
        } finally {
            if (result != null && result != limit) result.recycle();
            limit.recycle();
        }
    }

    private static void log(FailureContext context,
                            IEnergyHandler handler,
                            String operation,
                            RuntimeException exception) {
        if (!shouldLog(context, handler, operation)) {
            return;
        }
        CirculationFlowNetworks.LOGGER.error(
            "Energy handler {} failed during {} at dimension {} position {} binding generation {}",
            handler.getClass().getName(), operation, context.dimensionId, formatPosition(context.packedPosition),
            context.bindingGeneration, exception
        );
    }

    static void logContractViolation(IEnergyHandler handler,
                                     String operation,
                                     FailureContext context,
                                     RuntimeException exception) {
        log(context, handler, operation + ":contract", exception);
    }

    /** Formats packed machine coordinates only on an error path. */
    static String formatPosition(long packedPosition) {
        if (packedPosition == UNKNOWN_POSITION) {
            return "unknown";
        }

        BlockPos position = BlockPos.fromLong(packedPosition);

        return "(" + position.getX() + ", " + position.getY() + ", " + position.getZ() + ")";
    }

    private static void logIndex(String operation, RuntimeException exception) {
        if (!shouldLog(FailureContext.UNKNOWN, null, "bindingIndex:" + operation)) {
            return;
        }
        CirculationFlowNetworks.LOGGER.error("Energy handler binding index failed during {}", operation, exception);
    }

    private static boolean shouldLog(FailureContext context, @Nullable IEnergyHandler handler, String operation) {
        long epoch = currentEpoch;
        FailureKey key = new FailureKey(context.dimensionId, context.packedPosition,
            handler == null ? 0 : System.identityHashCode(handler), operation, context.bindingGeneration);
        Long last = lastFailureLogEpochs.putIfAbsent(key, epoch);
        if (last == null) return true;
        if (last != Long.MIN_VALUE && epoch != Long.MIN_VALUE
            && epoch >= last && epoch - last < FAILURE_LOG_INTERVAL_EPOCHS) return false;
        return lastFailureLogEpochs.replace(key, last, epoch);
    }

    private static void pruneFailureLogEpochs(long epoch) {
        if (lastFailureLogEpochs.size() < 2048) {
            return;
        }
        lastFailureLogEpochs.entrySet().removeIf(entry -> epoch - entry.getValue() > FAILURE_LOG_INTERVAL_EPOCHS);
    }

    static final class FailureContext {
        static final FailureContext UNKNOWN = new FailureContext(UNKNOWN_DIMENSION, UNKNOWN_POSITION, 0L);

        private final int dimensionId;
        private final long packedPosition;
        final long bindingGeneration;

        private FailureContext(int dimensionId, long packedPosition, long bindingGeneration) {
            this.dimensionId = dimensionId;
            this.packedPosition = packedPosition;
            this.bindingGeneration = bindingGeneration;
        }
    }

    @Desugar
    private record FailureKey(int dimensionId, long packedPosition, int handlerIdentity, String operation,
                              long bindingGeneration) {
    }
}
