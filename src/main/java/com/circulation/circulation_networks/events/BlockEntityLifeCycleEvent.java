package com.circulation.circulation_networks.events;

import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraftforge.fml.common.eventhandler.Event;

// Shared lifecycle event for block entities across supported loaders and versions.
public class BlockEntityLifeCycleEvent extends Event {

    private final World world;
    private final BlockPos pos;
    private final TileEntity blockEntity;

    public BlockEntityLifeCycleEvent(World world, BlockPos pos, TileEntity blockEntity) {
        this.world = world;
        this.pos = pos;
        this.blockEntity = blockEntity;
    }

    public World getWorld() {
        return world;
    }

    public BlockPos getPos() {
        return pos;
    }

    public TileEntity getBlockEntity() {
        return blockEntity;
    }

    public static class Validate extends BlockEntityLifeCycleEvent {

        public Validate(World world, BlockPos pos, TileEntity blockEntity) {
            super(world, pos, blockEntity);
        }
    }

    public static class Invalidate extends BlockEntityLifeCycleEvent {

        public Invalidate(World world, BlockPos pos, TileEntity blockEntity) {
            super(world, pos, blockEntity);
        }
    }

}
