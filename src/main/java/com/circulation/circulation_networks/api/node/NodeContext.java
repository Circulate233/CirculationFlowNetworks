package com.circulation.circulation_networks.api.node;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

import org.jetbrains.annotations.NotNull;

public final class NodeContext {

    private final Level world;

    private final BlockPos pos;
    private final String defaultName;
    private final String visualId;

    private NodeContext(Level world, BlockPos pos, String defaultName, String visualId) {
        this.world = world;
        this.pos = pos;
        this.defaultName = defaultName;
        this.visualId = visualId;
    }

    public static NodeContext fromWorld(@NotNull Level world, @NotNull BlockPos pos) {
        return new NodeContext(world, pos, resolveDefaultName(world, pos), resolveVisualId(world, pos));
    }

    private static String resolveDefaultName(Level world, BlockPos pos) {
        return null;
    }

    private static String resolveVisualId(Level world, BlockPos pos) {

        ResourceLocation registryName = BuiltInRegistries.BLOCK.getKey(world.getBlockState(pos).getBlock());

        return registryName != null ? registryName.toString() : "";
    }

    public @NotNull Level getWorld() {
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
