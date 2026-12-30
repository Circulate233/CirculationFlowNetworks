package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.energy.handler.FEHandler;
import com.circulation.circulation_networks.network.Grid;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.circulation.circulation_networks.api.HandlerBindingPolicy.*;
import static com.circulation.circulation_networks.api.IEnergyHandler.EnergyType.*;
import static com.circulation.circulation_networks.manager.MachineFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class EnergyCleanTest {
    private static final HandlerBindingPolicy PAIRED = of(TickLifecycle.BEGIN_END_TICK,
        RoleScope.FIXED, MappingScope.NONE, PairMatching.REQUIRED);
    private static final HandlerBindingPolicy MAPPED = of(TickLifecycle.STATIC,
        RoleScope.ENDPOINT_DYNAMIC, MappingScope.SHARED_BACKEND, PairMatching.NONE);

    private static class Manual extends MachineFixture {
        boolean clean;
        int checks, pairs;
        Runnable onCheck;

        Manual(int id, EnergyType role, boolean white) { super(id, role, white); }

        @Override public boolean isClean() {
            checkPreparation();
            ++checks;
            if (onCheck != null) onCheck.run();
            return clean;
        }

        @Override public boolean canExtract(IEnergyHandler target, HubMetadata metadata) {
            requireServer();
            ++pairs;
            return true;
        }
    }

    private static final class Lazy extends Manual implements IEnergyHandler.OnDemandCleanCheck {
        Lazy(int id, EnergyType role, boolean white) { super(id, role, white); }
    }

    @AfterEach void stop() { INDEX.onServerStop(); }

    @Test void defaultAndForgeHandlersRemainOnTheirOriginalPath() {
        var handler = new MachineFixture(1, SEND, false);
        var fe = new FEHandler();
        assertFalse(handler.isClean());
        assertFalse(fe.isClean());
        assertFalse(EnergyHandlerRuntime.hasCleanCheck(handler));
        assertFalse(EnergyHandlerRuntime.hasCleanCheck(fe));
        assertFalse(EnergyHandlerRuntime.hasCleanCheck(new FEHandler() {}));
        assertTrue(EnergyHandlerRuntime.hasCleanCheck(new FEHandler() {
            @Override public boolean isClean() { return true; }
        }));
        handler.policy = DEFAULT;
        Grid grid = new Grid(UUID.randomUUID());
        handler.attach(grid, 0);
        var consumer = new ForgeEnergyFixture(2, RECEIVE, false).attach(grid, 0);
        tick(1);
        assertEquals(0, handler.begins);
        assertEquals(100, consumer.received);
        assertEquals(0, consumer.simulations);
    }

    @Test void cleanBeforeBeginKeepsPriorityAndDoesNotStartEndPairProbeOrThrottle() {
        Grid grid = new Grid(UUID.randomUUID());
        var source = new Manual(1, SEND, false);
        source.policy = PAIRED;
        source.attach(grid, 10);
        var backup = new MachineFixture(2, SEND, false).attach(grid, 0);
        var target = new Manual(3, RECEIVE, false);
        target.policy = PAIRED;
        target.attach(grid, 0);
        var bucket = source.slot.bucket;
        source.clean = true;
        tick(1);
        assertEquals(100, backup.sent);
        assertEquals(0, source.begins + source.ends + source.queries + source.numericCalls + source.pairs);
        assertEquals(0, source.timer + source.stage);
        assertSame(bucket, source.slot.bucket);
        source.clean = false;
        target.clean = true;
        tick(2);
        assertEquals(100, target.received);
        assertEquals(1, target.begins);
        assertEquals(1, target.ends);
        assertEquals(1, target.queries);
        target.clean = false;
        tick(3);
        assertEquals(3, source.checks);
        assertEquals(3, target.checks);
        assertEquals(2, source.begins);
        assertEquals(source.begins, source.ends);
        assertEquals(1, source.pairs);
        assertEquals(1, source.binds);
        assertEquals(100, source.sent);
        assertEquals(100, backup.sent);
        assertEquals(200, target.received);
    }

    @Test void staticManualFlagIsReadOnceAndFreezesAcrossGridsAndMidRoundChanges() {
        UUID id = UUID.randomUUID();
        Grid grid = channelGrid(id);
        var source = new Manual(1, SEND, true);
        source.policy = DEFAULT;
        source.attach(grid, 3);
        for (int i = 0; i < 16; ++i) source.join(channelGrid(id), source.binding.account(), 2);
        var target = new MachineFixture(2, RECEIVE, false).attach(grid, 0);
        source.clean = true;
        INDEX.beginServerTick(1);
        source.clean = false;
        try { EnergyScheduler.INSTANCE.route(1); }
        finally {
            EnergyScheduler.INSTANCE.endRouting(1);
            INDEX.endServerTick(1);
        }
        assertEquals(0, source.numericCalls + source.queries + source.begins + source.ends);
        assertEquals(0, target.received);
        assertEquals(1, source.checks);
        tick(2);
        assertEquals(2, source.checks);
        assertEquals(0, source.begins + source.ends);
        assertEquals(100, target.received);
    }

    @Test void explicitSkipHoldsRefusedEnergyUntilAnEligibleTick() {
        Grid grid = new Grid(UUID.randomUUID());
        var source = new Manual(1, SEND, false);
        source.attach(grid, 1);
        var receiver = new MachineFixture(2, RECEIVE, false).attach(grid, 0);
        receiver.reject = true;
        tick(1);
        var account = source.binding.account();
        assertEquals(100, account.reservedLimit());
        source.clean = true;
        receiver.reject = false;
        tick(2);
        assertEquals(100, account.reservedLimit());
        assertEquals(0, receiver.received);
        assertEquals(1, source.queries);
        assertEquals(1, source.numericCalls);
        source.clean = false;
        tick(3);
        assertEquals(0, account.reservedLimit());
        assertEquals(100, receiver.received);
        assertEquals(100, source.sent);
        assertEquals(1, source.queries, "exact replay at the final receiver needs no fresh output");
    }

    @Test void exactReplayWithMoreDemandStillUsesTheSameSourceBeforeALowerPriorityOne() {
        Grid grid = new Grid(UUID.randomUUID());
        var source = new Manual(1, SEND, false);
        source.attach(grid, 2);
        var backup = new MachineFixture(2, SEND, false).attach(grid, 1);
        var receiver = new MachineFixture(3, RECEIVE, false).attach(grid, 5);
        receiver.reject = true;
        tick(1);
        assertEquals(100, source.binding.account().reservedLimit());
        receiver.reject = false;
        var second = new MachineFixture(4, RECEIVE, false).attach(grid, 0);
        tick(2);
        assertEquals(100, receiver.received);
        assertEquals(100, second.received);
        assertEquals(200, source.sent);
        assertEquals(0, backup.sent);
        assertEquals(0, backup.queries);
        assertEquals(2, source.queries);
    }

    @Test void lazyChecksCannotStrandAWithdrawnBalanceOrPollUnvisitedMachines() {
        Grid grid = new Grid(UUID.randomUUID());
        var source = new Lazy(1, SEND, false);
        source.attach(grid, 1);
        var tail = new Lazy(2, SEND, false);
        tail.attach(grid, 0);
        var target = new Lazy(3, RECEIVE, false);
        target.attach(grid, 0);
        target.reject = true;
        tick(1);
        assertEquals(100, source.binding.account().reservedLimit());
        source.clean = true;
        target.reject = false;
        tick(2);
        assertEquals(1, source.checks);
        assertEquals(0, tail.checks);
        assertEquals(100, target.received);
        tick(3);
        assertEquals(100, source.sent);
        assertEquals(100, tail.sent);
        assertEquals(2, source.checks);
        assertEquals(1, tail.checks);
        assertEquals(3, target.checks);
    }

    @Test void aliasesMaySkipIndividuallyOrTogetherAndTheBackendIsCheckedOnce() {
        Grid grid = new Grid(UUID.randomUUID());
        var backend = new Manual(0, SEND, false);
        backend.policy = PAIRED;
        var provider = new MappedEnergyHandlerProvider() {
            public IEnergyHandler resolveRuntime(IEnergyHandler h, long epoch) { throw new AssertionError(); }
            public IEnergyHandler acquireSharedBackend(IEnergyHandler h) { return backend; }
            public void releaseSharedBackend(IEnergyHandler h, IEnergyHandler b) { assertSame(backend, b); }
        };
        var a = new Manual(1, SEND, false);
        var b = new Manual(2, SEND, false);
        for (Manual endpoint : new Manual[]{a, b}) {
            endpoint.policy = MAPPED;
            endpoint.binding = INDEX.bindBlockEntity(endpoint, endpoint, provider);
            endpoint.slot = endpoint.join(grid, endpoint.binding.account(), endpoint == a ? 10 : 0);
        }
        var middle = new MachineFixture(3, SEND, false).attach(grid, 5);
        var target = new MachineFixture(4, RECEIVE, false).attach(grid, 0);
        target.budget = 150;
        a.clean = true;
        tick(1);
        assertEquals(100, middle.sent);
        assertEquals(50, backend.sent);
        b.clean = true;
        tick(2);
        assertEquals(1, backend.checks);
        assertEquals(50, backend.sent);
        a.clean = b.clean = false;
        backend.clean = true;
        tick(3);
        assertEquals(2, backend.checks);
        assertEquals(1, backend.begins);
        assertEquals(1, backend.ends);
        assertEquals(1, backend.queries);
        assertEquals(350, target.received);
        backend.clean = false;
        tick(4);
        assertEquals(3, backend.checks);
        assertEquals(2, backend.begins);
        assertEquals(2, backend.ends);
        assertEquals(150, backend.sent);
        assertEquals(500, target.received);
        assertEquals(4, a.checks);
        assertEquals(4, b.checks);
    }

    @Test void workerBarriersPublishBothOptOutModesAndTheyReopenOncePerTick() {
        INDEX.useWorkers(new EnergyWorkers(3, 4, 1, 1, 64, 1));
        UUID channel = UUID.randomUUID();
        Grid grid = channelGrid(channel);
        Manual[] sources = new Manual[240];
        for (int i = 0; i < sources.length; ++i) {
            boolean white = i % 3 != 1;
            Manual source = sources[i] = i % 2 == 0 ? new Manual(i, SEND, white) : new Lazy(i, SEND, white);
            source.attach(grid, 1);
            source.join(channelGrid(channel), source.binding.account(), 0);
        }
        var target = new MachineFixture(250, RECEIVE, false).attach(grid, 0);
        target.budget = 1_000_000;
        for (int round = 1; round <= 16; ++round) {
            for (int i = 0; i < sources.length; ++i) sources[i].clean = (i + round) % 4 < 2;
            tick(round);
            assertEquals(12_000L * round, target.received);
            for (Manual source : sources) {
                assertEquals(round, source.checks);
                assertEquals(0, source.timer + source.stage);
            }
        }
        for (Manual source : sources) {
            assertEquals(800, source.sent);
            assertEquals(8, source.numericCalls);
            assertEquals(8, source.queries);
            assertEquals(source instanceof Lazy ? 16 : 8, source.begins);
        }
    }

    @Test void lookaheadLearnsTheEligibleSizeWithoutCachingTheCleanDecision() {
        var pool = new EnergyWorkers(-1, 5, 16, 4, 128, 1);
        INDEX.useWorkers(pool);
        Grid grid = new Grid(UUID.randomUUID());
        var source = new MachineFixture(200, SEND, false).attach(grid, 0);
        source.budget = 12_800;
        Manual[] receivers = new Manual[128];
        for (int i = 0; i < receivers.length; ++i) {
            Manual target = receivers[i] = new Manual(i, RECEIVE, true);
            target.clean = i >= 64;
            target.attach(grid, 0);
        }
        tick(1);
        assertEquals(6_400, source.sent);
        var queue = grid.getParticipantIndex().receive();
        assertEquals(64, queue.receiveWindowJobs);
        var serial = new EnergyWorkers.Timing();
        serial.record(64, 10_000_000_000L);
        serial.record(64, 1_000_000_000L);
        queue.sampleCosts(false)[Integer.numberOfLeadingZeros(64)] = serial;
        for (Manual target : receivers) target.clean = false;
        for (int epoch = 2; epoch <= 5; ++epoch) {
            tick(epoch);
            assertEquals(6_400 + 12_800L * (epoch - 1), source.sent);
            assertEquals(Math.min(3, epoch - 1), pool.lazyWindows());
        }
        assertEquals(128, queue.receiveWindowJobs);
        for (Manual target : receivers) assertEquals(5, target.checks);
        receivers[0].slot.updatePriority(1);
        assertEquals(0, queue.receiveWindowJobs);
    }

    @Test void realMekCapacityAndRefusalStayDistinctInAMixedFeChannel() {
        INDEX.useWorkers(new EnergyWorkers(3, 4, 1, 1, 32, 1));
        UUID channel = UUID.randomUUID();
        var source = new ForgeEnergyFixture(1, SEND, true).attach(channelGrid(channel), 0);
        Grid grid = channelGrid(channel);
        var intermittent = new MekSinkFixture(2, true).attach(grid, 10);
        var refusing = new MekSinkFixture(3, false).attach(grid, 5);
        var fallback = new ForgeEnergyFixture(4, RECEIVE, true).attach(grid, 0);
        refusing.reject = true;
        for (int epoch = 1; epoch <= 40; ++epoch) {
            intermittent.budget = (epoch & 1) == 0 ? 40 : 0;
            tick(epoch);
            assertEquals(40L * (epoch / 2), intermittent.received);
            assertEquals(0, intermittent.timer + intermittent.stage + intermittent.refused);
            assertEquals(epoch, refusing.refused);
            assertEquals(epoch, intermittent.queries);
            assertEquals(epoch, intermittent.capacityReads);
            assertEquals(epoch, refusing.queries);
            assertEquals(epoch, refusing.capacityReads);
            assertEquals(100L * epoch, source.sent);
            assertEquals(source.sent, intermittent.received + fallback.received);
            assertEquals(0, source.binding.account().reservedLimit());
        }
        refusing.reject = false;
        tick(41);
        assertEquals(60, refusing.received);
        assertEquals(40, refusing.refused);
        assertEquals(0, source.simulations + fallback.simulations);
        assertEquals(source.sent, intermittent.received + fallback.received + refusing.received);
    }

    @Test void checkFailureSkipsOneRoundAndCleanCannotSuppressInvalidation() {
        Grid grid = new Grid(UUID.randomUUID());
        var source = new Manual(1, SEND, false);
        source.attach(grid, 0);
        var sink = new MachineFixture(2, RECEIVE, false).attach(grid, 0);
        source.onCheck = () -> { throw new IllegalStateException("check unavailable"); };
        tick(1);
        assertEquals(0, source.numericCalls + source.begins + source.timer);
        source.onCheck = null;
        sink.reject = true;
        tick(2);
        var previous = source.binding.account();
        assertEquals(100, previous.reservedLimit());
        sink.reject = false;
        source.onCheck = () -> source.sink.invalidate();
        source.clean = true;
        tick(3);
        assertEquals(1, source.unbinds);
        assertEquals(0, sink.received);
        assertEquals(100, previous.reservedLimit());
        source.clean = false;
        source.onCheck = null;
        tick(4);
        assertEquals(2, source.binds);
        assertSame(previous, source.binding.account());
        assertEquals(100, source.sent);
        assertEquals(100, sink.received);
    }

    @Test void invalidationInsideALazyCheckCancelsTheSubsequentNumericRead() {
        INDEX.useWorkers(new EnergyWorkers(3, 4, 1, 1, 32, 1));
        Grid grid = new Grid(UUID.randomUUID());
        var first = new Lazy(1, SEND, true);
        first.attach(grid, 1);
        first.onCheck = first.sink::invalidate;
        var spare = new MachineFixture(2, SEND, true).attach(grid, 0);
        var target = new MachineFixture(3, RECEIVE, false).attach(grid, 0);
        tick(1);
        assertEquals(1, first.checks);
        assertEquals(0, first.numericCalls + first.queries + first.sent);
        assertEquals(1, first.unbinds);
        assertEquals(100, spare.sent);
        assertEquals(100, target.received);
    }

    @Test void staticSharedBackendUsesNoBeginEndCallbacksAndCanWakeAfterManyEmptyRounds() {
        Grid grid = new Grid(UUID.randomUUID());
        var backend = new Manual(0, RECEIVE, true);
        backend.policy = DEFAULT;
        var provider = new MappedEnergyHandlerProvider() {
            public IEnergyHandler resolveRuntime(IEnergyHandler h, long epoch) { throw new AssertionError(); }
            public IEnergyHandler acquireSharedBackend(IEnergyHandler h) { return backend; }
            public void releaseSharedBackend(IEnergyHandler h, IEnergyHandler b) { assertSame(backend, b); }
        };
        for (int i = 0; i < 3; ++i) {
            var endpoint = new MachineFixture(i + 1, RECEIVE, true);
            endpoint.policy = MAPPED;
            endpoint.binding = INDEX.bindBlockEntity(endpoint, endpoint, provider);
            endpoint.slot = endpoint.join(grid, endpoint.binding.account(), 0);
        }
        var source = new MachineFixture(5, SEND, true).attach(grid, 0);
        backend.clean = true;
        for (int i = 1; i <= 80; ++i) tick(i);
        assertEquals(80, backend.checks);
        assertEquals(0, backend.queries + backend.numericCalls);
        assertEquals(0, source.sent);
        backend.clean = false;
        tick(81);
        assertEquals(81, backend.checks);
        assertEquals(1, backend.queries);
        assertEquals(0, backend.begins + backend.ends);
        assertEquals(100, backend.received);
    }

    @Test void closedRoundAllowsOnlySettledReadsAndCannotBeReactivated() {
        Grid grid = new Grid(UUID.randomUUID());
        var source = new MachineFixture(1, SEND, false).attach(grid, 0);
        var target = new MachineFixture(2, RECEIVE, false).attach(grid, 0);
        target.budget = 150;
        var from = source.binding.account();
        var to = target.binding.account();
        tick(1);
        assertTrue(from.isSettled(1));
        assertTrue(to.isSettled(1));
        assertFalse(from.isActive(1));
        assertTrue(to.hasRemainingReceive(1, null));
        assertThrows(IllegalStateException.class, () -> from.activate(1));
        assertThrows(IllegalStateException.class, () -> from.offer(1, 1, null));
        assertThrows(IllegalStateException.class, () -> to.demand(1, null));
        INDEX.beginServerTick(2);
        try {
            assertThrows(IllegalStateException.class, () -> from.activate(1));
            assertFalse(to.isActive(2));
            to.activate(2);
            assertTrue(to.isActive(2));
            assertFalse(to.isSettled(1));
            assertThrows(IllegalStateException.class, () -> to.hasRemainingReceive(1, null));
            assertEquals(150, to.demand(2, null).limit());
        } finally {
            INDEX.endServerTick(2);
        }
        assertEquals(100, source.sent);
        assertEquals(100, target.received);
        assertEquals(2, target.queries);
    }

    @Test void reversingTwoSingleDirectionAccountsPreservesTheirHeldBalanceAndPriority() {
        INDEX.useWorkers(new EnergyWorkers(2, 3, 1, 1, 8, 1));
        Grid grid = new Grid(UUID.randomUUID());
        var first = new MachineFixture(1, SEND, true).attach(grid, 10);
        var second = new MachineFixture(2, RECEIVE, true).attach(grid, 5);
        var backup = new MachineFixture(3, SEND, false).attach(grid, 0);
        var a = first.binding.account();
        var b = second.binding.account();
        second.reject = true;
        tick(1);
        assertEquals(100, a.reservedLimit());
        second.reject = false;
        first.slot.configure(grid, a, first.policy, null, grid.getInteraction(), RECEIVE, 10,
            EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        second.slot.configure(grid, b, second.policy, null, grid.getInteraction(), SEND, 5,
            EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        tick(2);
        assertEquals(100, second.sent);
        assertEquals(100, first.received);
        assertEquals(100, a.reservedLimit());
        first.slot.configure(grid, a, first.policy, null, grid.getInteraction(), SEND, 10,
            EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        second.slot.configure(grid, b, second.policy, null, grid.getInteraction(), RECEIVE, 5,
            EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        tick(3);
        assertEquals(100, first.sent);
        assertEquals(100, second.received);
        assertEquals(0, a.reservedLimit() + b.reservedLimit());
        assertEquals(0, backup.sent + backup.queries);
        assertEquals(2, first.queries);
        assertEquals(3, second.queries);
    }

    @Test void previousCleanRunCannotPredictNewDemandOrReadPastAnExhaustedSource() {
        Grid grid = new Grid(UUID.randomUUID());
        var source = new MachineFixture(0, SEND, false).attach(grid, 0);
        var targets = new Lazy[128];
        var seen = new IntArrayList();
        for (int i = 0; i < targets.length; ++i) {
            var target = targets[i] = new Lazy(1 + i, RECEIVE, false);
            target.clean = true;
            target.attach(grid, i < 96 ? 1 : 0);
            int row = i;
            target.onCheck = () -> seen.add(row);
        }
        tick(1);
        assertEquals(targets.length, seen.size());
        assertEquals(0, source.sent);

        // Change two later inputs while inside the run. Only the first
        // can be reached this round. A throttled neighbour must also be skipped.
        seen.clear();
        targets[40].onCheck = () -> {
            seen.add(40);
            targets[47].timer = 1;
            targets[48].clean = targets[49].clean = false;
        };
        tick(2);
        assertEquals(48, seen.size());
        for (int i = 0; i < 47; ++i) assertEquals(i, seen.getInt(i));
        assertEquals(48, seen.getInt(47));
        assertEquals(100, targets[48].received);
        assertEquals(100, source.sent);
        assertEquals(1, targets[47].checks);
        for (int i = 49; i < targets.length; ++i) {
            assertEquals(1, targets[i].checks);
            assertEquals(0, targets[i].queries + targets[i].numericCalls);
        }

        targets[40].onCheck = () -> seen.add(40);
        targets[47].timer = 0;
        targets[48].clean = true;
        seen.clear();
        tick(3);
        assertEquals(50, seen.size());
        for (int i = 0; i < 50; ++i) assertEquals(i, seen.getInt(i));
        assertEquals(100, targets[49].received);
        assertEquals(200, source.sent);
    }

    @Test void emptyOutputRunCanWakeInsideTheSameTickAndLeaveTheTailUntouched() {
        Grid grid = new Grid(UUID.randomUUID());
        var sources = new MekSourceFixture[128];
        for (int i = 0; i < sources.length; ++i) {
            sources[i] = new MekSourceFixture(i, false).attach(grid, 0);
            sources[i].budget = 0;
        }
        var target = new MachineFixture(200, RECEIVE, false).attach(grid, 0);
        tick(1);
        assertEquals(0, target.queries);
        sources[40].onSample = () -> sources[48].budget = 100;
        tick(2);
        assertEquals(100, target.received);
        assertEquals(100, sources[48].sent);
        for (int i = 0; i < sources.length; ++i) {
            assertEquals(i <= 48 ? 2 : 1, sources[i].queries);
            assertEquals(i == 48 ? 1 : 0, sources[i].capacityReads);
            assertEquals(0, sources[i].timer + sources[i].stage);
        }
        sources[40].onSample = null;
        sources[48].budget = 0;
        sources[127].budget = 100;
        tick(3);
        assertEquals(100, sources[127].sent);
        assertEquals(200, target.received);
    }

    @Test void fullMekQueueReopensAtItsTailUsingTheExactHeldWithdrawal() {
        INDEX.useWorkers(new EnergyWorkers(3, 4, 8, 4, 32, 1));
        UUID channel = UUID.randomUUID();
        var source = new ForgeEnergyFixture(1, SEND, true).attach(channelGrid(channel), 0);
        var targets = new MekSinkFixture[192];
        Grid grid = channelGrid(channel);
        for (int i = 0; i < targets.length; ++i) {
            var target = targets[i] = new MekSinkFixture(2 + i, i % 3 != 0).attach(grid, 0);
            target.budget = 0;
        }
        var first = targets[0];
        var last = targets[targets.length - 1];
        first.budget = 100;
        first.reject = true;
        tick(1);
        first.budget = 0;
        first.reject = false;
        for (int epoch = 2; epoch <= 64; ++epoch) {
            tick(epoch);
            assertEquals(100, source.binding.account().reservedLimit());
            assertEquals(100, source.sent);
            assertEquals(0, last.received);
        }
        last.budget = 100;
        tick(65);
        assertEquals(100, last.received);
        assertEquals(0, source.binding.account().reservedLimit());
        assertEquals(100, source.sent);
        assertEquals(1, source.queries);
        assertEquals(0, source.simulations);
        for (var target : targets) {
            assertEquals(65, target.queries);
            assertEquals(65, target.capacityReads);
            assertEquals(0, target.stage + target.timer);
            assertEquals(target == first ? 1 : 0, target.refused);
            assertEquals(target == last ? 100 : 0, target.received);
        }
    }

    @Test void lazySharedBackendIsCheckedOnceAcrossPrefetchRoutingAndObservedGrids() {
        INDEX.useWorkers(new EnergyWorkers(2, 3, 1, 1, 4, 1));
        UUID channel = UUID.randomUUID();
        var source = new MachineFixture(15, SEND, false).attach(channelGrid(channel), 0);
        var backend = new Lazy(0, RECEIVE, true);
        backend.policy = DEFAULT;
        backend.budget = 200;
        var provider = new MappedEnergyHandlerProvider() {
            public IEnergyHandler resolveRuntime(IEnergyHandler h, long epoch) { throw new AssertionError(); }
            public IEnergyHandler acquireSharedBackend(IEnergyHandler h) { return backend; }
            public void releaseSharedBackend(IEnergyHandler h, IEnergyHandler b) { assertSame(backend, b); }
        };
        var endpoints = new MachineFixture[12];
        for (int i = 0; i < endpoints.length; ++i) {
            Grid grid = channelGrid(channel);
            var endpoint = endpoints[i] = new MachineFixture(1 + i, RECEIVE, true);
            endpoint.policy = MAPPED;
            endpoint.binding = INDEX.bindBlockEntity(endpoint, endpoint, provider);
            var account = endpoint.binding.account();
            endpoint.slot = endpoint.join(grid, account, i);
            endpoint.slot.configure(grid, account, MAPPED, null, grid.getInteraction(), RECEIVE, i,
                EnergyHandlerRuntime.FailureContext.UNKNOWN, "test");
        }
        var account = endpoints[0].binding.account();
        var observers = new Object2ObjectOpenHashMap<String, LongSet>();
        observers.put("test", new LongOpenHashSet(new long[]{0}));
        for (int epoch = 1; epoch <= 18; ++epoch) {
            backend.clean = epoch % 3 != 1;
            INDEX.beginServerTick(epoch);
            try {
                EnergyScheduler.INSTANCE.route(epoch);
                for (var endpoint : endpoints) assertTrue(endpoint.slot.prepareWarning(epoch, observers));
                assertEquals(backend.clean, account.clean());
                assertEquals(!backend.clean, account.available());
            } finally {
                EnergyScheduler.INSTANCE.endRouting(epoch);
                INDEX.endServerTick(epoch);
            }
            assertFalse(account.clean());
            assertTrue(account.isSettled(epoch));
            var warnings = new Object2ObjectOpenHashMap<String, LongSet>();
            for (var endpoint : endpoints) endpoint.slot.collectWarning(warnings, epoch, observers);
            assertEquals(backend.clean, warnings.isEmpty());
            assertEquals(!backend.clean, account.hasCachedWarning());
            assertEquals(epoch, backend.checks);
            assertEquals((epoch + 2) / 3, backend.queries);
            assertEquals(backend.queries, backend.numericCalls);
            assertEquals(backend.queries * 100L, backend.received);
            assertEquals(source.sent, backend.received);
        }
    }

    @Test void aCleanReceiverDropsItsOldWarningWithoutSamplingOrLosingItsRole() {
        Grid grid = new Grid(UUID.randomUUID());
        var target = new Manual(2, RECEIVE, false);
        target.attach(grid, 0);
        var account = target.binding.account();
        target.slot.configure(grid, account, target.policy, null, grid.getInteraction(), RECEIVE, 0,
            EnergyHandlerRuntime.FailureContext.UNKNOWN, "test");
        var observers = new Object2ObjectOpenHashMap<String, LongSet>();
        observers.put("test", new LongOpenHashSet(new long[]{0}));
        for (int round = 1; round <= 3; ++round) {
            target.clean = round == 2;
            INDEX.beginServerTick(round);
            try { target.slot.prepareWarning(round, observers); }
            finally { INDEX.endServerTick(round); }
            var warnings = new Object2ObjectOpenHashMap<String, LongSet>();
            target.slot.collectWarning(warnings, round, observers);
            assertEquals(target.clean, warnings.isEmpty());
            assertEquals(!target.clean, account.hasCachedWarning());
        }
        assertEquals(2, target.queries);
        assertEquals(2, target.numericCalls);
        assertEquals(0, target.stage);
    }
}
