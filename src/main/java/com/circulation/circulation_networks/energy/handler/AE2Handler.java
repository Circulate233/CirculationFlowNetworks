package com.circulation.circulation_networks.energy.handler;

import com.circulation.circulation_networks.api.hub.HubMetadata;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.energy.IEnergyGrid;
import appeng.api.networking.energy.IEnergyGridProvider;
import appeng.tile.grid.AENetworkPowerTile;
import appeng.tile.networking.TileController;
import appeng.tile.networking.TileEnergyAcceptor;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.manager.EnergyHandlerNotReadyException;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public final class AE2Handler implements IEnergyHandler {

    private static final HandlerBindingPolicy BINDING_POLICY = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
        HandlerBindingPolicy.RoleScope.FIXED,
        HandlerBindingPolicy.MappingScope.SHARED_BACKEND,
        HandlerBindingPolicy.PairMatching.NONE
    );

    @Nullable
    private AENetworkPowerTile blockEntity;
    @Nullable
    private IEnergyGrid backendIdentity;
    @Nullable
    private HandlerInvalidationSink invalidationSink;
    private long activeEpoch = Long.MIN_VALUE;
    private final ReferenceSet<IEnergyGrid> component = new ReferenceOpenHashSet<>(1);
    private final ReferenceSet<IEnergyGrid> componentScratch = new ReferenceOpenHashSet<>(1);
    private final ReferenceSet<IEnergyGridProvider> visited = new ReferenceOpenHashSet<>(2);
    private final ObjectArrayList<IEnergyGridProvider> queue = new ObjectArrayList<>();

    private static IllegalStateException endpointTransferCall() {
        return new IllegalStateException("AE2 endpoint handler cannot be used as a transfer backend");
    }

    @Override
    public HandlerBindingPolicy bindingPolicy() {
        return BINDING_POLICY;
    }

    @Override
    public void bindBlockEntity(TileEntity tileEntity, HandlerInvalidationSink invalidationSink) {
        if (blockEntity != null) {
            throw new IllegalStateException("AE2 endpoint handler is already bound");
        }
        TileEntity boundTileEntity = Objects.requireNonNull(tileEntity, "tileEntity");
        if (!(boundTileEntity instanceof TileController) && !(boundTileEntity instanceof TileEnergyAcceptor)) {
            throw new IllegalArgumentException("AE2 endpoint is not an AE power tile");
        }
        IGridNode node = ((AENetworkPowerTile) boundTileEntity).getProxy().getNode();
        if (node == null) {
            throw new EnergyHandlerNotReadyException("AE2 endpoint network node is not ready");
        }
        IGrid gridIdentity = node.getGrid();
        if (gridIdentity == null) {
            throw new EnergyHandlerNotReadyException("AE2 endpoint energy grid is not ready");
        }
        IEnergyGrid grid = gridIdentity.getCache(IEnergyGrid.class);
        if (grid == null) {
            throw new EnergyHandlerNotReadyException("AE2 endpoint energy-grid cache is not ready");
        }
        collectComponent(grid, component);
        blockEntity = (AENetworkPowerTile) boundTileEntity;
        backendIdentity = grid;
        this.invalidationSink = Objects.requireNonNull(invalidationSink, "invalidationSink");
    }

    @Override
    public HandlerTickResult beginServerTick(long epoch) {
        if (blockEntity == null || invalidationSink == null) {
            throw new IllegalStateException("AE2 endpoint handler has no block-entity binding");
        }
        if (epoch <= activeEpoch) {
            throw new IllegalArgumentException("AE2 endpoint epoch must increase: previous " + activeEpoch + ", got " + epoch);
        }
        activeEpoch = epoch;
        // A proxy can replace its node while the old node still reports a live grid.
        IGridNode currentNode = blockEntity.getProxy().getNode();
        IGrid currentGrid = currentNode == null ? null : currentNode.getGrid();
        IEnergyGrid current = currentGrid == null ? null : currentGrid.getCache(IEnergyGrid.class);
        if (current == null) {
            backendIdentity = null;
            return HandlerTickResult.RETRY_BINDING;
        }
        if (current == backendIdentity && component.size() == 1 && current.providers().isEmpty()) {
            return HandlerTickResult.UNCHANGED;
        }
        // An energy bridge can split or join without replacing either endpoint's own grid.
        collectComponent(current, componentScratch);
        if (current == backendIdentity && component.equals(componentScratch)) {
            return HandlerTickResult.UNCHANGED;
        }
        component.clear();
        component.addAll(componentScratch);
        backendIdentity = current;
        invalidationSink.backendChanged();
        return HandlerTickResult.STATE_CHANGED;
    }

    private void collectComponent(IEnergyGrid root, ReferenceSet<IEnergyGrid> destination) {
        destination.clear();
        queue.add(root);
        visited.add(root);
        try {
            for (int i = 0; i < queue.size(); i++) {
                IEnergyGridProvider provider = queue.get(i);
                if (provider instanceof IEnergyGrid grid) destination.add(grid);
                for (IEnergyGridProvider next : provider.providers()) {
                    if (visited.add(next)) queue.add(next);
                }
            }
        } finally {
            queue.clear();
            visited.clear();
        }
    }

    @Override
    public void endServerTick(long epoch) {
        throw new IllegalStateException("AE2 endpoint handler uses begin-only tick lifecycle");
    }

    @Override
    public void unbindBlockEntity() {
        blockEntity = null;
        backendIdentity = null;
        invalidationSink = null;
        component.clear();
        componentScratch.clear();
        activeEpoch = Long.MIN_VALUE;
    }

    public IEnergyGrid backendIdentity() {
        return Objects.requireNonNull(backendIdentity, "AE2 endpoint has no backend identity");
    }

    public ReferenceSet<IEnergyGrid> componentGrids() {
        return component;
    }

    @Override
    public void bindItem(ItemStack itemStack, @Nullable HubMetadata hubMetadata) {
        throw new UnsupportedOperationException("AE2 does not support item energy bindings");
    }

    @Override
    public void unbindItem() {
        throw new UnsupportedOperationException("AE2 does not support item energy bindings");
    }

    @Override
    public EnergyNumericType getNumericType(@Nullable HubMetadata hubMetadata) {
        return EnergyNumericType.BIG;
    }

    @Override
    public int canExtractInt(@Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public int canReceiveInt(@Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public int extractInt(int maximum, @Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public int receiveInt(int maximum, @Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public long canExtractLong(@Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public long canReceiveLong(@Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public long extractLong(long maximum, @Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public long receiveLong(long maximum, @Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public EnergyAmount canExtractBig(@Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public EnergyAmount canReceiveBig(@Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public EnergyAmount extractBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public EnergyAmount receiveBig(EnergyAmount maximum, @Nullable HubMetadata hubMetadata) {
        throw endpointTransferCall();
    }

    @Override
    public boolean canExtract(IEnergyHandler receiveHandler, @Nullable HubMetadata hubMetadata) {
        return false;
    }

    @Override
    public boolean canReceive(IEnergyHandler sendHandler, @Nullable HubMetadata hubMetadata) {
        return true;
    }

    @Override
    public EnergyType getType(@Nullable HubMetadata hubMetadata) {
        return EnergyType.RECEIVE;
    }
}
