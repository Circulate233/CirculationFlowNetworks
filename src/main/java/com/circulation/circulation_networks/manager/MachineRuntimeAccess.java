package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import org.jetbrains.annotations.Nullable;

/** Internal Mixin contract. External tile queries use CFNBlockEntityEx. */
public interface MachineRuntimeAccess extends CFNBlockEntityEx {
    /** Stateless, unbound reader. All subclasses of the injected TileEntity use the same call site. */
    @FunctionalInterface
    interface TransferCheck {
        int REMOVED = 1, THROTTLED = 2, BOTH = REMOVED | THROTTLED;
        TransferCheck DEFAULT = (tile, flags) ->
            ((flags & REMOVED) != 0 && tile.cfn_isRemoved())
                || ((flags & THROTTLED) != 0 && tile.cfn_getEnergyThrottleTimer() != 0);
        boolean blocked(CFNBlockEntityEx tile, int flags);
    }

    TransferCheck cfn_transferCheck();
    boolean cfn_canPrepareInParallel();
    @Nullable EnergyMachineManager.MachineState cfn_getMachineState();
    void cfn_installMachineState(EnergyMachineManager.MachineState runtime);
    @Nullable EnergyMachineManager.MachineState cfn_removeMachineState();
}
