package com.circulation.circulation_networks.energy.manager;

import appeng.api.networking.energy.IEnergyGrid;
import appeng.tile.networking.TileController;
import appeng.tile.networking.TileEnergyAcceptor;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.energy.handler.AE2BackendHandler;
import com.circulation.circulation_networks.energy.handler.AE2Handler;
import com.circulation.circulation_networks.manager.MappedEnergyHandlerProvider;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import org.jetbrains.annotations.NotNull;

public final class AE2HandlerManager implements IEnergyHandlerManager, MappedEnergyHandlerProvider {

    public static final AE2HandlerManager INSTANCE = new AE2HandlerManager();

    private final Reference2ObjectMap<IEnergyGrid, AE2BackendHandler> grids = new Reference2ObjectOpenHashMap<>();

    private AE2HandlerManager() {
    }

    private static AE2Handler requireEndpoint(IEnergyHandler handler) {
        if (!(handler instanceof AE2Handler endpoint)) {
            throw new IllegalArgumentException("AE2 manager received " + handler.getClass().getName());
        }
        return endpoint;
    }

    @Override
    public @NotNull IEnergyHandler resolveRuntime(IEnergyHandler boundHandler, long epoch) {
        throw new UnsupportedOperationException("AE2 uses shared backend leases");
    }

    @Override
    public @NotNull IEnergyHandler acquireSharedBackend(IEnergyHandler boundHandler) {
        AE2Handler endpoint = requireEndpoint(boundHandler);
        IEnergyGrid identity = endpoint.backendIdentity();
        ReferenceSet<IEnergyGrid> connectedGrids = endpoint.componentGrids();
        if (!connectedGrids.contains(identity)) {
            throw new IllegalStateException("AE2 endpoint does not belong to its energy component");
        }
        AE2BackendHandler backend = grids.get(identity);
        if (backend == null || !ownsComponent(backend, connectedGrids)) {
            backend = new AE2BackendHandler(identity, connectedGrids);
            for (int i = 0, n = backend.gridCount(); i < n; ++i) grids.put(backend.gridAt(i), backend);
        }
        backend.retainEndpoint();
        return backend;
    }

    private boolean ownsComponent(AE2BackendHandler backend, ReferenceSet<IEnergyGrid> component) {
        if (backend.gridCount() != component.size()) return false;
        for (int i = 0, n = backend.gridCount(); i < n; ++i) {
            IEnergyGrid grid = backend.gridAt(i);
            // A component can lose only some of its grids while the old endpoints are still retiring.
            if (!component.contains(grid) || grids.get(grid) != backend) return false;
        }
        return true;
    }

    @Override
    public void releaseSharedBackend(IEnergyHandler boundHandler, IEnergyHandler sharedBackend) {
        requireEndpoint(boundHandler);
        if (!(sharedBackend instanceof AE2BackendHandler backend)) {
            throw new IllegalStateException("Unknown AE2 shared backend");
        }
        if (backend.releaseEndpoint()) {
            for (int i = 0, n = backend.gridCount(); i < n; ++i) {
                IEnergyGrid identity = backend.gridAt(i);
                if (grids.get(identity) == backend) grids.remove(identity);
            }
            backend.close();
        }
    }

    @Override
    public boolean isAvailable(TileEntity tileEntity) {
        return tileEntity instanceof TileController || tileEntity instanceof TileEnergyAcceptor;
    }

    @Override
    public boolean isAvailable(ItemStack itemStack) {
        return false;
    }

    @Override
    public Class<AE2Handler> getEnergyHandlerClass() {
        return AE2Handler.class;
    }

    @Override
    public int getPriority() {
        return Integer.MAX_VALUE;
    }

    @Override
    public IEnergyHandler newBlockEntityInstance() {
        return new AE2Handler();
    }

    @Override
    public IEnergyHandler newItemInstance() {
        return new AE2Handler();
    }

    @Override
    public String getUnit() {
        return "AE";
    }

    @Override
    public double getMultiplying() {
        return 2.0D;
    }
}
