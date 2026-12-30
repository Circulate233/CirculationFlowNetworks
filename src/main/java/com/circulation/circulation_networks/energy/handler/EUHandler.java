package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import ic2.api.energy.EnergyNet;
import ic2.api.energy.tile.IEnergySink;
import ic2.api.energy.tile.IEnergySource;
import ic2.api.energy.tile.IEnergyTile;
import ic2.api.item.ElectricItem;
import ic2.core.WorldData;
import ic2.core.block.wiring.TileEntityCable;
import ic2.core.energy.grid.EnergyNetLocal;
import ic2.core.energy.grid.Tile;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public class EUHandler implements IEnergyHandler.OnDemandCleanCheck {
    private static final long MAX_EXACT_FE_TRANSFER = 1L << 52;
    private static final double MAX_EU_TRANSFER = Long.MAX_VALUE / 4.0D;
    private static final HandlerBindingPolicy BINDING_POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
        HandlerBindingPolicy.RoleScope.RUNTIME_DYNAMIC,
        HandlerBindingPolicy.MappingScope.NONE,
        HandlerBindingPolicy.PairMatching.NONE
    );

    private EnergyType energyType = EnergyType.INVALID;
    // Budget backoff can skip the exact periodic tick; refresh on the next eligible callback.
    private long lastRoleRefreshEpoch = Long.MIN_VALUE;
    @Nullable
    private IEnergySource send;

    private boolean isItem;
    private ItemStack itemStack = ItemStack.EMPTY;

    @Nullable
    private IEnergySink receive;
    @Nullable
    private IEnergyTile cachedTile;
    private EnumFacing receiveFacing = EnumFacing.NORTH;
    @Nullable
    private TileEntity blockEntity;
    private long activeEpoch = Long.MIN_VALUE;
    private long sampledOutput = -1, sampledInput = -1;
    private double sampledMaxCharge;

    static long positiveFeFromEu(double valueEu) {
        if (!(valueEu > 0.0D)) return 0L;
        if (valueEu >= MAX_EU_TRANSFER) return Long.MAX_VALUE;
        return (long) (valueEu * 4.0D);
    }

    private void clearTickState() {
        energyType = EnergyType.INVALID;
        send = null;
        receive = null;
        receiveFacing = EnumFacing.NORTH;
    }

    @Nullable
    private IEnergyTile getCachedTile(BlockPos pos) {
        if (cachedTile == null) {
            return null;
        }
        BlockPos cachedPos = EnergyNet.instance.getPos(cachedTile);
        if (!pos.equals(cachedPos)) {
            cachedTile = null;
            return null;
        }
        return cachedTile;
    }

    @Nullable
    private IEnergyTile findEnergyTile(TileEntity tileEntity, BlockPos pos) {
        IEnergyTile tile = getCachedTile(pos);
        if (tile != null) {
            return tile;
        }
        tile = resolveEnergyTile(tileEntity);
        cachedTile = tile;
        return tile;
    }

    /**
     * Resolves the IC2 tile currently registered for a block entity without assuming that
     * {@link EnergyNet#getSubTile(net.minecraft.world.World, BlockPos)} is already populated.
     * IC2 emits its load event before that public lookup is reliable for some machine classes.
     */
    @Nullable
    public static IEnergyTile resolveEnergyTile(TileEntity tileEntity) {
        Objects.requireNonNull(tileEntity, "tileEntity");
        if (tileEntity.getWorld() == null || tileEntity.getPos() == null) {
            return null;
        }
        BlockPos pos = tileEntity.getPos();
        IEnergyTile tile = EnergyNet.instance.getSubTile(tileEntity.getWorld(), pos);
        if (tile != null) {
            return tile;
        }
        var data = WorldData.get(tileEntity.getWorld(), false);
        if (data == null) {
            return null;
        }
        EnergyNetLocal energyNet = data.energyNet;
        Tile tiles = energyNet.getTile(pos);
        if (tiles != null) {
            for (IEnergyTile subTile : tiles.getSubTiles()) {
                if (EnergyNet.instance.getPos(subTile).equals(pos)) {
                    return subTile;
                }
            }
        }
        if (tileEntity instanceof IEnergyTile energyTile && pos.equals(EnergyNet.instance.getPos(energyTile))) {
            return energyTile;
        }
        return null;
    }

    /**
     * Returns whether an IC2 tile has a usable CFN structural role. Cables deliberately do not
     * qualify because connecting them would create a second energy network path.
     */
    public static boolean supportsEnergyTile(@Nullable IEnergyTile tile) {
        if (tile instanceof TileEntityCable) {
            return false;
        }
        if (tile instanceof IEnergySource) {
            return true;
        }
        if (tile instanceof IEnergySink sink) {
            for (EnumFacing facing : EnumFacing.VALUES) {
                if (sink.acceptsEnergyFrom(null, facing)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void prepareBlockState(TileEntity tileEntity) {
        clearTickState();
        BlockPos pos = tileEntity.getPos();
        IEnergyTile tile = findEnergyTile(tileEntity, pos);
        boolean output = tile instanceof IEnergySource;
        boolean input = tile instanceof IEnergySink;
        if (output) {
            send = (IEnergySource) tile;
            energyType = EnergyType.SEND;
        }
        if (input) {
            IEnergySink sink = (IEnergySink) tile;
            for (var value : EnumFacing.VALUES) {
                if (sink.acceptsEnergyFrom(null, value)) {
                    receiveFacing = value;
                    receive = sink;
                    energyType = output ? EnergyType.STORAGE : EnergyType.RECEIVE;
                    break;
                }
            }
        }
    }

    @Override
    public boolean hasReadOnlyLimits() { return true; }

    @Override
    public boolean isClean() {
        sampledOutput = sampledInput = -1;
        if (isItem) {
            sampledMaxCharge = ElectricItem.manager.getMaxCharge(itemStack);
            double charge = ElectricItem.manager.getCharge(itemStack);
            if (!Double.isFinite(sampledMaxCharge) || !Double.isFinite(charge)) return false;
            sampledInput = positiveFeFromEu(sampledMaxCharge - charge);
            return sampledInput == 0;
        }
        if (send == null && receive == null) return false;
        if (send != null) {
            double offer = send.getOfferedEnergy();
            if (!Double.isFinite(offer)) return false;
            sampledOutput = positiveFeFromEu(offer);
            if (sampledOutput > 0) return false;
        }
        if (receive == null) return true;
        double demand = receive.getDemandedEnergy();
        if (!Double.isFinite(demand)) return false;
        sampledInput = positiveFeFromEu(demand);
        return sampledInput == 0;
    }

    @Override
    public HandlerBindingPolicy bindingPolicy() {
        return BINDING_POLICY;
    }

    @Override
    public void bindBlockEntity(TileEntity tileEntity, HandlerInvalidationSink invalidationSink) {
        if (blockEntity != null || isItem) {
            throw new IllegalStateException("EU handler is already bound");
        }
        blockEntity = Objects.requireNonNull(tileEntity, "tileEntity");
        Objects.requireNonNull(invalidationSink, "invalidationSink");
        cachedTile = null;
        prepareBlockState(tileEntity);
        if (energyType == EnergyType.INVALID) {
            throw new IllegalArgumentException("IC2 block entity has no structural source or sink role");
        }
    }

    @Override
    public HandlerTickResult beginServerTick(long epoch) {
        if (blockEntity == null) {
            throw new IllegalStateException("EU handler has no block-entity binding");
        }
        if (epoch <= activeEpoch) {
            throw new IllegalArgumentException("EU handler epoch must increase: previous " + activeEpoch + ", got " + epoch);
        }
        activeEpoch = epoch;
        sampledOutput = sampledInput = -1;
        if (lastRoleRefreshEpoch == Long.MIN_VALUE || epoch - lastRoleRefreshEpoch >= 20L) {
            lastRoleRefreshEpoch = epoch;
            EnergyType previous = energyType;
            prepareBlockState(blockEntity);
            if (energyType == EnergyType.INVALID) return HandlerTickResult.RETRY_BINDING;
            if (energyType != previous) return HandlerTickResult.STATE_CHANGED;
        }
        return HandlerTickResult.UNCHANGED;
    }

    @Override
    public void endServerTick(long epoch) {
        throw new IllegalStateException("EU handler does not use end tick callbacks");
    }

    @Override
    public void unbindBlockEntity() {
        sampledOutput = sampledInput = -1;
        lastRoleRefreshEpoch = Long.MIN_VALUE;
        clearTickState();
        cachedTile = null;
        blockEntity = null;
        activeEpoch = Long.MIN_VALUE;
    }

    @Override
    public void bindItem(ItemStack itemStack, @Nullable HubMetadata hubMetadata) {
        if (blockEntity != null || isItem) {
            throw new IllegalStateException("EU handler is already bound");
        }
        isItem = true;
        this.itemStack = itemStack;
        energyType = EnergyType.RECEIVE;
    }

    @Override
    public void unbindItem() {
        sampledOutput = sampledInput = -1;
        this.energyType = EnergyType.INVALID;
        this.send = null;
        this.receive = null;
        this.itemStack = ItemStack.EMPTY;
        this.isItem = false;
    }

    @Override
    public EnergyNumericType getNumericType(@Nullable HubMetadata hubMetadata) {
        if (isItem) {
            double maximumCharge = sampledInput >= 0 ? sampledMaxCharge : ElectricItem.manager.getMaxCharge(itemStack);
            if (Double.isFinite(maximumCharge) && maximumCharge >= 0.0D
                && positiveFeFromEu(maximumCharge) <= Integer.MAX_VALUE) {
                return EnergyNumericType.INT;
            }
        }
        // IC2 block source and sink interfaces do not expose a rated capacity.
        return EnergyNumericType.LONG;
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
    public int canReceiveInt(@Nullable HubMetadata hubMetadata) {
        return (int) Math.min(Integer.MAX_VALUE, canReceiveLong(hubMetadata));
    }

    @Override
    public int canExtractInt(@Nullable HubMetadata hubMetadata) {
        return (int) Math.min(Integer.MAX_VALUE, canExtractLong(hubMetadata));
    }

    @Override
    public long receiveLong(long maximum, @Nullable HubMetadata hubMetadata) {
        sampledOutput = sampledInput = -1;
        if (!isItem && receive == null) return 0L;
        long requestedFe = Math.max(0L, Math.min(MAX_EXACT_FE_TRANSFER, maximum));
        if (!isItem) requestedFe = Math.min(requestedFe, positiveFeFromEu(receive.getDemandedEnergy()));
        if (requestedFe == 0L) return 0L;
        double requestedEu = requestedFe / 4.0D;
        double acceptedEu = isItem
            ? ElectricItem.manager.charge(itemStack, requestedEu, Integer.MAX_VALUE, false, false)
            : requestedEu - receive.injectEnergy(receiveFacing, requestedEu, 0);
        return Math.min(requestedFe, positiveFeFromEu(Math.min(requestedEu, acceptedEu)));
    }

    @Override
    public long extractLong(long maximum, @Nullable HubMetadata hubMetadata) {
        sampledOutput = sampledInput = -1;
        if (send == null) return 0L;
        // IC2 drawEnergy has no return value. Its live offer is the last safe bound.
        long requestedFe = Math.min(positiveFeFromEu(send.getOfferedEnergy()), Math.min(MAX_EXACT_FE_TRANSFER, maximum));
        if (requestedFe <= 0L) return 0L;
        send.drawEnergy(requestedFe / 4.0D);
        return requestedFe;
    }

    @Override
    public long canExtractLong(@Nullable HubMetadata hubMetadata) {
        if (sampledOutput >= 0) {
            long result = sampledOutput;
            sampledOutput = -1;
            return result;
        }
        return send == null ? 0L : positiveFeFromEu(send.getOfferedEnergy());
    }

    @Override
    public long canReceiveLong(@Nullable HubMetadata hubMetadata) {
        if (sampledInput >= 0) {
            long result = sampledInput;
            sampledInput = -1;
            return result;
        }
        if (isItem) {
            return positiveFeFromEu(ElectricItem.manager.getMaxCharge(itemStack)
                - ElectricItem.manager.getCharge(itemStack));
        }
        return receive == null ? 0L : positiveFeFromEu(receive.getDemandedEnergy());
    }

    @Override
    public EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(receiveLong(maximum.asLongClamped(), hubMetadata));
    }

    @Override
    public EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(extractLong(maximum.asLongClamped(), hubMetadata));
    }

    @Override
    public EnergyAmount canExtractBig(@Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(canExtractLong(hubMetadata));
    }

    @Override
    public EnergyAmount canReceiveBig(@Nullable HubMetadata hubMetadata) {
        return EnergyAmount.obtain(canReceiveLong(hubMetadata));
    }

    @Override
    public boolean canExtract(IEnergyHandler receiveHandler, @Nullable HubMetadata hubMetadata) {
        return send != null && send.getOfferedEnergy() > 0;
    }

    @Override
    public boolean canReceive(IEnergyHandler sendHandler, @Nullable HubMetadata hubMetadata) {
        if (isItem) {
            return ElectricItem.manager.getMaxCharge(itemStack) > 0;
        } else {
            return receive != null && receive.getDemandedEnergy() > 0;
        }
    }

    @Override
    public EnergyType getType(@Nullable HubMetadata hubMetadata) {
        return energyType;
    }
}
