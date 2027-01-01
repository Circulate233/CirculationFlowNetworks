package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.energy.handler.FEHandler;
import com.circulation.circulation_networks.manager.MachineRuntimeAccess.TransferCheck;
import com.circulation.circulation_networks.mixins.LateMixinLoader;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityNote;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;

import java.io.File;
import java.lang.reflect.Method;

/** Runs against Forge-transformed classes without starting a world or writing a chunk. */
public final class EnergyMixinCheck {
    private static final String PRIORITY = "circulation_networks:energy_priority";

    public static void main(String[] args) throws Exception {
        Bootstrap.register();
        requireHook(TileEntity.class, "cfn$loadEnergyPriority");
        // Cleanroom must be able to load this class directly once the early mixins are active.
        if (new LateMixinLoader().getMixinConfigs().isEmpty()) {
            throw new AssertionError("Missing late mixin configurations");
        }
        for (String hook : new String[]{"addTileEntity", "addTileEntityRemove", "removeTileEntity", "setBlockState"}) {
            requireHook(Chunk.class, hook);
        }
        Method save = requireHook(AnvilChunkLoader.class, "cfn$saveEnergyPriority");
        save.setAccessible(true);
        AnvilChunkLoader writer = new AnvilChunkLoader(new File("."), null);
        TileEntity tile = new TileEntityNote();
        MachineRuntimeAccess access = (MachineRuntimeAccess) tile;
        TransferCheck reader = access.cfn_transferCheck();
        TileEntity subclass = new TileEntity() {
            @Override public boolean isInvalid() { return !super.isInvalid(); }
        };
        MachineRuntimeAccess other = (MachineRuntimeAccess) subclass;
        if (reader == TransferCheck.DEFAULT || reader != other.cfn_transferCheck()
            || reader.blocked(access, TransferCheck.BOTH) || !reader.blocked(other, TransferCheck.REMOVED)
            || reader.blocked(other, TransferCheck.THROTTLED)) {
            throw new AssertionError("Invalid removal check or per-tile reader");
        }
        subclass.invalidate();
        if (reader.blocked(other, TransferCheck.BOTH)) throw new AssertionError("Stale subclass removal flag");
        subclass.validate();
        if (!reader.blocked(other, TransferCheck.BOTH)) throw new AssertionError("Missing subclass removal flag");
        if (access.cfn_getMachineState() != null || access.cfn_canPrepareInParallel()) {
            throw new AssertionError("Unexpected machine state or parallel eligibility on a new tile");
        }
        MachineBindingIndex index = MachineBindingIndex.INSTANCE;
        try {
            var binding = index.bindBlockEntity(access, new FEHandler(), null);
            if (binding != access.cfn_getMachineState()) throw new AssertionError("Tile did not retain its binding");
            access.cfn_setEnergyThrottleTimer(4);
            if (!reader.blocked(access, TransferCheck.THROTTLED) || !reader.blocked(access, TransferCheck.BOTH)
                || reader.blocked(access, TransferCheck.REMOVED)) {
                throw new AssertionError("Stale transfer state after throttling");
            }
            access.cfn_setEnergyLastThrottleTimer(8);
            for (int priority : new int[]{Integer.MIN_VALUE, Integer.MAX_VALUE, 0}) {
                access.cfn_setEnergyPriority(priority);
                NBTTagCompound tag = new NBTTagCompound();
                tag.setInteger(PRIORITY, 99);
                NBTTagCompound written = (NBTTagCompound) save.invoke(writer, tile, tag);
                if (written.hasKey(PRIORITY) != (priority != 0) || written.getInteger(PRIORITY) != priority) {
                    throw new AssertionError("Unexpected priority tag for " + priority);
                }
                TileEntity restored = TileEntity.create(null, written);
                if (!(restored instanceof TileEntityNote)) throw new AssertionError("Lost vanilla tile identity");
                MachineRuntimeAccess copy = (MachineRuntimeAccess) restored;
                if (copy.cfn_getEnergyPriority() != priority || copy.cfn_getMachineState() != null
                    || copy.cfn_getEnergyThrottleTimer() != 0 || copy.cfn_getEnergyLastThrottleTimer() != 0) {
                    throw new AssertionError("Priority or transient state changed on reload for " + priority);
                }
            }
            if (!index.unbindBlockEntity(access) || access.cfn_getMachineState() != null
                || access.cfn_getEnergyThrottleTimer() != 0 || access.cfn_getEnergyLastThrottleTimer() != 0
                || reader.blocked(access, TransferCheck.BOTH)) {
                throw new AssertionError("Detaching a machine left runtime state on the tile");
            }
        } finally {
            index.onServerStop();
        }
        System.out.println("CFN verified TileEntity, Chunk and AnvilChunkLoader mixins, binding and priority NBT.");
    }

    private static Method requireHook(Class<?> target, String hook) {
        for (Method method : target.getDeclaredMethods()) {
            if (method.getName().endsWith("$" + hook)) return method;
        }
        throw new AssertionError("Missing " + hook + " in " + target.getName());
    }
}
