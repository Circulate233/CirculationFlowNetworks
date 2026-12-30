package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.network.nodes.HubNode;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/** Server-owned active groups. Local groups still run before channels, including after a migration. */
final class RoutingIndex {
    static final RoutingIndex INSTANCE = new RoutingIndex();
    private final Object2ObjectOpenHashMap<UUID, RoutingGroup> channels = new Object2ObjectOpenHashMap<>();
    private final ObjectArrayList<RoutingGroup> local = new ObjectArrayList<>();
    private final ObjectArrayList<RoutingGroup> remote = new ObjectArrayList<>();

    private RoutingIndex() {}

    int routingGridCount() { return local.size(); }
    int size() { return local.size() + remote.size(); }
    RoutingGroup at(int index) { return index < local.size() ? local.get(index) : remote.get(index - local.size()); }
    @Nullable RoutingGroup channel(UUID id) { return channels.get(id); }

    void migrateGrid(IGrid grid, UUID oldId, UUID newId) {
        Objects.requireNonNull(newId, "newChannelId");
        GridParticipantIndex index = GridParticipantIndex.of(grid);
        RoutingGroup source = index.group;
        UUID current = source.channelId();
        if (current != null && !current.equals(oldId)) throw new IllegalStateException("Stale channel migration");
        if (current == null ? HubNode.EMPTY.equals(newId) : current.equals(newId)) return;
        boolean unbound = HubNode.EMPTY.equals(newId);
        RoutingGroup destination = unbound ? null : channels.get(newId);
        boolean create = destination == null;
        if (create) destination = new RoutingGroup(unbound ? null : newId);
        source.moveGrid(index, destination);
        if (index.size() != 0) source.redistribute();
        if (source.gridCount() == 0 && current != null) channels.remove(current);
        refresh(source);
        if (create && !unbound) channels.put(newId, destination);
        refresh(destination);
    }

    /** A channel deletion can return thousands of grids. Scan each priority queue just once. */
    void unbind(RoutingGroup source, ObjectArrayList<GridParticipantIndex> pending, int from, int to) {
        Object[] grids = pending.elements();
        boolean movedMembers = false;
        for (int i = from; i < to; ++i) {
            GridParticipantIndex grid = (GridParticipantIndex) grids[i];
            RoutingGroup localGroup = new RoutingGroup(null);
            source.moveGrid(grid, localGroup);
            if (grid.size() != 0) {
                movedMembers = true;
                refresh(localGroup);
            }
        }
        if (movedMembers) source.redistribute();
        if (source.gridCount() == 0) {
            channels.remove(source.channelId());
            refresh(source);
        }
    }

    void refresh(RoutingGroup group) {
        boolean channel = group.channelId() != null;
        ObjectArrayList<RoutingGroup> list = channel ? remote : local;
        boolean active = group.gridCount() > 0 && (channel || GridParticipantIndex.of(group.gridAt(0)).size() > 0);
        int index = group.routingIndex;
        if (active && index < 0) {
            group.routingIndex = list.size();
            list.add(group);
        } else if (!active && index >= 0) {
            RoutingGroup last = list.remove(list.size() - 1);
            if (index < list.size()) {
                list.set(index, last);
                last.routingIndex = index;
            }
            group.routingIndex = -1;
        }
    }

    /** Detach the channel groups before local removal starts shrinking the front of the index. */
    void detachForStop() {
        for (int i = size() - 1; i >= 0; --i) {
            RoutingGroup group = at(i);
            group.send().detachForStop();
            group.storage().detachForStop();
            group.receive().detachForStop();
        }
    }

    void onServerStop() {
        for (int i = 0, n = size(); i < n; ++i) at(i).routingIndex = -1;
        channels.clear();
        remote.clear();
        local.clear();
    }
}
