package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.energy.handler.MEKHandler;
import com.circulation.circulation_networks.network.Grid;
import mekanism.api.energy.IStrictEnergyOutputter;
import mekanism.api.energy.IStrictEnergyStorage;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;

/** Output-only counterpart to MekSinkFixture, using the real adapter. */
final class MekSourceFixture extends MachineFixture {
    private static final double JOULES_PER_FE = 2.5D;
    private final Source tile = new Source();
    int capacityReads;

    MekSourceFixture(int id, boolean white) {
        super(id, EnergyType.SEND, white);
        tile.setPos(pos);
    }

    @Override public MekSourceFixture attach(Grid grid, int priority) {
        this.priority = priority;
        var handler = new MEKHandler();
        policy = handler.bindingPolicy();
        binding = INDEX.bindBlockEntity(this, handler, null);
        slot = join(grid, binding.account(), priority);
        return this;
    }

    @Override public void cfn_bindEnergyHandler(IEnergyHandler handler, HandlerInvalidationSink invalidation) {
        requireServer();
        handler.bindBlockEntity(tile, invalidation);
    }

    private final class Source extends TileEntity implements IStrictEnergyStorage, IStrictEnergyOutputter {
        @Override public double getEnergy() {
            sample(EnergyNumericType.INT);
            return budget * JOULES_PER_FE;
        }

        @Override public double getMaxEnergy() {
            checkPreparation();
            ++capacityReads;
            return 100 * JOULES_PER_FE;
        }

        @Override public void setEnergy(double amount) { throw new AssertionError("Use the output face"); }
        @Override public boolean canOutputEnergy(EnumFacing face) {
            checkPreparation();
            return face == EnumFacing.NORTH;
        }

        @Override public double pullEnergy(EnumFacing face, double amount, boolean simulate) {
            requireServer();
            int fe = (int) (amount / JOULES_PER_FE);
            if (simulate || face != EnumFacing.NORTH || fe <= 0 || fe > budget || amount != fe * JOULES_PER_FE) {
                throw new AssertionError("Invalid Mekanism output");
            }
            return extractInt(fe, null) * JOULES_PER_FE;
        }
    }
}
