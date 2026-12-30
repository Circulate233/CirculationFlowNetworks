package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.energy.CapabilityEnergy;
import net.minecraftforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public class FEHandler implements IEnergyHandler {

    private static final HandlerBindingPolicy BINDING_POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
        HandlerBindingPolicy.RoleScope.RUNTIME_DYNAMIC,
        HandlerBindingPolicy.MappingScope.NONE,
        HandlerBindingPolicy.PairMatching.NONE
    );

    @Nullable
    private IEnergyStorage send;
    @Nullable
    private IEnergyStorage receive;
    @Nullable
    private EnumFacing sendFacing;
    @Nullable
    private EnumFacing receiveFacing;
    @Nullable
    private TileEntity blockEntity;
    private long activeEpoch = Long.MIN_VALUE;
    private boolean itemBound;
    private boolean supportsSend;
    private boolean supportsReceive;
    private boolean refreshPending;
    private boolean refreshFailed;
    private static final int OUTPUT = 1, INPUT = 2;
    private int confirmed;
    // A real zero closes this direction for the tick. Search from the next face
    // on its next limit read, without resubmitting the rejected request.
    private int rotate;
    private int singlePort;
    private boolean estimatedInput;
    private boolean ambiguous;
    private EnergyType energyType = EnergyType.INVALID;
    // Budget backoff can skip the exact periodic tick; refresh on the next eligible callback.
    private long lastRoleRefreshEpoch = Long.MIN_VALUE;

    public static boolean supports(TileEntity tileEntity) {
        for (EnumFacing facing : EnumFacing.VALUES) {
            IEnergyStorage storage = tileEntity.getCapability(CapabilityEnergy.ENERGY, facing);
            if (storage != null && (storage.canExtract() || storage.canReceive())) {
                return true;
            }
        }
        IEnergyStorage unsided = tileEntity.getCapability(CapabilityEnergy.ENERGY, null);
        return unsided != null && (unsided.canExtract() || unsided.canReceive())
            || tileEntity instanceof IEnergyStorage storage && (storage.canExtract() || storage.canReceive());
    }

    private static EnergyType structuralType(boolean send, boolean receive) {
        if (send) {
            return receive ? EnergyType.STORAGE : EnergyType.SEND;
        }
        return receive ? EnergyType.RECEIVE : EnergyType.INVALID;
    }

    private void discoverStructure(TileEntity tileEntity, boolean retry) {
        EnumFacing preferred = confirmed == INPUT ? receiveFacing : sendFacing;
        selectCapabilities(tileEntity, true, true);
        supportsSend = send != null;
        supportsReceive = receive != null;
        // Separate faces or a single explicit direction already describe the role.
        // Some FE implementations advertise both directions on the same wrapper
        // even though only one works. Probe only that unresolved role, never a budget.
        if (!supportsSend || !supportsReceive || send != receive) {
            ambiguous = false;
            confirmed = 0;
            energyType = structuralType(supportsSend, supportsReceive);
            return;
        }
        if (confirmed == (OUTPUT | INPUT)) {
            energyType = EnergyType.STORAGE;
            return;
        }
        if (ambiguous && !retry) return;
        ambiguous = true;
        // Keep the direction proven by an alternate port while it still
        // advertises that direction. Only the missing side may need a probe.
        if (confirmed != 0 && sendFacing != preferred) {
            IEnergyStorage port = storage(preferred);
            boolean output = port != null && port.canExtract();
            boolean input = port != null && port.canReceive();
            if (confirmed == INPUT ? !input : !output) {
                confirmed = 0;
            } else {
                if (output) { send = port; sendFacing = preferred; }
                if (input) { receive = port; receiveFacing = preferred; }
            }
        }
        if ((confirmed & OUTPUT) == 0 && send.extractEnergy(Integer.MAX_VALUE, true) > 0) confirmed |= OUTPUT;
        if ((confirmed & INPUT) == 0 && receive.receiveEnergy(Integer.MAX_VALUE, true) > 0) confirmed |= INPUT;
        if (confirmed == 0) discoverOtherPorts();
        energyType = structuralType((confirmed & OUTPUT) != 0, (confirmed & INPUT) != 0);
        if (send == receive && (confirmed == OUTPUT || confirmed == INPUT)) {
            // An empty or full battery cannot prove its other direction yet.
            // Keep it in the storage queue until the missing side can be verified.
            int stored = send.getEnergyStored();
            int capacity = send.getMaxEnergyStored();
            if (capacity > 0 && (confirmed == INPUT ? stored <= 0 : stored >= capacity)) {
                energyType = EnergyType.STORAGE;
            }
        }
    }

    // A disabled bidirectional wrapper on the first face must not hide the
    // machine's other ports. Only an unresolved role reaches this cold path.
    private void discoverOtherPorts() {
        IEnergyStorage blocked = send;
        EnumFacing first = sendFacing;
        IEnergyStorage[] probed = null;
        int count = 0;
        int sides = EnumFacing.VALUES.length;
        for (int i = 0; i <= sides; ++i) {
            EnumFacing face = i == sides ? null : EnumFacing.VALUES[i];
            if (face == first) continue;
            IEnergyStorage port = storage(face);
            if (port == null || port == blocked) continue;
            boolean output = port.canExtract(), input = port.canReceive();
            if (output && input) {
                if (probed == null) probed = new IEnergyStorage[sides];
                int j = 0;
                while (j < count && probed[j] != port) ++j;
                if (j < count) continue;
                probed[count++] = port;
                output = (confirmed & OUTPUT) == 0 && port.extractEnergy(Integer.MAX_VALUE, true) > 0;
                input = (confirmed & INPUT) == 0 && port.receiveEnergy(Integer.MAX_VALUE, true) > 0;
                if (confirmed == 0 && (output || input)) {
                    // An empty or full battery may need this same port for both directions.
                    send = receive = port;
                    sendFacing = receiveFacing = face;
                }
            }
            if (output && (confirmed & OUTPUT) == 0) {
                send = port;
                sendFacing = face;
                confirmed |= OUTPUT;
            }
            if (input && (confirmed & INPUT) == 0) {
                receive = port;
                receiveFacing = face;
                confirmed |= INPUT;
            }
            if (confirmed == (INPUT | OUTPUT)) return;
        }
    }

    private boolean selectCapabilities(TileEntity tileEntity, boolean wantSend, boolean wantReceive) {
        singlePort = 0;
        send = null;
        receive = null;
        sendFacing = null;
        receiveFacing = null;
        for (EnumFacing facing : EnumFacing.VALUES) {
            IEnergyStorage storage = tileEntity.getCapability(CapabilityEnergy.ENERGY, facing);
            if (storage == null) continue;
            if (wantSend && send == null && storage.canExtract()) {
                send = storage;
                sendFacing = facing;
            }
            if (wantReceive && receive == null && storage.canReceive()) {
                receive = storage;
                receiveFacing = facing;
            }
            if ((!wantSend || send != null) && (!wantReceive || receive != null)) return true;
        }
        IEnergyStorage direct = unsidedStorage(tileEntity);
        if (direct != null) {
            if (wantSend && send == null && direct.canExtract()) send = direct;
            if (wantReceive && receive == null && direct.canReceive()) receive = direct;
        }
        return (!wantSend || send != null) && (!wantReceive || receive != null);
    }

    private boolean refreshCachedCapabilities() {
        IEnergyStorage refreshedSend = supportsSend ? storage(sendFacing) : null;
        IEnergyStorage refreshedReceive = null;
        if (supportsReceive) {
            refreshedReceive = supportsSend && sendFacing == receiveFacing
                ? refreshedSend
                : storage(receiveFacing);
        }
        boolean sendValid = !supportsSend || refreshedSend != null && refreshedSend.canExtract();
        boolean receiveValid = !supportsReceive || refreshedReceive != null && refreshedReceive.canReceive();
        send = sendValid && supportsSend ? refreshedSend : null;
        receive = receiveValid && supportsReceive ? refreshedReceive : null;
        return sendValid && receiveValid;
    }

    @Nullable
    private IEnergyStorage storage(@Nullable EnumFacing facing) {
        return facing == null
            ? unsidedStorage(Objects.requireNonNull(blockEntity, "blockEntity"))
            : Objects.requireNonNull(blockEntity, "blockEntity").getCapability(CapabilityEnergy.ENERGY, facing);
    }

    private static IEnergyStorage unsidedStorage(TileEntity tile) {
        IEnergyStorage capability = tile.getCapability(CapabilityEnergy.ENERGY, null);
        return capability != null ? capability : tile instanceof IEnergyStorage storage ? storage : null;
    }

    @Override
    public boolean hasReadOnlyLimits() { return true; }

    @Override
    public boolean isClean() { return false; }

    @Override
    public HandlerBindingPolicy bindingPolicy() {
        return BINDING_POLICY;
    }

    @Override
    public void bindBlockEntity(TileEntity tileEntity, HandlerInvalidationSink invalidationSink) {
        if (blockEntity != null || itemBound) {
            throw new IllegalStateException("FE handler is already bound");
        }
        blockEntity = Objects.requireNonNull(tileEntity, "tileEntity");
        Objects.requireNonNull(invalidationSink, "invalidationSink");
        discoverStructure(tileEntity, false);
    }

    /**
     * Arms a lazy capability refresh instead of resolving capabilities for every bound machine on every tick.
     * 1.12.2 has no reliable capability invalidation event, so the refresh cannot be event-driven; it is instead
     * deferred to the first physical read of this tick, which never happens for a machine that no route selects.
     * A refresh failure observed lazily is reported through the ordinary zero-budget path and is escalated to
     * {@link HandlerTickResult#RETRY_BINDING} on the following tick.
     */
    @Override
    public HandlerTickResult beginServerTick(long epoch) {
        if (blockEntity == null) {
            throw new IllegalStateException("FE handler has no block-entity binding");
        }
        if (epoch <= activeEpoch) {
            throw new IllegalArgumentException("FE handler epoch must increase: previous " + activeEpoch + ", got " + epoch);
        }
        activeEpoch = epoch;
        if (energyType == EnergyType.INVALID || refreshFailed) {
            send = null;
            receive = null;
            energyType = EnergyType.INVALID;
            refreshPending = false;
            refreshFailed = false;
            return HandlerTickResult.RETRY_BINDING;
        }
        if (lastRoleRefreshEpoch == Long.MIN_VALUE || epoch - lastRoleRefreshEpoch >= 20L) {
            boolean retry = lastRoleRefreshEpoch != Long.MIN_VALUE;
            lastRoleRefreshEpoch = epoch;
            EnergyType previous = energyType;
            EnumFacing previousSend = sendFacing;
            EnumFacing previousReceive = receiveFacing;
            discoverStructure(blockEntity, retry);
            refreshPending = true;
            if (energyType != previous) return HandlerTickResult.STATE_CHANGED;
            // Keep the working faces across a structural check. First use still
            // revalidates both capabilities and can fall back to a fresh scan.
            if (supportsSend) sendFacing = previousSend;
            if (supportsReceive) receiveFacing = previousReceive;
        }
        refreshPending = true;
        return HandlerTickResult.UNCHANGED;
    }

    // The first access of this tick can be a limit query or an actual transfer.
    // Separate checks let the JVM profile first-use probes independently from
    // transfers that normally reuse the already selected face.
    private void refreshCapabilities() {
        refreshPending = false;
        if (refreshCachedCapabilities()
            || selectCapabilities(Objects.requireNonNull(blockEntity, "blockEntity"), supportsSend, supportsReceive)) {
            return;
        }
        // On failure the transfer paths see no storage. The budget path must also
        // suppress its alternate-face search until the normal rebind.
        send = null;
        receive = null;
        refreshFailed = true;
    }

    @Override
    public void endServerTick(long epoch) {
        throw new IllegalStateException("FE handler uses begin-only tick lifecycle");
    }

    @Override
    public void unbindBlockEntity() {
        lastRoleRefreshEpoch = Long.MIN_VALUE;
        confirmed = 0;
        rotate = singlePort = 0;
        estimatedInput = false;
        ambiguous = false;
        send = null;
        receive = null;
        sendFacing = null;
        receiveFacing = null;
        blockEntity = null;
        activeEpoch = Long.MIN_VALUE;
        supportsSend = false;
        supportsReceive = false;
        refreshPending = false;
        refreshFailed = false;
        energyType = EnergyType.INVALID;
    }

    @Override
    public void bindItem(ItemStack itemStack, @Nullable HubMetadata hubMetadata) {
        if (blockEntity != null || itemBound) {
            throw new IllegalStateException("FE handler is already bound");
        }
        IEnergyStorage storage = Objects.requireNonNull(itemStack, "itemStack")
                                        .getCapability(CapabilityEnergy.ENERGY, null);
        itemBound = true;
        if (storage != null && storage.canReceive()) {
            receive = storage;
            energyType = EnergyType.RECEIVE;
        } else {
            energyType = EnergyType.INVALID;
        }
    }

    @Override
    public void unbindItem() {
        send = null;
        receive = null;
        estimatedInput = false;
        itemBound = false;
        refreshPending = false;
        refreshFailed = false;
        energyType = EnergyType.INVALID;
    }

    @Override
    public EnergyNumericType getNumericType(@Nullable HubMetadata hubMetadata) {
        return EnergyNumericType.INT;
    }

    @Override
    public int extractInt(int maximum, @Nullable HubMetadata hubMetadata) {
        if (refreshPending) refreshCapabilities();
        if (send == null || maximum <= 0) return 0;
        int actual = send.extractEnergy(maximum, false);
        if (actual <= 0) {
            rotate |= OUTPUT & ~singlePort;
            return 0;
        }
        // A successful real operation also resolves a provisional battery role.
        if (confirmed == INPUT) confirmed |= OUTPUT;
        return Math.min(maximum, actual);
    }

    @Override
    public int receiveInt(int maximum, @Nullable HubMetadata hubMetadata) {
        if (refreshPending) refreshCapabilities();
        if (receive == null || maximum <= 0) return 0;
        int actual = receive.receiveEnergy(maximum, false);
        if (actual <= 0) {
            if (!itemBound) rotate |= INPUT & ~singlePort;
            return 0;
        }
        if (confirmed == OUTPUT) confirmed |= INPUT;
        return Math.min(maximum, actual);
    }

    @Override
    public int canExtractInt(@Nullable HubMetadata hubMetadata) {
        int limit = selectBudget(false);
        return limit < 0 ? CFNConfig.energyUnknownLimit : limit;
    }

    @Override
    public int canReceiveInt(@Nullable HubMetadata hubMetadata) {
        int limit = selectBudget(true);
        estimatedInput = limit < 0;
        return estimatedInput ? CFNConfig.energyUnknownLimit : limit;
    }

    @Override
    public boolean hasUnmetReceiveDemand() { return !estimatedInput; }

    @Override
    public long extractLong(long maximum, @Nullable HubMetadata hubMetadata) {
        return extractInt(clampMaximum(maximum), hubMetadata);
    }

    @Override
    public long receiveLong(long maximum, @Nullable HubMetadata hubMetadata) {
        return receiveInt(clampMaximum(maximum), hubMetadata);
    }

    @Override
    public long canExtractLong(@Nullable HubMetadata hubMetadata) {
        return canExtractInt(hubMetadata);
    }

    @Override
    public long canReceiveLong(@Nullable HubMetadata hubMetadata) {
        return canReceiveInt(hubMetadata);
    }

    @Override
    public EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(extractInt(maximum.intValue(), hubMetadata));
    }

    @Override
    public EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(receiveInt(maximum.intValue(), hubMetadata));
    }

    @Override
    public EnergyAmount canExtractBig(@Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(canExtractInt(hubMetadata));
    }

    @Override
    public EnergyAmount canReceiveBig(@Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(canReceiveInt(hubMetadata));
    }

    private static int clampMaximum(long maximum) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, maximum));
    }

    private int selectBudget(boolean input) {
        if (refreshPending) refreshCapabilities();
        if (refreshFailed) return 0;
        IEnergyStorage selected = input ? receive : send;
        int available = budget(selected, input);
        int direction = input ? INPUT : OUTPUT;
        if (available > 0 && (rotate & direction) == 0) return available;
        if (blockEntity != null && (available == 0 || (singlePort & direction) == 0)) {
            return findAlternativeBudget(input, selected, available, direction);
        }
        return available;
    }

    private int findAlternativeBudget(boolean input, @Nullable IEnergyStorage selected, int current, int direction) {
        EnumFacing original = input ? receiveFacing : sendFacing;
        boolean refused = (rotate & direction) != 0;
        rotate &= ~direction;
        // Consider all six faces and the unsided capability. Start after a refused
        // face so several optimistic wrappers cannot keep selecting one another.
        int sides = EnumFacing.VALUES.length;
        int index = refused && original != null ? original.ordinal() + 1 : 0;
        IEnergyStorage best = null;
        EnumFacing bestFace = null;
        int limit = 0;
        boolean alternative = false;
        for (int n = 0; n <= sides; ++n) {
            EnumFacing face = index == sides ? null : EnumFacing.VALUES[index];
            if (++index > sides) index = 0;
            if (face == original && selected != null) continue;
            IEnergyStorage candidate = storage(face);
            if (candidate == null || candidate == selected) continue;
            alternative = true;
            int available = budget(candidate, input);
            if (available > 0 || available < 0 && best == null && (refused || current == 0)) {
                best = candidate;
                bestFace = face;
                limit = available;
                if (available > 0) break;
            }
        }
        if (!alternative) singlePort |= direction;
        if (best == null) return current;
        if (input) { receive = best; receiveFacing = bestFace; }
        else { send = best; sendFacing = bestFace; }
        return limit;
    }

    private static int budget(@Nullable IEnergyStorage storage, boolean input) {
        if (storage == null || !(input ? storage.canReceive() : storage.canExtract())) return 0;
        int capacity = storage.getMaxEnergyStored();
        int stored = storage.getEnergyStored();
        if (capacity <= 0 || stored < 0 || stored > capacity) return -1;
        return input ? capacity - stored : stored;
    }

    @Override
    public boolean canExtract(IEnergyHandler receiveHandler, @Nullable HubMetadata hubMetadata) {
        return supportsSend;
    }

    @Override
    public boolean canReceive(IEnergyHandler sendHandler, @Nullable HubMetadata hubMetadata) {
        return supportsReceive || (itemBound && receive != null);
    }

    @Override
    public EnergyType getType(@Nullable HubMetadata hubMetadata) {
        return energyType;
    }
}
