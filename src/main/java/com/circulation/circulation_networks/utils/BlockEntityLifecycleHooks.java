package com.circulation.circulation_networks.utils;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.INodeBlockEntity;
import com.circulation.circulation_networks.events.BlockEntityLifeCycleEvent;
import com.circulation.circulation_networks.manager.EnergyMachineManager;
import com.circulation.circulation_networks.manager.EnergyTypeOverrideManager;
import com.circulation.circulation_networks.manager.HubChannelManager;
import com.circulation.circulation_networks.manager.NetworkManager;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;

import net.minecraftforge.common.MinecraftForge;

import net.minecraftforge.fml.common.eventhandler.EventBus;

public final class BlockEntityLifecycleHooks {
    private static final EventBus EVENT_BUS = MinecraftForge.EVENT_BUS;
    private static final ThreadLocal<ReferenceOpenHashSet<TileEntity>> validating =
        ThreadLocal.withInitial(ReferenceOpenHashSet::new);
    private static final ThreadLocal<ReferenceOpenHashSet<TileEntity>> invalidating =
        ThreadLocal.withInitial(ReferenceOpenHashSet::new);

    private BlockEntityLifecycleHooks() {
    }

    public static void dispatchValidate(BlockEntityLifeCycleEvent.Validate event) {
        if (event.getWorld().isRemote || CirculationFlowNetworks.isStopping()) return;
        NetworkManager.INSTANCE.onBlockEntityValidate(event);
        EnergyMachineManager.INSTANCE.onBlockEntityValidate(event);
        HubChannelManager.INSTANCE.onBlockEntityValidate(event);
    }

    public static void dispatchInvalidate(BlockEntityLifeCycleEvent.Invalidate event) {
        if (event.getWorld().isRemote || CirculationFlowNetworks.isStopping()) return;
        NetworkManager.INSTANCE.onBlockEntityInvalidate(event);
        EnergyMachineManager.INSTANCE.onBlockEntityInvalidate(event);
        HubChannelManager.INSTANCE.onBlockEntityInvalidate(event);
        var overrideManager = EnergyTypeOverrideManager.get();
        if (overrideManager != null) {
            overrideManager.onBlockEntityInvalidate(event);
        }
    }

    private static boolean defer(World world, BlockPos pos, TileEntity tile, boolean validate) {
        if (world.isRemote) return false;
        if (CirculationFlowNetworks.isStopping()) return true;
        if (world instanceof WorldServer serverWorld && !serverWorld.isCallingFromMinecraftThread()) {
            BlockPos immutable = pos.toImmutable();
            serverWorld.addScheduledTask(() -> {
                if (DimensionManager.getWorld(serverWorld.provider.getDimension()) == serverWorld) {
                    dispatchLater(serverWorld, immutable, tile, validate);
                }
            });
            return true;
        }
        if (!NetworkManager.INSTANCE.deferringMutations()) return false;
        BlockPos immutable = pos.toImmutable();
        NetworkManager.INSTANCE.deferMutation(() -> dispatchLater(world, immutable, tile, validate));
        return true;
    }

    private static void dispatchLater(World world, BlockPos pos, TileEntity tile, boolean validate) {
        // Looking up a tile through World#getTileEntity could load a chunk that has since left memory.
        var chunk = world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4);
        TileEntity current = chunk == null ? null : chunk.getTileEntityMap().get(pos);
        if (validate) {
            if (current == tile && !tile.isInvalid()) postValidate(world, pos, tile);
        } else if (current != null && current != tile) {
            var previous = tile instanceof INodeBlockEntity<?> old ? old.getNode() : null;
            var bound = current instanceof INodeBlockEntity<?> replacement ? replacement.getNode() : null;
            if (previous != null && previous != bound
                && NetworkManager.INSTANCE.getNodeFromPos(world, pos) == previous) {
                // A queued validation has not yet installed the replacement.
                postInvalidate(world, pos, tile);
            } else {
                // Never clear state already owned by a newer tile.
                var event = new BlockEntityLifeCycleEvent.Invalidate(world, pos, tile);
                EnergyMachineManager.INSTANCE.onBlockEntityInvalidate(event);
                EVENT_BUS.post(event);
            }
        } else if (current != tile || tile.isInvalid()) {
            postInvalidate(world, pos, tile);
        }
    }

    public static void postValidate(World world, BlockPos pos, TileEntity blockEntity) {
        if (defer(world, pos, blockEntity, true)) return;
        var active = validating.get();
        if (!active.add(blockEntity)) {
            return;
        }
        try {
            if (blockEntity instanceof INodeBlockEntity<?> nodeBlockEntity) {
                nodeBlockEntity.nodeValidate();
            }
            BlockEntityLifeCycleEvent.Validate event = new BlockEntityLifeCycleEvent.Validate(world, pos, blockEntity);
            dispatchValidate(event);
            EVENT_BUS.post(event);
        } finally {
            active.remove(blockEntity);
        }
    }

    public static void postInvalidate(World world, BlockPos pos, TileEntity blockEntity) {
        if (defer(world, pos, blockEntity, false)) return;
        var active = invalidating.get();
        if (!active.add(blockEntity)) {
            return;
        }
        try {
            if (blockEntity instanceof INodeBlockEntity<?> nodeBlockEntity) {
                nodeBlockEntity.nodeInvalidate();
            }
            BlockEntityLifeCycleEvent.Invalidate event = new BlockEntityLifeCycleEvent.Invalidate(world, pos, blockEntity);
            dispatchInvalidate(event);
            EVENT_BUS.post(event);
        } finally {
            active.remove(blockEntity);
        }
    }

}
