package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import crazypants.enderio.base.machine.base.te.AbstractCapabilityGeneratorEntity;
import crazypants.enderio.base.machine.base.te.AbstractCapabilityMachineEntity;
import crazypants.enderio.base.machine.baselegacy.AbstractGeneratorEntity;
import crazypants.enderio.base.machine.modes.IoMode;
import crazypants.enderio.base.power.EnergyTank;
import crazypants.enderio.base.power.IEnergyTank;
import crazypants.enderio.base.power.IPowerStorage;
import crazypants.enderio.base.power.forge.tile.ILegacyPoweredTile;
import crazypants.enderio.powertools.machine.capbank.TileCapBank;
import crazypants.enderio.powertools.machine.capbank.network.ICapBankNetwork;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public final class EIOHandler implements IEnergyHandler.OnDemandCleanCheck {

    private static final HandlerBindingPolicy ORDINARY_POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
        HandlerBindingPolicy.RoleScope.FIXED,
        HandlerBindingPolicy.MappingScope.NONE,
        HandlerBindingPolicy.PairMatching.NONE
    );
    private static final HandlerBindingPolicy CAP_BANK_POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
        HandlerBindingPolicy.RoleScope.ENDPOINT_DYNAMIC,
        HandlerBindingPolicy.MappingScope.SHARED_BACKEND,
        HandlerBindingPolicy.PairMatching.NONE
    );

    @Nullable
    private TileEntity blockEntity;
    @Nullable
    private HandlerInvalidationSink invalidationSink;
    @Nullable
    private TileCapBank capBank;
    @Nullable
    private IPowerStorage backendIdentity;
    @Nullable
    private ILegacyPoweredTile legacySend;
    @Nullable
    private ILegacyPoweredTile.Receiver legacyReceive;
    @Nullable
    private EnergyTank machineSend;
    @Nullable
    private EnergyTank machineReceive;
    @Nullable
    private EnumFacing sendFacing;
    @Nullable
    private EnumFacing receiveFacing;
    private HandlerBindingPolicy policy = ORDINARY_POLICY;
    private EnergyType energyType = EnergyType.INVALID;
    private boolean supportsSend;
    private boolean supportsReceive;
    private boolean refreshPending;
    private boolean refreshFailed;
    private int sampledOutput = -1, sampledInput = -1;
    private long activeEpoch = Long.MIN_VALUE;

    public static boolean supports(TileEntity tileEntity) {
        if (tileEntity instanceof TileCapBank bank) {
            return capBankType(bank) != EnergyType.INVALID;
        }
        return ordinaryType(tileEntity) != EnergyType.INVALID;
    }

    private static IPowerStorage resolveCapBankStorage(TileCapBank capBank, @Nullable ICapBankNetwork network) {
        if (network != null) {
            return network;
        }
        IPowerStorage controller = capBank.getController();
        return controller != null ? controller : capBank;
    }

    private static EnergyType capBankType(TileCapBank bank) {
        ICapBankNetwork network = bank.getNetwork();
        return capBankType(bank, network);
    }

    private static EnergyType capBankType(TileCapBank bank, @Nullable ICapBankNetwork network) {
        if (network == null) {
            return EnergyType.STORAGE;
        }
        boolean inputEnabled = false;
        boolean outputEnabled = false;
        for (EnumFacing facing : EnumFacing.VALUES) {
            if (!inputEnabled) inputEnabled = bank.isInputEnabled(facing);
            if (!outputEnabled) outputEnabled = bank.isOutputEnabled(facing);
            if (inputEnabled && outputEnabled) break;
        }
        return capBankEndpointType(inputEnabled, outputEnabled);
    }

    static EnergyType capBankEndpointType(boolean inputEnabled, boolean outputEnabled) {
        return structuralType(outputEnabled, inputEnabled);
    }

    private static EnergyType ordinaryType(TileEntity tileEntity) {
        boolean send = false;
        boolean receive = false;
        if (tileEntity instanceof ILegacyPoweredTile powered) {
            for (EnumFacing facing : EnumFacing.VALUES) {
                if (!powered.canConnectEnergy(facing)) continue;
                send |= powered instanceof AbstractGeneratorEntity generator && generator.getMaxEnergySent() > 0;
                receive |= powered instanceof ILegacyPoweredTile.Receiver receiver
                    && receiver.getMaxEnergyRecieved(facing) > 0;
            }
        } else if (tileEntity instanceof AbstractCapabilityMachineEntity machine) {
            IEnergyTank tank = machine.getEnergy();
            if (!(tank instanceof EnergyTank energyTank)) return EnergyType.INVALID;
            for (EnumFacing facing : EnumFacing.VALUES) {
                IoMode mode = machine.getIoMode(facing);
                if (mode == null) continue;
                send |= machine instanceof AbstractCapabilityGeneratorEntity && mode.canOutput()
                    && energyTank.getMaxUsage() > 0;
                receive |= mode.canRecieveInput() && energyTank.getMaxEnergyRecieved() > 0;
            }
        }
        return structuralType(send, receive);
    }

    private static EnergyType structuralType(boolean send, boolean receive) {
        if (send) return receive ? EnergyType.STORAGE : EnergyType.SEND;
        return receive ? EnergyType.RECEIVE : EnergyType.INVALID;
    }

    private static boolean validLegacySend(ILegacyPoweredTile powered, @Nullable EnumFacing facing) {
        // The bound role is already known. Legacy getMaxEnergySent() includes current charge,
        // so an empty generator has no budget but still has a valid output face.
        return facing != null && powered instanceof AbstractGeneratorEntity && powered.canConnectEnergy(facing);
    }

    private static boolean validLegacyReceive(ILegacyPoweredTile powered, @Nullable EnumFacing facing) {
        return facing != null && powered.canConnectEnergy(facing)
            && powered instanceof ILegacyPoweredTile.Receiver receiver
            && receiver.getMaxEnergyRecieved(facing) > 0;
    }

    private static boolean validMachineSend(AbstractCapabilityMachineEntity machine, EnergyTank tank,
                                            @Nullable EnumFacing facing) {
        if (facing == null || !(machine instanceof AbstractCapabilityGeneratorEntity) || tank.getMaxUsage() <= 0) {
            return false;
        }
        IoMode mode = machine.getIoMode(facing);
        return mode != null && mode.canOutput();
    }

    private static boolean validMachineReceive(AbstractCapabilityMachineEntity machine, EnergyTank tank,
                                               @Nullable EnumFacing facing) {
        if (facing == null || tank.getMaxEnergyRecieved() <= 0) return false;
        IoMode mode = machine.getIoMode(facing);
        return mode != null && mode.canRecieveInput();
    }

    private static int clamp(long value) {
        if (value <= 0L) return 0;
        return value >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
    }

    private static int clamp(long value, long firstLimit, long secondLimit) {
        if (value <= 0L || firstLimit <= 0L || secondLimit <= 0L) return 0;
        long result = Math.min(value, Math.min(firstLimit, secondLimit));
        return result >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) result;
    }

    private boolean refreshOrdinary() {
        legacySend = null;
        legacyReceive = null;
        machineSend = null;
        machineReceive = null;
        if (blockEntity instanceof ILegacyPoweredTile powered) {
            boolean sendValid;
            boolean receiveValid;
            if (supportsSend && supportsReceive && sendFacing == receiveFacing) {
                EnumFacing facing = sendFacing;
                boolean connected = facing != null && powered.canConnectEnergy(facing);
                sendValid = connected && powered instanceof AbstractGeneratorEntity;
                receiveValid = connected && powered instanceof ILegacyPoweredTile.Receiver receiver
                    && receiver.getMaxEnergyRecieved(facing) > 0;
            } else {
                sendValid = !supportsSend || validLegacySend(powered, sendFacing);
                receiveValid = !supportsReceive || validLegacyReceive(powered, receiveFacing);
            }
            if (sendValid && receiveValid) {
                if (supportsSend) legacySend = powered;
                if (supportsReceive) legacyReceive = (ILegacyPoweredTile.Receiver) powered;
                return true;
            }
            return scanLegacy(powered);
        }
        if (blockEntity instanceof AbstractCapabilityMachineEntity machine) {
            IEnergyTank tank = machine.getEnergy();
            if (!(tank instanceof EnergyTank energyTank)) return false;
            boolean sendValid;
            boolean receiveValid;
            if (supportsSend && supportsReceive && sendFacing == receiveFacing) {
                EnumFacing facing = sendFacing;
                boolean sendLimitValid = machine instanceof AbstractCapabilityGeneratorEntity
                    && energyTank.getMaxUsage() > 0;
                boolean receiveLimitValid = energyTank.getMaxEnergyRecieved() > 0;
                IoMode mode = facing != null && (sendLimitValid || receiveLimitValid) ? machine.getIoMode(facing) : null;
                sendValid = sendLimitValid && mode != null && mode.canOutput();
                receiveValid = receiveLimitValid && mode != null && mode.canRecieveInput();
            } else {
                sendValid = !supportsSend || validMachineSend(machine, energyTank, sendFacing);
                receiveValid = !supportsReceive || validMachineReceive(machine, energyTank, receiveFacing);
            }
            if (sendValid && receiveValid) {
                if (supportsSend) machineSend = energyTank;
                if (supportsReceive) machineReceive = energyTank;
                return true;
            }
            return scanMachine(machine, energyTank);
        }
        return false;
    }

    private boolean scanLegacy(ILegacyPoweredTile powered) {
        for (EnumFacing facing : EnumFacing.VALUES) {
            if (supportsSend && legacySend == null && validLegacySend(powered, facing)) {
                legacySend = powered;
                sendFacing = facing;
            }
            if (supportsReceive && legacyReceive == null && validLegacyReceive(powered, facing)) {
                legacyReceive = (ILegacyPoweredTile.Receiver) powered;
                receiveFacing = facing;
            }
        }
        return (!supportsSend || legacySend != null) && (!supportsReceive || legacyReceive != null);
    }

    private boolean scanMachine(AbstractCapabilityMachineEntity machine, EnergyTank tank) {
        for (EnumFacing facing : EnumFacing.VALUES) {
            if (supportsSend && machineSend == null && validMachineSend(machine, tank, facing)) {
                machineSend = tank;
                sendFacing = facing;
            }
            if (supportsReceive && machineReceive == null && validMachineReceive(machine, tank, facing)) {
                machineReceive = tank;
                receiveFacing = facing;
            }
        }
        return (!supportsSend || machineSend != null) && (!supportsReceive || machineReceive != null);
    }

    @Override
    public boolean hasReadOnlyLimits() { return true; }

    @Override
    public boolean isClean() {
        // A capacitor bank still needs to discover network and face changes.
        // Its physical limits belong to the shared EIOBackendHandler.
        if (capBank != null || blockEntity == null || !ensureRefreshed()) return false;
        sampledInput = -1;
        sampledOutput = supportsSend ? outputLimit() : 0;
        if (sampledOutput > 0) return false;
        sampledInput = supportsReceive ? inputLimit() : 0;
        return sampledInput == 0;
    }

    @Override
    public HandlerBindingPolicy bindingPolicy() {
        return policy;
    }

    @Override
    public void bindBlockEntity(TileEntity tileEntity, HandlerInvalidationSink invalidationSink) {
        if (blockEntity != null) throw new IllegalStateException("Ender IO handler is already bound");
        blockEntity = Objects.requireNonNull(tileEntity, "tileEntity");
        this.invalidationSink = Objects.requireNonNull(invalidationSink, "invalidationSink");
        if (tileEntity instanceof TileCapBank bank) {
            policy = CAP_BANK_POLICY;
            capBank = bank;
            ICapBankNetwork network = bank.getNetwork();
            backendIdentity = resolveCapBankStorage(bank, network);
            energyType = capBankType(bank, network);
            if (energyType == EnergyType.INVALID) {
                throw new IllegalArgumentException("Ender IO capacitor bank has no active storage role");
            }
            return;
        }
        policy = ORDINARY_POLICY;
        energyType = ordinaryType(tileEntity);
        supportsSend = energyType == EnergyType.SEND || energyType == EnergyType.STORAGE;
        supportsReceive = energyType == EnergyType.RECEIVE || energyType == EnergyType.STORAGE;
        if (energyType == EnergyType.INVALID || !refreshOrdinary()) {
            throw new IllegalArgumentException("Ender IO block entity has no structural energy role");
        }
    }

    @Override
    public HandlerTickResult beginServerTick(long epoch) {
        if (blockEntity == null || invalidationSink == null) {
            throw new IllegalStateException("Ender IO handler has no block-entity binding");
        }
        if (epoch <= activeEpoch) {
            throw new IllegalArgumentException("Ender IO epoch must increase: previous " + activeEpoch + ", got " + epoch);
        }
        activeEpoch = epoch;
        sampledOutput = sampledInput = -1;
        if (capBank != null) {
            ICapBankNetwork network = capBank.getNetwork();
            IPowerStorage currentBackend = resolveCapBankStorage(capBank, network);
            EnergyType currentType = capBankType(capBank, network);
            if (currentType == EnergyType.INVALID) {
                energyType = EnergyType.INVALID;
                backendIdentity = null;
                return HandlerTickResult.RETRY_BINDING;
            }
            boolean backendChanged = currentBackend != backendIdentity;
            boolean changed = backendChanged || currentType != energyType;
            if (backendChanged) invalidationSink.backendChanged();
            backendIdentity = currentBackend;
            energyType = currentType;
            return changed ? HandlerTickResult.STATE_CHANGED : HandlerTickResult.UNCHANGED;
        }
        if (refreshFailed) {
            energyType = EnergyType.INVALID;
            refreshPending = false;
            refreshFailed = false;
            return HandlerTickResult.RETRY_BINDING;
        }
        refreshPending = true;
        return HandlerTickResult.UNCHANGED;
    }

    /**
     * Resolves the armed ordinary-backend refresh at most once per tick. 1.12.2 cannot rely on a capability
     * invalidation event, so the refresh stays polled but is deferred to the first physical read, which never
     * happens for a machine that no route selects this tick.
     *
     * @return {@code true} when this endpoint currently owns the backend its structural role requires
     */
    private boolean ensureRefreshed() {
        if (!refreshPending) {
            return !refreshFailed;
        }
        refreshPending = false;
        if (refreshOrdinary()) {
            return true;
        }
        legacySend = null;
        legacyReceive = null;
        machineSend = null;
        machineReceive = null;
        refreshFailed = true;
        return false;
    }

    @Override
    public void endServerTick(long epoch) {
        throw new IllegalStateException("Ender IO endpoint handler uses begin-only tick lifecycle");
    }

    @Override
    public void unbindBlockEntity() {
        sampledOutput = sampledInput = -1;
        blockEntity = null;
        invalidationSink = null;
        capBank = null;
        backendIdentity = null;
        legacySend = null;
        legacyReceive = null;
        machineSend = null;
        machineReceive = null;
        sendFacing = null;
        receiveFacing = null;
        policy = ORDINARY_POLICY;
        energyType = EnergyType.INVALID;
        supportsSend = false;
        supportsReceive = false;
        refreshPending = false;
        refreshFailed = false;
        activeEpoch = Long.MIN_VALUE;
    }

    public IPowerStorage backendIdentity() {
        return Objects.requireNonNull(backendIdentity, "Capacitor bank endpoint has no backend identity");
    }

    @Override
    public void bindItem(ItemStack itemStack, @Nullable HubMetadata hubMetadata) {
        throw new UnsupportedOperationException("Ender IO does not support item energy bindings");
    }

    @Override
    public void unbindItem() {
        throw new UnsupportedOperationException("Ender IO does not support item energy bindings");
    }

    private void requireOrdinaryBackend() {
        if (capBank != null) throw new IllegalStateException("Capacitor bank endpoint cannot be used as its backend");
    }

    @Override
    public EnergyNumericType getNumericType(@Nullable HubMetadata metadata) {
        return EnergyNumericType.INT;
    }

    @Override
    public int receiveInt(int maximum, @Nullable HubMetadata metadata) {
        requireOrdinaryBackend();
        sampledOutput = sampledInput = -1;
        if (!ensureRefreshed() || maximum <= 0) return 0;
        if (legacyReceive != null && receiveFacing != null) {
            int accepted = legacyReceive.receiveEnergy(receiveFacing, maximum, false);
            return Math.min(maximum, Math.max(0, accepted));
        }
        if (machineReceive != null) {
            int stored = machineReceive.getEnergyStored();
            int accepted = clamp(maximum, (long) machineReceive.getMaxEnergyStored() - stored,
                machineReceive.getMaxEnergyRecieved());
            if (accepted > 0) machineReceive.setEnergyStored(stored + accepted);
            return accepted;
        }
        return 0;
    }

    @Override
    public int extractInt(int maximum, @Nullable HubMetadata metadata) {
        requireOrdinaryBackend();
        sampledOutput = sampledInput = -1;
        if (!ensureRefreshed() || maximum <= 0) return 0;
        if (legacySend != null) {
            int output = ((AbstractGeneratorEntity) legacySend).getMaxEnergySent();
            int stored = legacySend.getEnergyStored();
            int extracted = clamp(maximum, stored, output);
            if (extracted > 0) legacySend.setEnergyStored(stored - extracted);
            return extracted;
        }
        if (machineSend != null) {
            int stored = machineSend.getEnergyStored();
            int extracted = clamp(maximum, stored, machineSend.getMaxUsage());
            if (extracted > 0) machineSend.setEnergyStored(stored - extracted);
            return extracted;
        }
        return 0;
    }

    @Override
    public int canExtractInt(@Nullable HubMetadata metadata) {
        requireOrdinaryBackend();
        if (!ensureRefreshed()) return 0;
        if (sampledOutput < 0) return outputLimit();
        int result = sampledOutput;
        sampledOutput = -1;
        return result;
    }

    private int outputLimit() {
        if (legacySend != null) return clamp(Integer.MAX_VALUE, legacySend.getEnergyStored(),
            ((AbstractGeneratorEntity) legacySend).getMaxEnergySent());
        if (machineSend != null)
            return clamp(Integer.MAX_VALUE, machineSend.getEnergyStored(), machineSend.getMaxUsage());
        return 0;
    }

    @Override
    public int canReceiveInt(@Nullable HubMetadata metadata) {
        requireOrdinaryBackend();
        if (!ensureRefreshed()) return 0;
        if (sampledInput < 0) return inputLimit();
        int result = sampledInput;
        sampledInput = -1;
        return result;
    }

    private int inputLimit() {
        if (legacyReceive != null && receiveFacing != null) {
            return clamp(Integer.MAX_VALUE,
                (long) legacyReceive.getMaxEnergyStored() - legacyReceive.getEnergyStored(),
                legacyReceive.getMaxEnergyRecieved(receiveFacing));
        }
        if (machineReceive != null) return clamp(Integer.MAX_VALUE,
            (long) machineReceive.getMaxEnergyStored() - machineReceive.getEnergyStored(), machineReceive.getMaxEnergyRecieved());
        return 0;
    }

    @Override
    public long receiveLong(long maximum, @Nullable HubMetadata metadata) {
        return receiveInt(clamp(maximum), metadata);
    }

    @Override
    public long extractLong(long maximum, @Nullable HubMetadata metadata) {
        return extractInt(clamp(maximum), metadata);
    }

    @Override
    public long canExtractLong(@Nullable HubMetadata metadata) {
        return canExtractInt(metadata);
    }

    @Override
    public long canReceiveLong(@Nullable HubMetadata metadata) {
        return canReceiveInt(metadata);
    }

    @Override
    public EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata metadata) {
        return EnergyAmount.obtain(receiveInt(maximum.intValue(), metadata));
    }

    @Override
    public EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata metadata) {
        return EnergyAmount.obtain(extractInt(maximum.intValue(), metadata));
    }

    @Override
    public EnergyAmount canExtractBig(@Nullable HubMetadata metadata) {
        return EnergyAmount.obtain(canExtractInt(metadata));
    }

    @Override
    public EnergyAmount canReceiveBig(@Nullable HubMetadata metadata) {
        return EnergyAmount.obtain(canReceiveInt(metadata));
    }

    @Override
    public boolean canExtract(IEnergyHandler receiver, @Nullable HubMetadata metadata) {
        return canExtractInt(metadata) > 0;
    }

    @Override
    public boolean canReceive(IEnergyHandler sender, @Nullable HubMetadata metadata) {
        return canReceiveInt(metadata) > 0;
    }

    @Override
    public EnergyType getType(@Nullable HubMetadata metadata) {
        return energyType;
    }
}
