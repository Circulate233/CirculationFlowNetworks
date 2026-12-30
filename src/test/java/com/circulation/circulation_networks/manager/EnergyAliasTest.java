package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.network.Grid;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.UUID;

import static com.circulation.circulation_networks.api.IEnergyHandler.EnergyType.*;
import static com.circulation.circulation_networks.manager.MachineFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class EnergyAliasTest {
    private static final HandlerBindingPolicy MAPPED = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.STATIC, HandlerBindingPolicy.RoleScope.ENDPOINT_DYNAMIC,
        HandlerBindingPolicy.MappingScope.SHARED_BACKEND, HandlerBindingPolicy.PairMatching.NONE);

    @AfterEach void stop() { INDEX.onServerStop(); }

    @Test void onePhysicalJobCoversAllAliasesAndAnyUnqualifiedAliasRestrictsTheEntireAccount() {
        INDEX.useWorkers(new EnergyWorkers(3, 8, 1, 1, 32, 1));
        UUID channel = UUID.randomUUID();
        Grid first = channelGrid(channel), second = channelGrid(channel);
        MachineFixture backend = new MachineFixture(0, SEND, false);
        MappedEnergyHandlerProvider provider = new MappedEnergyHandlerProvider() {
            public IEnergyHandler resolveRuntime(IEnergyHandler h, long epoch) { throw new AssertionError(); }
            public IEnergyHandler acquireSharedBackend(IEnergyHandler h) { return backend; }
            public void releaseSharedBackend(IEnergyHandler h, IEnergyHandler b) { assertSame(backend, b); }
        };
        MachineFixture a = new MachineFixture(1, SEND, true);
        MachineFixture b = new MachineFixture(2, SEND, false);
        a.policy = b.policy = MAPPED;
        a.binding = INDEX.bindBlockEntity(a, a, provider);
        a.slot = a.join(first, a.binding.account(), 0);
        b.binding = INDEX.bindBlockEntity(b, b, provider);
        b.slot = b.join(second, b.binding.account(), 1);
        assertSame(a.binding.account(), b.binding.account());
        assertFalse(a.binding.account().parallelSafe());
        MachineFixture receiver = new MachineFixture(3, RECEIVE, true).attach(second, 0);
        receiver.budget = 1000;
        for (int i = 0; i < 32; ++i) new MachineFixture(10 + i, SEND, true).attach(first, -1);
        tick(1);
        assertEquals(1, backend.begins);
        assertEquals(1, backend.queries);
        assertEquals(100, backend.sent);
        assertFalse(backend.workerBegin || backend.workerQuery);
        b.slot.detachGrid();
        assertTrue(INDEX.unbindBlockEntity(b));
        assertTrue(a.binding.account().parallelSafe());
    }

    @Test void fullyQualifiedAliasesAreSampledOnceAcrossManyMemberships() {
        INDEX.useWorkers(new EnergyWorkers(4, 8, 1, 1, 8, 1));
        UUID channel = UUID.randomUUID();
        Grid first = channelGrid(channel);
        MachineFixture sender = new MachineFixture(1, SEND, true).attach(first, 0);
        for (int i = 0; i < 30; ++i) sender.join(channelGrid(channel), sender.binding.account(), 0);
        MachineFixture receiver = new MachineFixture(2, RECEIVE, true).attach(first, 0);
        receiver.budget = 2000;
        tick(1);
        assertEquals(1, sender.queries);
        assertEquals(1, sender.numericCalls);
        assertEquals(100, sender.sent);
        assertEquals(100, receiver.received);
    }

    @Test void changingMultiplicityOnlyStampsAccountsThatCanRecurInAWindow() {
        var pool = new EnergyWorkers(3, 4, 1, 1, 8, 1);
        INDEX.useWorkers(pool);
        UUID id = UUID.randomUUID();
        Grid a = channelGrid(id), b = channelGrid(id);
        var machines = new MachineFixture[4];
        for (int i = 0; i < machines.length; ++i) {
            var m = machines[i] = new MachineFixture(i, i < 2 ? SEND : RECEIVE, true);
            m.policy = HandlerBindingPolicy.DEFAULT;
            m.attach(a, 0);
        }
        var source = machines[0].binding.account();
        var target = machines[2].binding.account();
        tick(1);
        assertEquals(0, source.queuedPhase);
        assertEquals(0, target.queuedPhase);
        var otherSource = machines[0].join(b, source, 1);
        var otherTarget = machines[2].join(b, target, 1);
        tick(2);
        long sourcePhase = source.queuedPhase, targetPhase = target.queuedPhase;
        assertNotEquals(0, sourcePhase);
        assertNotEquals(0, targetPhase);
        otherSource.detachGrid();
        otherTarget.detachGrid();
        tick(3);
        assertEquals(sourcePhase, source.queuedPhase);
        assertEquals(targetPhase, target.queuedPhase);
        assertEquals(12, pool.jobs());
        for (var machine : machines) {
            assertEquals(3, machine.queries);
            assertEquals(300, machine.sent + machine.received);
        }
    }

    @Test void invalidationDuringAReadOnlyLimitQueryPreventsActualExtraction() {
        INDEX.useWorkers(new EnergyWorkers(2, 4, 1, 1, 8, 1));
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture source = new MachineFixture(1, SEND, true).attach(grid, 0);
        MachineFixture fallback = new MachineFixture(2, SEND, true).attach(grid, -1);
        MachineFixture load = new MachineFixture(3, RECEIVE, false).attach(grid, 0);
        source.onSample = () -> source.sink.invalidate();
        tick(1);
        assertEquals(0, source.sent);
        assertEquals(100, fallback.sent);
        assertEquals(100, load.received);
        assertEquals(1, source.unbinds);
    }

    @Test void aDirectDeferredReceiverRefundsTheTailBeforeSettlingEitherSource() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture first = new MachineFixture(1, SEND, false).attach(grid, 3);
        MachineFixture last = new MachineFixture(2, SEND, false).attach(grid, 0);
        DirectReceiver deferred = new DirectReceiver();
        deferred.attach(grid, 0);
        deferred.budget = 180;
        tick(1);
        assertEquals(100, first.sent);
        assertEquals(80, last.sent);
        assertEquals(1, deferred.ends);
        assertFalse(first.binding.account().hasReservedExtract());
        assertTrue(last.binding.account().hasReservedExtract());
        assertEquals(1, deferred.drains);
        deferred.slot.detachGrid();
        first.slot.detachGrid();
        MachineFixture load = new MachineFixture(4, RECEIVE, false).attach(grid, 0);
        load.budget = 60;
        tick(2);
        assertEquals(80, last.sent);
        assertEquals(60, load.received);
        assertFalse(last.binding.account().hasReservedExtract());
    }

    @Test void replayedEscrowUsesDeferredSettlementAndOnlyRefillsTheMissingBalance() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture first = new MachineFixture(1, SEND, false).attach(grid, 1);
        MachineFixture second = new MachineFixture(2, SEND, false).attach(grid, 0);
        MachineFixture prime = new MachineFixture(4, RECEIVE, false).attach(grid, 1);
        prime.reject = true;
        int[] calls = {0};
        DirectReceiver receiver = new DirectReceiver() {
            @Override public int receiveInt(int n, HubMetadata metadata) {
                requireServer();
                assertEquals(100, n);
                ++calls[0];
                return super.receiveInt(n, metadata);
            }
        };
        receiver.attach(grid, 0);
        tick(1);
        assertEquals(1, calls[0]);
        assertEquals(1, prime.refused);
        assertEquals(1, receiver.drains);
        assertEquals(60, first.binding.account().reservedAmount().longValueExact());
        assertFalse(second.binding.account().hasReservedExtract());
        assertEquals(0, second.sent);
        tick(2);
        assertEquals(2, calls[0]);
        assertEquals(2, prime.refused);
        assertEquals(2, receiver.drains);
        assertEquals(140, first.sent);
        assertFalse(first.binding.account().hasReservedExtract());
        assertEquals(0, second.sent);
        assertFalse(second.binding.account().hasReservedExtract());
        assertEquals(2, first.queries);
        assertEquals(0, second.queries);
    }

    @Test void rebindPreservesEscrowWithoutDrawingAgain() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture sender = new MachineFixture(1, SEND, true).attach(grid, 0);
        MachineFixture load = new MachineFixture(2, RECEIVE, false).attach(grid, 0);
        load.reject = true;
        tick(1);
        EnergyAccount original = sender.binding.account();
        assertTrue(original.hasReservedExtract());
        sender.sink.invalidate();
        load.reject = false;
        tick(2);
        assertSame(original, sender.binding.account());
        assertEquals(2, sender.binds);
        assertEquals(100, sender.sent);
        assertEquals(100, load.received);
        assertEquals(0, sender.received);
    }

    @Test void removalRefundsBeforeUnbindingAndRateLimitedRefundDoesNotSpin() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture source = new MachineFixture(1, SEND, false) {
            public int receiveInt(int n, HubMetadata m) {
                assertEquals(0, unbinds);
                return super.receiveInt(Math.min(25, n), m);
            }
        }.attach(grid, 0);
        MachineFixture target = new MachineFixture(2, RECEIVE, false).attach(grid, 0);
        target.reject = true;
        tick(1);
        source.slot.detachGrid();
        INDEX.unbindBlockEntity(source);
        assertEquals(25, source.received);
        assertEquals(0, source.unbinds);
        tick(2);
        tick(3);
        assertEquals(100, source.received);
        assertEquals(1, source.unbinds);
    }

    private static class DirectReceiver extends MachineFixture implements DeferredReceiveCommit {
        int drains;
        DirectReceiver() {
            super(3, RECEIVE, false);
            policy = HandlerBindingPolicy.of(HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK,
                HandlerBindingPolicy.RoleScope.FIXED, HandlerBindingPolicy.MappingScope.NONE,
                HandlerBindingPolicy.PairMatching.NONE);
        }
        public EnergyAmount drainRejectedReceive() {
            requireServer();
            return EnergyAmount.obtain(++drains == 1 ? 60 : 0);
        }
        public void rollbackPendingReceive(EnergyAmount amount) { throw new AssertionError(); }
    }

    @Test void transientRebindFailureCannotDropOrDuplicateTheExistingEscrow() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture source = new MachineFixture(4, SEND, true) {
            @Override public void bindBlockEntity(net.minecraft.tileentity.TileEntity tile,
                                                  com.circulation.circulation_networks.api.HandlerInvalidationSink sink) {
                super.bindBlockEntity(tile, sink);
                if (binds == 2) throw new IllegalStateException("capability is not ready");
            }
            @Override public int receiveInt(int amount, HubMetadata metadata) {
                throw new AssertionError("a transient bind failure must preserve the escrow");
            }
        }.attach(grid, 0);
        MachineFixture target = new MachineFixture(5, RECEIVE, false).attach(grid, 0);
        target.reject = true;
        tick(1);
        EnergyAccount original = source.binding.account();
        target.reject = false;
        source.sink.invalidate();
        tick(2);
        assertFalse(source.binding.isActive());
        assertEquals(0, target.received);
        assertTrue(original.hasReservedExtract());
        tick(3);
        tick(4);
        assertSame(original, source.binding.account());
        assertEquals(100, source.sent);
        assertEquals(100, target.received);
    }

    @Test void removingFirstOrMiddleAliasUpdatesTheMovedEndpointIndex() {
        MachineFixture backend = new MachineFixture(0, SEND, true);
        int[] releases = new int[1];
        MappedEnergyHandlerProvider provider = new MappedEnergyHandlerProvider() {
            public IEnergyHandler resolveRuntime(IEnergyHandler h, long epoch) { throw new AssertionError(); }
            public IEnergyHandler acquireSharedBackend(IEnergyHandler h) { return backend; }
            public void releaseSharedBackend(IEnergyHandler h, IEnergyHandler b) { ++releases[0]; }
        };
        MachineFixture[] aliases = new MachineFixture[5];
        for (int i = 0; i < aliases.length; ++i) {
            MachineFixture endpoint = new MachineFixture(1 + i, SEND, i != 2);
            endpoint.policy = MAPPED;
            endpoint.binding = INDEX.bindBlockEntity(endpoint, endpoint, provider);
            aliases[i] = endpoint;
        }
        EnergyAccount account = aliases[0].binding.account();
        assertFalse(account.parallelSafe());
        for (int i : new int[]{0, 2, 4, 3, 1}) {
            assertTrue(INDEX.unbindBlockEntity(aliases[i]));
            if (i == 2) assertTrue(account.parallelSafe());
        }
        assertEquals(5, releases[0]);
        assertEquals(0, account.references);
    }

    @Test void invalidFeedbackQuarantinesOnlyItsBackendAndReleasesUnconfirmedSources() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture source = new MachineFixture(1, SEND, true).attach(grid, 0);
        MachineFixture invalid = new DirectReceiver() {
            @Override public EnergyAmount drainRejectedReceive() { return EnergyAmount.obtain(101L); }
        }.attach(grid, 1);
        tick(1);
        assertFalse(invalid.binding.isActive());
        assertTrue(source.binding.account().hasReservedExtract());
        invalid.slot.detachGrid();
        MachineFixture next = new MachineFixture(2, RECEIVE, false).attach(grid, 0);
        tick(2);
        assertEquals(100, next.received);
        assertEquals(100, source.sent);
        assertFalse(source.binding.account().hasReservedExtract());
    }

    @Test void oversizedResponsesDoNotAbortTheRestOfTheChannel() {
        UUID channel = UUID.randomUUID();
        Grid first = channelGrid(channel), second = channelGrid(channel);
        MachineFixture badSource = new MachineFixture(1, SEND, false) {
            @Override public int extractInt(int n, HubMetadata ignored) { return n + 1; }
        }.attach(first, 1);
        MachineFixture goodSource = new MachineFixture(2, SEND, false).attach(first, 0);
        MachineFixture badTarget = new MachineFixture(3, RECEIVE, false) {
            @Override public int receiveInt(int n, HubMetadata ignored) { return n + 1; }
        }.attach(second, 1);
        MachineFixture goodTarget = new MachineFixture(4, RECEIVE, false).attach(second, 0);
        tick(1);
        assertEquals(100, goodSource.sent);
        assertEquals(100, goodTarget.received);
        assertEquals(1, badSource.unbinds);
        assertEquals(1, badTarget.unbinds);
    }

    @Test void anOverReportedDeferredPaymentIsRolledBackBeforeTheNextReceiver() {
        for (var mode : EnergyNumericType.values()) {
            Grid grid = new Grid(UUID.randomUUID());
            MachineFixture source = new MachineFixture(1, SEND, true).attach(grid, 0);
            BigInteger huge = BigInteger.ONE.shiftLeft(71);
            var bad = new DirectReceiver() {
                BigInteger reverted;
                @Override public int receiveInt(int n, HubMetadata m) { return n + 1; }
                @Override public long receiveLong(long n, HubMetadata m) { return n + 1; }
                @Override public EnergyAmount receiveBig(EnergyAmount n, HubMetadata m) { return EnergyAmount.obtain(huge); }
                @Override public EnergyAmount drainRejectedReceive() { return EnergyAmount.obtain(0); }
                @Override public void rollbackPendingReceive(EnergyAmount amount) {
                    requireServer();
                    reverted = amount.asBigInteger();
                }
            };
            bad.mode = mode;
            bad.attach(grid, 3);
            MachineFixture good = new MachineFixture(2, RECEIVE, false).attach(grid, 1);
            tick(1);
            assertEquals(mode == EnergyNumericType.BIG
                ? huge : BigInteger.valueOf(101L), bad.reverted);
            assertEquals(100, source.sent);
            assertEquals(100, good.received);
            INDEX.onServerStop();
        }
    }
}
