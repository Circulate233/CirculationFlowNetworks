package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.energy.handler.MEKHandler;
import com.circulation.circulation_networks.network.Grid;
import mekanism.api.energy.IStrictEnergyAcceptor;
import mekanism.api.energy.IStrictEnergyStorage;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;

/** A real Mekanism adapter. Each round presents the configured free space in a 250 J sink. */
final class MekSinkFixture extends MachineFixture {
    private static final double JOULES_PER_FE = 2.5D;
    private final Sink tile = new Sink();
    int capacityReads;

    MekSinkFixture(int id, boolean white) {
        super(id, EnergyType.RECEIVE, white);
        tile.setPos(pos);
    }

    @Override public MekSinkFixture attach(Grid grid, int priority) {
        return attach(grid, priority, new MEKHandler());
    }

    MekSinkFixture attach(Grid grid, int priority, MEKHandler handler) {
        this.priority = priority;
        policy = handler.bindingPolicy();
        binding = INDEX.bindBlockEntity(this, handler, null);
        slot = join(grid, binding.account(), priority);
        return this;
    }

    @Override public void cfn_bindEnergyHandler(IEnergyHandler handler, HandlerInvalidationSink invalidation) {
        requireServer();
        handler.bindBlockEntity(tile, invalidation);
    }

    private final class Sink extends TileEntity implements IStrictEnergyStorage, IStrictEnergyAcceptor {
        @Override public double getEnergy() {
            sample(EnergyNumericType.INT);
            return (100 - budget) * JOULES_PER_FE;
        }

        @Override public double getMaxEnergy() {
            checkPreparation();
            ++capacityReads;
            return 100 * JOULES_PER_FE;
        }

        @Override public void setEnergy(double amount) { throw new AssertionError("Use the input face"); }
        @Override public boolean canReceiveEnergy(EnumFacing face) {
            checkPreparation();
            return face == EnumFacing.NORTH;
        }

        @Override public double acceptEnergy(EnumFacing face, double amount, boolean simulate) {
            requireServer();
            int fe = (int) (amount / JOULES_PER_FE);
            if (simulate || face != EnumFacing.NORTH || fe <= 0 || fe > budget || amount != fe * JOULES_PER_FE) {
                throw new AssertionError("Invalid Mekanism input");
            }
            return receiveInt(fe, null) * JOULES_PER_FE;
        }
    }
}
