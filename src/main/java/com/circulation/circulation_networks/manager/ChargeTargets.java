package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.registry.RegistryEnergyHandler;
import net.minecraft.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.Arrays;

import static com.circulation.circulation_networks.manager.EnergyHandlerRuntime.FailureContext.UNKNOWN;

/** Reusable slot arrays for one player's charging pass through one grid. Never retain a bound stack across ticks. */
final class ChargeTargets {
    private IEnergyHandlerManager[] owners = new IEnergyHandlerManager[41];
    private IEnergyHandler[] handlers = new IEnergyHandler[41];
    private EnergyNumericType[] types = new EnergyNumericType[41];
    private boolean[] pairs = new boolean[41];
    private int[] slots = new int[41];
    private long[] remaining = new long[41];
    @Nullable private BigInteger[] largeRemaining;
    private final EnergyBudget demand = new EnergyBudget();
    @Nullable HubMetadata metadata;
    int count;
    int gridOrder;

    void collect(int slot, ItemStack stack) {
        if (stack == null || stack.isEmpty() || slot < 0) return;
        try {
            IEnergyHandlerManager manager = RegistryEnergyHandler.getEnergyManager(stack);
            if (manager != null) bind(slot, stack, manager);
        } catch (RuntimeException failure) {
            CirculationFlowNetworks.LOGGER.warn("Could not bind charging item in slot {}", slot, failure);
        }
    }

    void bind(int slot, ItemStack stack, IEnergyHandlerManager manager) {
        if (slot >= handlers.length) {
            int size = Math.max(handlers.length * 2, slot + 1);
            handlers = Arrays.copyOf(handlers, size);
            owners = Arrays.copyOf(owners, size);
            types = Arrays.copyOf(types, size);
            pairs = Arrays.copyOf(pairs, size);
            slots = Arrays.copyOf(slots, size);
            remaining = Arrays.copyOf(remaining, size);
            if (largeRemaining != null) largeRemaining = Arrays.copyOf(largeRemaining, size);
        }
        if (types[slot] != null) throw new IllegalStateException("Duplicate charging slot");
        IEnergyHandler handler = owners[slot] == manager ? handlers[slot] : manager.newItemInstance();
        owners[slot] = null;
        handlers[slot] = handler;
        boolean active = false;
        try {
            handler.bindItem(stack, metadata);
            if (handler.isClean()) {
                if (manager instanceof ChargingManager.ReusableItemManager) owners[slot] = manager;
                return;
            }
            pairs[slot] = EnergyHandlerRuntime.policy(handler).pairMatching() == HandlerBindingPolicy.PairMatching.REQUIRED;
            types[slot] = EnergyHandlerRuntime.numericType(handler, metadata, UNKNOWN);
            EnergyHandlerRuntime.sample(handler, types[slot], metadata, false, demand, 0, UNKNOWN);
            if (types[slot] != null && manager instanceof ChargingManager.ReusableItemManager) owners[slot] = manager;
            if (demand.limit() > 0) {
                saveDemand(slot);
                slots[count++] = slot;
                active = true;
            }
        } finally {
            if (!active) unbind(slot);
        }
    }

    int slot(int index) {
        return slots[index];
    }

    IEnergyHandler handler(int slot) {
        return handlers[slot];
    }

    boolean requiresPairMatch(int slot) {
        return pairs[slot];
    }

    EnergyNumericType type(int slot) {
        return types[slot];
    }

    EnergyBudget demand(int slot) {
        if (remaining[slot] == 0) {
            demand.initialize(0, 0);
        } else {
            // Another grid can have charged this stack since collection. A later storage
            // pass must not replenish the same binding's exhausted or partially used limit.
            EnergyHandlerRuntime.sample(handlers[slot], types[slot], metadata, false, demand, 0, UNKNOWN);
            demand.cap(remaining[slot], largeRemaining == null ? null : largeRemaining[slot]);
        }
        return demand;
    }

    void saveDemand(int slot) {
        remaining[slot] = demand.limit();
        if (demand.large() != null && largeRemaining == null) largeRemaining = new BigInteger[remaining.length];
        if (largeRemaining != null) largeRemaining[slot] = demand.large();
    }

    void invalidate(int slot) {
        EnergyHandlerRuntime.logContractViolation(handlers[slot], "charge", UNKNOWN,
            new IllegalStateException("Item handler exceeded the charging request"));
        types[slot] = null;
        owners[slot] = null;
    }

    void release() {
        for (int i = 0; i < count; ++i) unbind(slots[i]);
        count = 0;
        metadata = null;
        demand.reset();
    }

    private void unbind(int slot) {
        remaining[slot] = 0;
        if (largeRemaining != null) largeRemaining[slot] = null;
        types[slot] = null;
        if (!EnergyHandlerRuntime.unbindItem(handlers[slot]) || owners[slot] == null) {
            handlers[slot] = null;
            owners[slot] = null;
        }
    }
}
