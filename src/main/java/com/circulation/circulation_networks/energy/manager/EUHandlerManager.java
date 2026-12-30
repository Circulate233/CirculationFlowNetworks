package com.circulation.circulation_networks.energy.manager;

import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.manager.ChargingManager.ReusableItemManager;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.energy.handler.EUHandler;
import com.circulation.circulation_networks.manager.EnergyMachineManager;
import ic2.api.energy.EnergyNet;
import ic2.api.energy.event.EnergyTileLoadEvent;
import ic2.api.energy.event.EnergyTileUnloadEvent;
import ic2.api.energy.tile.IEnergyTile;
import ic2.api.item.ElectricItem;
import ic2.core.block.wiring.TileEntityCable;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

public final class EUHandlerManager implements ReusableItemManager {

    public static final EUHandlerManager INSTANCE = new EUHandlerManager();

    private final Reference2ObjectOpenHashMap<WorldServer, WorldTiles> worlds = new Reference2ObjectOpenHashMap<>();

    private EUHandlerManager() {}

    @Override
    public boolean isAvailable(TileEntity tileEntity) {
        return EUHandler.supportsEnergyTile(EUHandler.resolveEnergyTile(tileEntity));
    }

    @Override
    public boolean isAvailable(ItemStack itemStack) {
        return ElectricItem.manager.getMaxCharge(itemStack) > 0;
    }

    @Override
    public Class<EUHandler> getEnergyHandlerClass() {
        return EUHandler.class;
    }

    @Override
    public int getPriority() {
        return 0;
    }

    @Override
    public IEnergyHandler newBlockEntityInstance() {
        return new EUHandler();
    }

    @Override
    public IEnergyHandler newItemInstance() {
        return new EUHandler();
    }

    @Override
    public String getUnit() {
        return "EU";
    }

    @Override
    public double getMultiplying() {
        return 4;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onEnergyTileLoad(EnergyTileLoadEvent event) {
        if (event.getWorld() instanceof WorldServer world) submit(world, event.tile, true);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onEnergyTileUnload(EnergyTileUnloadEvent event) {
        if (event.getWorld() instanceof WorldServer world) submit(world, event.tile, false);
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (event.getWorld() instanceof WorldServer world) {
            synchronized (worlds) {
                worlds.remove(world);
            }
        }
    }

    // Only event stamps cross the thread boundary. Neither IC2 lookups nor the position
    // index can be accessed from a mod's background event thread.
    private void submit(WorldServer world, IEnergyTile tile, boolean load) {
        if (tile instanceof TileEntityCable) return;
        final WorldTiles index;
        final long stamp;
        synchronized (worlds) {
            if (CirculationFlowNetworks.isStopping()) return;
            index = worlds.computeIfAbsent(world, ignored -> new WorldTiles());
            stamp = ++index.generation;
            index.pending.put(tile, stamp);
        }
        if (world.isCallingFromMinecraftThread()) {
            apply(world, index, tile, stamp, load, false);
        } else {
            world.addScheduledTask(() -> apply(world, index, tile, stamp, load, true));
        }
    }

    private void apply(WorldServer world, WorldTiles index, IEnergyTile tile, long stamp,
                       boolean load, boolean scheduled) {
        synchronized (worlds) {
            if (worlds.get(world) != index || index.pending.getLong(tile) != stamp) return;
        }
        try {
            if (CirculationFlowNetworks.isStopping()) return;
            if (scheduled && DimensionManager.getWorld(world.provider.getDimension()) != world) return;
            BlockPos position;
            if (!load && index.positions.containsKey(tile)) {
                position = BlockPos.fromLong(index.positions.getLong(tile));
            } else {
                if (EnergyNet.instance.getWorld(tile) != world) return;
                position = EnergyNet.instance.getPos(tile);
                if (position == null) return;
            }
            // Resolving a modded position can itself post a more recent lifecycle event.
            synchronized (worlds) {
                if (worlds.get(world) != index || index.pending.getLong(tile) != stamp) return;
            }
            long packed = position.toLong();
            if (load) {
                if (index.positions.containsKey(tile) && index.positions.getLong(tile) != packed) {
                    long previous = index.positions.getLong(tile);
                    if (index.release(tile, previous)) {
                        EnergyMachineManager.INSTANCE.onManagerUnavailableAtPosition(
                            world, BlockPos.fromLong(previous), this);
                    }
                }
                index.track(tile, packed);
                EnergyMachineManager.INSTANCE.onBlockPositionReady(world, position);
            } else if (index.release(tile, packed)) {
                EnergyMachineManager.INSTANCE.onManagerUnavailableAtPosition(world, position, this);
            }
        } catch (RuntimeException failure) {
            CirculationFlowNetworks.LOGGER.error("Failed to process IC2 energy tile {} generation {}",
                load ? "load" : "unload", stamp, failure);
        } finally {
            synchronized (worlds) {
                if (index.pending.getLong(tile) == stamp) index.pending.removeLong(tile);
                if (index.pending.isEmpty() && index.positions.isEmpty() && worlds.get(world) == index) {
                    worlds.remove(world);
                }
            }
        }
    }

    public void onServerStop() {
        synchronized (worlds) {
            worlds.clear();
        }
    }

    /** A loaded world owns one reverse index. Several IC2 subtiles may occupy the same block. */
    private static final class WorldTiles {
        final Reference2LongOpenHashMap<IEnergyTile> pending = new Reference2LongOpenHashMap<>();
        final Reference2LongOpenHashMap<IEnergyTile> positions = new Reference2LongOpenHashMap<>();
        final Long2IntOpenHashMap occupants = new Long2IntOpenHashMap();
        long generation;

        void track(IEnergyTile tile, long packed) {
            if (positions.containsKey(tile)) return;
            positions.put(tile, packed);
            occupants.addTo(packed, 1);
        }

        boolean release(IEnergyTile tile, long packed) {
            if (positions.containsKey(tile)) {
                positions.removeLong(tile);
                if (occupants.addTo(packed, -1) == 1) occupants.remove(packed);
            }
            return !occupants.containsKey(packed);
        }
    }
}
