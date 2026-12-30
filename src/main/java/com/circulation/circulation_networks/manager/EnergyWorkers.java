package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CFNConfig;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * One server-owned, non-reentrant preparation barrier. Workers only see the eligible
 * array. The server runs its private lane before helping claim contiguous ranges.
 * A volatile dispatch publishes the frozen inputs, the last decrement publishes
 * all completed results to the server before it mutates any indexes.
 */
final class EnergyWorkers implements AutoCloseable {
    private static final int FINAL_WORKER_POLLS = 512;

    /** One invocation per claimed range. The concrete loop runs over the owner's own array. */
    @FunctionalInterface
    interface Batch {
        void acceptRange(int from, int to);
    }

    /**
     * Main-thread feedback for comparable phases. The first two observations run the real work
     * once each, in opposite modes. Prefer serial near a tie and bound the time until a new
     * comparison. A sustained change of cost triggers one sooner, a single pause does not.
     */
    static final class Timing {
        private double nanosPerJob;
        private int untilProbe;
        private int interval = 4;
        private boolean parallel = true;
        private boolean probe;
        private int deviation;

        boolean useWorkers() {
            return parallel != probe;
        }

        // After real measurements favour serial execution, do not build a job
        // array for every lookahead. Leave every fourth window (and the last
        // one before a comparison) intact, so a cost increase is observed soon.
        boolean allowLazyWindow() {
            if (parallel || probe || deviation != 0 || untilProbe <= 1 || (untilProbe & 3) == 1) return false;
            --untilProbe;
            return true;
        }

        long serialLimit(int size) {
            // During a serial comparison stop if the elapsed time alone has already lost
            // to the last parallel phase. In steady serial execution allow more headroom.
            return (long) (nanosPerJob * size * (parallel ? 1.05 : 1.75));
        }

        void record(int jobs, long elapsed) {
            record(jobs, elapsed, 0L);
        }

        void record(int jobs, long elapsed, long setupNanos) {
            // A stable serial queue skips three of four lookaheads. Compare
            // the extra measured work of preparing those windows against the
            // time saved by dispatching them. Other phases have no such cost.
            if (setupNanos > 0 && useWorkers()) elapsed += setupNanos - (setupNanos >>> 2);
            double cost = (double) Math.max(1L, elapsed) / jobs;
            if (nanosPerJob == 0) {
                nanosPerJob = cost;
                probe = true;
            } else if (probe) {
                // Enter parallel execution for a clear win. Keep it only while it still pays.
                if (parallel ? cost < nanosPerJob * 1.05 : cost * 1.15 < nanosPerJob) {
                    parallel = !parallel;
                    nanosPerJob = cost;
                    interval = 4;
                } else {
                    interval = Math.min(128, interval * 2);
                }
                probe = false;
                untilProbe = interval;
                deviation = 0;
            } else {
                int change = cost > nanosPerJob * 1.75 ? 1 : cost < nanosPerJob * 0.55 ? -1 : 0;
                if (change != 0 && change == deviation) {
                    nanosPerJob = cost;
                    interval = 4;
                    probe = true;
                } else {
                    deviation = change;
                    if (change == 0) nanosPerJob += (cost - nanosPerJob) * 0.125;
                    if (--untilProbe == 0) probe = true;
                }
            }
        }
    }

    // Each workload has one band per power of two. Keep mixed/private phases separate.
    // Only observed bands have records. The index owns the two budget histories for its queue.
    @Nullable final Timing[] bindingCosts;
    @Nullable final Timing[] backendCosts;
    @Nullable final Timing[] roleCosts;

    private final ObjectArrayList<Worker> workers = new ObjectArrayList<>();
    private final AtomicLong cursor = new AtomicLong();
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final Object completion = new Object();
    private final Thread owner = Thread.currentThread();
    private final boolean automatic;
    final int capacity;
    final int threshold;
    final int batchSize;
    final int window;
    private volatile boolean stopping;
    private volatile boolean waiting;
    private boolean running;
    private int count;
    private Batch job;
    private long waitNanos;
    private long phases;
    private long invitations;
    private long serialPhases;
    private long lazyWindows;
    private long handoffs;
    private int invited;
    private long jobs;
    private long serverJobs;
    // Opt-in diagnostic clocks used by the standalone benchmark. Only the server writes these.
    boolean profile;
    long dispatchNanos;
    long sampleSetupNanos;

    static EnergyWorkers configured() {
        return new EnergyWorkers(CFNConfig.energyWorkerThreads, Runtime.getRuntime().availableProcessors(),
            CFNConfig.energyParallelThreshold, CFNConfig.energyTaskBatchSize,
            CFNConfig.energyPrefetchWindow, CFNConfig.energyBatchesPerWorker);
    }

    EnergyWorkers(int requested, int processors, int threshold, int batch, int prefetch, int batchesPerWorker) {
        automatic = requested < 0;
        capacity = automatic ? Math.max(0, processors - 1) : requested;
        bindingCosts = automatic && capacity > 0 ? new Timing[Integer.SIZE * 2] : null;
        backendCosts = automatic && capacity > 0 ? new Timing[Integer.SIZE * 2] : null;
        roleCosts = automatic && capacity > 0 ? new Timing[Integer.SIZE * 2] : null;
        this.threshold = Math.max(1, threshold);
        batchSize = Math.max(1, batch);
        long perBatch = Math.min(Integer.MAX_VALUE, (long) capacity * batchSize);
        window = (int) Math.min(Integer.MAX_VALUE,
            Math.max(Math.max(1, prefetch), perBatch * Math.max(1, batchesPerWorker)));
    }

    boolean eligible(int size) {
        return capacity > 0 && size >= threshold;
    }

    int activeCount(int size) {
        return eligible(size) ? Math.min(capacity, 1 + (size - 1) / batchSize) : 0;
    }

    long waitNanos() {
        return waitNanos;
    }

    long phases() { return phases; }
    long invitations() { return invitations; }
    long serialPhases() { return serialPhases; }
    long lazyWindows() { return lazyWindows; }

    boolean useLazyWindow(Timing[] costs, int expectedJobs) {
        if (expectedJobs < threshold) return false;
        Timing timing = costs[Integer.numberOfLeadingZeros(expectedJobs)];
        if (timing == null || !timing.allowLazyWindow()) return false;
        ++lazyWindows;
        return true;
    }
    long handoffs() { return handoffs; }
    long jobs() { return jobs; }
    long serverJobs() { return serverJobs; }
    long workerId(int index) { return workers.get(index).getId(); }

    int startedCount() {
        return workers.size();
    }

    void run(int size, Batch parallel, @Nullable Runnable mainOnly) {
        run(size, parallel, mainOnly, bindingCosts);
    }

    boolean automatic() { return automatic; }

    void run(int size, Batch parallel, @Nullable Runnable mainOnly, @Nullable Timing[] costs) {
        run(size, parallel, mainOnly, costs, 0L);
    }

    void run(int size, Batch parallel, @Nullable Runnable mainOnly, @Nullable Timing[] costs, long setupNanos) {
        if (Thread.currentThread() != owner || running || stopping) {
            throw new IllegalStateException("Invalid energy preparation phase");
        }
        int active = activeCount(size);
        running = true;
        try {
            if (active == 0) {
                if (mainOnly != null) mainOnly.run();
                if (size > 0) parallel.acceptRange(0, size);
                return;
            }
            ++phases;
            jobs += size;
            if (!automatic || costs == null) {
                if (workers.size() < active) startWorkers(active);
                runParallel(0, size, parallel, mainOnly, active);
                return;
            }
            int band = Integer.numberOfLeadingZeros(size) + (mainOnly == null ? 0 : Integer.SIZE);
            Timing timing = costs[band];
            if (timing == null) costs[band] = timing = new Timing();
            boolean dispatch = timing.useWorkers();
            // Don't charge a once-per-server thread start to every future comparison.
            if (dispatch && workers.size() < active) startWorkers(active);
            long start = System.nanoTime();
            if (dispatch) runParallel(0, size, parallel, mainOnly, active);
            else runSerial(size, parallel, mainOnly, timing, start);
            timing.record(size, System.nanoTime() - start, setupNanos);
        } finally {
            job = null;
            running = false;
        }
    }

    private void runSerial(int size, Batch batch, @Nullable Runnable mainOnly, Timing timing, long start) {
        if (mainOnly != null) mainOnly.run();
        int from = 0;
        if (mainOnly == null && size / batchSize >= 8) {
            long limit = timing.serialLimit(size);
            // Check at roughly 1/8, 1/4 and 1/2. A sudden load increase can use workers
            // this very phase. The completed prefix is never put back in the work queue.
            int stride = (size / batchSize / 8) * batchSize;
            for (int to = stride; to <= size / 2 && size - to >= threshold; to *= 2) {
                runRanges(batch, from, to);
                from = to;
                if (System.nanoTime() - start > limit) {
                    int active = activeCount(size - from);
                    if (workers.size() < active) startWorkers(active);
                    serverJobs += from;
                    runParallel(from, size, batch, null, active);
                    ++handoffs;
                    return;
                }
            }
        }
        runRanges(batch, from, size);
        serverJobs += size;
        ++serialPhases;
    }

    private void runRanges(Batch batch, int from, int size) {
        for (int to; from < size; from = to) {
            to = from + Math.min(batchSize, size - from);
            batch.acceptRange(from, to);
        }
    }

    private void runParallel(int offset, int size, Batch parallel, @Nullable Runnable mainOnly, int active) {
        job = parallel;
        count = size;
        cursor.set(offset);
        pending.set(active);
        final Object[] threads = workers.elements();
        invited = 0;
        try {
            if (automatic && active > 1 && mainOnly == null) {
                assistAndScale(threads, active, offset);
            } else {
                wake(threads, active, false);
            }
            if (mainOnly != null) mainOnly.run();
            if (cursor.get() < size) serverJobs += claimRanges();
        } catch (Throwable problem) {
            failure.compareAndSet(null, problem);
        } finally {
            finishPhase(threads, active);
        }
        if (failure.get() != null) throwFailure();
    }

    private void startWorkers(int active) {
        while (workers.size() < active) {
            Worker worker = new Worker(workers.size());
            worker.start();
            workers.add(worker);
        }
    }

    private void throwFailure() {
        Throwable problem = failure.getAndSet(null);
        if (problem instanceof Error error) throw error;
        if (problem instanceof RuntimeException exception) throw exception;
        throw new IllegalStateException("Energy preparation failed", problem);
    }

    private void finishPhase(Object[] threads, int active) {
        invitations += invited;
        int withdraw = active - invited;
        if (pending.get() != 0 && cursor.get() >= count) {
            // Only the winner of READY -> IDLE can withdraw a parked worker. Claimed
            // batches always finish behind the barrier, even when a callback fails.
            for (int i = invited - 1; i >= 0; --i) {
                Worker worker = (Worker) threads[i];
                if (worker.dispatch.get() == Worker.READY
                    && worker.dispatch.compareAndSet(Worker.READY, Worker.IDLE)) ++withdraw;
            }
        }
        if (withdraw != 0) pending.addAndGet(-withdraw);
        awaitCompletion();
    }

    private long wake(Object[] threads, int limit, boolean measure) {
        long start = profile || measure ? System.nanoTime() : 0L;
        while (invited < limit && cursor.get() < count) {
            Worker worker = (Worker) threads[invited++];
            worker.dispatch.set(Worker.READY);
            LockSupport.unpark(worker);
        }
        if (!profile && !measure) return 0L;
        long elapsed = System.nanoTime() - start;
        if (profile) dispatchNanos += elapsed;
        return elapsed;
    }

    /** Only run after the private lane is known to be empty. No sampling callback is repeated. */
    private void assistAndScale(Object[] threads, int active, int offset) {
        long wakeCost = wake(threads, 1, true);
        // A fast prefix can be followed by expensive capabilities. Recheck a real
        // batch at each quarter while workers remain parked, at most four per phase.
        int stride = Math.max(batchSize, 1 + (count - offset - 1) / 4);
        for (long at = offset; at < count && invited < active; at += stride) {
            while (cursor.get() < at) serverJobs += claimBatch();
            if (cursor.get() >= count) break;
            long before = System.nanoTime();
            int done = claimBatch();
            long elapsed = System.nanoTime() - before;
            serverJobs += done;
            int limit = usefulWorkers(active, count - cursor.get(), done, elapsed, wakeCost);
            if (limit > invited) wake(threads, limit, false);
        }
    }

    /**
     * Estimate the remaining serial cost from one batch. Balance waking w threads
     * against the work per thread (w * wake ~ work / w). Re-estimate every phase;
     * this within-phase estimate never changes eligibility or the window.
     */
    static int usefulWorkers(int active, long remaining, int done, long elapsed, long wake) {
        if (remaining <= 0 || done == 0) return 1;
        double work = (double) remaining * Math.max(1L, elapsed) / done;
        return Math.min(active, Math.max(1, (int) Math.sqrt(work / Math.max(1L, wake))));
    }

    private int claimBatch() {
        long start = cursor.getAndAdd(batchSize);
        if (start >= count) return 0;
        int end = (int) Math.min(count, start + batchSize);
        job.acceptRange((int) start, end);
        return end - (int) start;
    }

    private int claimRanges() {
        int processed = 0, done;
        while ((done = claimBatch()) != 0) processed += done;
        return processed;
    }

    private void awaitCompletion() {
        if (pending.get() == 0) return;
        boolean interrupted = false;
        long start = System.nanoTime();
        // Give the final short batch a bounded chance to finish before a monitor handoff.
        for (int poll = 0; poll < FINAL_WORKER_POLLS && pending.get() == 1; ++poll) { }
        if (pending.get() == 0) {
            waitNanos += System.nanoTime() - start;
            return;
        }
        synchronized (completion) {
            // Publish before rechecking the count so that the last decrement either sees the
            // waiter or is observed here. The owner is the only possible waiter.
            waiting = true;
            try {
                while (pending.get() != 0) {
                    try {
                        completion.wait();
                    } catch (InterruptedException ignored) {
                        // No worker may outlive its input snapshot, even on server shutdown.
                        interrupted = true;
                    }
                }
            } finally {
                waiting = false;
            }
        }
        waitNanos += System.nanoTime() - start;
        if (interrupted) owner.interrupt();
    }

    @Override
    public void close() {
        if (Thread.currentThread() != owner || running) throw new IllegalStateException("Energy phase still in use");
        stopping = true;
        boolean interrupted = false;
        final Object[] threads = workers.elements();
        final int size = workers.size();
        for (int i = 0; i < size; ++i) LockSupport.unpark((Worker) threads[i]);
        for (int i = 0; i < size; ++i) {
            Worker worker = (Worker) threads[i];
            while (worker.isAlive()) {
                try {
                    worker.join();
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        }
        workers.clear();
        if (interrupted) owner.interrupt();
    }

    private final class Worker extends Thread {
        static final int IDLE = 0, READY = 1, EXECUTING = 2;
        final AtomicInteger dispatch = new AtomicInteger(IDLE);

        Worker(int index) {
            super("CFN energy " + (index + 1));
            setDaemon(true);
        }

        @Override
        public void run() {
            for (;;) {
                while (!dispatch.compareAndSet(READY, EXECUTING)) {
                    if (stopping) return;
                    LockSupport.park(this);
                    Thread.interrupted();
                }
                try {
                    claimRanges();
                } catch (Throwable problem) {
                    failure.compareAndSet(null, problem);
                } finally {
                    dispatch.set(IDLE);
                    if (pending.decrementAndGet() == 0 && waiting) {
                        synchronized (completion) {
                            completion.notify();
                        }
                    }
                }
            }
        }
    }
}
