package com.circulation.circulation_networks.energy.manager;

import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.energy.handler.EIOBackendHandler;
import com.circulation.circulation_networks.energy.handler.EIOHandler;
import com.circulation.circulation_networks.manager.MappedEnergyHandlerProvider;
import crazypants.enderio.base.power.IPowerStorage;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;

public final class EIOHandlerManager implements IEnergyHandlerManager, MappedEnergyHandlerProvider {

    public static final EIOHandlerManager INSTANCE = new EIOHandlerManager();
    private final Reference2ObjectMap<IPowerStorage, EIOBackendHandler> identities = new Reference2ObjectOpenHashMap<>();

    private EIOHandlerManager() {
    }

    private static EIOHandler requireEndpoint(IEnergyHandler handler) {
        if (!(handler instanceof EIOHandler endpoint)) {
            throw new IllegalArgumentException("Ender IO manager received " + handler.getClass().getName());
        }
        return endpoint;
    }

    @Override
    public IEnergyHandler resolveRuntime(IEnergyHandler value, long epoch) {
        throw new UnsupportedOperationException("Ender IO capacitor banks use shared backend leases");
    }

    @Override
    public IEnergyHandler acquireSharedBackend(IEnergyHandler boundHandler) {
        EIOHandler endpoint = requireEndpoint(boundHandler);
        IPowerStorage identity = endpoint.backendIdentity();
        EIOBackendHandler backend = identities.get(identity);
        if (backend == null) {
            backend = new EIOBackendHandler(identity);
            identities.put(identity, backend);
        }
        backend.retainEndpoint();
        return backend;
    }

    @Override
    public void releaseSharedBackend(IEnergyHandler boundHandler, IEnergyHandler sharedBackend) {
        requireEndpoint(boundHandler);
        // The endpoint may already be bound to a different network. Retire the original storage only.
        if (!(sharedBackend instanceof EIOBackendHandler backend)
            || identities.get(backend.backendIdentity()) != backend) {
            throw new IllegalStateException("Unknown Ender IO shared backend");
        }
        if (backend.releaseEndpoint()) identities.remove(backend.backendIdentity());
    }

    @Override
    public boolean isAvailable(TileEntity tileEntity) {
        return EIOHandler.supports(tileEntity);
    }

    @Override
    public boolean isAvailable(ItemStack itemStack) {
        return false;
    }

    @Override
    public Class<EIOHandler> getEnergyHandlerClass() {
        return EIOHandler.class;
    }

    @Override
    public int getPriority() {
        return 12;
    }

    @Override
    public IEnergyHandler newBlockEntityInstance() {
        return new EIOHandler();
    }

    @Override
    public IEnergyHandler newItemInstance() {
        return new EIOHandler();
    }

    @Override
    public String getUnit() {
        return "RF";
    }
}
