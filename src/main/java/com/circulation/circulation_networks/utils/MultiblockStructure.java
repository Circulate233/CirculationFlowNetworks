package com.circulation.circulation_networks.utils;

import com.circulation.circulation_networks.blocks.MultiblockShellBlock;
import com.circulation.circulation_networks.registry.CFNBlocks;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import com.circulation.circulation_networks.tiles.TileEntityMultiblockShell;

/** Shared shell placement/removal for the hub and tall nodes. */
public final class MultiblockStructure {
    private MultiblockStructure() {
    }

    public static boolean canReplace(World world, BlockPos pos) {
        if (pos.getY() < 0 || pos.getY() >= world.getHeight()) return false;
        var state = world.getBlockState(pos);
        return state.getBlock() instanceof MultiblockShellBlock
            ? MultiblockShellBlock.canBeReplacedAt(world, pos) : state.getBlock().isReplaceable(world, pos);
    }

    public static void place(World world, BlockPos origin, BlockPos[] positions) {
        if (world.isRemote) return;
        for (BlockPos pos : positions) {
            world.setBlockState(pos, CFNBlocks.blockMultiblockShell.getDefaultState(), 3);
            if (world.getTileEntity(pos) instanceof TileEntityMultiblockShell shell) shell.setOriginPos(origin);
        }
    }

    public static void remove(World world, BlockPos origin, BlockPos[] positions) {
        for (BlockPos pos : positions) {
            if (world.getTileEntity(pos) instanceof TileEntityMultiblockShell shell
                && shell.getOriginPos().equals(origin)) {
                // Detach before removal so the shell does not recursively destroy its origin.
                shell.setOriginPos(pos);
                world.setBlockToAir(pos);
            }
        }
    }

}
