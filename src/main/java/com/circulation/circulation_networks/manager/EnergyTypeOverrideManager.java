package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.events.BlockEntityLifeCycleEvent;
import com.circulation.circulation_networks.packets.ConfigOverrideRendering;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.common.util.Constants;

import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;
import java.io.File;

public final class EnergyTypeOverrideManager {

    private static final IEnergyHandler.EnergyType[] ENERGY_TYPES = IEnergyHandler.EnergyType.values();

    private static volatile EnergyTypeOverrideManager INSTANCE;

    private final Int2ObjectOpenHashMap<Long2ObjectOpenHashMap<IEnergyHandler.EnergyType>> overrides = new Int2ObjectOpenHashMap<>();

    private EnergyTypeOverrideManager() {
    }

    @Nullable
    public static EnergyTypeOverrideManager get() {
        MinecraftServer server = CirculationFlowNetworks.server;
        if (server == null || !server.isCallingFromMinecraftThread()) return null;
        if (INSTANCE != null) return INSTANCE;
        INSTANCE = new EnergyTypeOverrideManager();
        INSTANCE.loadFromFile();
        return INSTANCE;
    }

    public static void onServerStop() {
        if (INSTANCE != null) {
            INSTANCE.overrides.clear();
        }
        INSTANCE = null;
    }

    public static boolean save() {
        if (INSTANCE != null) {
            return INSTANCE.saveToFile();
        }
        return true;
    }

    public void setOverride(int dim, BlockPos pos, IEnergyHandler.EnergyType type) {
        if (type == null) {
            throw new IllegalArgumentException("type must not be null");
        }
        long packedPos = pos.toLong();
        IEnergyHandler.EnergyType oldType = overrides.computeIfAbsent(dim, k -> new Long2ObjectOpenHashMap<>()).put(packedPos, type);
        MachineBindingIndex.INSTANCE.onEnergyTypeOverrideChanged(dim, packedPos, oldType, type);
        markDirty();
    }

    public void clearOverride(int dim, BlockPos pos) {
        var dimMap = overrides.get(dim);
        if (dimMap == null) return;
        long packedPos = pos.toLong();
        IEnergyHandler.EnergyType oldType = dimMap.remove(packedPos);
        if (oldType == null) return;
        if (dimMap.isEmpty()) overrides.remove(dim);
        MachineBindingIndex.INSTANCE.onEnergyTypeOverrideChanged(dim, packedPos, oldType, null);
        markDirty();
    }

    @Nullable
    public IEnergyHandler.EnergyType getOverride(int dim, BlockPos pos) {
        var dimMap = overrides.get(dim);
        if (dimMap == null) return null;
        return dimMap.get(pos.toLong());
    }

    public void markDirty() {
        DatPersistenceScheduler.INSTANCE.markDirty(DatPersistenceScheduler.Target.ENERGY_TYPE_OVERRIDE);
    }

    @Nullable
    public Long2ObjectMap<IEnergyHandler.EnergyType> getOverridesForDim(int dim) {
        return overrides.get(dim);
    }

    public boolean isEmpty() {
        return overrides.isEmpty();
    }

    public boolean hasOverridesForDim(int dim) {
        var dimMap = overrides.get(dim);
        return dimMap != null && !dimMap.isEmpty();
    }

    public void onBlockEntityInvalidate(BlockEntityLifeCycleEvent.Invalidate event) {
        if (event.getWorld().isRemote) return;
        int dim = (event.getWorld().provider.getDimension());
        BlockPos pos = event.getPos();
        if (getOverride(dim, pos) != null) {
            MinecraftServer server = (CirculationFlowNetworks.server);
            if (server != null) {

                long packedPos = pos.toLong();

                for (EntityPlayerMP player : server.getPlayerList().getPlayers()) {
                    if ((player.dimension) == dim) {
                        ConfigOverrideRendering.sendRemove(player, packedPos);
                    }
                }

            }
        }
        clearOverride(dim, pos);
    }

    private void loadFromFile() {
        File saveFile = new File(NetworkManager.getSaveFile(), "EnergyTypeOverride.dat");
        if (!saveFile.exists()) {
            MachineBindingIndex.INSTANCE.onEnergyTypeOverridesLoaded(this);
            return;
        }

        try {
            NBTTagCompound nbt = DatFileStore.read(saveFile, "energy type overrides");
            if (nbt == null) {
                CirculationFlowNetworks.LOGGER.warn("Energy type override file {} contains no data", saveFile.getAbsolutePath());
                MachineBindingIndex.INSTANCE.onEnergyTypeOverridesLoaded(this);
                return;
            }

            overrides.clear();
            NBTTagList dims = nbt.getTagList("overrides", Constants.NBT.TAG_COMPOUND);
            for (int i = 0; i < dims.tagCount(); i++) {
                NBTTagCompound dimTag = dims.getCompoundTagAt(i);
                int dim = dimTag.getInteger("dim");
                NBTTagList entries = dimTag.getTagList("entries", Constants.NBT.TAG_COMPOUND);
                var dimMap = new Long2ObjectOpenHashMap<IEnergyHandler.EnergyType>();
                for (int j = 0; j < entries.tagCount(); j++) {
                    NBTTagCompound entry = entries.getCompoundTagAt(j);
                    long pos = entry.getLong("pos");
                    int type = entry.getInteger("type");
                    if (type >= 0 && type < ENERGY_TYPES.length) {
                        dimMap.put(pos, ENERGY_TYPES[type]);
                    }
                }
                if (!dimMap.isEmpty()) overrides.put(dim, dimMap);
            }
        } catch (RuntimeException exception) {
            CirculationFlowNetworks.LOGGER.error("Failed to load energy type overrides from {}", saveFile.getAbsolutePath(), exception);
        }
        MachineBindingIndex.INSTANCE.onEnergyTypeOverridesLoaded(this);
    }

    private boolean saveToFile() {
        DatPersistenceScheduler saves = DatPersistenceScheduler.INSTANCE;
        DatPersistenceScheduler.Target target = DatPersistenceScheduler.Target.ENERGY_TYPE_OVERRIDE;
        long revision = saves.revision(target);
        if (overrides.isEmpty() && !saves.dirty(target)) {
            return true;
        }

        File saveFile = new File(NetworkManager.getSaveFile(), "EnergyTypeOverride.dat");
        NBTTagCompound nbt = new NBTTagCompound();

        NBTTagList dims = new NBTTagList();
        var dimensions = overrides.int2ObjectEntrySet().fastIterator();
        while (dimensions.hasNext()) {
            var dimEntry = dimensions.next();
            NBTTagCompound dimTag = new NBTTagCompound();
            dimTag.setInteger("dim", dimEntry.getIntKey());
            NBTTagList entries = new NBTTagList();
            var positions = dimEntry.getValue().long2ObjectEntrySet().fastIterator();
            while (positions.hasNext()) {
                var posEntry = positions.next();
                NBTTagCompound entry = new NBTTagCompound();
                entry.setLong("pos", posEntry.getLongKey());
                entry.setInteger("type", posEntry.getValue().ordinal());
                entries.appendTag(entry);
            }
            dimTag.setTag("entries", entries);
            dims.appendTag(dimTag);
        }
        nbt.setTag("overrides", dims);

        saves.save(target, revision, saveFile, nbt);
        return true;
    }

}
