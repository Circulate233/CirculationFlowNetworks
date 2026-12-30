package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.CFNConfig;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.manager.EnergyHandlerNotReadyException;
import com.circulation.circulation_networks.utils.EnergyAmountConversionUtils;
import com.github.bsideup.jabel.Desugar;
import mekanism.api.energy.IEnergizedItem;
import mekanism.api.energy.IStrictEnergyAcceptor;
import mekanism.api.energy.IStrictEnergyOutputter;
import mekanism.api.energy.IStrictEnergyStorage;
import mekanism.common.base.IEnergyWrapper;
import mekanism.common.content.matrix.SynchronizedMatrixData;
import mekanism.common.tier.EnergyCubeTier;
import mekanism.common.tile.TileEntityEnergyCube;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;

import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Objects;

public class MEKHandler implements IEnergyHandler.OnDemandCleanCheck {

    private static final HandlerBindingPolicy BINDING_POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
        HandlerBindingPolicy.RoleScope.RUNTIME_DYNAMIC,
        HandlerBindingPolicy.MappingScope.NONE,
        HandlerBindingPolicy.PairMatching.NONE
    );
    private static final double FE_TO_MEK_RATIO = 2.5D;
    private static final int ROLE_UNKNOWN = 0;
    private static final int ROLE_SUPPORTED = 1;
    private static final int ROLE_UNSUPPORTED = 2;
    private static final int MODE_UNKNOWN = 0;
    private static final int MODE_ENERGY_CUBE = 1;
    private static final int MODE_INDUCTION_PORT = 2;
    private static final int MODE_ORDINARY = 3;
    private static final InductionPortAccess INDUCTION_PORT = resolveInductionPortAccess();
    private static final int ROLE_CHECK_INTERVAL = 20;
    private static final double MAX_FE = Double.MAX_VALUE / FE_TO_MEK_RATIO;
    private static final BigInteger MAX_SCALED_DOUBLE_TRANSFER = BigDecimal.valueOf(MAX_FE).toBigInteger();

    private long needEnergy;
    private double sampledEnergy, sampledCapacity;

    private int sendState = ROLE_UNKNOWN;
    private int receiveState = ROLE_UNKNOWN;
    private int roleCheckOffset;
    private int blockMode = MODE_UNKNOWN;
    private double maxExtract = MAX_FE;
    private double maxReceive = MAX_FE;
    private long activeEpoch = Long.MIN_VALUE;
    private long nextRoleCheckEpoch = Long.MIN_VALUE;
    private boolean refreshPending;
    private boolean refreshFailed;
    private boolean sampled;
    private boolean isItem;
    private boolean creative;
    private boolean supportsSend;
    private boolean supportsReceive;
    private boolean estimatedInput;
    private EnergyType energyType = EnergyType.INVALID;
    @Nullable
    private TileEntity blockEntity;
    @Nullable
    private IEnergyWrapper ordinaryWrapper;
    @Nullable
    private IStrictEnergyOutputter send;
    @Nullable
    private IStrictEnergyAcceptor receive;
    @Nullable
    private EnumFacing sendFacing;
    @Nullable
    private EnumFacing receiveFacing;

    @Nullable
    private BigInteger bigNeedEnergy;
    private IEnergizedItem receiveItem;
    private ItemStack stack = ItemStack.EMPTY;

    private static EnergyType structuralType(boolean send, boolean receive) {
        if (send) {
            return receive ? EnergyType.STORAGE : EnergyType.SEND;
        }
        return receive ? EnergyType.RECEIVE : EnergyType.INVALID;
    }

    private void bindOrdinaryHint(TileEntity tileEntity) {
        if (!(tileEntity instanceof IStrictEnergyStorage)) {
            return;
        }
        if (sendState == ROLE_SUPPORTED && sendFacing != null) {
            if (tileEntity instanceof IStrictEnergyOutputter outputter && outputter.canOutputEnergy(sendFacing)) {
                send = outputter;
            } else {
                sendState = ROLE_UNKNOWN;
            }
        }
        if (receiveState == ROLE_SUPPORTED && receiveFacing != null) {
            if (tileEntity instanceof IStrictEnergyAcceptor acceptor && acceptor.canReceiveEnergy(receiveFacing)) {
                receive = acceptor;
            } else {
                receiveState = ROLE_UNKNOWN;
            }
        }
    }

    private int bindOrdinarySide(TileEntity tileEntity,
                                 EnumFacing facing,
                                 boolean needSendScan,
                                 boolean needReceiveScan) {
        if (!needSendScan && !needReceiveScan) {
            return 0;
        }
        int attempted = 0;
        if (needSendScan) {
            attempted |= 1;
            if (tileEntity instanceof IStrictEnergyOutputter outputter && outputter.canOutputEnergy(facing)) {
                send = outputter;
                sendFacing = facing;
                sendState = ROLE_SUPPORTED;
            }
        }
        if (needReceiveScan) {
            attempted |= 2;
            if (tileEntity instanceof IStrictEnergyAcceptor acceptor && acceptor.canReceiveEnergy(facing)) {
                receive = acceptor;
                receiveFacing = facing;
                receiveState = ROLE_SUPPORTED;
            }
        }
        return attempted;
    }

    private void prepareEnergyCube(TileEntityEnergyCube tileEntity) {
        creative = tileEntity.tier == EnergyCubeTier.CREATIVE;
        send = tileEntity;
        receive = tileEntity;
        energyType = EnergyType.STORAGE;
        double maxOutput = tileEntity.getMaxOutput();
        maxExtract = fromJoules(maxOutput);
        maxReceive = fromJoules(maxOutput);
    }

    private void prepareInductionPort(TileEntity tileEntity) {
        if (!(tileEntity instanceof IStrictEnergyStorage)) {
            throw new IllegalStateException("Mekanism induction port does not implement IStrictEnergyStorage: "
                + describeTile(tileEntity, INDUCTION_PORT.layoutName()));
        }
        if (!(tileEntity instanceof IStrictEnergyOutputter outputter)
            || !(tileEntity instanceof IStrictEnergyAcceptor acceptor)) {
            throw new IllegalStateException("Mekanism induction port does not expose strict transfer APIs: "
                + describeTile(tileEntity, INDUCTION_PORT.layoutName()));
        }
        send = outputter;
        receive = acceptor;
        energyType = EnergyType.STORAGE;
        var matrixData = INDUCTION_PORT.structure(tileEntity);
        if (matrixData != null) {
            maxExtract = fromJoules(matrixData.getRemainingOutput());
            maxReceive = fromJoules(matrixData.getRemainingInput());
        }
    }

    private static boolean isInductionPort(TileEntity tileEntity) {
        return INDUCTION_PORT.isInstance(tileEntity);
    }

    private static String describeTile(TileEntity tileEntity, String layoutName) {
        return "tile=" + tileEntity.getClass().getName() + ", pos=" + tileEntity.getPos() + ", layout=" + layoutName;
    }

    private void prepareOrdinaryTransferLimits() {
        double maxOutput = ordinaryWrapper == null ? 0.0D : ordinaryWrapper.getMaxOutput();
        maxExtract = maxReceive = maxOutput == 0.0D ? MAX_FE : fromJoules(maxOutput);
    }

    private void prepareOrdinaryBlock(TileEntity tileEntity) {
        if (!(tileEntity instanceof IStrictEnergyStorage)) {
            energyType = EnergyType.INVALID;
            return;
        }
        bindOrdinaryHint(tileEntity);
        boolean needSendScan = send == null && sendState == ROLE_UNKNOWN;
        boolean needReceiveScan = receive == null && receiveState == ROLE_UNKNOWN;
        boolean attemptedSend = false;
        boolean attemptedReceive = false;
        for (var i = 0; i < EnumFacing.VALUES.length; i++) {
            if (!needSendScan && !needReceiveScan) break;
            int attempted = bindOrdinarySide(tileEntity, EnumFacing.VALUES[i], needSendScan, needReceiveScan);
            attemptedSend |= (attempted & 1) != 0;
            attemptedReceive |= (attempted & 2) != 0;
            needSendScan = send == null && sendState == ROLE_UNKNOWN;
            needReceiveScan = receive == null && receiveState == ROLE_UNKNOWN;
        }
        if (send == null && sendState == ROLE_UNKNOWN && attemptedSend) {
            sendState = ROLE_UNSUPPORTED;
        }
        if (receive == null && receiveState == ROLE_UNKNOWN && attemptedReceive) {
            receiveState = ROLE_UNSUPPORTED;
        }
        energyType = structuralType(send != null, receive != null);

        ordinaryWrapper = tileEntity instanceof IEnergyWrapper wrapper ? wrapper : null;
        prepareOrdinaryTransferLimits();
    }

    private boolean refreshOrdinaryCached() {
        // Interface identity lasts for the binding. Face permission and the
        // wrapper's rate can change independently on every selected tick.
        boolean output = !supportsSend || send != null && sendFacing != null && send.canOutputEnergy(sendFacing);
        boolean input = !supportsReceive || receive != null && receiveFacing != null && receive.canReceiveEnergy(receiveFacing);
        if (ordinaryWrapper != null) prepareOrdinaryTransferLimits();
        return output && input;
    }

    private boolean rediscoverRequiredOrdinary(TileEntity tileEntity) {
        if (!(tileEntity instanceof IStrictEnergyStorage)) {
            return false;
        }
        send = null;
        receive = null;
        sendFacing = null;
        receiveFacing = null;
        for (EnumFacing facing : EnumFacing.VALUES) {
            if (supportsSend && send == null && tileEntity instanceof IStrictEnergyOutputter outputter
                && outputter.canOutputEnergy(facing)) {
                send = outputter;
                sendFacing = facing;
            }
            if (supportsReceive && receive == null && tileEntity instanceof IStrictEnergyAcceptor acceptor
                && acceptor.canReceiveEnergy(facing)) {
                receive = acceptor;
                receiveFacing = facing;
            }
        }
        sendState = supportsSend && send != null ? ROLE_SUPPORTED : ROLE_UNSUPPORTED;
        receiveState = supportsReceive && receive != null ? ROLE_SUPPORTED : ROLE_UNSUPPORTED;
        return (!supportsSend || send != null) && (!supportsReceive || receive != null);
    }

    private void refreshBlockState(TileEntity tileEntity) {
        if (blockMode == MODE_ENERGY_CUBE && tileEntity instanceof TileEntityEnergyCube te) {
            prepareEnergyCube(te);
        } else if (blockMode == MODE_INDUCTION_PORT && isInductionPort(tileEntity)) {
            prepareInductionPort(tileEntity);
        } else if (blockMode == MODE_ORDINARY && !(tileEntity instanceof TileEntityEnergyCube)
            && !isInductionPort(tileEntity)) {
            prepareOrdinaryBlock(tileEntity);
        } else if (tileEntity instanceof TileEntityEnergyCube te) {
            blockMode = MODE_ENERGY_CUBE;
            prepareEnergyCube(te);
        } else if (isInductionPort(tileEntity)) {
            blockMode = MODE_INDUCTION_PORT;
            prepareInductionPort(tileEntity);
        } else {
            blockMode = MODE_ORDINARY;
            prepareOrdinaryBlock(tileEntity);
        }
    }

    @Override
    public boolean hasReadOnlyLimits() { return true; }

    @Override
    public boolean isClean() {
        if (isItem) return itemNeedLong() == 0;
        sampled = false;
        if (blockEntity == null || !ensureRefreshed()) return false;
        boolean output = send != null && maxExtract >= 1.0D;
        boolean input = receive != null && maxReceive >= 1.0D;
        if (output && creative) return false;
        if (!output && !input) return true;
        IStrictEnergyStorage storage = (IStrictEnergyStorage) blockEntity;
        double energy = storage.getEnergy();
        if (!Double.isFinite(energy) || energy < 0.0D) return false;
        boolean canSend = output && energy >= FE_TO_MEK_RATIO;
        if (!canSend && !input) return true;
        // Ordinary storage also supplies the width when no rated limit exists.
        // Keep one snapshot for that choice and the first directional limit.
        double capacity = input || blockMode == MODE_ORDINARY ? storage.getMaxEnergy() : 0;
        if (!canSend && capacity > 0.0D && Double.isFinite(capacity)
            && capacity - energy < FE_TO_MEK_RATIO) return true;
        sampledCapacity = capacity;
        sampledEnergy = energy;
        sampled = true;
        return false;
    }

    @Override
    public HandlerBindingPolicy bindingPolicy() {
        return BINDING_POLICY;
    }

    @Override
    public void bindBlockEntity(TileEntity tileEntity, HandlerInvalidationSink invalidationSink) {
        if (blockEntity != null || isItem) {
            throw new IllegalStateException("Mekanism handler is already bound");
        }
        blockEntity = Objects.requireNonNull(tileEntity, "tileEntity");
        Objects.requireNonNull(invalidationSink, "invalidationSink");
        refreshBlockState(tileEntity);
        supportsSend = send != null;
        supportsReceive = receive != null;
        energyType = structuralType(supportsSend, supportsReceive);
        if (energyType == EnergyType.INVALID) {
            // Do not publish a successful binding with no route capable of triggering lazy refresh.
            throw new EnergyHandlerNotReadyException("Mekanism energy faces are temporarily unavailable");
        }
        roleCheckOffset = Math.floorMod(tileEntity.getPos().hashCode(), ROLE_CHECK_INTERVAL);
    }

    /**
     * Arms a lazy state refresh instead of re-resolving every bound machine on every tick. The dynamic
     * transfer limits of energy cubes and induction ports must be sampled before a physical read, not at
     * tick start, so the refresh is deferred to {@link #ensureRefreshed()} and is skipped entirely for a
     * machine that no route selects this tick.
     */
    @Override
    public HandlerTickResult beginServerTick(long epoch) {
        if (blockEntity == null) {
            throw new IllegalStateException("Mekanism handler has no block-entity binding");
        }
        if (epoch <= activeEpoch) {
            throw new IllegalArgumentException("Mekanism handler epoch must increase: previous " + activeEpoch + ", got " + epoch);
        }
        activeEpoch = epoch;
        sampled = false;
        if (energyType == EnergyType.INVALID || refreshFailed) {
            send = null;
            receive = null;
            energyType = EnergyType.INVALID;
            creative = false;
            maxReceive = 0.0D;
            maxExtract = 0.0D;
            refreshPending = false;
            refreshFailed = false;
            return HandlerTickResult.RETRY_BINDING;
        }
        refreshPending = true;
        if (nextRoleCheckEpoch == Long.MIN_VALUE) nextRoleCheckEpoch = epoch + roleCheckOffset;
        if (blockMode == MODE_ORDINARY && epoch >= nextRoleCheckEpoch) {
            // Backoff may skip the scheduled tick. Run once when resumed, without catching up scans.
            nextRoleCheckEpoch = epoch + ROLE_CHECK_INTERVAL;
            if (discoverMissingOrdinaryRoles()) return HandlerTickResult.STATE_CHANGED;
        }
        return HandlerTickResult.UNCHANGED;
    }

    /**
     * Only missing directions need periodic discovery. Existing faces are validated lazily, and a
     * receiver without an output interface performs no periodic face probes at all. The position
     * offset spreads discovery over ticks rather than scanning every configurable machine at once.
     */
    private boolean discoverMissingOrdinaryRoles() {
        boolean findSend = !supportsSend && blockEntity instanceof IStrictEnergyOutputter;
        boolean findReceive = !supportsReceive && blockEntity instanceof IStrictEnergyAcceptor;
        if (!findSend && !findReceive) return false;
        EnergyType previous = energyType;
        for (EnumFacing facing : EnumFacing.VALUES) {
            if (findSend && ((IStrictEnergyOutputter) blockEntity).canOutputEnergy(facing)) {
                send = (IStrictEnergyOutputter) blockEntity;
                supportsSend = true;
                sendFacing = facing;
                sendState = ROLE_SUPPORTED;
                findSend = false;
            }
            if (findReceive && ((IStrictEnergyAcceptor) blockEntity).canReceiveEnergy(facing)) {
                receive = (IStrictEnergyAcceptor) blockEntity;
                supportsReceive = true;
                receiveFacing = facing;
                receiveState = ROLE_SUPPORTED;
                findReceive = false;
            }
            if (!findSend && !findReceive) break;
        }
        energyType = structuralType(supportsSend, supportsReceive);
        return energyType != previous;
    }

    /**
     * Resolves the armed state refresh at most once per tick.
     *
     * @return {@code true} when this handler currently owns the backend its structural role requires
     */
    private boolean ensureRefreshed() {
        if (!refreshPending) {
            return !refreshFailed;
        }
        refreshPending = false;
        TileEntity boundBlockEntity = Objects.requireNonNull(blockEntity, "blockEntity");
        if (blockMode == MODE_ORDINARY) {
            try {
                if (refreshOrdinaryCached() || rediscoverRequiredOrdinary(boundBlockEntity)) return true;
            } catch (RuntimeException failure) {
                invalidateFaces();
                throw failure;
            }
            return invalidateFaces();
        }
        send = null;
        receive = null;
        energyType = EnergyType.INVALID;
        creative = false;
        maxReceive = 0.0D;
        maxExtract = 0.0D;
        boolean valid;
        if (blockMode == MODE_ENERGY_CUBE && boundBlockEntity instanceof TileEntityEnergyCube energyCube) {
            prepareEnergyCube(energyCube);
            valid = true;
        } else if (blockMode == MODE_INDUCTION_PORT && INDUCTION_PORT.isInstance(boundBlockEntity)) {
            prepareInductionPort(boundBlockEntity);
            valid = true;
        } else {
            valid = false;
        }
        if (valid && (supportsSend || supportsReceive)) {
            energyType = structuralType(supportsSend, supportsReceive);
            return true;
        }
        return invalidateFaces();
    }

    private boolean invalidateFaces() {
        send = null;
        receive = null;
        energyType = EnergyType.INVALID;
        refreshFailed = true;
        return false;
    }

    @Override
    public void endServerTick(long epoch) {
        throw new IllegalStateException("Mekanism handler uses begin-only tick lifecycle");
    }

    @Override
    public void unbindBlockEntity() {
        sampled = false;
        nextRoleCheckEpoch = Long.MIN_VALUE;
        estimatedInput = false;
        send = null;
        receive = null;
        energyType = EnergyType.INVALID;
        creative = false;
        maxReceive = 0.0D;
        maxExtract = 0.0D;
        activeEpoch = Long.MIN_VALUE;
        blockEntity = null;
        ordinaryWrapper = null;
        sendFacing = null;
        receiveFacing = null;
        sendState = ROLE_UNKNOWN;
        receiveState = ROLE_UNKNOWN;
        blockMode = MODE_UNKNOWN;
        supportsSend = false;
        supportsReceive = false;
        refreshPending = false;
        refreshFailed = false;
    }

    @Override
    public void bindItem(ItemStack itemStack, @Nullable HubMetadata hubMetadata) {
        if (blockEntity != null || isItem) {
            throw new IllegalStateException("Mekanism handler is already bound");
        }
        isItem = true;
        receiveItem = (IEnergizedItem) itemStack.getItem();
        double i = receiveItem.getMaxTransfer(itemStack);
        double r = receiveItem.getMaxEnergy(itemStack) - receiveItem.getEnergy(itemStack);
        setItemNeed(fromJoules(i == 0 ? r : Math.min(r, i)));
        stack = itemStack;
        energyType = EnergyType.RECEIVE;
    }

    @Override
    public void unbindItem() {
        maxReceive = 0.0D;
        maxExtract = 0.0D;
        send = null;
        receive = null;
        receiveItem = null;
        energyType = EnergyType.INVALID;
        creative = false;
        isItem = false;
        needEnergy = 0L;
        bigNeedEnergy = null;
        stack = ItemStack.EMPTY;
    }

    @Override
    public EnergyNumericType getNumericType(@Nullable HubMetadata hubMetadata) {
        if (isItem) {
            if (bigNeedEnergy != null) return EnergyNumericType.BIG;
            return needEnergy <= Integer.MAX_VALUE ? EnergyNumericType.INT : EnergyNumericType.LONG;
        }
        if (!ensureRefreshed()) return EnergyNumericType.INT;
        double limit = Math.max(send == null ? 0.0D : maxExtract, receive == null ? 0.0D : maxReceive);
        if (blockMode == MODE_ORDINARY && limit >= (double) Integer.MAX_VALUE + 1.0D
            && blockEntity instanceof IStrictEnergyStorage storage) {
            // Ordinary strict storage has no finite transfer limit in its API. Capacity supplies
            // a conservative bound without simulating either direction just to choose a type.
            double capacity = sampled ? sampledCapacity : storage.getMaxEnergy();
            if (Double.isFinite(capacity) && capacity > 0.0D) {
                double stored = send == null ? 0.0D : sampled ? sampledEnergy : storage.getEnergy();
                if (Double.isFinite(stored) && stored >= 0.0D) {
                    limit = Math.min(limit, fromJoules(Math.max(capacity, stored)));
                }
            }
        }
        if (limit < (double) Integer.MAX_VALUE + 1.0D) return EnergyNumericType.INT;
        if (limit < 0x1.0p63) return EnergyNumericType.LONG;
        return EnergyNumericType.BIG;
    }

    @Override
    public int receiveInt(int maximum, @Nullable HubMetadata hubMetadata) {
        return (int) receiveLong(maximum, hubMetadata);
    }

    @Override
    public int extractInt(int maximum, @Nullable HubMetadata hubMetadata) {
        return (int) extractLong(maximum, hubMetadata);
    }

    @Override
    public int canExtractInt(@Nullable HubMetadata hubMetadata) {
        return (int) Math.min(Integer.MAX_VALUE, canExtractLong(hubMetadata));
    }

    @Override
    public int canReceiveInt(@Nullable HubMetadata hubMetadata) {
        return (int) Math.min(Integer.MAX_VALUE, canReceiveLong(hubMetadata));
    }

    @Override
    public long receiveLong(long maximum, @Nullable HubMetadata hubMetadata) {
        sampled = false;
        if (isItem) {
            if (maximum <= 0L) return 0L;
            double before = receiveItem.getEnergy(stack);
            long requested = Math.min(maximum, Math.min(itemNeedLong(), (long) itemRoom(before)));
            if (requested <= 0L) return 0L;
            receiveItem.setEnergy(stack, before + toJoules(requested));
            long accepted = Math.min(requested, (long) fromJoules(receiveItem.getEnergy(stack) - before));
            subtractItemNeed(accepted);
            return accepted;
        }
        if (!ensureRefreshed() || receive == null || maximum <= 0L) return 0L;
        long requestedFe = Math.min(maximum, (long) maxReceive);
        if (requestedFe == 0L) return 0L;
        double requested = toJoules(requestedFe);
        double accepted = resultFromJoules(receive.acceptEnergy(receiveFacing, requested, false), requested, "acceptEnergy");
        return Math.min(requestedFe, (long) accepted);
    }

    @Override
    public long extractLong(long maximum, @Nullable HubMetadata hubMetadata) {
        sampled = false;
        if (!ensureRefreshed() || send == null || maximum <= 0L) return 0L;
        long requestedFe = Math.min(maximum, (long) maxExtract);
        if (requestedFe == 0L || creative) return requestedFe;
        double requested = toJoules(requestedFe);
        double extracted = resultFromJoules(send.pullEnergy(sendFacing, requested, false), requested, "pullEnergy");
        return Math.min(requestedFe, (long) extracted);
    }

    @Override
    public long canExtractLong(@Nullable HubMetadata hubMetadata) {
        return (long) outputLimit();
    }

    @Override
    public long canReceiveLong(@Nullable HubMetadata hubMetadata) {
        return isItem ? Math.min(itemNeedLong(), (long) itemRoom(receiveItem.getEnergy(stack))) : (long) inputLimit();
    }

    @Override
    public EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        sampled = false;
        if (maximum.compareTo(Long.MAX_VALUE) <= 0) {
            return EnergyAmount.obtain(receiveLong(maximum.asLongClamped(), hubMetadata));
        }
        if (isItem) {
            if (bigNeedEnergy == null) return EnergyAmount.obtain(receiveLong(Long.MAX_VALUE, hubMetadata));
            double before = receiveItem.getEnergy(stack);
            BigInteger requested = boundedBigMaximum(maximum, itemRoom(before)).min(bigNeedEnergy);
            if (requested.signum() == 0) return EnergyAmount.obtain(0);
            receiveItem.setEnergy(stack, before + toJoules(requested.doubleValue()));
            BigInteger accepted = positiveFeAsBigInteger(fromJoules(receiveItem.getEnergy(stack) - before)).min(requested);
            setBigItemNeed(bigNeedEnergy.subtract(accepted));
            return EnergyAmount.obtain(accepted);
        }
        if (!ensureRefreshed() || receive == null) return EnergyAmount.obtain(0L);
        BigInteger requestedFe = boundedBigMaximum(maximum, maxReceive);
        if (requestedFe.signum() == 0) return EnergyAmount.obtain(0L);
        double requested = toJoules(requestedFe.doubleValue());
        double accepted = resultFromJoules(receive.acceptEnergy(receiveFacing, requested, false), requested, "acceptEnergy");
        return EnergyAmount.obtain(positiveFeAsBigInteger(accepted).min(requestedFe));
    }

    @Override
    public EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        sampled = false;
        if (maximum.compareTo(Long.MAX_VALUE) <= 0) {
            return EnergyAmount.obtain(extractLong(maximum.asLongClamped(), hubMetadata));
        }
        if (!ensureRefreshed() || send == null) return EnergyAmount.obtain(0L);
        BigInteger requestedFe = boundedBigMaximum(maximum, maxExtract);
        if (requestedFe.signum() == 0 || creative) return EnergyAmount.obtain(requestedFe);
        double requested = toJoules(requestedFe.doubleValue());
        double extracted = resultFromJoules(send.pullEnergy(sendFacing, requested, false), requested, "pullEnergy");
        return EnergyAmount.obtain(positiveFeAsBigInteger(extracted).min(requestedFe));
    }

    @Override
    public EnergyAmount canExtractBig(@Nullable HubMetadata hubMetadata) {
        return EnergyAmountConversionUtils.obtainFromDoubleFloor(outputLimit());
    }

    @Override
    public EnergyAmount canReceiveBig(@Nullable HubMetadata hubMetadata) {
        if (isItem) {
            if (bigNeedEnergy == null) return EnergyAmount.obtain(canReceiveLong(hubMetadata));
            return EnergyAmount.obtain(bigNeedEnergy.min(positiveFeAsBigInteger(itemRoom(receiveItem.getEnergy(stack)))));
        }
        return EnergyAmountConversionUtils.obtainFromDoubleFloor(inputLimit());
    }

    private double itemRoom(double stored) {
        return fromJoules(receiveItem.getMaxEnergy(stack) - stored);
    }

    private double outputLimit() {
        if (!ensureRefreshed() || send == null) return 0.0D;
        if (creative) return maxExtract;
        double stored = sampled ? sampledEnergy : ((IStrictEnergyStorage) blockEntity).getEnergy();
        sampled = false;
        return Math.min(maxExtract, Double.isFinite(stored) && stored >= 0.0D
            ? fromJoules(stored) : CFNConfig.energyUnknownLimit);
    }

    private double inputLimit() {
        estimatedInput = false;
        if (!ensureRefreshed() || receive == null) return 0.0D;
        IStrictEnergyStorage storage = (IStrictEnergyStorage) blockEntity;
        double capacity = sampled ? sampledCapacity : storage.getMaxEnergy();
        double stored = sampled ? sampledEnergy : storage.getEnergy();
        sampled = false;
        if (!(capacity > 0.0D) || !Double.isFinite(capacity) || !Double.isFinite(stored) || stored < 0.0D) {
            estimatedInput = true;
            return Math.min(maxReceive, CFNConfig.energyUnknownLimit);
        }
        return Math.min(maxReceive, fromJoules(capacity - stored));
    }

    @Override
    public boolean hasUnmetReceiveDemand() { return !estimatedInput; }

    private void setItemNeed(double amount) {
        if (amount < 0x1.0p63) {
            needEnergy = (long) amount;
            bigNeedEnergy = null;
        } else {
            setBigItemNeed(positiveFeAsBigInteger(amount));
        }
    }

    private void setBigItemNeed(BigInteger amount) {
        if (amount.bitLength() <= 63) {
            needEnergy = amount.longValue();
            bigNeedEnergy = null;
        } else {
            needEnergy = 0L;
            bigNeedEnergy = amount;
        }
    }

    private long itemNeedLong() {
        return bigNeedEnergy == null ? needEnergy : Long.MAX_VALUE;
    }

    private void subtractItemNeed(long amount) {
        if (bigNeedEnergy == null) {
            needEnergy -= amount;
        } else {
            setBigItemNeed(bigNeedEnergy.subtract(BigInteger.valueOf(amount)));
        }
    }

    @Override
    public boolean canExtract(IEnergyHandler receiveHandler, @Nullable HubMetadata hubMetadata) {
        return ensureRefreshed() && send != null;
    }

    @Override
    public boolean canReceive(IEnergyHandler sendHandler, @Nullable HubMetadata hubMetadata) {
        return isItem ? itemNeedLong() > 0L : ensureRefreshed() && receive != null;
    }

    @Override
    public EnergyType getType(@Nullable HubMetadata hubMetadata) {
        return energyType;
    }

    private static double fromJoules(double joules) {
        double amount = joules / FE_TO_MEK_RATIO;
        return amount > 0.0D ? amount : 0.0D;
    }

    private static BigInteger positiveFeAsBigInteger(double amount) {
        if (amount < 0x1.0p63) return BigInteger.valueOf((long) amount);
        if (amount == Double.POSITIVE_INFINITY) {
            return BigDecimal.valueOf(Double.MAX_VALUE).toBigInteger().shiftLeft(8);
        }
        return amount == 0x1.0p63 ? BigInteger.ONE.shiftLeft(63) : BigDecimal.valueOf(amount).toBigInteger();
    }

    private static BigInteger boundedBigMaximum(EnergyAmount maximum, double limit) {
        BigInteger requested = maximum.asBigInteger().min(MAX_SCALED_DOUBLE_TRANSFER);
        return limit >= MAX_FE ? requested : requested.min(positiveFeAsBigInteger(limit));
    }

    private static double toJoules(double amount) {
        double joules = amount * FE_TO_MEK_RATIO;
        if (!Double.isFinite(joules) || joules < 0.0D) {
            throw new IllegalArgumentException("Mekanism transfer request is not a finite non-negative value: " + joules);
        }
        return joules;
    }

    private static double resultFromJoules(double transferred, double requested, String operation) {
        if (!Double.isFinite(transferred) || transferred < 0.0D || transferred > requested) {
            throw new IllegalStateException("Mekanism " + operation + " returned " + transferred
                + " J for a " + requested + " J request");
        }
        return transferred / FE_TO_MEK_RATIO;
    }

    private static InductionPortAccess resolveInductionPortAccess() {
        String dependencyVersion = IStrictEnergyStorage.class.getPackage().getImplementationVersion();
        try {
            ClassLoader loader = MEKHandler.class.getClassLoader();
            ClassNotFoundException missingModern = null;
            for (String candidate : new String[] {
                "mekanism.common.tile.multiblock.TileEntityInductionPort",
                "mekanism.common.tile.TileEntityInductionPort"
            }) {
                try {
                    Class<?> portClass = Class.forName(candidate, false, loader);
                    MethodHandle structureGetter = MethodHandles.publicLookup()
                        .unreflectGetter(portClass.getField("structure"))
                        .asType(MethodType.methodType(SynchronizedMatrixData.class, Object.class));
                    return new InductionPortAccess(portClass, structureGetter, candidate);
                } catch (ClassNotFoundException exception) {
                    if (missingModern == null) {
                        missingModern = exception;
                    }
                }
            }
            IllegalStateException failure = new IllegalStateException(
                "Cannot resolve Mekanism induction-port structure accessor: version="
                    + (dependencyVersion == null ? "unknown" : dependencyVersion)
                    + ", candidates=mekanism.common.tile.multiblock.TileEntityInductionPort,"
                    + "mekanism.common.tile.TileEntityInductionPort, accessor=public field structure",
                missingModern
            );
            CirculationFlowNetworks.LOGGER.error(failure.getMessage(), failure);
            throw failure;
        } catch (NoSuchFieldException | IllegalAccessException exception) {
            IllegalStateException failure = new IllegalStateException(
                "Cannot resolve Mekanism induction-port structure accessor: version="
                    + (dependencyVersion == null ? "unknown" : dependencyVersion),
                exception
            );
            CirculationFlowNetworks.LOGGER.error(failure.getMessage(), failure);
            throw failure;
        }
    }

    @Desugar
    private record InductionPortAccess(Class<?> portClass, MethodHandle structureGetter, String layoutName) {

        private boolean isInstance(TileEntity tileEntity) {
            return portClass.isInstance(tileEntity);
        }

        @Nullable
        private SynchronizedMatrixData structure(TileEntity tileEntity) {
            try {
                return (SynchronizedMatrixData) structureGetter.invokeExact((Object) tileEntity);
            } catch (RuntimeException | Error exception) {
                throw exception;
            } catch (Throwable throwable) {
                throw new IllegalStateException(
                    "Failed to read Mekanism induction-port structure: " + describeTile(tileEntity, layoutName),
                    throwable
                );
            }
        }

        public String layoutName() {
            return layoutName;
        }
    }

}
