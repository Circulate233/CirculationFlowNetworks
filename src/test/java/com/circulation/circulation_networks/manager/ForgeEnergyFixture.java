package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.energy.handler.FEHandler;
import com.circulation.circulation_networks.network.Grid;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.energy.CapabilityEnergy;
import net.minecraftforge.energy.IEnergyStorage;

/** The real FE adapter operating on a deterministic sided capability, without a live world. */
final class ForgeEnergyFixture extends MachineFixture {
    private final SidedStorage tile = new SidedStorage();
    EnumFacing face = EnumFacing.NORTH;
    boolean workerRediscovery;
    int probes, simulations;

    ForgeEnergyFixture(int id, EnergyType role, boolean white) {
        super(id, role, white);
    }

    @Override public ForgeEnergyFixture attach(Grid grid, int priority) {
        this.priority = priority;
        FEHandler handler = new FEHandler() {
            @Override public HandlerTickResult beginServerTick(long epoch) {
                ForgeEnergyFixture.this.beginServerTick(epoch);
                return super.beginServerTick(epoch);
            }
        };
        policy = handler.bindingPolicy();
        binding = INDEX.bindBlockEntity(this, handler, null);
        slot = join(grid, binding.account(), priority);
        return this;
    }

    @Override public void cfn_bindEnergyHandler(IEnergyHandler handler, HandlerInvalidationSink invalidation) {
        requireServer();
        handler.bindBlockEntity(tile, invalidation);
    }

    private final class SidedStorage extends TileEntity implements IEnergyStorage {
        @Override @SuppressWarnings("unchecked")
        public <T> T getCapability(Capability<T> capability, EnumFacing facing) {
            checkPreparation();
            ++probes;
            if (capability != CapabilityEnergy.ENERGY || facing != face) return null;
            workerRediscovery |= Thread.currentThread() != server;
            return (T) this;
        }

        @Override public int extractEnergy(int n, boolean simulate) {
            if (!canExtract()) throw new AssertionError("FE consumer asked to extract");
            if (simulate) { ++simulations; return canExtractInt(null); }
            return extractInt(n, null);
        }

        @Override public int receiveEnergy(int n, boolean simulate) {
            if (!canReceive()) throw new AssertionError("FE producer asked to receive");
            if (simulate) { ++simulations; return canReceiveInt(null); }
            return receiveInt(n, null);
        }

        @Override public int getEnergyStored() {
            sample(EnergyNumericType.INT);
            return canExtract() ? (int) budget : getMaxEnergyStored() - (int) budget;
        }
        @Override public int getMaxEnergyStored() { return Math.max(1, Math.toIntExact(budget)); }
        @Override public boolean canExtract() { return role == EnergyType.SEND; }
        @Override public boolean canReceive() { return role == EnergyType.RECEIVE; }
    }
}
