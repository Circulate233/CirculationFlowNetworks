package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.network.nodes.HubNode;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.math.BigInteger;
import java.util.UUID;

/** Exercises the actual binding, priority, channel and transfer path with no Forge world or mock framework. */
class MachineFixture implements MachineRuntimeAccess, IEnergyHandler {
    static final MachineBindingIndex INDEX = MachineBindingIndex.INSTANCE;
    static final HandlerBindingPolicy BEGIN = HandlerBindingPolicy.of(HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
        HandlerBindingPolicy.RoleScope.FIXED, HandlerBindingPolicy.MappingScope.NONE, HandlerBindingPolicy.PairMatching.NONE);
    final Thread server = Thread.currentThread();
    final BlockPos pos;
    final EnergyType role;
    final boolean white;
    EnergyNumericType mode;
    HandlerBindingPolicy policy = BEGIN;
    HandlerInvalidationSink sink;
    EnergyMachineManager.MachineState state;
    MachineBindingIndex.Binding binding;
    EnergyMachineManager.MachineMembership slot;
    int priority, timer, stage, queries, numericCalls, begins, ends, binds, unbinds, work;
    long nonce, budget = 100, sent, received, refused;
    BigInteger wideLimit, wideSent = BigInteger.ZERO, wideReceived = BigInteger.ZERO;
    boolean reject;
    boolean workerBegin, workerQuery;
    Runnable onBegin, onSample, onTransfer;

    MachineFixture(int id, EnergyType role, boolean white) {
        this(id, role, white, EnergyNumericType.INT);
    }

    MachineFixture(int id, EnergyType role, boolean white, EnergyNumericType mode) {
        pos = new BlockPos(id, 64, 0);
        nonce = id;
        this.role = role;
        this.white = white;
        this.mode = mode;
    }

    MachineFixture attach(Grid grid, int priority) {
        this.priority = priority;
        binding = INDEX.bindBlockEntity(this, this, null);
        slot = join(grid, binding.account(), priority);
        return this;
    }

    EnergyMachineManager.MachineMembership join(Grid grid, EnergyAccount account, int priority) {
        var member = new EnergyMachineManager.MachineMembership(this, pos.toLong(),
            new EnergyMachineManager.Interaction(true));
        member.attachGridTracking(grid, grid.getInteraction());
        member.configure(grid, account, policy, null, grid.getInteraction(), role, priority,
            EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        return member;
    }

    static Grid channelGrid(UUID channel) {
        Grid grid = new Grid(UUID.randomUUID());
        RoutingIndex.INSTANCE.migrateGrid(grid, HubNode.EMPTY, channel);
        return grid;
    }

    static void tick(long epoch) {
        INDEX.beginServerTick(epoch);
        try {
            EnergyScheduler.INSTANCE.route(epoch);
        } finally {
            try { EnergyScheduler.INSTANCE.endRouting(epoch); }
            finally { INDEX.endServerTick(epoch); }
        }
    }

    public World cfn_getWorld() { return null; }
    public int cfn_getDimensionId() { return 0; }
    public String cfn_getTypeName() { return "MachineFixture"; }
    public BlockPos cfn_getBlockPos() { return pos; }
    public boolean cfn_isRemoved() { return false; }
    public TransferCheck cfn_transferCheck() { return MachineFixture::blocked; }
    private static boolean blocked(CFNBlockEntityEx value, int flags) {
        MachineFixture machine = (MachineFixture) value;
        return ((flags & TransferCheck.REMOVED) != 0 && machine.cfn_isRemoved())
            || ((flags & TransferCheck.THROTTLED) != 0 && machine.cfn_getEnergyThrottleTimer() != 0);
    }
    public IEnergyHandlerManager cfn_getEnergyManager(IEnergyHandlerManager excluded) { return null; }
    public boolean cfn_isEnergyBlacklisted() { return false; }
    public boolean cfn_isSupplyBlacklisted() { return false; }
    public void cfn_bindEnergyHandler(IEnergyHandler handler, HandlerInvalidationSink sink) {
        handler.bindBlockEntity(null, sink);
    }
    public int cfn_getEnergyPriority() { return priority; }
    public void cfn_setEnergyPriority(int v) { priority = v; }
    public void cfn_loadEnergyPriority(int v) { priority = v; }
    public int cfn_getEnergyThrottleTimer() { return timer; }
    public void cfn_setEnergyThrottleTimer(int timer) { requireServer(); this.timer = timer; }
    public int cfn_getEnergyLastThrottleTimer() { return stage; }
    public void cfn_setEnergyLastThrottleTimer(int stage) { requireServer(); this.stage = stage; }
    public boolean cfn_canPrepareInParallel() { return white; }
    public EnergyMachineManager.MachineState cfn_getMachineState() { return state; }
    public void cfn_installMachineState(EnergyMachineManager.MachineState s) { state = s; }
    public EnergyMachineManager.MachineState cfn_removeMachineState() {
        EnergyMachineManager.MachineState old = state;
        state = null;
        return old;
    }

    void requireServer() {
        if (Thread.currentThread() != server) throw new AssertionError("expected server thread");
    }
    void checkPreparation() { if (!white) requireServer(); }
    public HandlerBindingPolicy bindingPolicy() { return policy; }
    public boolean hasReadOnlyLimits() { return true; }
    public void bindBlockEntity(TileEntity tile, HandlerInvalidationSink invalidation) {
        requireServer();
        binds++;
        sink = invalidation;
    }
    public void unbindBlockEntity() { requireServer(); unbinds++; }
    public HandlerTickResult beginServerTick(long epoch) {
        checkPreparation();
        workerBegin |= Thread.currentThread() != server;
        ++begins;
        if (onBegin != null) onBegin.run();
        return HandlerTickResult.UNCHANGED;
    }
    public void endServerTick(long epoch) { requireServer(); ++ends; }
    public void bindItem(ItemStack stack, HubMetadata metadata) { requireServer(); }
    public void unbindItem() { requireServer(); }
    public EnergyType getType(HubMetadata m) { checkPreparation(); return role; }
    public boolean canExtract(IEnergyHandler h, HubMetadata m) { requireServer(); return true; }
    public boolean canReceive(IEnergyHandler h, HubMetadata m) { requireServer(); return true; }
    public EnergyNumericType getNumericType(HubMetadata m) {
        checkPreparation();
        ++numericCalls;
        return mode;
    }

    final void sample(EnergyNumericType expected) {
        if (expected != mode) throw new AssertionError("wrong query type " + expected);
        checkPreparation();
        workerQuery |= Thread.currentThread() != server;
        ++queries;
        if (onSample != null) onSample.run();
        long v = nonce;
        for (int i = 0; i < work; i++) v = Long.rotateLeft(v * 0x9E3779B97F4A7C15L + i, 11);
        nonce = v;
    }
    private void transfer(EnergyNumericType expected) {
        if (mode != expected) throw new AssertionError("wrong transfer type " + expected);
        requireServer();
        if (onTransfer != null) onTransfer.run();
    }

    public int canExtractInt(HubMetadata m) { sample(EnergyNumericType.INT); return Math.toIntExact(budget); }
    public int canReceiveInt(HubMetadata m) { sample(EnergyNumericType.INT); return Math.toIntExact(budget); }
    public int extractInt(int n, HubMetadata m) { transfer(EnergyNumericType.INT); sent += n; return n; }
    public int receiveInt(int n, HubMetadata m) {
        transfer(EnergyNumericType.INT);
        if (reject) {
            ++refused;
            return 0;
        }
        received += n;
        return n;
    }
    public long canExtractLong(HubMetadata m) { sample(EnergyNumericType.LONG); return budget; }
    public long canReceiveLong(HubMetadata m) { sample(EnergyNumericType.LONG); return budget; }
    public long extractLong(long n, HubMetadata m) { transfer(EnergyNumericType.LONG); sent += n; return n; }
    public long receiveLong(long n, HubMetadata m) {
        transfer(EnergyNumericType.LONG);
        if (reject) return 0;
        received += n;
        return n;
    }
    private EnergyAmount sampleBig() {
        sample(EnergyNumericType.BIG);
        return wideLimit == null ? EnergyAmount.obtain(budget) : EnergyAmount.obtain(wideLimit);
    }
    public EnergyAmount canExtractBig(HubMetadata m) { return sampleBig(); }
    public EnergyAmount canReceiveBig(HubMetadata m) { return sampleBig(); }
    public EnergyAmount extractBig(EnergyAmount n, HubMetadata m) {
        transfer(EnergyNumericType.BIG);
        wideSent = wideSent.add(n.asBigInteger());
        return n;
    }
    public EnergyAmount receiveBig(EnergyAmount n, HubMetadata m) {
        transfer(EnergyNumericType.BIG);
        if (reject) return EnergyAmount.obtain(0);
        wideReceived = wideReceived.add(n.asBigInteger());
        return n;
    }
}
