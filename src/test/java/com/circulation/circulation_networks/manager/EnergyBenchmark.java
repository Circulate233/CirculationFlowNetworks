package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.energy.handler.MEKHandler;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.network.nodes.HubNode;
import com.circulation.circulation_networks.network.nodes.Node;
import com.circulation.circulation_networks.registry.NodeTypes;
import com.circulation.circulation_networks.utils.ChunkCoordUtils;
import com.sun.management.ThreadMXBean;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;

import java.io.File;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;

import static com.circulation.circulation_networks.api.IEnergyHandler.EnergyType.RECEIVE;
import static com.circulation.circulation_networks.api.IEnergyHandler.EnergyType.SEND;

/** Standalone channel workloads. Use the Gradle energyBenchmark task outside the unit test suite. */
public final class EnergyBenchmark implements AutoCloseable {
    private static final int PROCESSORS = Runtime.getRuntime().availableProcessors();
    private static final long TICK_NANOS = 50_000_000L;
    // A comparison loads the same fixtures against the old and new schedulers.
    // Their real rejection policies differ, so check each against its own exact call count.
    private static final boolean DIRECT = directTransfers();
    private static final boolean COMBINES = combinesSmallOffers();
    private static final boolean CLEAN_CHECKS = supportsCleanChecks();

    private static boolean supportsCleanChecks() {
        try {
            EnergyAccount.class.getDeclaredMethod("markClean", long.class);
            return true;
        } catch (NoSuchMethodException legacy) {
            return false;
        }
    }

    private static boolean combinesSmallOffers() {
        try {
            EnergyAccount.class.getDeclaredField("combineInputs");
            return true;
        } catch (NoSuchFieldException legacy) {
            return false;
        }
    }

    private static boolean directTransfers() {
        try {
            // Only the direct scheduler can initialize a budget without a
            // simulated query. The debit helper's signature can vary by build.
            EnergyBudget.class.getDeclaredMethod("initializeFallback", long.class, int.class);
            return true;
        } catch (NoSuchMethodException legacy) {
            return false;
        }
    }
    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final GarbageCollectorMXBean[] COLLECTORS = ManagementFactory.getGarbageCollectorMXBeans()
        .toArray(new GarbageCollectorMXBean[0]);
    private static final BigInteger WIDE = BigInteger.ONE.shiftLeft(65);
    private enum Scenario { INT, FE, SKEW, POLY, POLY_REFUSAL, POLY_BLOCKED, MIXED, BIG, SHORTAGE, FULL, PARTIAL,
        REFUSAL, BLOCKED, CHURN, SHARED, BACKEND, CROSS, CHARGING, PAIR, FILTER, PACKET, PACKETS,
        DIRECT_BLOCKED, TILE_BLOCKED, HANDLER_BLOCKED, BOTH_BLOCKED,
        FLAG, FLAG_REFUSAL, FLAG_BLOCKED, LAZY_BLOCKED, POLY_FLAG,
        MEK, MEK_FULL, MEK_EMPTY, MEK_MIXED, MEK_CHECK }

    private static final HandlerBindingPolicy PAIR = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK, HandlerBindingPolicy.RoleScope.FIXED,
        HandlerBindingPolicy.MappingScope.NONE, HandlerBindingPolicy.PairMatching.REQUIRED);
    private static final HandlerBindingPolicy MAPPED = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.STATIC, HandlerBindingPolicy.RoleScope.ENDPOINT_DYNAMIC,
        HandlerBindingPolicy.MappingScope.SHARED_BACKEND, HandlerBindingPolicy.PairMatching.NONE);
    private final MachineFixture[] machines;
    private final Scenario scenario;
    private final int ratio;
    private final boolean profile;
    private long beginNanos, routeNanos, settleNanos;
    private EnergyWorkers warmedPool;
    private final long buildStartGc;
    private long warmStartGc, warmEndGc;
    private boolean knownFull;
    private final ChargingLoad charging;
    private long epoch;
    private BigInteger expected = BigInteger.ZERO;

    public static void main(String[] args) throws Exception {
        int[] sizes = values(args, 0, "100,1000,10000,50000");
        int[] ratios = values(args, 1, "0,25,50,75,100");
        int[] counts = values(args, 2, "0,1,2,4,8,-1");
        int[] loads = values(args, 3, "0,512");
        int warmup = args.length > 4 ? Integer.parseInt(args[4]) : 60;
        int samples = args.length > 5 ? Integer.parseInt(args[5]) : 120;
        String[] scenarios = (args.length > 6 ? args[6] : "int").split(",");
        boolean profile = args.length > 7 && "profile".equalsIgnoreCase(args[7]);
        if (warmup < 1 || samples < 1) throw new IllegalArgumentException("warmup and samples must be positive");
        if (THREADS.isThreadAllocatedMemorySupported()) THREADS.setThreadAllocatedMemoryEnabled(true);
        if (THREADS.isThreadCpuTimeSupported()) THREADS.setThreadCpuTimeEnabled(true);
        System.out.println("FastUtil " + ObjectArrayList.class.getProtectionDomain().getCodeSource().getLocation());
        System.out.println("Scheduler " + EnergyScheduler.class.getProtectionDomain().getCodeSource().getLocation());
        System.out.printf("JVM %s, availableProcessors=%d, warmup=%d, samples=%d%n",
            System.getProperty("java.version"), PROCESSORS, warmup, samples);
        if (scenarios.length == 1 && "switch".equalsIgnoreCase(scenarios[0])) {
            measureSwitches(sizes, ratios, counts, loads, warmup, samples);
            return;
        }
        if (scenarios.length == 1 && "charge-grids".equalsIgnoreCase(scenarios[0])) {
            measureChargeGrids(sizes, loads, warmup, samples);
            return;
        }
        if (scenarios.length == 1 && "links".equalsIgnoreCase(scenarios[0])) {
            measureLinks(sizes, ratios, loads, warmup, samples);
            return;
        }
        if (scenarios.length == 1 && "warnings".equalsIgnoreCase(scenarios[0])) {
            measureWarnings(sizes, ratios, loads, warmup, samples);
            return;
        }
        if (scenarios.length == 1 && "unbind".equalsIgnoreCase(scenarios[0])) {
            measureUnbinding(sizes, loads, warmup, samples);
            return;
        }
        String reference = System.getProperty("cfn.benchmark.reference");
        String mode = args.length > 9 ? args[9].toLowerCase(Locale.ROOT) : "";
        boolean lookahead = "lookahead".equals(mode);
        boolean control = "repeat".equals(mode) || "order".equals(mode)
            || "relocate".equals(mode) || "rewarm".equals(mode);
        if (reference == null && ("isolate".equals(mode) || "collected".equals(mode) || "paced".equals(mode))) {
            throw new IllegalArgumentException("Isolation requires two networks");
        }
        boolean meter = Arrays.stream(scenarios).anyMatch(s -> "mek_check".equalsIgnoreCase(s));
        if (meter && (lookahead || control || scenarios.length != 1)) throw new IllegalArgumentException("Use mek_check alone");
        if ((lookahead || meter || control) && reference != null) throw new IllegalArgumentException("This comparison uses one network");
        System.out.println("scenario,machines,white_pct,workers,capacity,started,work,mean_ms,p95_ms,p99_ms,wait_ms,"
            + "bytes_tick,gc,queries_tick,fe_tick,phases_tick,jobs_tick,main_jobs_pct,worker_cpu_pct,main_cpu_pct,wake_requests_tick,"
            + "refusals_tick,setup_ms,dispatch_ms,begin_ms,route_ms,settle_ms,serial_phases_tick,simulations_tick,lazy_windows_tick"
            + (reference == null && !lookahead && !meter && !control ? "" : ",stage,round"));
        if (reference != null) {
            compare(new File(reference), scenarios, sizes, ratios, counts, loads, warmup, samples, profile,
                args.length > 8 ? Integer.parseInt(args[8]) : 4, mode,
                args.length > 10 ? Integer.parseInt(args[10]) : 1);
            return;
        }
        for (String name : scenarios) {
            Scenario scenario = Scenario.valueOf(name.toUpperCase(Locale.ROOT));
            for (int n : sizes) {
                if (n < 2 || (n & 1) != 0) throw new IllegalArgumentException("An even number of machines is required");
                for (int ratio : ratios) {
                    if (ratio < 0 || ratio > 100) throw new IllegalArgumentException("Invalid whitelist percentage");
                    try {
                        EnergyBenchmark network = new EnergyBenchmark(n, ratio, scenario, profile);
                        for (int work : loads) {
                            network.setWork(work);
                            for (int workers : counts) {
                                if (control) network.control(mode, workers, work, warmup, samples, Integer.parseInt(args[8]));
                                else if (lookahead) network.compareLookahead(workers, work, warmup, samples, Integer.parseInt(args[8]));
                                else if (meter) network.compareFullChecks(workers, work, warmup, samples,
                                    args.length > 8 ? Integer.parseInt(args[8]) : 16);
                                else network.measure(workers, work, warmup, samples, "");
                            }
                        }
                        network.drainEscrow();
                    } finally {
                        MachineFixture.INDEX.onServerStop();
                    }
                }
            }
        }
    }

    // Controls run on the exact same objects in one class loader. Only the
    // benchmark can request a collection, always outside the timed interval.
    private void control(String mode, int workers, int work, int warmup, int samples, int rounds) {
        if (rounds < 2 || (rounds & 1) != 0) throw new IllegalArgumentException("Use an even number of pairs");
        boolean order = "order".equals(mode);
        boolean collect = "relocate".equals(mode);
        boolean split = collect || "rewarm".equals(mode);
        if (order && (machines.length % 16 != 0 || scenario != Scenario.MEK_FULL && scenario != Scenario.POLY)) {
            throw new IllegalArgumentException("Use balanced 8-priority POLY or MEK_FULL fixtures");
        }
        warmUp(workers, warmup);
        for (int i = 0; i < 2 * rounds; ++i) {
            int round = split ? i % rounds + 1 : i / 2 + 1;
            boolean second = split ? i >= rounds : ((round - 1 + i) & 1) != 0;
            if (split && i == rounds) {
                if (collect) requestCollection();
                for (int j = 0; j < warmup; ++j) tick();
            }
            if (order) {
                assignPriorities(second);
                // Both arms restart the same queue histories. Restore the
                // short-source hint and let the controller observe the load.
                for (int j = 0; j < 12; ++j) tick();
            }
            String stage = order ? (second ? "clustered" : "striped")
                : collect ? (second ? "postgc" : "pregc")
                : split ? (second ? "late" : "early") : (second ? "b" : "a");
            sample(workers, work, samples, "," + stage + "," + round);
        }
    }

    private static void requestCollection() {
        long before = gcCount();
        System.gc();
        if (gcCount() == before) throw new IllegalStateException("Diagnostic collection did not complete");
    }

    // Change only the synthetic priority assignment, between complete
    // ticks. Same eight bucket sizes, same peers, same bindings and pool.
    private void assignPriorities(boolean clustered) {
        int width = machines.length / 16;
        for (int side = 0; side < 2; ++side) {
            GridParticipantIndex index = machines[side].slot.owner;
            for (int i = machines.length - 2 + side; i >= 0; i -= 2) index.remove(machines[i].slot);
            for (int i = side; i < machines.length; i += 2) {
                MachineFixture m = machines[i];
                m.priority = clustered ? 7 - (i >>> 1) / width : (i >>> 1) & 7;
                index.add(m.role, m.slot, m.priority);
            }
        }
    }

    /**
     * A/B on the same warmed graph. Only the cursor's eligibility hint changes,
     * between complete ticks. Keeping the bindings, pool and lifecycle plan fixed
     * separates budget lookahead costs from parallel begin-tick work. The field
     * is accessed only by this fixture so production needs no benchmark branch.
     */
    private void compareLookahead(int workers, int work, int warmup, int samples, int rounds) throws Exception {
        if (rounds < 2 || (rounds & 1) != 0 || workers == 0 || (scenario != Scenario.POLY && scenario != Scenario.FE
            && scenario != Scenario.MEK_FULL && scenario != Scenario.MEK_MIXED && scenario != Scenario.MEK)) {
            throw new IllegalArgumentException("Use a fixed channel, enabled workers and an even number of pairs");
        }
        warmUp(workers, warmup);
        var send = machines[0].slot.bucket.owner;
        var receive = machines[1].slot.bucket.owner;
        if (send == receive || send.size() + receive.size() != machines.length) throw new AssertionError("Unexpected channel");
        int generators = send.parallelCandidates(), sinks = receive.parallelCandidates();
        var candidates = PriorityRoleIndex.class.getDeclaredField("parallelCandidates");
        candidates.setAccessible(true);
        for (int round = 1; round <= rounds; ++round) {
            for (int run = 0; run < 2; ++run) {
                boolean lazy = ((round - 1 + run) & 1) != 0;
                try {
                    if (lazy) {
                        candidates.setInt(send, 0);
                        candidates.setInt(receive, 0);
                    }
                    // A disabled cursor does not maintain the one-source hint.
                    // Re-establish it before either clock starts, otherwise a
                    // switch back to normal can speculatively read a whole row.
                    tick();
                    sample(workers, work, samples, (lazy ? ",demand," : ",normal,") + round);
                    if (send.parallelCandidates() != (lazy ? 0 : generators)
                        || receive.parallelCandidates() != (lazy ? 0 : sinks)) throw new AssertionError("Topology changed");
                } finally {
                    candidates.setInt(send, generators);
                    candidates.setInt(receive, sinks);
                }
            }
        }
    }

    // The control is deliberately limited to permanently full, input-only
    // test tiles. Both sides keep real lifecycle work, priority and routing.
    private void compareFullChecks(int workers, int work, int warmup, int samples, int rounds) {
        if (!CLEAN_CHECKS || rounds < 2 || (rounds & 1) != 0) throw new IllegalArgumentException("Use an even number of pairs");
        knownFull = false;
        warmUp(workers, warmup);
        long reads = machines[1].queries;
        for (int round = 1; round <= rounds; ++round) {
            for (int run = 0; run < 2; ++run) {
                knownFull = ((round - 1 + run) & 1) == 0;
                tick();
                sample(workers, work, samples, (knownFull ? ",known," : ",live,") + round);
                if (!knownFull) reads += 1L + samples;
                for (int i = 1; i < machines.length; i += 2) {
                    var sink = (MekSinkFixture) machines[i];
                    if (sink.queries != reads || sink.capacityReads != reads || sink.received != 0 || sink.refused != 0
                        || sink.timer != 0 || sink.stage != 0) throw new AssertionError("Unexpected full receiver work");
                }
            }
        }
        knownFull = false;
    }

    // Two isolated copies of the same fixtures in one Java 8 VM. Alternate AB/BA close
    // together to reduce drift from compilation, system load and CPU frequency changes.
    private static void compare(File archive, String[] scenarios, int[] sizes, int[] ratios, int[] counts,
                                int[] loads, int warmup, int samples, boolean profile, int rounds, String mode,
                                int cohorts) throws Exception {
        boolean paced = "paced".equals(mode);
        boolean collected = "collected".equals(mode) || paced;
        boolean isolate = "isolate".equals(mode) || collected;
        boolean steady = "steady".equals(mode) || isolate;
        if (rounds < 1 || cohorts < 1 || rounds % cohorts != 0 || (!steady && cohorts != 1)) {
            throw new IllegalArgumentException("Use a positive number of pairs per group of warmed networks");
        }
        URLClassLoader app = (URLClassLoader) EnergyBenchmark.class.getClassLoader();
        URL[] common = app.getURLs();
        URL[] paths = new URL[common.length + 1];
        paths[0] = archive.toURI().toURL();
        System.arraycopy(common, 0, paths, 1, common.length);
        // Both sides run in sibling loaders, with the same reflective boundary outside the clock.
        try (URLClassLoader ref = new URLClassLoader(paths, app.getParent());
             URLClassLoader now = new URLClassLoader(common, app.getParent())) {
            URL source = ref.loadClass(EnergyScheduler.class.getName()).getProtectionDomain().getCodeSource().getLocation();
            URL current = now.loadClass(EnergyScheduler.class.getName()).getProtectionDomain().getCodeSource().getLocation();
            String frozen = System.getProperty("cfn.benchmark.candidate");
            if (frozen != null && !current.equals(new File(frozen).toURI().toURL())) {
                throw new IllegalStateException("The requested benchmark candidate is not first on the classpath");
            }
            if (!source.equals(paths[0]) || !current.equals(EnergyScheduler.class.getProtectionDomain().getCodeSource().getLocation())) {
                throw new IllegalStateException("Benchmark classpath does not match the two requested schedulers");
            }
            System.out.println("Reference " + source);
            System.out.println("Reference FE " + ref.getResource("com/circulation/circulation_networks/energy/handler/FEHandler.class"));
            System.out.println("Candidate " + current);
            System.out.println("Candidate FE " + now.getResource("com/circulation/circulation_networks/energy/handler/FEHandler.class"));
            String mek = "com/circulation/circulation_networks/energy/handler/MEKHandler.class";
            System.out.println("Reference Mekanism " + ref.getResource(mek));
            System.out.println("Candidate Mekanism " + now.getResource(mek));
            System.out.println("Reuse warmed networks: " + steady + ", cohorts=" + cohorts);
            Class<?>[] types = {ref.loadClass(EnergyBenchmark.class.getName()), now.loadClass(EnergyBenchmark.class.getName())};
            Method[] open = new Method[2], measure = new Method[2];
            for (int i = 0; i < 2; ++i) {
                open[i] = types[i].getMethod("openTrial", String.class, int[].class, boolean.class);
                measure[i] = types[i].getMethod("trial", String.class, int[].class, boolean.class, String.class, types[i]);
            }
            for (String name : scenarios) for (int n : sizes) for (int ratio : ratios) {
                if (n < 2 || (n & 1) != 0 || ratio < 0 || ratio > 100) throw new IllegalArgumentException();
                for (int work : loads) for (int workers : counts) {
                    int[] p = {n, ratio, workers, work, warmup, samples, paced ? 1 : 0};
                    for (int group = 0; group < cohorts; ++group) {
                        int first = group & 1;
                        // Diagnostic control: reset the heap before constructing either
                        // graph, never between the two sides or during measurements.
                        if (isolate) requestCollection();
                        // Alternate allocation and warmup order too. Each network keeps its workers and
                        // priorities for the whole group. The other pool is parked during measurement.
                        try (AutoCloseable one = steady ? (AutoCloseable) open[first].invoke(null, name, p, profile) : null;
                             AutoCloseable two = steady ? (AutoCloseable) open[1 - first].invoke(null, name, p, profile) : null) {
                            if (collected) {
                                // Both complete graphs survive the same collection.
                                // Give each an equal second warmup before the first clock.
                                requestCollection();
                                measure[first].invoke(null, name, p, profile, null, one);
                                measure[1 - first].invoke(null, name, p, profile, null, two);
                            }
                            int end = (group + 1) * (rounds / cohorts);
                            for (int round = end - rounds / cohorts + 1; round <= end; ++round) {
                                for (int run = 0; run < 2; ++run) {
                                    int side = (round - 1 + run) & 1;
                                    String suffix = (side == 0 ? ",before," : ",after,") + round;
                                    measure[side].invoke(null, name, p, profile, suffix, side == first ? one : two);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Reflective class-loader boundary. Each implementation owns its fixtures, static indexes and workers. */
    public static EnergyBenchmark openTrial(String name, int[] p, boolean profile) {
        Thread thread = Thread.currentThread();
        ClassLoader saved = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(EnergyBenchmark.class.getClassLoader());
            EnergyBenchmark network = new EnergyBenchmark(p[0], p[1], Scenario.valueOf(name.toUpperCase(Locale.ROOT)), profile);
            network.setWork(p[3]);
            network.warmUp(p[2], p[4]);
            return network;
        } catch (RuntimeException | Error failure) {
            MachineFixture.INDEX.onServerStop();
            throw failure;
        } finally {
            thread.setContextClassLoader(saved);
        }
    }

    public static void trial(String name, int[] p, boolean profile, String suffix, EnergyBenchmark prepared) {
        Thread thread = Thread.currentThread();
        ClassLoader saved = thread.getContextClassLoader();
        try (EnergyBenchmark fresh = prepared == null ? openTrial(name, p, profile) : null) {
            thread.setContextClassLoader(EnergyBenchmark.class.getClassLoader());
            EnergyBenchmark network = prepared == null ? fresh : prepared;
            if (suffix == null) {
                for (int j = 0; j < p[4]; ++j) network.tick();
            } else network.sample(p[2], p[3], p[5], suffix, p[6] != 0);
        } finally {
            thread.setContextClassLoader(saved);
        }
    }

    @Override public void close() {
        try { drainEscrow(); }
        finally { MachineFixture.INDEX.onServerStop(); }
    }

    // Measure the actual queue and commit path. Rejoining the channel and validating the result are untimed.
    private static void measureUnbinding(int[] sizes, int[] priorities, int warmup, int samples) {
        System.out.println("grids,machines,priorities,warmup,samples,mean_ms,p95_ms,p99_ms,bytes_batch");
        for (int n : sizes) {
            for (int levels : priorities) {
                if (levels <= 0 || n <= 0) throw new IllegalArgumentException("Expected a positive grid and priority count");
                UUID channel = UUID.randomUUID();
                Grid[] grids = new Grid[n];
                long[] elapsed = new long[samples];
                long[] noWorkers = new long[0];
                long total = 0, bytes = 0;
                try {
                    for (int i = 0; i < n; ++i) {
                        Grid grid = grids[i] = new Grid(UUID.randomUUID());
                        for (int j = 0; j < 4; ++j) {
                            var role = j == 1 ? RECEIVE : j == 2 ? IEnergyHandler.EnergyType.STORAGE : SEND;
                            new MachineFixture(4 * i + j, role, (j & 1) == 0).attach(grid, (i + j) % levels);
                        }
                    }
                    for (int round = -warmup; round < samples; ++round) {
                        for (Grid grid : grids) MachineFixture.INDEX.queueChannelBinding(grid, channel);
                        MachineFixture.INDEX.commitPendingUpdates();
                        RoutingGroup group = RoutingIndex.INSTANCE.channel(channel);
                        if (group == null || group.gridCount() != n || group.send().size() != 2 * n) {
                            throw new AssertionError("Incomplete channel join");
                        }
                        long before = allocated(noWorkers);
                        long start = System.nanoTime();
                        for (Grid grid : grids) MachineFixture.INDEX.queueChannelBinding(grid, HubNode.EMPTY);
                        MachineFixture.INDEX.commitPendingUpdates();
                        long time = System.nanoTime() - start;
                        if (round >= 0) {
                            bytes += allocated(noWorkers) - before;
                            total += elapsed[round] = time;
                        }
                        if (RoutingIndex.INSTANCE.channel(channel) != null || RoutingIndex.INSTANCE.size() != n) {
                            throw new AssertionError("Channel still active after unbinding");
                        }
                        for (Grid grid : grids) {
                            GridParticipantIndex index = grid.getParticipantIndex();
                            if (index.channelId() != null || index.send().size() != 2 || index.storage().size() != 1
                                || index.receive().size() != 1 || index.send().parallelCandidates() != 1
                                || index.storage().parallelCandidates() != 1 || index.receive().parallelCandidates() != 0) {
                                throw new AssertionError("Lost members in channel migration");
                            }
                        }
                    }
                    Arrays.sort(elapsed);
                    System.out.printf(Locale.ROOT, "%d,%d,%d,%d,%d,%.5f,%.5f,%.5f,%.1f%n",
                        n, 4 * n, levels, warmup, samples, total / 1e6 / samples,
                        elapsed[(int) Math.ceil(.95 * samples) - 1] / 1e6, elapsed[(int) Math.ceil(.99 * samples) - 1] / 1e6,
                        THREADS.isThreadAllocatedMemorySupported() ? (double) bytes / samples : -1d);
                } finally {
                    MachineFixture.INDEX.onServerStop();
                }
            }
        }
    }

    // Time collecting pre-bound targets, charging in grid order, distributing statistics and clearing the queues.
    private static void measureChargeGrids(int[] sizes, int[] loads, int warmup, int samples) {
        System.out.println("grids,active_grids,warmup,samples,mean_ms,p95_ms,p99_ms,bytes_tick,fe_tick");
        for (int n : sizes) {
            for (int active : loads) {
                if (n < 1 || active < 1 || active > n) continue;
                Grid[] grids = new Grid[n];
                UUID channel = UUID.randomUUID();
                ChargingManager manager = ChargingManager.INSTANCE;
                ChargingLoad items = new ChargingLoad(1);
                ChargeTargets[] queues = new ChargeTargets[active];
                long[] elapsed = new long[samples], noWorkers = new long[0];
                long total = 0, bytes = 0;
                try {
                    for (int i = 0; i < n; ++i) grids[i] = MachineFixture.channelGrid(channel);
                    MachineFixture source = new MachineFixture(1, SEND, false).attach(grids[0], 0);
                    source.budget = items.slotLimit * active;
                    for (int i = 0; i < active; ++i) queues[i] = new ChargeTargets();
                    for (int round = -warmup; round < samples; ++round) {
                        long tick = round + warmup + 1L;
                        MachineFixture.INDEX.beginServerTick(tick);
                        try {
                            EnergyScheduler.INSTANCE.route(tick);
                            for (ChargeTargets q : queues) q.bind(0, ItemStack.EMPTY, items);
                            long accepted = items.accepted;
                            long before = allocated(noWorkers);
                            long start = System.nanoTime();
                            for (int i = active - 1; i >= 0; --i) manager.queueTargets(grids[(int) ((long) i * n / active)], queues[i]);
                            manager.transferEnergyToTargets(tick);
                            manager.recycleChargeTargets();
                            long time = System.nanoTime() - start;
                            if (round >= 0) {
                                bytes += allocated(noWorkers) - before;
                                total += elapsed[round] = time;
                            }
                            if (items.accepted - accepted != source.budget || source.sent != items.accepted) {
                                throw new AssertionError("Incorrect charge amount");
                            }
                        } finally {
                            for (ChargeTargets q : queues) q.release();
                            EnergyScheduler.INSTANCE.endRouting(tick);
                            MachineFixture.INDEX.endServerTick(tick);
                        }
                    }
                    Arrays.sort(elapsed);
                    System.out.printf(Locale.ROOT, "%d,%d,%d,%d,%.5f,%.5f,%.5f,%.1f,%d%n",
                        n, active, warmup, samples, total / 1e6 / samples,
                        elapsed[(int) Math.ceil(.95 * samples) - 1] / 1e6, elapsed[(int) Math.ceil(.99 * samples) - 1] / 1e6,
                        THREADS.isThreadAllocatedMemorySupported() ? (double) bytes / samples : -1d, source.budget);
                } finally {
                    manager.onServerStop();
                    MachineFixture.INDEX.onServerStop();
                }
            }
        }
    }

    // Include snapshot comparison and per-player filtering. Network serialization is excluded.
    private static void measureWarnings(int[] sizes, int[] viewerCounts, int[] layouts, int warmup, int samples) {
        System.out.println("warnings,viewers,spread,warmup,samples,mean_ms,p95_ms,p99_ms,bytes_check,checks,visible");
        for (int n : sizes) {
            for (int viewers : viewerCounts) {
                for (int layout : layouts) {
                    if (n < 1 || viewers < 1 || layout < 0 || layout > 1) throw new IllegalArgumentException();
                    var players = new UUID[viewers];
                    int[] centers = new int[viewers];
                    var observers = new WarningObserverIndex(3);
                    var snapshots = new WarningSnapshotSynchronizer(60, () -> 0L);
                    var positions = new LongOpenHashSet();
                    String dimension = "0";
                    for (int i = 0; i < viewers; ++i) {
                        players[i] = new UUID(1, 1 + i);
                        centers[i] = (i - viewers / 2) * 256 * layout;
                        observers.update(players[i], dimension, centers[i] >> 4, 0);
                    }
                    for (int i = 0; i < n; ++i) {
                        int point = layout == 0 ? i : i / viewers;
                        int x = centers[i % viewers] + (point % 48) - 24;
                        int y = 64 + point / (48 * 48);
                        int z = (point / 48) % 48 - 24;
                        positions.add(new BlockPos(x, y, z).toLong());
                    }
                    if (positions.size() != n) throw new AssertionError("Unexpected overlapping positions");
                    long[] elapsed = new long[samples], noWorkers = new long[0], checks = {0}, visible = {0};
                    long total = 0, bytes = 0;
                    WarningSnapshotSynchronizer.SnapshotSink sink = (key, revision, result) -> visible[0] += result.size();
                    for (int round = -warmup; round < samples; ++round) {
                        if (round == 0) checks[0] = 0;
                        long before = allocated(noWorkers);
                        long start = System.nanoTime();
                        observers.preparePositions(dimension, positions);
                        for (int p = 0; p < viewers; ++p) {
                            int center = centers[p];
                            var nearby = observers.candidates(dimension, positions, center >> 4, 0);
                            snapshots.synchronize(players[p], dimension, (round + warmup) * 20L, nearby, packed -> {
                                ++checks[0];
                                double dx = ChunkCoordUtils.blockX(packed) + .5D - center;
                                double dy = ChunkCoordUtils.blockY(packed) + 1.25D - 64;
                                double dz = ChunkCoordUtils.blockZ(packed) + .5D;
                                return dx * dx + dy * dy + dz * dz <= 48 * 48;
                            }, sink);
                        }
                        long time = System.nanoTime() - start;
                        if (round >= 0) {
                            bytes += allocated(noWorkers) - before;
                            total += elapsed[round] = time;
                        }
                    }
                    long expected = (long) n * (layout == 0 ? viewers : 1);
                    if (visible[0] != expected * ((warmup + samples + 2L) / 3L)) throw new AssertionError("Changed visible set");
                    Arrays.sort(elapsed);
                    System.out.printf(Locale.ROOT, "%d,%d,%d,%d,%d,%.5f,%.5f,%.5f,%.1f,%d,%d%n",
                        n, viewers, layout, warmup, samples, total / 1e6 / samples,
                        elapsed[(int) Math.ceil(.95 * samples) - 1] / 1e6, elapsed[(int) Math.ceil(.99 * samples) - 1] / 1e6,
                        THREADS.isThreadAllocatedMemorySupported() ? (double) bytes / samples : -1d,
                        checks[0] / samples, expected);
                }
            }
        }
    }

    private static void measureLinks(int[] sizes, int[] widths, int[] layouts, int warmup, int samples) {
        System.out.println("nodes,links_per_node,layout,warmup,samples,mean_ms,p95_ms,p99_ms,bytes_check,bytes_node,components");
        for (int n : sizes) {
            for (int width : widths) {
                for (int layout : layouts) {
                    if (n < 4 || width < 1 || layout < 0 || layout > 2) throw new IllegalArgumentException();
                    var nodes = new ReferenceOpenHashSet<INode>(n);
                    var points = new Node[n];
                    var tag = new NBTTagCompound();
                    tag.setDouble("linkScope", 16);
                    long[] elapsed = new long[samples], noWorkers = new long[0];
                    long total = 0, bytes = 0, nodeBytes = 0;
                    try {
                        for (int i = 0; i < n; ++i) {
                            tag.setLong("pos", new BlockPos(i, 64, 0).toLong());
                            long before = allocated(noWorkers);
                            points[i] = new Node(NodeTypes.RELAY_NODE, tag);
                            if (i >= n / 2) nodeBytes += allocated(noWorkers) - before;
                            points[i].setActive(true);
                            nodes.add(points[i]);
                            for (int j = Math.max(0, i - width); j < i; ++j) {
                                if (layout == 2 && i >= n / 2 && j < n / 2) continue;
                                points[j].addNeighbor(points[i]);
                                if (layout != 1) points[i].addNeighbor(points[j]);
                            }
                        }
                        int expected = layout == 2 ? 2 : 1;
                        for (int round = -warmup; round < samples; ++round) {
                            long before = allocated(noWorkers);
                            long start = System.nanoTime();
                            var components = NetworkManager.connectedComponents(nodes);
                            long time = System.nanoTime() - start;
                            if (round >= 0) {
                                bytes += allocated(noWorkers) - before;
                                total += elapsed[round] = time;
                            }
                            int count = components == null ? 1 : components.size();
                            if (count != expected || count == 2 && components.get(0).size() != n / 2)
                                throw new AssertionError("Incorrect connected components " + count);
                        }
                        Arrays.sort(elapsed);
                        System.out.printf(Locale.ROOT, "%d,%d,%d,%d,%d,%.5f,%.5f,%.5f,%.1f,%.1f,%d%n",
                            n, width, layout, warmup, samples, total / 1e6 / samples,
                            elapsed[(int) Math.ceil(.95 * samples) - 1] / 1e6, elapsed[(int) Math.ceil(.99 * samples) - 1] / 1e6,
                            THREADS.isThreadAllocatedMemorySupported() ? (double) bytes / samples : -1d,
                            THREADS.isThreadAllocatedMemorySupported() ? (double) nodeBytes / (n - n / 2) : -1d, expected);
                    } finally {
                        MachineFixture.INDEX.onServerStop();
                    }
                }
            }
        }
    }

    /** Change query work without rebuilding the channel or its workers. Keep all printing out of the timeline. */
    private static void measureSwitches(int[] sizes, int[] ratios, int[] counts, int[] loads, int warmup, int samples) {
        System.out.println("machines,white_pct,workers,capacity,step,work,tick,elapsed_ns,phases,serial_phases,"
            + "jobs,main_jobs,wakes,wait_ns,expected_queries,expected_fe,handoffs,lazy_windows");
        for (int n : sizes) for (int ratio : ratios) for (int workers : counts) {
            if (n < 2 || (n & 1) != 0 || ratio < 0 || ratio > 100) throw new IllegalArgumentException();
            try (var network = new EnergyBenchmark(n, ratio, Scenario.FE, false)) {
                int total = Math.multiplyExact(loads.length, samples);
                long[] elapsed = new long[total], wait = new long[total], wakes = new long[total];
                long[] phases = new long[total], serial = new long[total], jobs = new long[total], main = new long[total];
                long[] handoffs = new long[total], lazy = new long[total];
                network.setWork(loads[0]);
                network.warmUp(workers, warmup);
                EnergyWorkers pool = network.warmedPool;
                for (int step = 0; step < loads.length; ++step) {
                    network.setWork(loads[step]);
                    for (int tick = 0; tick < samples; ++tick) {
                        int i = step * samples + tick;
                        long beforeWait = pool.waitNanos(), beforeWakes = pool.invitations();
                        long beforePhases = pool.phases(), beforeSerial = pool.serialPhases();
                        long beforeJobs = pool.jobs(), beforeMain = pool.serverJobs();
                        long beforeHandoffs = pool.handoffs(), beforeLazy = pool.lazyWindows();
                        long start = System.nanoTime();
                        network.tick();
                        elapsed[i] = System.nanoTime() - start;
                        wait[i] = pool.waitNanos() - beforeWait;
                        wakes[i] = pool.invitations() - beforeWakes;
                        phases[i] = pool.phases() - beforePhases;
                        serial[i] = pool.serialPhases() - beforeSerial;
                        jobs[i] = pool.jobs() - beforeJobs;
                        main[i] = pool.serverJobs() - beforeMain;
                        handoffs[i] = pool.handoffs() - beforeHandoffs;
                        lazy[i] = pool.lazyWindows() - beforeLazy;
                    }
                    for (MachineFixture machine : network.machines) {
                        if (machine.queries != network.epoch || machine.begins != network.epoch
                            || machine.sent + machine.received != network.epoch * 100L) {
                            throw new AssertionError("Callback count or throughput changed across a transition");
                        }
                    }
                    if (!network.received().equals(network.expected.multiply(BigInteger.valueOf(network.epoch)))) {
                        throw new AssertionError("Energy changed across a transition");
                    }
                }
                for (int i = 0; i < total; ++i) {
                    int step = i / samples;
                    System.out.printf(Locale.ROOT, "%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s,%d,%d%n",
                        n, ratio, workers, pool.capacity, step, loads[step], i % samples + 1, elapsed[i], phases[i],
                        serial[i], jobs[i], main[i], wakes[i], wait[i], n, network.expected, handoffs[i], lazy[i]);
                }
            }
        }
    }

    private static int[] values(String[] args, int i, String fallback) {
        return Arrays.stream((args.length > i ? args[i] : fallback).split(",")).mapToInt(Integer::parseInt).toArray();
    }

    private void setWork(int work) {
        // Same placement for serial and parallel comparisons. Each automatic-size
        // window starts with one quarter cheap queries, then the expensive tail.
        int window = Math.max(256, Math.max(0, PROCESSORS - 1) * 64);
        for (int i = 0; i < machines.length; ++i) {
            boolean cheap = scenario == Scenario.SKEW && (i >>> 1) % window < window / 4;
            machines[i].work = cheap ? 0 : work;
        }
    }

    // Four receiver classes at the same INT call sites. Rotate inside each priority,
    // so the rejecting priorities exercise all four implementations too.
    private static MachineFixture mixedHandlers(int id, IEnergyHandler.EnergyType role, boolean white) {
        return switch ((id >>> 4) & 3) {
            case 0 -> new ForgeEnergyFixture(id, role, white);
            case 1 -> new MachineFixture(id, role, white);
            case 2 -> new MachineFixture(id, role, white) {
                @Override public int canExtractInt(HubMetadata m) { return Math.min(100, super.canExtractInt(m)); }
                @Override public int canReceiveInt(HubMetadata m) { return Math.min(100, super.canReceiveInt(m)); }
                @Override public int extractInt(int n, HubMetadata m) { return super.extractInt(Math.min(100, n), m); }
                @Override public int receiveInt(int n, HubMetadata m) { return super.receiveInt(Math.min(100, n), m); }
            };
            default -> new MachineFixture(id, role, white) {
                @Override public int canExtractInt(HubMetadata m) { return Math.max(0, super.canExtractInt(m)); }
                @Override public int canReceiveInt(HubMetadata m) { return Math.max(0, super.canReceiveInt(m)); }
                @Override public int extractInt(int n, HubMetadata m) { return n <= 0 ? 0 : super.extractInt(n, m); }
                @Override public int receiveInt(int n, HubMetadata m) { return n <= 0 ? 0 : super.receiveInt(n, m); }
            };
        };
    }

    // Factorial control: always use separate tile and handler objects. Change only the
    // number of concrete classes at one or both interface calls. Every offer still executes.
    private static MachineFixture variant(int id, IEnergyHandler.EnergyType role, boolean white, boolean mixed) {
        if (!mixed) return new MachineFixture(id, role, white);
        return switch ((id >>> 4) & 3) {
            case 0 -> new MachineFixture(id, role, white);
            case 1 -> new MachineFixture(id, role, white) {
                @Override public int receiveInt(int n, HubMetadata m) { return super.receiveInt(n, m); }
            };
            case 2 -> new MachineFixture(id, role, white) {
                @Override public int receiveInt(int n, HubMetadata m) { return super.receiveInt(n, m); }
            };
            default -> new MachineFixture(id, role, white) {
                @Override public int receiveInt(int n, HubMetadata m) { return super.receiveInt(n, m); }
            };
        };
    }

    // Both versions see the same devices. The old scheduler discovers a
    // disabled input through an actual zero. The new one can read its flag.
    private static class Marked extends MachineFixture {
        int checks;
        Marked(int id, boolean white) { super(id, RECEIVE, white); }
        @Override public boolean isClean() {
            checkPreparation();
            ++checks;
            return reject;
        }
    }

    private static final class OnDemand extends Marked implements IEnergyHandler.OnDemandCleanCheck {
        OnDemand(int id, boolean white) { super(id, white); }
    }

    private static MachineFixture markedMixture(int id, boolean white) {
        return switch ((id >>> 4) & 3) {
            case 0 -> new ForgeEnergyFixture(id, RECEIVE, white);
            case 1 -> new Marked(id, white);
            case 2 -> new OnDemand(id, white);
            default -> new Marked(id, white) {
                @Override public int receiveInt(int n, HubMetadata m) { return super.receiveInt(n, m); }
            };
        };
    }

    private boolean splitFixture() {
        return scenario == Scenario.DIRECT_BLOCKED || scenario == Scenario.TILE_BLOCKED
            || scenario == Scenario.HANDLER_BLOCKED || scenario == Scenario.BOTH_BLOCKED;
    }

    private boolean allRefuse() {
        return scenario == Scenario.BLOCKED || scenario == Scenario.POLY_BLOCKED || splitFixture()
            || scenario == Scenario.FLAG_BLOCKED || scenario == Scenario.LAZY_BLOCKED || scenario == Scenario.POLY_FLAG;
    }

    private boolean someRefuse() {
        return scenario == Scenario.REFUSAL || scenario == Scenario.POLY_REFUSAL || scenario == Scenario.FLAG_REFUSAL
            || scenario == Scenario.MEK_MIXED;
    }

    private EnergyBenchmark(int count, int ratio, Scenario scenario, boolean profile) {
        buildStartGc = profile ? gcCount() : 0;
        this.profile = profile;
        this.ratio = ratio;
        this.scenario = scenario;
        UUID id = UUID.randomUUID();
        Grid send = MachineFixture.channelGrid(id);
        Grid receive = MachineFixture.channelGrid(id);
        machines = new MachineFixture[count];
        charging = scenario == Scenario.CHARGING ? new ChargingLoad(count) : null;
        for (int i = 0; i < count; ++i) {
            int pair = i >>> 1;
            int smallCount = scenario == Scenario.PACKET ? 1 : scenario == Scenario.PACKETS ? Math.min(8, count / 2) : 0;
            boolean producer = charging != null || (i & 1) == 0;
            boolean white = (i * 37) % 100 < ratio;
            IEnergyHandler.EnergyType role = producer ? SEND : RECEIVE;
            MachineFixture machine;
            // Mix all four states within each priority, not one state per priority.
            int mekLane = scenario == Scenario.MEK_MIXED ? (pair >>> 3) & 3 : -1;
            if (scenario == Scenario.MEK_EMPTY) {
                machine = producer ? new MekSourceFixture(i, white) : new ForgeEnergyFixture(i, role, white);
                if (producer) machine.budget = 0;
            } else if (scenario == Scenario.MEK || scenario == Scenario.MEK_FULL || scenario == Scenario.MEK_CHECK || mekLane >= 0) {
                machine = producer || mekLane == 0 ? new ForgeEnergyFixture(i, role, white) : new MekSinkFixture(i, white);
            } else if (scenario == Scenario.FE || scenario == Scenario.SKEW) machine = new ForgeEnergyFixture(i, role, white);
            else if (scenario == Scenario.POLY_FLAG) machine = producer ? mixedHandlers(i, role, white) : markedMixture(i, white);
            else if (!producer && scenario == Scenario.LAZY_BLOCKED) machine = new OnDemand(i, white);
            else if (!producer && (scenario == Scenario.FLAG || scenario == Scenario.FLAG_REFUSAL
                || scenario == Scenario.FLAG_BLOCKED)) machine = new Marked(i, white);
            else if (scenario == Scenario.POLY || scenario == Scenario.POLY_REFUSAL || scenario == Scenario.POLY_BLOCKED)
                machine = mixedHandlers(i, role, white);
            else if (splitFixture())
                machine = variant(i, role, white, scenario == Scenario.HANDLER_BLOCKED || scenario == Scenario.BOTH_BLOCKED);
            else if (i == 0 && (scenario == Scenario.PAIR || scenario == Scenario.FILTER)) {
                machine = new MachineFixture(i, role, white) {
                    @Override public boolean canExtract(IEnergyHandler target, HubMetadata metadata) {
                        requireServer();
                        return scenario == Scenario.PAIR || target == machines[1];
                    }
                };
                machine.policy = PAIR;
            } else if (scenario == Scenario.CROSS) {
                machine = new MachineFixture(pair, role, white) {
                    @Override public int cfn_getDimensionId() { return producer ? -1 : 1; }
                };
            } else if (scenario == Scenario.BACKEND && producer) {
                machine = new MachineFixture(i, IEnergyHandler.EnergyType.STORAGE, white);
            } else if (smallCount != 0 && pair >= smallCount && !producer) {
                machine = new MachineFixture(i, role, white) {
                    @Override public int receiveInt(int n, HubMetadata m) {
                        requireServer();
                        if (n >= 100) return super.receiveInt(n, m);
                        ++refused;
                        return 0;
                    }
                };
            } else if (scenario == Scenario.PARTIAL && !producer && pair % 4 == 0) {
                machine = new MachineFixture(i, role, white) {
                    @Override public int receiveInt(int n, HubMetadata m) {
                        return super.receiveInt(Math.min(n, 35), m);
                    }
                };
            } else machine = new MachineFixture(i, role, white);
            machines[i] = machine;
            if (scenario == Scenario.MIXED || scenario == Scenario.BIG) {
                machine.mode = (pair + (i & 1)) % 3 == 1 ? EnergyNumericType.INT : EnergyNumericType.LONG;
                if (pair % 4 == 1) {
                    machine.mode = EnergyNumericType.LONG;
                    machine.budget = 1L << 34;
                }
                if (scenario == Scenario.BIG) {
                    if (pair % 4 == 0) {
                        machine.mode = EnergyNumericType.BIG;
                        machine.wideLimit = WIDE;
                    } else if (i % 5 == 4 && pair % 4 != 1) {
                        machine.mode = EnergyNumericType.BIG;
                    }
                }
            }
            if (pair < smallCount) machine.budget = 1;
            if (scenario == Scenario.SHORTAGE && producer) machine.budget = 50;
            boolean full = scenario == Scenario.FULL || scenario == Scenario.MEK_FULL || scenario == Scenario.MEK_CHECK || mekLane == 2;
            if (full && !producer) machine.budget = 0;
            boolean rejects = mekLane >= 0 ? mekLane == 3 : allRefuse() || (someRefuse() && pair % 4 == 0);
            if (!producer && rejects) machine.reject = true;
            if (scenario == Scenario.MEK_CHECK && machine instanceof MekSinkFixture sink) {
                sink.attach(receive, pair % 8, new MEKHandler() {
                    @Override public boolean isClean() { return knownFull || super.isClean(); }
                });
            } else if (splitFixture()) {
                MachineFixture tile = variant(i, role, white, scenario == Scenario.TILE_BLOCKED || scenario == Scenario.BOTH_BLOCKED);
                tile.priority = pair % 8;
                machine.binding = tile.binding = MachineFixture.INDEX.bindBlockEntity(tile, machine, null);
                machine.slot = tile.slot = tile.join(producer ? send : receive, tile.binding.account(), tile.priority);
            } else if (scenario == Scenario.BACKEND && producer) {
                attachSharedStorage(machine, send, receive, i, pair % 8);
            } else if (scenario == Scenario.CROSS) {
                // This fixture has no Minecraft world. Pass the dimension explicitly, just as the
                // production tile registration path does, including equal positions across worlds.
                int dim = machine.cfn_getDimensionId();
                machine.priority = pair % 8;
                machine.binding = MachineFixture.INDEX.bind(new EnergyMachineManager.MachineState(
                    machine, machine, null, null, dim, machine.pos.toLong()));
                machine.slot = machine.join(producer ? send : receive, machine.binding.account(), machine.priority);
                if (machine.binding.dimensionId != dim) throw new AssertionError("Lost dimension");
            } else {
                int priority = scenario == Scenario.SKEW ? 0 : pair % 8;
                // Keep a non-matching head live for the entire pass, then satisfy its last consumer.
                if ((scenario == Scenario.FILTER && pair == 0) || pair < smallCount) priority = producer ? 8 : -1;
                machine.attach(producer ? send : receive, priority);
            }
            if (scenario == Scenario.SHARED && producer) machine.join(receive, machine.binding.account(), pair % 8);
            if (producer && !full && !rejects
                && (!DIRECT || COMBINES || smallCount == 0 || pair < smallCount)) {
                expected = expected.add(machine.wideLimit == null ? BigInteger.valueOf(machine.budget) : machine.wideLimit);
            }
        }
    }

    /** Two distinct endpoint bindings refer to one storage account, with one alias on each grid. */
    private static void attachSharedStorage(MachineFixture backend, Grid a, Grid b, int id, int priority) {
        MappedEnergyHandlerProvider provider = new MappedEnergyHandlerProvider() {
            public IEnergyHandler resolveRuntime(IEnergyHandler h, long epoch) { throw new AssertionError(); }
            public IEnergyHandler acquireSharedBackend(IEnergyHandler h) { return backend; }
            public void releaseSharedBackend(IEnergyHandler h, IEnergyHandler account) {
                if (account != backend) throw new AssertionError();
            }
        };
        for (int alias = 0; alias < 2; ++alias) {
            var tile = new MachineFixture(-1 - id * 2 - alias, backend.role, backend.white);
            tile.policy = MAPPED;
            tile.binding = MachineFixture.INDEX.bindBlockEntity(tile, tile, provider);
            tile.slot = tile.join(alias == 0 ? a : b, tile.binding.account(), priority);
            if (alias == 0) backend.binding = tile.binding;
            else if (tile.binding.account() != backend.binding.account()) throw new AssertionError("Duplicate backend");
        }
    }

    private void tick() {
        ++epoch;
        if (scenario == Scenario.CHURN) {
            for (int i = (int) (epoch % 100); i < machines.length; i += 100) {
                MachineFixture machine = machines[i];
                machine.priority = (machine.priority + 1) % 8;
                machine.slot.updatePriority(machine.priority);
            }
        }
        if (charging != null) charging.tick(epoch);
        else if (!profile) MachineFixture.tick(epoch);
        else {
            long start = System.nanoTime();
            MachineFixture.INDEX.beginServerTick(epoch);
            long began = System.nanoTime();
            long routed;
            try {
                EnergyScheduler.INSTANCE.route(epoch);
                routed = System.nanoTime();
            } finally {
                try { EnergyScheduler.INSTANCE.endRouting(epoch); }
                finally { MachineFixture.INDEX.endServerTick(epoch); }
            }
            beginNanos += began - start;
            routeNanos += routed - began;
            settleNanos += System.nanoTime() - routed;
        }
    }

    private void warmUp(int workers, int warmup) {
        if (profile) warmStartGc = gcCount();
        warmedPool = new EnergyWorkers(workers, PROCESSORS, 64, 16, 256, 4);
        warmedPool.profile = profile;
        MachineFixture.INDEX.useWorkers(warmedPool);
        for (int i = 0; i < warmup; ++i) tick();
        if (profile) warmEndGc = gcCount();
    }

    private void measure(int workers, int work, int warmup, int samples, String suffix) {
        warmUp(workers, warmup);
        sample(workers, work, samples, suffix);
    }

    // Older versions lack these counters. Keep reflection outside the timed interval.
    private static long counter(EnergyWorkers pool, String name) {
        try {
            return (long) EnergyWorkers.class.getDeclaredMethod(name).invoke(pool);
        } catch (NoSuchMethodException priorVersion) {
            return 0;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static long compilerTime() {
        var compiler = ManagementFactory.getCompilationMXBean();
        return compiler == null || !compiler.isCompilationTimeMonitoringSupported() ? -1 : compiler.getTotalCompilationTime();
    }

    private void sample(int workers, int work, int samples, String suffix) {
        sample(workers, work, samples, suffix, false);
    }

    private void sample(int workers, int work, int samples, String suffix, boolean paced) {
        boolean trace = profile && machines.length >= 16384;
        boolean traceCpu = trace && THREADS.isCurrentThreadCpuTimeSupported() && THREADS.isThreadCpuTimeEnabled();
        long compiled = trace ? compilerTime() : -1;
        EnergyWorkers pool = warmedPool;
        long setup = pool.sampleSetupNanos, dispatch = pool.dispatchNanos;
        beginNanos = routeNanos = settleNanos = 0;
        long refused = refusals();
        long simulations = simulations();
        long serial = counter(pool, "serialPhases"), lazy = counter(pool, "lazyWindows");
        long[] elapsed = new long[samples];
        long[] ids = new long[pool.startedCount()];
        for (int i = 0; i < ids.length; ++i) ids[i] = pool.workerId(i);
        long beforeGC = gcCount();
        long wait = pool.waitNanos();
        long invitations = pool.invitations();
        long phases = pool.phases(), jobs = pool.jobs(), mainJobs = pool.serverJobs();
        long queries = queries();
        BigInteger received = received();
        long mainCpu = cpu(Thread.currentThread().getId());
        long workerCpu = cpu(ids);
        long before = allocated(ids);
        long total = 0;
        // Warmup stays unpaced. A paced trial allows the pool to park before
        // each measured tick, including the first one. Never charge idle time
        // to the energy scheduler or sleep after an overrun.
        long previous = paced ? System.nanoTime() : 0L;
        long firstStart = 0L;
        // Keep the matching stage durations for the same slowest tick. Maxima
        // of unrelated ticks would not explain where that time was spent.
        int peak = 0;
        long previousBegin = 0, previousRoute = 0, previousSettle = 0, previousWait = wait;
        long peakBegin = 0, peakRoute = 0, peakSettle = 0, peakWait = 0, peakCpu = -1L;
        for (int i = 0; i < samples; ++i) {
            if (paced) {
                long delay;
                while ((delay = TICK_NANOS - (System.nanoTime() - previous)) > 0) {
                    if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Benchmark interrupted");
                    LockSupport.parkNanos(delay);
                }
            }
            // CPU time is coarse on Windows. Use only to diagnose long stalls,
            // and keep both reads outside the wall clock for the tick.
            long cpuStart = traceCpu ? THREADS.getCurrentThreadCpuTime() : -1L;
            long start = System.nanoTime();
            tick();
            elapsed[i] = System.nanoTime() - start;
            total += elapsed[i];
            if (trace) {
                long waited = pool.waitNanos();
                if (i == 0 || elapsed[i] > elapsed[peak]) {
                    peak = i;
                    if (cpuStart >= 0L) peakCpu = THREADS.getCurrentThreadCpuTime() - cpuStart;
                    peakBegin = beginNanos - previousBegin;
                    peakRoute = routeNanos - previousRoute;
                    peakSettle = settleNanos - previousSettle;
                    peakWait = waited - previousWait;
                }
                previousBegin = beginNanos;
                previousRoute = routeNanos;
                previousSettle = settleNanos;
                previousWait = waited;
            }
            if (i == 0) firstStart = start;
            previous = start;
        }
        long allocation = allocated(ids) - before;
        workerCpu = cpu(ids) - workerCpu;
        mainCpu = cpu(Thread.currentThread().getId()) - mainCpu;
        long gc = gcCount() - beforeGC;
        wait = pool.waitNanos() - wait;
        phases = pool.phases() - phases;
        jobs = pool.jobs() - jobs;
        mainJobs = pool.serverJobs() - mainJobs;
        queries = queries() - queries;
        refused = refusals() - refused;
        simulations = simulations() - simulations;
        if (DIRECT && simulations != 0) throw new AssertionError("Unexpected FE simulation during routing");
        if (scenario == Scenario.FLAG || scenario == Scenario.FLAG_REFUSAL || scenario == Scenario.FLAG_BLOCKED
            || scenario == Scenario.LAZY_BLOCKED || scenario == Scenario.POLY_FLAG) {
            for (MachineFixture machine : machines) {
                if (!(machine instanceof Marked marked)) continue;
                boolean skipped = CLEAN_CHECKS && marked.reject;
                if (marked.checks != (CLEAN_CHECKS ? epoch : 0)
                    || marked.queries != (skipped ? 0 : epoch)
                    || marked.numericCalls != (skipped ? 0 : epoch)
                    || marked.begins != (skipped && !(marked instanceof OnDemand) ? 0 : epoch)) {
                    throw new AssertionError("Unexpected clean handler activity at " + marked.pos + " in epoch " + epoch);
                }
            }
        }
        if (CLEAN_CHECKS && (scenario == Scenario.MEK || scenario == Scenario.MEK_FULL || scenario == Scenario.MEK_MIXED)) {
            for (MachineFixture machine : machines) {
                if (machine instanceof MekSinkFixture sink && (sink.queries != epoch || sink.capacityReads != epoch)) {
                    throw new AssertionError("Expected one Mekanism balance and capacity read per round at " + sink.pos);
                }
            }
        }
        if (scenario == Scenario.MEK_EMPTY) {
            for (MachineFixture machine : machines) {
                if (machine instanceof MekSourceFixture source) {
                    if (source.queries != epoch || source.capacityReads != 0 || source.sent != 0) {
                        throw new AssertionError("Expected only one balance read at " + source.pos);
                    }
                } else if (machine.queries != 0 || machine.received != 0) {
                    throw new AssertionError("No receiver should be visited without supply");
                }
            }
        }
        checkRefusals(refused, samples);
        received = received().subtract(received);
        if (!received.equals(expected.multiply(BigInteger.valueOf(samples)))) {
            throw new AssertionError(scenario + " received " + received + ", expected " + expected + " x " + samples);
        }
        if (scenario == Scenario.INT || scenario == Scenario.FE || scenario == Scenario.SKEW || scenario == Scenario.MIXED
            || scenario == Scenario.BIG || scenario == Scenario.POLY || scenario == Scenario.CHURN || scenario == Scenario.SHARED
            || scenario == Scenario.BACKEND || scenario == Scenario.CROSS
            || scenario == Scenario.PAIR || scenario == Scenario.FILTER
            || !DIRECT && (scenario == Scenario.PACKET || scenario == Scenario.PACKETS)) {
            for (MachineFixture machine : machines) {
                if (machine.queries != epoch || machine.begins != epoch) {
                    throw new AssertionError("Unexpected sample count at " + machine.pos + " in epoch " + epoch);
                }
            }
        }
        Arrays.sort(elapsed);
        if (trace) {
            Runtime runtime = Runtime.getRuntime();
            int over = 0;
            for (int i = samples - 1; i >= 0 && elapsed[i] > TICK_NANOS; --i) ++over;
            if (peakBegin + peakRoute + peakSettle > elapsed[samples - 1] || peakWait > elapsed[samples - 1]) {
                throw new AssertionError("Inconsistent stage durations in slowest tick");
            }
            System.out.printf(Locale.ROOT, "# batch,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                epoch, beforeGC, runtime.totalMemory() - runtime.freeMemory(), compiled,
                compiled < 0 ? -1L : compilerTime() - compiled, elapsed[0], elapsed[(samples - 1) / 2],
                elapsed[(int) Math.ceil(0.9 * samples) - 1], elapsed[samples - 1], buildStartGc, warmStartGc, warmEndGc,
                over, samples < 2 ? 0L : (previous - firstStart) / (samples - 1),
                peak + 1, peakBegin, peakRoute, peakSettle, peakWait, peakCpu);
        }
        System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%.5f,%.5f,%.5f,%.5f,%.1f,%d,%.2f,%s,"
                + "%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.5f,%.5f,%.5f,%.5f,%.5f,%.4f,%.2f,%.4f%s%n",
            scenario, machines.length, ratio, workers, pool.capacity, pool.startedCount(), work, total / 1e6 / samples,
            elapsed[(int) Math.ceil(.95 * samples) - 1] / 1e6, elapsed[(int) Math.ceil(.99 * samples) - 1] / 1e6,
            wait / 1e6 / samples, before < 0 ? -1d : (double) allocation / samples, gc, (double) queries / samples,
            received.divide(BigInteger.valueOf(samples)), (double) phases / samples, (double) jobs / samples,
            jobs == 0 ? 0 : 100d * mainJobs / jobs, ids.length == 0 ? 0 : cpuPercent(workerCpu, total, ids.length),
            cpuPercent(mainCpu, total, 1), (double) (pool.invitations() - invitations) / samples,
            (double) refused / samples, (pool.sampleSetupNanos - setup) / 1e6 / samples,
            (pool.dispatchNanos - dispatch) / 1e6 / samples, beginNanos / 1e6 / samples,
            routeNanos / 1e6 / samples, settleNanos / 1e6 / samples,
            (double) (counter(pool, "serialPhases") - serial) / samples, (double) simulations / samples,
            (double) (counter(pool, "lazyWindows") - lazy) / samples, suffix);
    }

    private long simulations() {
        long count = 0;
        for (MachineFixture machine : machines) {
            if (machine instanceof ForgeEnergyFixture fe) count += fe.simulations;
        }
        return count;
    }

    private long refusals() {
        long count = 0;
        for (MachineFixture machine : machines) count += machine.refused;
        return count;
    }

    // A send-only FE capability cannot refund itself. Let the simulated receivers
    // consume the held energy after timing, without allowing any new extraction.
    private void drainEscrow() {
        if (!allRefuse() && !someRefuse()) return;
        BigInteger before = received(), held = BigInteger.ZERO;
        for (MachineFixture machine : machines) {
            if (machine.role == SEND) {
                held = held.add(machine.binding.account().reservedAmount());
                machine.budget = 0;
            } else {
                machine.reject = false;
            }
        }
        tick();
        if (!received().equals(before.add(held))) throw new AssertionError("Failed to consume the held FE");
        for (MachineFixture machine : machines) {
            if (machine.binding.account().hasReservedExtract()) throw new AssertionError("Escrow survived recovery");
        }
    }

    private void checkRefusals(long refused, int samples) {
        if (scenario == Scenario.PACKET || scenario == Scenario.PACKETS) {
            long small = scenario == Scenario.PACKET ? 1 : Math.min(8, machines.length / 2);
            long expected = (COMBINES ? 0 : DIRECT ? 1 : small) * (machines.length / 2 - small) * samples;
            if (refused != expected) throw new AssertionError(scenario + " refused " + refused + " vs " + expected);
            return;
        }
        if (!someRefuse() && !allRefuse()) return;
        // All offers are 100 FE. Each successful receiver exhausts exactly one source.
        // Earlier schedulers retry each remaining source. Direct transfers
        // stop after one real zero, and a clean device needs no transaction.
        long remaining = machines.length / 2, expected = 0;
        for (int priority = 7; priority >= 0; --priority) {
            for (int pair = priority; pair < machines.length / 2; pair += 8) {
                MachineFixture receiver = machines[2 * pair + 1];
                if (receiver.budget == 0) continue;
                if (receiver.reject && CLEAN_CHECKS && receiver instanceof Marked) continue;
                if (receiver.reject) expected += DIRECT ? 1 : remaining;
                else --remaining;
            }
        }
        if (refused != expected * samples) {
            throw new AssertionError(scenario + " refused " + refused + ", expected " + expected + " x " + samples);
        }
    }

    private long queries() {
        long queries = 0;
        for (MachineFixture machine : machines) queries += machine.queries;
        return queries;
    }

    private BigInteger received() {
        long received = charging == null ? 0 : charging.accepted;
        long sent = 0;
        BigInteger bigSent = BigInteger.ZERO, bigReceived = BigInteger.ZERO;
        for (MachineFixture machine : machines) {
            sent += machine.sent;
            received += machine.received;
            bigSent = bigSent.add(machine.wideSent);
            bigReceived = bigReceived.add(machine.wideReceived);
        }
        BigInteger actual = bigReceived.add(BigInteger.valueOf(received));
        BigInteger drawn = bigSent.add(BigInteger.valueOf(sent));
        BigInteger held = BigInteger.ZERO;
        if (someRefuse() || allRefuse() || scenario == Scenario.PARTIAL) {
            for (MachineFixture machine : machines) held = held.add(machine.binding.account().reservedAmount());
        }
        if (!drawn.equals(actual.add(held))) {
            throw new AssertionError("Energy conservation failed: " + drawn + " vs " + actual + " + " + held);
        }
        return actual;
    }

    private static long gcCount() {
        long sum = 0;
        for (GarbageCollectorMXBean collector : COLLECTORS) sum += Math.max(0, collector.getCollectionCount());
        return sum;
    }

    private static long allocated(long[] ids) {
        if (!THREADS.isThreadAllocatedMemorySupported()) return -1;
        long sum = Math.max(0, THREADS.getThreadAllocatedBytes(Thread.currentThread().getId()));
        for (long id : ids) sum += Math.max(0, THREADS.getThreadAllocatedBytes(id));
        return sum;
    }

    private static double cpuPercent(long cpu, long elapsed, int threads) {
        // Windows can expose thread CPU time in ~15.6 ms increments. Exclude very short measurement windows.
        if (elapsed < 250_000_000L || !THREADS.isThreadCpuTimeSupported()) return -1;
        return 100d * cpu / elapsed / threads;
    }

    private static long cpu(long[] ids) {
        long sum = 0;
        for (long id : ids) sum += cpu(id);
        return sum;
    }

    private static long cpu(long id) {
        return THREADS.isThreadCpuTimeSupported() ? Math.max(0, THREADS.getThreadCpuTime(id)) : 0;
    }

    /** Sixteen players, four active slots each. Exercise binding, live demand and routing without world lookup. */
    private static final class ChargingLoad implements ChargingManager.ReusableItemManager {
        private final ObjectArrayList<ChargeTargets> players = new ObjectArrayList<>(16);
        private final long slotLimit;
        private long accepted;

        ChargingLoad(int count) {
            slotLimit = (100L * count + 63) / 64;
            for (int i = 0; i < 16; ++i) players.add(new ChargeTargets());
        }

        void tick(long epoch) {
            final Object[] data = players.elements();
            MachineFixture.INDEX.beginServerTick(epoch);
            try {
                EnergyScheduler.INSTANCE.route(epoch);
                for (int i = 0; i < 16; ++i) {
                    ChargeTargets targets = (ChargeTargets) data[i];
                    for (int slot = 0; slot < 4; ++slot) targets.bind(slot, ItemStack.EMPTY, this);
                }
                EnergyScheduler.transferEnergy(RoutingIndex.INSTANCE.at(0).send(), players,
                    EnergyMachineManager.Status.EXTRACT, epoch);
            } finally {
                for (int i = 0; i < 16; ++i) ((ChargeTargets) data[i]).release();
                EnergyScheduler.INSTANCE.endRouting(epoch);
                MachineFixture.INDEX.endServerTick(epoch);
            }
        }

        public boolean isAvailable(TileEntity tile) { return false; }
        public boolean isAvailable(ItemStack stack) { return true; }
        public Class<? extends IEnergyHandler> getEnergyHandlerClass() { return MachineFixture.class; }
        public int getPriority() { return 0; }
        public IEnergyHandler newBlockEntityInstance() { throw new AssertionError(); }
        public IEnergyHandler newItemInstance() {
            return new MachineFixture(0, RECEIVE, false) {
                @Override public void bindItem(ItemStack stack, HubMetadata m) { requireServer(); budget = slotLimit; }
                @Override public int receiveInt(int n, HubMetadata m) {
                    requireServer();
                    if (n > budget) throw new AssertionError("Item received more than its budget");
                    accepted += n;
                    budget -= n;
                    return n;
                }
            };
        }
    }
}
