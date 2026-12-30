package com.circulation.circulation_networks.utils;

import net.minecraft.util.math.BlockPos;

public final class ChunkCoordUtils {

    private ChunkCoordUtils() {
    }

    public static long mergeChunkCoords(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    // Forge 1.12.2 BlockPos packs signed X/Y/Z in 26/12/26 bits, in that order.
    public static int blockX(long packed) { return (int) (packed >> 38); }
    public static int blockY(long packed) { return (int) (packed << 26 >> 52); }
    public static int blockZ(long packed) { return (int) (packed << 38 >> 38); }

    public static long chunkOf(long packed) {
        return mergeChunkCoords(blockX(packed) >> 4, blockZ(packed) >> 4);
    }

    public static int getChunkX(BlockPos pos) {
        return pos.getX() >> 4;
    }

    public static int getChunkZ(BlockPos pos) {
        return pos.getZ() >> 4;
    }


    public static long mergeChunkCoords(BlockPos pos) {
        return mergeChunkCoords(getChunkX(pos), getChunkZ(pos));
    }
}
