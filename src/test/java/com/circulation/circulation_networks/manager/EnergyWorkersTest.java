package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.HandlerInvalidationSink;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.network.Grid;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.function.IntConsumer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReference;

import static com.circulation.circulation_networks.api.IEnergyHandler.EnergyType.*;
import static com.circulation.circulation_networks.manager.MachineFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class EnergyWorkersTest {
    private static void runItems(EnergyWorkers pool, int size, IntConsumer action, Runnable serverOnly) {
        pool.run(size, (from, to) -> {
            for (int i = from; i < to; ++i) action.accept(i);
        }, serverOnly);
    }

    @AfterEach void stop() { INDEX.onServerStop(); }

    @Test void feedbackPrefersSerialForLightWorkAndRecoversWhenTheLoadChangesBothWays() {
        var timing = new EnergyWorkers.Timing();
        int lightParallel = 0, heavySerial = 0, restoredParallel = 0;
        for (int i = 0; i < 1024; i++) {
            boolean worker = timing.useWorkers();
            if (worker) ++lightParallel;
            timing.record(256, worker ? 45_000 : 10_000);
        }
        assertTrue(lightParallel > 1 && lightParallel < 50, "occasional comparison without constant wakeups");
        for (int i = 0; i < 1024; i++) {
            boolean worker = timing.useWorkers();
            if (!worker) ++heavySerial;
            timing.record(256, worker ? 100_000 : 700_000);
            if (i == 3) assertTrue(timing.useWorkers());
        }
        assertTrue(heavySerial < 50);
        for (int i = 0; i < 256; i++) {
            boolean worker = timing.useWorkers();
            if (worker) ++restoredParallel;
            timing.record(256, worker ? 40_000 : 10_000);
            if (i == 3) assertFalse(timing.useWorkers());
        }
        assertTrue(restoredParallel < 20);
    }

    @Test void automaticLookaheadPaysForWindowSetupBeforeDispatchingLightQueries() {
        var timing = new EnergyWorkers.Timing();
        // Parallel lookup alone wins 30 vs. 50 microseconds, but building
        // the window takes 80 microseconds, most of which lazy reads avoid.
        timing.record(256, 30_000, 80_000);
        timing.record(256, 50_000, 80_000);
        assertFalse(timing.useWorkers());
        int workers = 0, lazy = 0;
        for (int i = 0; i < 512; ++i) {
            if (timing.allowLazyWindow()) { ++lazy; continue; }
            boolean dispatch = timing.useWorkers();
            if (dispatch) ++workers;
            timing.record(256, dispatch ? 30_000 : 50_000, 80_000);
        }
        assertTrue(workers > 0 && workers < 32);
        assertTrue(lazy > 300);
        for (int i = 0; i < 12; ++i) {
            if (timing.allowLazyWindow()) continue;
            timing.record(256, timing.useWorkers() ? 100_000 : 700_000, 80_000);
        }
        assertTrue(timing.useWorkers());
        // Lifecycle work always visits the full list. It has no avoidable setup.
        var lifecycle = new EnergyWorkers.Timing();
        lifecycle.record(256, 30_000);
        lifecycle.record(256, 50_000);
        assertTrue(lifecycle.useWorkers());
    }

    @Test void isolatedTimingSpikeDoesNotChangeTheDecisionAndTiesFavourSerial() {
        var timing = new EnergyWorkers.Timing();
        assertTrue(timing.useWorkers());
        timing.record(500, 10_000);
        assertFalse(timing.useWorkers());
        timing.record(500, 10_000);
        assertFalse(timing.useWorkers());
        timing.record(500, 5_000_000L);
        assertFalse(timing.useWorkers());
        timing.record(500, 10_000);
        assertFalse(timing.useWorkers());
        for (int i = 0; i < 128; ++i) {
            boolean wasParallel = timing.useWorkers();
            timing.record(500, wasParallel ? 9_800 : 10_000);
            if (wasParallel) assertFalse(timing.useWorkers(), "a marginal gain should not keep workers active");
        }
    }

    @Test void serialSelectionUsesNoDispatchAndRetainsPrivateOwnershipAndExceptionCleanup() {
        try (var pool = new EnergyWorkers(-1, 5, 4, 4, 64, 1)) {
            Thread owner = Thread.currentThread();
            var count = new AtomicIntegerArray(17);
            AtomicInteger step = new AtomicInteger();
            runItems(pool, 17, i -> {}, () -> assertSame(owner, Thread.currentThread()));
            long wakes = pool.invitations();
            assertTrue(wakes > 0);
            assertThrows(IllegalStateException.class, () -> runItems(pool, 17, i -> {
                assertSame(owner, Thread.currentThread());
                assertEquals(1, step.get());
                throw new IllegalStateException("timed callback failed");
            }, step::incrementAndGet));
            assertEquals(wakes, pool.invitations());
            // A failed phase cannot teach a bogus zero cost or leave a dispatch behind.
            runItems(pool, 17, i -> {
                assertSame(owner, Thread.currentThread());
                assertEquals(2, step.get());
                assertEquals(1, count.incrementAndGet(i));
            }, step::incrementAndGet);
            assertEquals(wakes, pool.invitations());
            assertEquals(1, pool.serialPhases());
            for (int i = 0; i < 17; ++i) assertEquals(1, count.get(i));
            runItems(pool, 17, i -> {}, null);
            assertTrue(pool.invitations() > wakes, "the private lane must have its own history");
            wakes = pool.invitations();
            runItems(pool, 65, i -> {}, null);
            assertTrue(pool.invitations() > wakes, "a larger phase needs a separate comparison");
        }
    }

    @Test void onlyStableSerialQueuesMayDeferAtMostThreeLookaheadsBeforeMeasuringAgain() {
        var t = new EnergyWorkers.Timing();
        assertFalse(t.allowLazyWindow());
        t.record(128, 80_000);
        assertFalse(t.allowLazyWindow(), "must compare with a real serial phase first");
        t.record(128, 10_000);
        int consecutive = 0, maximum = 0, comparisons = 0;
        for (int i = 0; i < 1_024; ++i) {
            if (t.allowLazyWindow()) {
                assertFalse(t.useWorkers());
                maximum = Math.max(maximum, ++consecutive);
            } else {
                consecutive = 0;
                if (t.useWorkers()) ++comparisons;
                t.record(128, t.useWorkers() ? 80_000 : 10_000);
            }
        }
        assertEquals(3, maximum);
        assertTrue(comparisons >= 8 && comparisons < 50);
        for (int i = 0; i < 6; ++i) {
            if (!t.allowLazyWindow()) t.record(128, t.useWorkers() ? 50_000 : 700_000);
        }
        assertTrue(t.useWorkers(), "rising cost needs a new comparison despite the long steady period");
        assertFalse(t.allowLazyWindow());
    }

    @Test void deferredWindowsUseOnlyNeededSourcesAndMeasureAgainInTheSamePriorityOrder() {
        EnergyWorkers pool = new EnergyWorkers(-1, 5, 16, 4, 128, 1);
        INDEX.useWorkers(pool);
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture[] sources = new MachineFixture[96];
        for (int i = 0; i < sources.length; ++i) {
            sources[i] = new MachineFixture(i, SEND, i % 3 != 0).attach(grid, -(i / 10));
        }
        MachineFixture load = new MachineFixture(100, RECEIVE, false).attach(grid, 0);
        load.budget = 200;
        var t = new EnergyWorkers.Timing();
        t.record(64, 10_000_000_000L);
        t.record(64, 1_000_000_000L);
        grid.getParticipantIndex().send().sampleCosts(true)[Integer.numberOfLeadingZeros(64)] = t;
        for (int epoch = 1; epoch <= 4; ++epoch) {
            tick(epoch);
            assertEquals(200L * epoch, load.received);
            assertEquals(Math.min(epoch, 3), pool.lazyWindows());
            for (int i = 0; i < sources.length; ++i) {
                assertEquals(i < 2 ? 100L * epoch : 0, sources[i].sent);
                assertEquals(i < 2 ? epoch : epoch == 4 && sources[i].white ? 1 : 0, sources[i].queries);
            }
        }
    }

    @Test void autoFeedbackIsIsolatedBetweenDirectionsChannelsAndFixedWorkerSettings() {
        var left = new PriorityRoleIndex(STORAGE);
        var right = new PriorityRoleIndex(STORAGE);
        try (var pool = new EnergyWorkers(-1, 5, 8, 4, 64, 1)) {
            EnergyWorkers.Batch work = (f, t) -> {};
            pool.run(64, work, null, left.sampleCosts(true));
            // A synthetic wide margin keeps scheduler pauses from turning this history
            // isolation test into the emergency handoff case tested separately.
            var cheap = new EnergyWorkers.Timing();
            cheap.record(64, 10_000_000_000L);
            left.sampleCosts(true)[Integer.numberOfLeadingZeros(64)] = cheap;
            long wakes = pool.invitations();
            pool.run(64, work, null, left.sampleCosts(true));
            assertEquals(wakes, pool.invitations());
            pool.run(64, work, null, left.sampleCosts(false));
            assertTrue(pool.invitations() > wakes);
            wakes = pool.invitations();
            pool.run(64, work, null, right.sampleCosts(true));
            assertTrue(pool.invitations() > wakes);
        }
        for (int fixed : new int[]{0, 1, 4}) {
            try (var pool = new EnergyWorkers(fixed, 5, 4, 4, 64, 1)) {
                for (int i = 0; i < 100; ++i) runItems(pool, 64, index -> {}, null);
                assertEquals(0L, pool.serialPhases());
                if (fixed == 0) assertEquals(0L, pool.invitations());
                else assertTrue(pool.invitations() >= 100);
            }
        }
    }

    @Test void theLastEligibleDepartureReleasesBothHistoriesEvenWhenOrdinaryMembersRemain() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture ordinary = new MachineFixture(1, STORAGE, false).attach(grid, 0);
        MachineFixture first = new MachineFixture(2, STORAGE, true).attach(grid, 2);
        MachineFixture second = new MachineFixture(3, STORAGE, true).attach(grid, 3);
        PriorityRoleIndex storage = grid.getParticipantIndex().storage();
        var send = storage.sampleCosts(true);
        var receive = storage.sampleCosts(false);
        assertEquals(2, storage.parallelCandidates());
        first.slot.stopTracking();
        assertSame(send, storage.sampleCosts(true));
        assertSame(receive, storage.sampleCosts(false));
        second.slot.stopTracking();
        assertEquals(0, storage.parallelCandidates());
        assertEquals(1, storage.size());
        storage.validate(ordinary.slot);
        assertNotSame(send, storage.sampleCosts(true));
        assertNotSame(receive, storage.sampleCosts(false));
    }

    @Test void risingCostHandsOnlyTheUntouchedSuffixToWorkersIncludingAfterFailure() {
        Thread server = Thread.currentThread();
        try (EnergyWorkers pool = new EnergyWorkers(-1, 5, 16, 8, 128, 1)) {
            int size = 163;
            AtomicIntegerArray visits = new AtomicIntegerArray(size);
            for (int run = 0; run < 2; ++run) {
                var timing = new EnergyWorkers.Timing();
                timing.record(size, 1);
                pool.bindingCosts[Integer.numberOfLeadingZeros(size)] = timing;
                boolean fail = run == 0;
                CountDownLatch claimed = new CountDownLatch(1);
                Runnable phase = () -> pool.run(size, (from, to) -> {
                    if (from < 16) {
                        assertSame(server, Thread.currentThread());
                        // The trial limit is 1 ns. Cross the clock resolution deterministically.
                        long before = System.nanoTime();
                        while (System.nanoTime() - before < 1000L) { }
                    }
                    else if (Thread.currentThread() == server) await(claimed);
                    else claimed.countDown();
                    if (fail && from == 16) throw new IllegalArgumentException("suffix failed");
                    for (int i = from; i < to; ++i) assertEquals(0, visits.getAndIncrement(i));
                }, null);
                if (fail) assertThrows(IllegalArgumentException.class, phase::run);
                else phase.run();
                assertEquals(0L, claimed.getCount());
                for (int i = 0; i < size; ++i) {
                    if (!fail || i < 16) assertEquals(1, visits.get(i));
                    visits.set(i, 0);
                }
            }
            assertEquals(1L, pool.handoffs());
            assertEquals(0L, pool.serialPhases());
            assertTrue(pool.invitations() > 0);
        }
    }

    @Test void autoSizingUsesAvailableProcessorsAndStartsThreadsOnlyForUsefulBatches() {
        try (EnergyWorkers pool = new EnergyWorkers(-1, 128, 64, 16, 256, 4)) {
            assertEquals(127, pool.capacity);
            assertEquals(0, pool.activeCount(63));
            assertEquals(4, pool.activeCount(64));
            assertEquals(127, pool.activeCount(100_000));
            assertEquals(8128, pool.window);
            runItems(pool, 63, i -> {}, null);
            assertEquals(0, pool.startedCount());
            runItems(pool, 65, i -> {}, null);
            assertEquals(5, pool.startedCount());
        }
        try (EnergyWorkers oneCore = new EnergyWorkers(-1, 1, 1, 1, 1, 1);
             EnergyWorkers manual = new EnergyWorkers(0, 64, 1, 1, 1, 1);
             EnergyWorkers high = new EnergyWorkers(32, 128, 1, Integer.MAX_VALUE, 1, Integer.MAX_VALUE)) {
            assertEquals(0, oneCore.capacity);
            assertEquals(0, manual.capacity);
            assertEquals(32, high.capacity);
            assertEquals(Integer.MAX_VALUE, high.window);
        }
    }

    @Test void batchDispatchCoversEachContiguousRangeExactlyOnceAcrossModes() {
        for (int requested : new int[]{0, 1, 6, -1}) {
            try (EnergyWorkers pool = new EnergyWorkers(requested, 24, 8, 7, 64, 2)) {
                for (int count : new int[]{0, 1, 7, 8, 14, 15, 109, 1025, 50_003}) {
                    AtomicInteger ranges = new AtomicInteger();
                    AtomicIntegerArray visits = new AtomicIntegerArray(count);
                    boolean split = pool.eligible(count);
                    pool.run(count, (from, to) -> {
                        assertTrue(from >= 0 && from < to && to <= count);
                        assertEquals(0, from % pool.batchSize);
                        assertEquals(split ? Math.min(from + pool.batchSize, count) : count, to);
                        ranges.incrementAndGet();
                        for (int i = from; i < to; ++i) visits.incrementAndGet(i);
                    }, null);
                    int expected = split ? (count + pool.batchSize - 1) / pool.batchSize : Math.min(1, count);
                    assertEquals(expected, ranges.get());
                    for (int i = 0; i < count; ++i) assertEquals(1, visits.get(i));
                }
            }
        }
    }

    @Test void automaticWakePlanningUsesMeasuredWorkAndNeverExceedsAvailableCapacity() {
        assertEquals(1, EnergyWorkers.usefulWorkers(127, 0, 16, 10_000, 100));
        assertEquals(1, EnergyWorkers.usefulWorkers(127, 128, 0, 1, 1));
        assertEquals(1, EnergyWorkers.usefulWorkers(127, 32, 16, 100, 1000));
        assertEquals(4, EnergyWorkers.usefulWorkers(127, 256, 16, 1000, 1000));
        assertEquals(16, EnergyWorkers.usefulWorkers(127, 256, 16, 16_000, 1000));
        assertEquals(3, EnergyWorkers.usefulWorkers(3, 256, 16, 16_000, 1000));
        assertEquals(127, EnergyWorkers.usefulWorkers(127, Integer.MAX_VALUE, 1, Long.MAX_VALUE, 0));
    }

    @Test void failureDuringAnAutomaticServerBatchStillJoinsAllClaimedWork() {
        Thread server = Thread.currentThread();
        try (EnergyWorkers pool = new EnergyWorkers(-1, 8, 2, 4, 128, 2)) {
            CountDownLatch failed = new CountDownLatch(1);
            AtomicInteger inFlight = new AtomicInteger();
            assertThrows(IllegalArgumentException.class, () -> runItems(pool, 131, i -> {
                if (Thread.currentThread() == server) {
                    failed.countDown();
                    throw new IllegalArgumentException("owner failed");
                }
                inFlight.incrementAndGet();
                try { await(failed); }
                finally { inFlight.decrementAndGet(); }
            }, null));
            assertEquals(0, inFlight.get());
            var visits = new AtomicIntegerArray(131);
            runItems(pool, visits.length(), visits::incrementAndGet, null);
            for (int i = 0; i < visits.length(); ++i) assertEquals(1, visits.get(i));
        }
    }

    @Test void aWindowSmallerThanTheThresholdNeverScansOrdinarySpares() {
        var pool = new EnergyWorkers(-1, 5, 16, 1, 8, 1);
        INDEX.useWorkers(pool);
        Grid grid = new Grid(UUID.randomUUID());
        var first = new MachineFixture(1, SEND, true);
        first.policy = HandlerBindingPolicy.DEFAULT;
        first.attach(grid, 1);
        var visits = new AtomicInteger();
        for (int i = 2; i < 50; ++i) {
            var spare = new MachineFixture(i, SEND, true) {
                @Override public boolean cfn_isRemoved() { visits.incrementAndGet(); return false; }
            };
            spare.policy = HandlerBindingPolicy.DEFAULT;
            spare.attach(grid, 0);
        }
        var load = new MachineFixture(80, RECEIVE, false).attach(grid, 0);
        visits.set(0);
        tick(1);
        assertEquals(100, load.received);
        assertEquals(0, visits.get());
        assertEquals(0, pool.startedCount());
    }

    @Test void mainCompletesPrivateLaneBeforeHelpingAndEveryRangeRunsOnce() {
        verifyPrivateLane(1, 1);
        verifyPrivateLane(-1, 4);
    }

    private void verifyPrivateLane(int capacity, int expected) {
        Thread server = Thread.currentThread();
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch helped = new CountDownLatch(1);
        AtomicInteger privateDone = new AtomicInteger();
        AtomicIntegerArray visits = new AtomicIntegerArray(103);
        try (EnergyWorkers pool = new EnergyWorkers(capacity, 5, 1, 3, 16, 1)) {
            runItems(pool, visits.length(), i -> {
                visits.incrementAndGet(i);
                if (Thread.currentThread() == server) {
                    assertEquals(1, privateDone.get());
                    helped.countDown();
                } else {
                    worker.set(Thread.currentThread());
                    claimed.countDown();
                    await(helped);
                }
            }, () -> {
                assertSame(server, Thread.currentThread());
                await(claimed);
                privateDone.incrementAndGet();
            });
            for (int i = 0; i < visits.length(); ++i) assertEquals(1, visits.get(i));
            assertEquals(expected, pool.startedCount());
        }
        assertFalse(worker.get().isAlive());
    }

    @Test void aFailedOrInterruptedPhaseCannotLeakJobsIntoTheNextEpoch() {
        try (EnergyWorkers pool = new EnergyWorkers(4, 8, 1, 7, 16, 1)) {
            assertThrows(IllegalArgumentException.class,
                () -> runItems(pool, 100, i -> { if (i == 12) throw new IllegalArgumentException(); }, null));
            int[] results = new int[509];
            for (int pass = 1; pass <= 500; ++pass) {
                int size = 1 + pass * 37 % results.length;
                int current = pass;
                runItems(pool, size, i -> results[i] = current, null);
                for (int i = 0; i < size; ++i) assertEquals(pass, results[i]);
            }
            try {
                runItems(pool, 50, i -> {}, () -> Thread.currentThread().interrupt());
                assertTrue(Thread.interrupted());
            } finally {
                Thread.interrupted();
            }
        }
    }

    @Test void interruptedOwnerStillWaitsForTheLastWorkerAndSeesItsWrites() {
        Thread owner = Thread.currentThread();
        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch privateDone = new CountDownLatch(1);
        int[] result = new int[1];
        try (EnergyWorkers pool = new EnergyWorkers(1, 2, 1, 1, 1, 1)) {
            pool.run(1, (from, to) -> {
                assertNotSame(owner, Thread.currentThread());
                claimed.countDown();
                await(privateDone);
                owner.interrupt();
                // Keep the last range in flight until the owner's wait consumes the interrupt.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (owner.isInterrupted() && System.nanoTime() - deadline < 0) Thread.yield();
                assertFalse(owner.isInterrupted());
                result[0] = 42;
            }, () -> {
                await(claimed);
                privateDone.countDown();
            });
            assertTrue(Thread.interrupted(), "the barrier must restore the owner's interrupt");
            assertEquals(42, result[0]);
            pool.run(1, (from, to) -> ++result[0], null);
            assertEquals(43, result[0]);
        } finally {
            Thread.interrupted();
        }
    }

    @Test void oneMixedChannelPreparesOnWorkersAndTransfersOnlyOnServer() {
        INDEX.useWorkers(new EnergyWorkers(3, 4, 2, 1, 24, 2));
        UUID id = UUID.randomUUID();
        Grid a = channelGrid(id), b = channelGrid(id);
        MachineFixture[] machines = new MachineFixture[128];
        CountDownLatch workerBegan = new CountDownLatch(1);
        CountDownLatch workerQueried = new CountDownLatch(1);
        for (int i = 0; i < machines.length; ++i) {
            boolean sends = (i & 1) == 0;
            MachineFixture machine = new MachineFixture(i, sends ? SEND : RECEIVE, i % 5 != 0)
                .attach(sends ? a : b, i / 2 % 8);
            machine.onBegin = () -> {
                if (machine.workerBegin) workerBegan.countDown();
                if (!machine.white) await(workerBegan);
            };
            machine.onSample = () -> {
                if (machine.workerQuery) workerQueried.countDown();
                if (machine.white && !machine.workerQuery) await(workerQueried);
            };
            machines[i] = machine;
        }
        for (int i = 1; i <= 20; ++i) tick(i);
        for (MachineFixture machine : machines) {
            assertEquals(20, machine.begins);
            assertEquals(20, machine.queries);
            assertEquals(20, machine.numericCalls);
            assertEquals(2000, machine.sent + machine.received);
            if (!machine.white) assertFalse(machine.workerBegin || machine.workerQuery);
        }
        assertEquals(0, workerQueried.getCount());
    }

    @Test void thresholdCountsDistinctEligibleAccountsInTheCurrentWindowOnly() {
        for (int distinct : new int[]{63, 64}) {
            EnergyWorkers pool = new EnergyWorkers(-1, 5, 64, 1, 64, 1);
            INDEX.useWorkers(pool);
            UUID channel = UUID.randomUUID();
            Grid grid = channelGrid(channel), other = channelGrid(channel);
            var machines = new MachineFixture[distinct + 1];
            for (int i = 0; i < machines.length; ++i) {
                MachineFixture source = new MachineFixture(i, SEND, true);
                source.policy = HandlerBindingPolicy.DEFAULT;
                source.attach(grid, 0);
                machines[i] = source;
                if (i == 0 && distinct == 63) source.join(other, source.binding.account(), 0);
            }
            MachineFixture load = new MachineFixture(100, RECEIVE, false).attach(other, 1);
            tick(1);
            assertEquals(100, load.received);
            assertEquals(distinct == 64 ? 64 : 0, pool.jobs());
            assertEquals(distinct == 64 ? 4 : 0, pool.startedCount());
            for (int i = 0; i < machines.length; ++i) {
                assertEquals(i == 0 || (distinct == 64 && i < 64) ? 1 : 0, machines[i].queries);
                assertEquals(i == 0 ? 100 : 0, machines[i].sent);
            }
            INDEX.onServerStop();
        }
    }

    @Test void changingQueryCostInOneChannelPreservesMixedOwnershipAndSingleSampling() {
        EnergyWorkers pool = new EnergyWorkers(-1, 12, 8, 4, 128, 2);
        INDEX.useWorkers(pool);
        var id = UUID.randomUUID();
        Grid left = channelGrid(id), right = channelGrid(id);
        var machines = new MachineFixture[384];
        for (int i = 0; i < machines.length; ++i) {
            boolean send = (i & 1) == 0;
            machines[i] = new MachineFixture(i, send ? SEND : RECEIVE, i % 5 != 0)
                .attach(send ? left : right, i / 2 % 3);
        }
        for (int tick = 1; tick <= 72; ++tick) {
            for (int i = 0; i < machines.length; ++i) {
                machines[i].work = tick <= 18 || tick > 54 ? 0 : (tick <= 36 || i % 4 == 0 ? 512 : 0);
            }
            tick(tick);
            for (MachineFixture machine : machines) {
                assertEquals(tick, machine.begins);
                assertEquals(tick, machine.queries);
                assertEquals(tick, machine.numericCalls);
                assertEquals(100L * tick, machine.sent + machine.received);
                if (!machine.white) assertFalse(machine.workerBegin || machine.workerQuery);
            }
        }
        // One lifecycle phase and two 128/64-position windows per direction.
        assertEquals(72 * 5, pool.phases() + pool.lazyWindows());
        assertTrue(pool.invitations() > 0);
    }

    @Test void boundedLookaheadDoesNotProbeOrdinarySparesOrChangeStablePriority() {
        INDEX.useWorkers(new EnergyWorkers(2, 4, 2, 1, 6, 1));
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture[] sources = new MachineFixture[80];
        for (int i = 0; i < sources.length; ++i) {
            sources[i] = new MachineFixture(i, SEND, i % 2 == 0).attach(grid, 1);
        }
        MachineFixture highest = new MachineFixture(81, SEND, true).attach(grid, 2);
        MachineFixture receiver = new MachineFixture(82, RECEIVE, false).attach(grid, 0);
        tick(1);
        assertEquals(100, highest.sent);
        assertEquals(100, receiver.received);
        for (int i = 0; i < sources.length; ++i) {
            assertEquals(i < 5 && i % 2 == 0 ? 1 : 0, sources[i].queries);
            assertEquals(0, sources[i].sent);
            assertEquals(0, sources[i].timer);
        }
        receiver.budget = 200;
        tick(2);
        assertEquals(100, sources[0].sent);
        assertEquals(0, sources[1].sent);
    }

    @Test void priorityAndWindowBoundariesSurviveForksAndItemRestarts() {
        EnergyWorkers pool = new EnergyWorkers(2, 8, 2, 1, 5, 1);
        INDEX.useWorkers(pool);
        Grid grid = new Grid(UUID.randomUUID());
        int[] priorities = {9, 9, 8, 8, 8, 8, 8, 7, 6, 6, 6, 6, 5, 5, 5};
        MachineFixture[] sources = new MachineFixture[priorities.length];
        for (int i = 0; i < priorities.length; ++i) {
            MachineFixture source = new MachineFixture(i, SEND, true);
            source.policy = HandlerBindingPolicy.DEFAULT;
            sources[i] = source.attach(grid, priorities[i]);
        }
        PriorityRoleIndex send = grid.getParticipantIndex().send();
        var primary = new EnergyScheduler.PriorityRoleCursor();
        var fallback = new EnergyScheduler.PriorityRoleCursor();
        INDEX.beginServerTick(1);
        try {
            primary.prepare(send, 1, true);
            for (int i = 0; i < sources.length; ++i) {
                assertSame(sources[i].slot, primary.next());
                assertEquals(i + 1 < sources.length, primary.hasRemaining());
                assertEquals(5 * (1 + i / 5), pool.jobs(), "a slice ended inside a priority bucket");
                fallback.copyRemaining(primary);
                assertSame(i + 1 == sources.length ? null : sources[i + 1].slot, fallback.next());
                fallback.close();
            }
            assertNull(primary.next());
            assertNull(primary.next());
            for (MachineFixture source : sources) assertEquals(1, source.queries);
            primary.close();
            assertThrows(IllegalStateException.class, primary::next);

            primary.prepare(send);
            for (int i = 0; i < sources.length; ++i) {
                assertSame(sources[i].slot, primary.next());
                primary.skipForRemainingItems();
                primary.reset();
            }
            assertNull(primary.next());
        } finally {
            primary.close();
            fallback.close();
            INDEX.endServerTick(1);
        }
    }

    @Test void refusedPacketsKeepTheWalkShortAndTheNextTickCanStillCrossMultipleWindows() {
        var workers = new EnergyWorkers(2, 4, 4, 1, 8, 1);
        INDEX.useWorkers(workers);
        var grid = new Grid(UUID.randomUUID());
        MachineFixture tiny = new MachineFixture(0, SEND, true).attach(grid, 3);
        tiny.budget = 1;
        MachineFixture[] sources = new MachineFixture[47];
        MachineFixture[] loads = new MachineFixture[47];
        for (int i = 0; i < sources.length; ++i) {
            sources[i] = new MachineFixture(i + 1, SEND, true).attach(grid, 2);
            loads[i] = new MachineFixture(100 + i, RECEIVE, false) {
                @Override public int receiveInt(int amount, HubMetadata metadata) {
                    requireServer();
                    return amount < 100 ? 0 : super.receiveInt(amount, metadata);
                }
            }.attach(grid, 1);
        }
        MachineFixture smallLoad = new MachineFixture(200, RECEIVE, false).attach(grid, 0);
        smallLoad.budget = 1;
        MachineFixture spare = new MachineFixture(201, SEND, true).attach(grid, 0);
        tick(1);
        assertEquals(0, spare.queries, "exact fill must not open the next window");
        assertEquals(1, tiny.sent);
        assertEquals(1, smallLoad.received);
        assertEquals(2, workers.phases(), "one lifecycle phase and one source window");
        for (int i = 0; i < sources.length; ++i) {
            assertEquals(i < 7 ? 1 : 0, sources[i].queries);
            assertEquals(0, sources[i].sent);
            assertEquals(0, loads[i].received);
            assertFalse(loads[i].workerQuery);
        }
        long before = workers.phases();
        tiny.budget = 100;
        smallLoad.budget = 100;
        tick(2);
        assertTrue(workers.phases() - before >= 7);
        assertEquals(101, tiny.sent);
        assertEquals(101, smallLoad.received);
        assertEquals(0, spare.sent);
        for (int i = 0; i < sources.length; ++i) {
            assertEquals(i < 7 ? 2 : 1, sources[i].queries);
            assertEquals(100, sources[i].sent);
            assertEquals(100, loads[i].received);
        }
    }

    @Test void eligibleMachinesInAnotherGroupDoNotCauseAnOrdinaryQueueScan() {
        EnergyWorkers pool = new EnergyWorkers(2, 4, 2, 1, 256, 1);
        INDEX.useWorkers(pool);
        Grid ordinary = new Grid(UUID.randomUUID()), other = new Grid(UUID.randomUUID());
        new MachineFixture(1, SEND, false).attach(ordinary, 1);
        MachineFixture load = new MachineFixture(2, RECEIVE, false).attach(ordinary, 0);
        AtomicInteger visits = new AtomicInteger();
        for (int i = 3; i < 100; ++i) {
            MachineFixture spare = new MachineFixture(i, SEND, false) {
                @Override public boolean cfn_isRemoved() {
                    visits.incrementAndGet();
                    return false;
                }
            };
            spare.policy = HandlerBindingPolicy.DEFAULT;
            spare.attach(ordinary, 0);
        }
        for (int i = 100; i < 110; ++i) new MachineFixture(i, SEND, true).attach(other, 0);
        INDEX.beginServerTick(1);
        try {
            visits.set(0);
            EnergyScheduler.INSTANCE.route(1);
            assertEquals(0, visits.get());
            assertEquals(100, load.received);
            assertTrue(pool.startedCount() > 0);
        } finally {
            EnergyScheduler.INSTANCE.endRouting(1);
            INDEX.endServerTick(1);
        }
    }

    @Test void chargingStorageDoesNotReadItsUnusedOutputLimit() {
        for (int workers : new int[]{0, 2, -1}) {
            INDEX.useWorkers(new EnergyWorkers(workers, 4, 1, 1, 16, 1));
            Grid grid = new Grid(UUID.randomUUID());
            new MachineFixture(1, SEND, true).attach(grid, 0).budget = 1_600;
            var batteries = new MachineFixture[16];
            for (int i = 0; i < batteries.length; ++i) {
                batteries[i] = new MachineFixture(i + 2, STORAGE, true) {
                    @Override public int canExtractInt(HubMetadata m) {
                        throw new AssertionError("An input limit already confirmed storage availability");
                    }
                }.attach(grid, 0);
            }
            for (int epoch = 1; epoch <= 12; ++epoch) tick(epoch);
            for (MachineFixture battery : batteries) {
                assertEquals(1_200, battery.received);
                assertEquals(12, battery.queries);
                assertEquals(0, battery.timer);
            }
            INDEX.onServerStop();
        }
    }

    @Test void emptyWhitelistAndDisabledWorkersKeepTheLazyPath() {
        for (int i = 0; i < 2; ++i) {
            boolean white = i == 1;
            EnergyWorkers pool = new EnergyWorkers(white ? 0 : 3, 8, 1, 1, 32, 1);
            INDEX.useWorkers(pool);
            Grid grid = new Grid(UUID.randomUUID());
            new MachineFixture(1, SEND, white).attach(grid, 0);
            MachineFixture spare = new MachineFixture(2, SEND, white).attach(grid, 0);
            MachineFixture load = new MachineFixture(3, RECEIVE, white);
            load.policy = HandlerBindingPolicy.DEFAULT;
            load.attach(grid, 0);
            tick(1);
            assertEquals(100, load.received);
            assertEquals(0, load.begins);
            assertEquals(0, spare.queries);
            assertEquals(0, pool.startedCount());
            INDEX.onServerStop();
        }
    }

    @Test void callbacksAreCoalescedAndOldGenerationCannotInvalidateReboundMachine() throws Exception {
        MachineFixture tile = new MachineFixture(1, SEND, true);
        MachineBindingIndex.Binding binding = INDEX.bindBlockEntity(tile, tile, null);
        HandlerInvalidationSink stale = tile.sink;
        Thread event = new Thread(() -> {
            for (int i = 0; i < 500; ++i) stale.invalidate();
        });
        event.start();
        event.join();
        assertFalse(binding.isActive());
        assertEquals(0, tile.unbinds);
        tick(1);
        assertEquals(1, tile.unbinds);
        assertEquals(2, tile.binds);
        assertTrue(binding.isActive());
        stale.suspendUntilRebind();
        tick(2);
        assertTrue(binding.isActive());
        assertEquals(1, tile.unbinds);
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS), "preparation did not progress"); }
        catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
    }

    @Test void changedAndQuietLifecyclePhasesNeverReplayEarlierEndCallbacks() {
        var both = HandlerBindingPolicy.of(HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK,
            HandlerBindingPolicy.RoleScope.FIXED, HandlerBindingPolicy.MappingScope.NONE,
            HandlerBindingPolicy.PairMatching.NONE);
        var pool = new EnergyWorkers(-1, 8, 12, 5, 64, 2);
        INDEX.useWorkers(pool);
        var actual = new IntArrayList();
        var expected = new IntArrayList();
        MachineFixture[] entries = new MachineFixture[112];
        for (int i = 0; i < entries.length; ++i) {
            int id = i;
            var machine = new MachineFixture(i, SEND, i % 5 != 0) {
                @Override public void endServerTick(long epoch) {
                    super.endServerTick(epoch);
                    actual.add(id);
                }
            };
            if (i % 3 == 0) machine.policy = both;
            machine.binding = INDEX.bindBlockEntity(machine, machine, null);
            entries[i] = machine;
        }
        int quiet = 0, changes = 0;
        for (int epoch = 1; epoch <= 48; ++epoch) {
            expected.clear();
            actual.clear();
            for (int i = 0; i < entries.length; ++i) {
                MachineFixture machine = entries[i];
                if ((epoch == 2 && machine.policy == both) || (epoch == 18 && i % 4 != 0)) {
                    INDEX.markEnergyBudgetFailure(machine);
                }
                if (machine.policy == both && machine.timer == 0) expected.add(i);
            }
            tick(epoch);
            assertArrayEquals(expected.toIntArray(), actual.toIntArray(), "epoch " + epoch);
            if (actual.isEmpty()) ++quiet;
            else ++changes;
        }
        assertTrue(quiet > 0 && changes > 0);
        for (MachineFixture machine : entries) {
            assertEquals(machine.policy == both ? machine.begins : 0, machine.ends);
            if (!machine.white) assertFalse(machine.workerBegin);
        }
    }

    @Test void throttledMachinesDoNotCountTowardsWorkerActivation() {
        EnergyWorkers pool = new EnergyWorkers(-1, 64, 64, 16, 256, 4);
        INDEX.useWorkers(pool);
        MachineFixture[] fixtures = new MachineFixture[256];
        for (int i = 0; i < fixtures.length; ++i) {
            MachineFixture tile = new MachineFixture(i, SEND, true);
            fixtures[i] = tile;
            INDEX.bindBlockEntity(tile, tile, null);
            if (i >= 63) INDEX.markEnergyBudgetFailure(tile);
        }
        tick(1);
        assertEquals(0, pool.startedCount());
        for (int i = 0; i < fixtures.length; ++i) assertEquals(i < 63 ? 1 : 0, fixtures[i].begins);
        long epoch = 1;
        while (fixtures[255].timer > 0 && epoch < 100) tick(++epoch);
        tick(++epoch);
        assertEquals(16, pool.startedCount());
        assertEquals(1, fixtures[255].begins);
    }

    @Test void successfulBeginIsPairedBeforeInvalidatingItsBinding() {
        INDEX.useWorkers(new EnergyWorkers(2, 4, 1, 1, 8, 2));
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture sender = new MachineFixture(1, SEND, true) {
            @Override public void unbindBlockEntity() {
                assertEquals(begins, ends, "unbind must follow end");
                super.unbindBlockEntity();
            }
        };
        sender.policy = HandlerBindingPolicy.of(HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK,
            HandlerBindingPolicy.RoleScope.FIXED, HandlerBindingPolicy.MappingScope.NONE,
            HandlerBindingPolicy.PairMatching.NONE);
        sender.attach(grid, 1);
        sender.onBegin = () -> sender.sink.invalidate();
        MachineFixture receiver = new MachineFixture(2, RECEIVE, false).attach(grid, 0);
        tick(1);
        assertEquals(1, sender.ends);
        assertEquals(1, sender.unbinds);
        assertEquals(0, sender.queries);
        assertEquals(0, receiver.received);
        sender.onBegin = null;
        tick(2);
        assertEquals(2, sender.binds);
        assertEquals(2, sender.ends);
    }

    @Test void actualRemovalDuringExtractionSkipsTheRetiredTargetAndReusesTheOffer() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture sender = new MachineFixture(1, SEND, false).attach(grid, 0);
        boolean[] removed = new boolean[1];
        MachineFixture old = new MachineFixture(2, RECEIVE, false) {
            @Override public boolean cfn_isRemoved() { return removed[0]; }
        }.attach(grid, 1);
        MachineFixture next = new MachineFixture(3, RECEIVE, false).attach(grid, 0);
        sender.onTransfer = () -> removed[0] = true;
        tick(1);
        assertEquals(100, sender.sent);
        assertEquals(0, old.received);
        assertEquals(100, next.received);
    }

    @Test void feRefreshAndFaceRediscoveryFollowTheTileWhitelist() {
        INDEX.useWorkers(new EnergyWorkers(2, 3, 2, 1, 64, 1));
        Grid grid = new Grid(UUID.randomUUID());
        ForgeEnergyFixture[] sources = new ForgeEnergyFixture[64];
        for (int i = 0; i < sources.length; ++i) {
            sources[i] = new ForgeEnergyFixture(i, SEND, true).attach(grid, 0);
        }
        ForgeEnergyFixture load = new ForgeEnergyFixture(65, RECEIVE, false).attach(grid, 0);
        load.budget = 6400;
        tick(1);
        CountDownLatch rediscovered = new CountDownLatch(1);
        for (ForgeEnergyFixture source : sources) {
            source.face = net.minecraft.util.EnumFacing.SOUTH;
            source.workerRediscovery = false;
            source.onSample = () -> {
                if (source.workerRediscovery) rediscovered.countDown();
                else await(rediscovered);
            };
        }
        load.face = net.minecraft.util.EnumFacing.UP;
        tick(2);
        assertEquals(0, rediscovered.getCount());
        assertFalse(load.workerRediscovery);
        assertFalse(load.workerQuery);
        assertEquals(0, load.simulations);
        assertEquals(12_800, load.received);
        for (ForgeEnergyFixture source : sources) {
            assertEquals(0, source.simulations);
            assertEquals(2, source.queries);
            assertEquals(200, source.sent);
        }
    }

    @Test void withdrawingUnclaimedInvitationsNeverCarriesWorkAcrossBarriers() {
        AtomicIntegerArray visits = new AtomicIntegerArray(137);
        try (EnergyWorkers pool = new EnergyWorkers(-1, 41, 1, 1, 1, 1)) {
            runItems(pool, 0, index -> fail("empty phase"), null);
            assertEquals(0, pool.startedCount());
            for (int pass = 0; pass < 1000; ++pass) {
                int size = pass % 2 == 0 ? visits.length() : 1 + pass % 7;
                int current = pass + 1;
                runItems(pool, size, index -> assertEquals(0, visits.getAndSet(index, current)), null);
                for (int i = 0; i < visits.length(); ++i) {
                    assertEquals(i < size ? current : 0, visits.getAndSet(i, 0));
                }
            }
            assertEquals(40, pool.startedCount());
        }
    }

    @Test void foreignThreadRecyclingCannotSupplyTheSameMutableNumberToTwoOwners() throws Exception {
        var value = EnergyAmount.obtain(java.math.BigInteger.ONE.shiftLeft(88));
        var job = new java.util.concurrent.FutureTask<Boolean>(() -> {
            value.recycle();
            var local = EnergyAmount.obtain(23L);
            boolean independent = local != value && local.asLongExact() == 23L;
            local.recycle();
            local.recycle();
            var first = EnergyAmount.obtain(37L);
            var second = EnergyAmount.obtain(75L);
            try {
                return independent && first == local && first != second && first.asLongExact() == 37L;
            } finally {
                first.recycle();
                second.recycle();
            }
        });
        Thread worker = new Thread(job);
        worker.start();
        assertTrue(job.get(10, TimeUnit.SECONDS));
        worker.join();
        assertFalse(value.isInitialized());
    }

    @Test void idleReceiversStopSpeculativeSourceReadsAndResumeTheFullWalkWithinOneTick() {
        EnergyWorkers pool = new EnergyWorkers(3, 4, 4, 2, 32, 2);
        INDEX.useWorkers(pool);
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture[] sources = new MachineFixture[96];
        for (int i = 0; i < sources.length; ++i) {
            sources[i] = new MachineFixture(i, SEND, true).attach(grid, -i);
        }
        MachineFixture full = new MachineFixture(100, RECEIVE, false).attach(grid, 0);
        full.budget = 0;
        tick(1);
        assertEquals(1, sources[31].queries);
        assertEquals(0, sources[32].queries);
        tick(2);
        assertEquals(2, sources[0].queries);
        for (int i = 1; i < sources.length; ++i) assertEquals(i < 32 ? 1 : 0, sources[i].queries);
        MachineFixture load = new MachineFixture(101, RECEIVE, false).attach(grid, 1);
        load.budget = 8000;
        long before = pool.jobs();
        tick(3);
        assertTrue(pool.jobs() - before >= 96 + 64, "the next window must resume parallel samples");
        assertEquals(8000, load.received);
        for (int i = 0; i < sources.length; ++i) assertEquals(i < 80 ? 100 : 0, sources[i].sent);
    }
}
