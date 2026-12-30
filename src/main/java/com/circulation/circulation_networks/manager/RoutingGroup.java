package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.IEnergyHandler.EnergyType;
import com.circulation.circulation_networks.api.IGrid;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** A single local grid or all grids in a channel, with exactly one set of transfer queues. */
final class RoutingGroup {
    @Nullable private final UUID channel;
    private final ObjectArrayList<IGrid> grids = new ObjectArrayList<>(1);
    private final PriorityRoleIndex send = new PriorityRoleIndex(EnergyType.SEND);
    private final PriorityRoleIndex storage = new PriorityRoleIndex(EnergyType.STORAGE);
    private final PriorityRoleIndex receive = new PriorityRoleIndex(EnergyType.RECEIVE);
    private long routingEpoch = Long.MIN_VALUE;
    private long chargingEpoch = Long.MIN_VALUE;
    @Nullable ObjectArrayList<ChargeTargets> chargeTargets;
    boolean needsChargeOrdering;
    int routingIndex = -1;

    RoutingGroup(@Nullable UUID channel) {
        this.channel = channel;
    }

    @Nullable UUID channelId() { return channel; }
    int gridCount() { return grids.size(); }
    IGrid gridAt(int index) { return grids.get(index); }
    PriorityRoleIndex send() { return send; }
    PriorityRoleIndex storage() { return storage; }
    PriorityRoleIndex receive() { return receive; }

    PriorityRoleIndex role(EnergyType role) {
        return switch (role) {
            case SEND -> send;
            case RECEIVE -> receive;
            case STORAGE -> storage;
            case INVALID -> throw new IllegalArgumentException("INVALID is not a transfer role");
        };
    }

    void attach(GridParticipantIndex grid) {
        grid.groupIndex = grids.size();
        grids.add(grid.grid);
        grid.group = this;
    }

    /** A commit moves grid ownership first, then partitions the source queues before any callback can run. */
    void moveGrid(GridParticipantIndex grid, RoutingGroup destination) {
        requireMutable();
        destination.requireMutable();
        if (grid.group != this || gridAt(grid.groupIndex) != grid.grid || this == destination) {
            throw new IllegalStateException("Grid routing ownership changed during migration");
        }
        int index = grid.groupIndex;
        IGrid moved = grids.remove(grids.size() - 1);
        if (index < grids.size()) {
            grids.set(index, moved);
            GridParticipantIndex.of(moved).groupIndex = index;
        }
        destination.attach(grid);
    }

    void redistribute() {
        send.redistribute(this);
        storage.redistribute(this);
        receive.redistribute(this);
    }

    boolean isRoutingActive() { return routingEpoch != Long.MIN_VALUE; }
    long routingEpoch() { return routingEpoch; }

    void requireMutable() {
        if (isRoutingActive()) throw new IllegalStateException("Cannot change routing membership during a transfer");
    }

    void beginRouting(long epoch) {
        if (isRoutingActive() && routingEpoch != epoch) throw new IllegalStateException("Routing epoch still active");
        routingEpoch = epoch;
    }

    void endRouting(long epoch) {
        if (routingEpoch != epoch) throw new IllegalStateException("Routing epoch mismatch");
        routingEpoch = Long.MIN_VALUE;
    }

    boolean beginChargingEpoch(long epoch) {
        if (chargingEpoch == epoch) return false;
        chargingEpoch = epoch;
        return true;
    }
}
