package com.circulation.circulation_networks.api.node;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraft.util.ResourceLocation;

import org.jetbrains.annotations.NotNull;

public final class NodeContext {

    private final World world;

    private final BlockPos pos;
    private final String defaultName;
    private final String visualId;

    private NodeContext(World world, BlockPos pos, String defaultName, String visualId) {
        this.world = world;
        this.pos = pos;
        this.defaultName = defaultName;
        this.visualId = visualId;
    }

    public static NodeContext fromWorld(@NotNull World world, @NotNull BlockPos pos) {
        return new NodeContext(world, pos, resolveDefaultName(world, pos), resolveVisualId(world, pos));
    }

    private static String resolveDefaultName(World world, BlockPos pos) {
        return null;
    }

    private static String resolveVisualId(World world, BlockPos pos) {

        ResourceLocation registryName = world.getBlockState(pos).getBlock().getRegistryName();

        return registryName != null ? registryName.toString() : "";
    }

    public @NotNull World getWorld() {
        return world;
    }

    public @NotNull BlockPos getPos() {
        return pos;
    }

    public @NotNull String getDefaultName() {
        return defaultName;
    }

    public @NotNull String getVisualId() {
        return visualId;
    }

}
