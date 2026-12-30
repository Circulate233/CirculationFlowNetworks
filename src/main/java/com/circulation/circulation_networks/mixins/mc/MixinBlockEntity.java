package com.circulation.circulation_networks.mixins.mc;

import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.manager.EnergyMachineManager;
import com.circulation.circulation_networks.manager.MachineRuntimeAccess;
import com.circulation.circulation_networks.registry.RegistryEnergyHandler;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Objects;

@Mixin(TileEntity.class)
public abstract class MixinBlockEntity implements MachineRuntimeAccess {

    @Unique
    private static final String CFN_ENERGY_PRIORITY_KEY = "circulation_networks:energy_priority";

    @Unique
    private EnergyMachineManager.MachineState cfn$machineState;

    @Unique
    private int cfn$energyThrottleTimer;

    @Unique
    private int cfn$energyLastThrottleTimer;

    @Unique
    private int cfn$energyPriority;

    @Unique
    private byte cfn$classification;

    @Unique
    private int cfn$classificationFlags() {
        if (cfn$classification != 0) return cfn$classification;
        TileEntity tile = (TileEntity) (Object) this;
        int flags = 1;
        if (RegistryEnergyHandler.isBlack(tile)) flags |= 2;
        if (RegistryEnergyHandler.isSupplyBlack(tile)) flags |= 4;
        if (RegistryEnergyHandler.isParallelAllowed(getClass())) flags |= 8;
        if (RegistryEnergyHandler.isLocked()) cfn$classification = (byte) flags;
        return flags;
    }

    @Override
    @Unique
    public boolean cfn_canPrepareInParallel() {
        return (cfn$classificationFlags() & 8) != 0;
    }

    @Shadow
    public abstract BlockPos getPos();

    @Shadow
    public abstract boolean isInvalid();

    @Shadow
    public abstract void markDirty();

    @Shadow protected World world;

    @Inject(
        method = "create(Lnet/minecraft/world/World;Lnet/minecraft/nbt/NBTTagCompound;)Lnet/minecraft/tileentity/TileEntity;",
        at = @At("RETURN"),
        require = 1
    )
    private static void cfn$loadEnergyPriority(World worldIn,
                                               NBTTagCompound compound,
                                               CallbackInfoReturnable<TileEntity> callback) {
        TileEntity blockEntity = callback.getReturnValue();
        if (blockEntity != null) {
            CFNBlockEntityEx.cfn_cast(blockEntity).cfn_loadEnergyPriority(compound.getInteger(CFN_ENERGY_PRIORITY_KEY));
        }
    }

    @Override
    @Unique
    public World cfn_getWorld() {
        return world;
    }

    @Override
    @Unique
    public int cfn_getDimensionId() {
        return world.provider.getDimension();
    }

    @Override
    @Unique
    public String cfn_getTypeName() {
        return getClass().getName();
    }

    @Override
    @Unique
    public BlockPos cfn_getBlockPos() {
        return getPos();
    }

    @Override
    @Unique
    public boolean cfn_isRemoved() {
        return isInvalid();
    }

    @Override
    @Unique
    public TransferCheck cfn_transferCheck() {
        return MixinBlockEntity::cfn$transferBlocked;
    }

    @Unique
    private static boolean cfn$transferBlocked(CFNBlockEntityEx value, int flags) {
        // Mixin rewrites the owner to TileEntity. The virtual calls keep subclass
        // overrides live while avoiding a separate interface lookup per flag.
        MixinBlockEntity tile = (MixinBlockEntity) value;
        return ((flags & TransferCheck.REMOVED) != 0 && tile.cfn_isRemoved())
            || ((flags & TransferCheck.THROTTLED) != 0 && tile.cfn_getEnergyThrottleTimer() != 0);
    }

    @Override
    @Unique
    public @Nullable IEnergyHandlerManager cfn_getEnergyManager(@Nullable IEnergyHandlerManager excludedManager) {
        var blockEntity = (TileEntity) (Object) this;
        return excludedManager == null
            ? RegistryEnergyHandler.getEnergyManager(blockEntity)
            : RegistryEnergyHandler.getEnergyManagerExcluding(blockEntity, excludedManager);
    }

    @Override
    @Unique
    public boolean cfn_isEnergyBlacklisted() {
        return (cfn$classificationFlags() & 2) != 0;
    }

    @Override
    @Unique
    public boolean cfn_isSupplyBlacklisted() {
        return (cfn$classificationFlags() & 4) != 0;
    }

    @Override
    @Unique
    public void cfn_bindEnergyHandler(IEnergyHandler handler, HandlerInvalidationSink invalidationSink) {
        handler.bindBlockEntity((TileEntity) (Object) this, invalidationSink);
    }

    @Override
    @Unique
    public @Nullable EnergyMachineManager.MachineState cfn_getMachineState() {
        return cfn$machineState;
    }

    @Override
    @Unique
    public void cfn_installMachineState(EnergyMachineManager.MachineState runtime) {
        if (cfn$machineState != null) {
            throw new IllegalStateException("Machine handler runtime was overwritten without removal");
        }
        cfn$machineState = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    @Unique
    public @Nullable EnergyMachineManager.MachineState cfn_removeMachineState() {
        var runtime = cfn$machineState;
        cfn$machineState = null;
        return runtime;
    }

    @Override
    @Unique
    public int cfn_getEnergyPriority() {
        return cfn$energyPriority;
    }

    @Override
    @Unique
    public void cfn_setEnergyPriority(int priority) {
        if (cfn$energyPriority == priority) {
            return;
        }
        cfn$energyPriority = priority;
        markDirty();
    }

    @Override
    @Unique
    public void cfn_loadEnergyPriority(int priority) {
        cfn$energyPriority = priority;
    }

    @Override
    @Unique
    public int cfn_getEnergyThrottleTimer() {
        return cfn$energyThrottleTimer;
    }

    @Override
    @Unique
    public void cfn_setEnergyThrottleTimer(int timer) {
        if (timer < 0 || timer > CFNBlockEntityEx.MAX_STORED_ENERGY_THROTTLE_TIMER) {
            throw new IllegalArgumentException("Energy throttle timer must be between 0 and "
                + CFNBlockEntityEx.MAX_STORED_ENERGY_THROTTLE_TIMER + ": " + timer);
        }
        cfn$energyThrottleTimer = timer;
    }

    @Override
    @Unique
    public int cfn_getEnergyLastThrottleTimer() {
        return cfn$energyLastThrottleTimer;
    }

    @Override
    @Unique
    public void cfn_setEnergyLastThrottleTimer(int timer) {
        if (timer != 0 && timer != 1 && timer != 2 && timer != 4 && timer != 8 && timer != 16
            && timer != CFNBlockEntityEx.SATURATED_ENERGY_THROTTLE_STAGE) {
            throw new IllegalArgumentException("Invalid previous energy throttle stage: " + timer);
        }
        cfn$energyLastThrottleTimer = timer;
    }

}
