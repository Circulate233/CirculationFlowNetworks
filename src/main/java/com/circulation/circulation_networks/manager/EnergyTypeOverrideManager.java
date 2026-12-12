package com.circulation.circulation_networks.manager;

import net.neoforged.neoforge.server.ServerLifecycleHooks;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.events.BlockEntityLifeCycleEvent;
import com.circulation.circulation_networks.packets.ConfigOverrideRendering;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;


public final class EnergyTypeOverrideManager {

    private static final IEnergyHandler.EnergyType[] ENERGY_TYPES = IEnergyHandler.EnergyType.values();

    private static volatile EnergyTypeOverrideManager INSTANCE;

    private final Object2ObjectMap<String, Long2ObjectMap<IEnergyHandler.EnergyType>> overrides = new Object2ObjectOpenHashMap<>();
    private boolean m;

    private EnergyTypeOverrideManager() {
    }

    @Nullable
    public static EnergyTypeOverrideManager get() {
        if (INSTANCE != null) return INSTANCE;
        if (!NetworkManager.isServerAvailable()) return null;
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

    public void setOverride(String dim, BlockPos pos, IEnergyHandler.EnergyType type) {
        if (type == null) {
            throw new IllegalArgumentException("type must not be null");
        }
        long packedPos = pos.asLong();
        IEnergyHandler.EnergyType oldType = overrides.computeIfAbsent(dim, _ -> new Long2ObjectOpenHashMap<>())
            .put(packedPos, type);
        MachineBindingIndex.INSTANCE.onEnergyTypeOverrideChanged(EnergyMachineManager.dimensionIndexKey(dim), packedPos, oldType, type);
        markDirty();
    }

    public void clearOverride(String dim, BlockPos pos) {
        var dimMap = overrides.get(dim);
        IEnergyHandler.EnergyType oldType = null;
        long packedPos = pos.asLong();
        if (dimMap != null) {
            oldType = dimMap.remove(packedPos);
            if (dimMap.isEmpty()) overrides.remove(dim);
        }
        MachineBindingIndex.INSTANCE.onEnergyTypeOverrideChanged(EnergyMachineManager.dimensionIndexKey(dim), packedPos, oldType, null);
        markDirty();
    }

    @Nullable
    public IEnergyHandler.EnergyType getOverride(String dim, BlockPos pos) {
        var dimMap = overrides.get(dim);
        if (dimMap == null) return null;
        return dimMap.get(pos.asLong());
    }

    public void markDirty() {
        m = true;
        DatPersistenceScheduler.INSTANCE.markDirty(DatPersistenceScheduler.Target.ENERGY_TYPE_OVERRIDE);
    }

    @Nullable
    public Long2ObjectMap<IEnergyHandler.EnergyType> getOverridesForDim(String dim) {
        return overrides.get(dim);
    }

    public boolean isEmpty() {
        return overrides.isEmpty();
    }

    public boolean hasOverridesForDim(String dim) {
        var dimMap = overrides.get(dim);
        return dimMap != null && !dimMap.isEmpty();
    }

    public void onBlockEntityInvalidate(BlockEntityLifeCycleEvent.Invalidate event) {
        if (event.getWorld().isClientSide()) return;
        String dim = event.getWorld().dimension().identifier().toString();
        BlockPos pos = event.getPos();
        if (getOverride(dim, pos) != null) {
            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                long packedPos = pos.asLong();
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    if (dim.equals(player.level().dimension().identifier().toString())) {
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
            CompoundTag nbt = NetworkManager.readCompressedNbt(saveFile);
            if (nbt == null) {
                CirculationFlowNetworks.LOGGER.warn(
                    "Energy type override file {} contains no data", saveFile.getAbsolutePath()
                );
                MachineBindingIndex.INSTANCE.onEnergyTypeOverridesLoaded(this);
                return;
            }

            overrides.clear();
            ListTag dims = nbt.getList("overrides").orElseGet(ListTag::new);
            for (int i = 0; i < dims.size(); i++) {
                CompoundTag dimTag = dims.getCompound(i).orElseGet(CompoundTag::new);
                String dim = dimTag.getString("dim").orElse("");
                if (dim.isEmpty()) continue;
                ListTag entries = dimTag.getList("entries").orElseGet(ListTag::new);
                Long2ObjectMap<IEnergyHandler.EnergyType> dimMap = new Long2ObjectOpenHashMap<>();
                for (int j = 0; j < entries.size(); j++) {
                    CompoundTag entry = entries.getCompound(j).orElseGet(CompoundTag::new);
                    long pos = entry.getLong("pos").orElse(0L);
                    int type = entry.getInt("type").orElse(-1);
                    if (type >= 0 && type < ENERGY_TYPES.length) {
                        dimMap.put(pos, ENERGY_TYPES[type]);
                    }
                }
                if (!dimMap.isEmpty()) overrides.put(dim, dimMap);
            }
        } catch (IOException exception) {
            CirculationFlowNetworks.LOGGER.error(
                "Failed to load energy type overrides from {}", saveFile.getAbsolutePath(), exception
            );
        }
        MachineBindingIndex.INSTANCE.onEnergyTypeOverridesLoaded(this);
    }

    private boolean saveToFile() {
        if (overrides.isEmpty() && !m) {
            return true;
        }

        File saveFile = new File(NetworkManager.getSaveFile(), "EnergyTypeOverride.dat");
        CompoundTag nbt = new CompoundTag();

        ListTag dims = new ListTag();
        for (var dimEntry : overrides.object2ObjectEntrySet()) {
            CompoundTag dimTag = new CompoundTag();
            dimTag.putString("dim", dimEntry.getKey());
            ListTag entries = new ListTag();
            for (var posEntry : dimEntry.getValue().long2ObjectEntrySet()) {
                CompoundTag entry = new CompoundTag();
                entry.putLong("pos", posEntry.getLongKey());
                entry.putInt("type", posEntry.getValue().ordinal());
                entries.add(entry);
            }
            dimTag.put("entries", entries);
            dims.add(dimTag);
        }
        nbt.put("overrides", dims);

        try {
            NetworkManager.writeCompressedNbt(nbt, saveFile);
            m = false;
            return true;
        } catch (IOException exception) {
            CirculationFlowNetworks.LOGGER.error(
                "Failed to save energy type overrides to {}", saveFile.getAbsolutePath(), exception
            );
            return false;
        }
    }
}
