package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.ICirculationShielderBlockEntity;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.util.math.BlockPos;

/** Server-owned index of actual coverage. Inactive shielders occupy no chunk entries. */
public final class CirculationShielderManager {
    public static final CirculationShielderManager INSTANCE = new CirculationShielderManager();
    private static final ICirculationShielderBlockEntity[] EMPTY = new ICirculationShielderBlockEntity[0];

    private final Int2ObjectOpenHashMap<ReferenceOpenHashSet<ICirculationShielderBlockEntity>> byDimension =
        new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<ICirculationShielderBlockEntity[]> dimensionViews = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<Long2ObjectOpenHashMap<ObjectArrayList<Coverage>>> byChunk =
        new Int2ObjectOpenHashMap<>();
    private final Reference2ObjectOpenHashMap<ICirculationShielderBlockEntity, Coverage> active =
        new Reference2ObjectOpenHashMap<>();

    public Int2ObjectMap<ICirculationShielderBlockEntity[]> getDimShielders() {
        return dimensionViews;
    }

    public ICirculationShielderBlockEntity[] getShieldersForDim(int dimId) {
        var view = dimensionViews.get(dimId);
        return view == null ? EMPTY : view;
    }

    public void register(ICirculationShielderBlockEntity shielder, int dimId) {
        refreshActiveState(shielder, dimId);
    }

    public void unregister(ICirculationShielderBlockEntity shielder, int dimId) {
        if (shielder == null) return;
        if (NetworkManager.INSTANCE.deferringMutations()) {
            NetworkManager.INSTANCE.deferMutation(() -> unregister(shielder, dimId));
            return;
        }
        var all = byDimension.get(dimId);
        if (all == null || !all.remove(shielder)) return;
        Coverage previous = active.remove(shielder);
        if (previous != null) updateChunks(dimId, previous, false);
        if (all.isEmpty()) {
            byDimension.remove(dimId);
            dimensionViews.remove(dimId);
        } else {
            dimensionViews.put(dimId, all.toArray(EMPTY));
        }
    }

    public void refreshActiveState(ICirculationShielderBlockEntity shielder, int dimId) {
        if (shielder == null) return;
        if (NetworkManager.INSTANCE.deferringMutations()) {
            NetworkManager.INSTANCE.deferMutation(() -> refreshActiveState(shielder, dimId));
            return;
        }
        var all = byDimension.computeIfAbsent(dimId, ignored -> new ReferenceOpenHashSet<>());
        if (all.add(shielder)) dimensionViews.put(dimId, all.toArray(EMPTY));
        Coverage previous = active.get(shielder);
        boolean enabled = shielder.isActive();
        if (previous == null && !enabled) return;
        BlockPos pos = shielder.getBEPos();
        int radius = Math.max(0, shielder.getScope());
        if (previous != null) {
            if (enabled && previous.matches(pos, radius)) return;
            active.remove(shielder);
            updateChunks(dimId, previous, false);
        }
        if (enabled) {
            Coverage current = new Coverage(pos, radius);
            active.put(shielder, current);
            updateChunks(dimId, current, true);
        }
    }

    private void updateChunks(int dimId, Coverage area, boolean add) {
        var chunks = byChunk.get(dimId);
        if (chunks == null) {
            if (!add) return;
            byChunk.put(dimId, chunks = new Long2ObjectOpenHashMap<>());
        }
        // A shielder gates machine membership, including machines with no node at their position.
        // Repeated enqueues on intersecting old/new chunks coalesce on the machine itself.
        for (int x = area.minX >> 4; x <= area.maxX >> 4; ++x) {
            for (int z = area.minZ >> 4; z <= area.maxZ >> 4; ++z) {
                long key = ChunkCoordUtils.mergeChunkCoords(x, z);
                var list = chunks.get(key);
                if (add) {
                    if (list == null) chunks.put(key, list = new ObjectArrayList<>(1));
                    list.add(area);
                } else if (list != null) {
                    list.remove(area);
                    if (list.isEmpty()) chunks.remove(key);
                }
                MachineBindingIndex.INSTANCE.enqueueMachineRoutesForChunk(dimId, key);
            }
        }
        if (chunks.isEmpty()) byChunk.remove(dimId);
    }

    public boolean isBlockedByShielder(int dimId, BlockPos pos) {
        var chunks = byChunk.get(dimId);
        if (chunks == null) return false;
        var areas = chunks.get(ChunkCoordUtils.mergeChunkCoords(pos));
        if (areas == null) return false;
        final Object[] entries = areas.elements();
        for (int i = 0, size = areas.size(); i < size; ++i) {
            if (((Coverage) entries[i]).contains(pos)) return true;
        }
        return false;
    }

    public boolean hasActiveShielderInChunk(int dimId, long chunkCoord) {
        var chunks = byChunk.get(dimId);
        return chunks != null && chunks.containsKey(chunkCoord);
    }

    public void clearDimension(int dimId) {
        var removed = byDimension.remove(dimId);
        dimensionViews.remove(dimId);
        var chunks = byChunk.remove(dimId);
        if (removed != null) {
            for (var shielder : removed) active.remove(shielder);
        }
        if (chunks != null) {
            var keys = chunks.keySet().iterator();
            while (keys.hasNext()) MachineBindingIndex.INSTANCE.enqueueMachineRoutesForChunk(dimId, keys.nextLong());
        }
    }

    public void onServerStop() {
        byDimension.clear();
        dimensionViews.clear();
        byChunk.clear();
        active.clear();
    }

    private static final class Coverage {
        final int minX, minY, minZ, maxX, maxY, maxZ;

        Coverage(BlockPos pos, int radius) {
            minX = pos.getX() - radius;
            minY = pos.getY() - radius;
            minZ = pos.getZ() - radius;
            maxX = pos.getX() + radius;
            maxY = pos.getY() + radius;
            maxZ = pos.getZ() + radius;
        }

        boolean matches(BlockPos pos, int radius) {
            return minX == pos.getX() - radius && maxX == pos.getX() + radius
                && minY == pos.getY() - radius && minZ == pos.getZ() - radius;
        }

        boolean contains(BlockPos pos) {
            return minX <= pos.getX() && pos.getX() <= maxX
                && minY <= pos.getY() && pos.getY() <= maxY
                && minZ <= pos.getZ() && pos.getZ() <= maxZ;
        }
    }
}
