package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayFIFOQueue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.nbt.NBTTagCompound;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

/**
 * The server captures NBT and owns revisions. One session-local writer sees only file names and
 * detached NBT. An old completion can never acknowledge a newer snapshot or a retired grid.
 */
public final class DatPersistenceScheduler {
    private static final long SAVE_DELAY_TICKS = 20L;
    private static final long FORCE_SAVE_TICKS = 200L;
    private static final long RETRY_DELAY_TICKS = 20L;
    private static final Target[] TARGETS = Target.values();
    public static final DatPersistenceScheduler INSTANCE = new DatPersistenceScheduler(DatFileStore::write);

    private final TargetState[] states = new TargetState[TARGETS.length];
    private final Object2ObjectOpenHashMap<File, Write> latest = new Object2ObjectOpenHashMap<>();
    private final ObjectArrayList<Write> retries = new ObjectArrayList<>();
    private final WriteAction action;
    private Writer writer;
    private long currentTick;
    private boolean closed;

    DatPersistenceScheduler(WriteAction action) {
        this.action = action;
        reset();
    }

    public void markDirty(Target target) {
        if (closed) return;
        TargetState state = states[target.ordinal()];
        if (!state.pending) {
            state.pending = true;
            state.firstDirtyTick = currentTick;
        }
        ++state.revision;
        state.lastDirtyTick = currentTick;
    }

    long revision(Target target) {
        return states[target.ordinal()].revision;
    }

    boolean dirty(Target target) {
        TargetState state = states[target.ordinal()];
        return state.revision != state.saved;
    }

    public void onServerTick() {
        if (closed) return;
        pollWrites(false);
        for (Target target : TARGETS) {
            TargetState state = states[target.ordinal()];
            if (state.pending && currentTick - state.lastAttemptTick >= RETRY_DELAY_TICKS
                && (currentTick - state.lastDirtyTick >= SAVE_DELAY_TICKS
                || currentTick - state.firstDirtyTick >= FORCE_SAVE_TICKS)) capture(target);
        }
        ++currentTick;
    }

    private void capture(Target target) {
        TargetState state = states[target.ordinal()];
        long revision = state.revision;
        state.lastAttemptTick = currentTick;
        try {
            boolean captured;
            NetworkManager.INSTANCE.beginCallbacks();
            try {
                captured = target.save();
            } finally {
                // A custom serializer can load a chunk or remove a node. Publish those changes
                // before comparing revisions so they are included in the final shutdown pass.
                NetworkManager.INSTANCE.endCallbacks();
            }
            state.pending = !captured || state.revision != revision;
        } catch (RuntimeException exception) {
            state.pending = true;
            CirculationFlowNetworks.LOGGER.error("Failed to snapshot {}", target, exception);
        }
    }

    boolean scheduled(File file, long revision) {
        Write previous = latest.get(file);
        return previous != null && previous.revision == revision && previous.snapshot != null;
    }

    void save(Target target, long revision, File file, @Nullable NBTTagCompound nbt) {
        enqueue(new Write(target, revision, null, file, nbt));
    }

    void saveGrid(UUID id, long revision, File file, NBTTagCompound nbt) {
        enqueue(new Write(Target.NETWORK_GRID, revision, id, file, nbt));
    }

    void retireGrid(File file) {
        enqueue(new Write(Target.NETWORK_GRID, revision(Target.NETWORK_GRID), null, file, null));
    }

    private void enqueue(Write write) {
        if (closed) throw new IllegalStateException("Save session has ended");
        if (writer == null) {
            writer = new Writer(action);
            writer.start();
        }
        latest.put(write.file, write);
        writer.submit(write);
    }

    private void pollWrites(boolean force) {
        if (writer == null || (latest.isEmpty() && retries.isEmpty())) return;
        for (Write write; (write = writer.completed()) != null;) {
            if (latest.get(write.file) != write) continue;
            if (write.failure != null) {
                write.retryAt = currentTick + RETRY_DELAY_TICKS;
                retries.add(write);
                CirculationFlowNetworks.LOGGER.error("Could not save {}. Keeping revision {} for retry",
                    write.file, write.revision, write.failure);
                continue;
            }
            latest.remove(write.file);
            if (write.target == Target.NETWORK_GRID) {
                if (write.gridId != null) NetworkManager.INSTANCE.confirmGridSaved(write.gridId, write.revision);
            } else {
                TargetState state = states[write.target.ordinal()];
                if (state.revision == write.revision) state.saved = write.revision;
            }
        }
        for (int i = retries.size() - 1; i >= 0; --i) {
            Write write = retries.get(i);
            if (latest.get(write.file) == write) {
                if (!force && currentTick < write.retryAt) continue;
                write.failure = null;
                writer.submit(write);
            }
            MachineBindingIndex.swapRemove(retries, i);
        }
    }

    /** The first pass includes every manager. A serialization hook may dirty this or an earlier target. */
    public boolean saveAndStop() {
        if (closed) return latest.isEmpty() && !hasPendingSnapshots();
        try {
            for (Target target : TARGETS) capture(target);
            // Bound callbacks which perpetually modify their own snapshot. Report them instead of
            // blocking server shutdown indefinitely or claiming the last revision was saved.
            for (int pass = 0; pass < TARGETS.length && hasPendingSnapshots(); ++pass) {
                for (Target target : TARGETS) {
                    if (states[target.ordinal()].pending) capture(target);
                }
            }
        } finally {
            closed = true;
        }
        boolean saved = finishWrites();
        for (Target target : TARGETS) {
            TargetState state = states[target.ordinal()];
            if (state.pending) {
                CirculationFlowNetworks.LOGGER.error("Could not capture final revision {} of {}", state.revision, target);
                saved = false;
            }
        }
        return saved;
    }

    private boolean hasPendingSnapshots() {
        for (TargetState state : states) if (state.pending) return true;
        return false;
    }

    boolean finishWrites() {
        if (writer == null) return latest.isEmpty();
        try {
            writer.awaitIdle();
            pollWrites(true);
        } finally {
            writer.finish();
            try {
                pollWrites(false);
            } finally {
                writer = null;
            }
        }
        if (!latest.isEmpty()) {
            CirculationFlowNetworks.LOGGER.error("Unsaved data after final retry for {}", latest.keySet());
            return false;
        }
        return true;
    }

    /** Release even failed snapshots on teardown. Never publish them into the next world's session. */
    public void closeSession() {
        try {
            reset();
        } finally {
            closed = true;
        }
    }

    public void reset() {
        if (writer != null) finishWrites();
        latest.clear();
        retries.clear();
        closed = false;
        currentTick = 0L;
        for (int i = 0; i < states.length; ++i) states[i] = new TargetState();
    }

    public enum Target {
        NETWORK_GRID, POCKET_NODE, HUB_CHANNEL, ENERGY_TYPE_OVERRIDE;

        boolean save() {
            return switch (this) {
                case NETWORK_GRID -> NetworkManager.INSTANCE.saveGrid();
                case POCKET_NODE -> PocketNodeManager.INSTANCE.save();
                case HUB_CHANNEL -> HubChannelManager.INSTANCE.save();
                case ENERGY_TYPE_OVERRIDE -> EnergyTypeOverrideManager.save();
            };
        }
    }

    private static final class TargetState {
        boolean pending;
        long revision, saved, firstDirtyTick, lastDirtyTick;
        long lastAttemptTick = -RETRY_DELAY_TICKS;
    }

    @FunctionalInterface
    interface WriteAction {
        void write(File file, @Nullable NBTTagCompound data) throws IOException;
    }

    private static final class Write {
        final Target target;
        final long revision;
        @Nullable final UUID gridId;
        final File file;
        @Nullable final NBTTagCompound snapshot;
        @Nullable Throwable failure;
        long retryAt;

        Write(Target target, long revision, @Nullable UUID gridId, File file, @Nullable NBTTagCompound data) {
            this.target = target;
            this.revision = revision;
            this.gridId = gridId;
            this.file = file;
            // Node implementations may return tags also retained by live tile entities.
            snapshot = data == null ? null : data.copy();
        }
    }

    /** A file occupies at most one queued position in addition to its currently executing write. */
    private static final class Writer extends Thread {
        private final WriteAction action;
        private final ObjectArrayFIFOQueue<File> order = new ObjectArrayFIFOQueue<>();
        private final Object2ObjectOpenHashMap<File, Write> pending = new Object2ObjectOpenHashMap<>();
        private final ObjectArrayFIFOQueue<Write> done = new ObjectArrayFIFOQueue<>();
        private boolean busy, stopping;

        Writer(WriteAction action) {
            super("CFN world saves");
            this.action = action;
            setDaemon(true);
        }

        synchronized void submit(Write write) {
            if (stopping) throw new IllegalStateException("Save session closed");
            if (pending.put(write.file, write) == null) order.enqueue(write.file);
            notifyAll();
        }

        @Nullable synchronized Write completed() {
            return done.isEmpty() ? null : done.dequeue();
        }

        synchronized void awaitIdle() {
            boolean interrupted = false;
            while (busy || !order.isEmpty()) {
                try { wait(); }
                catch (InterruptedException ignored) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }

        void finish() {
            synchronized (this) {
                stopping = true;
                notifyAll();
            }
            boolean interrupted = false;
            while (isAlive()) {
                try { join(); }
                catch (InterruptedException ignored) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }

        @Override public void run() {
            for (;;) {
                Write write;
                synchronized (this) {
                    while (order.isEmpty()) {
                        if (stopping) return;
                        try { wait(); }
                        catch (InterruptedException ignored) { /* stop only after draining outstanding files */ }
                    }
                    busy = true;
                    write = pending.remove(order.dequeue());
                }
                try {
                    action.write(write.file, write.snapshot);
                } catch (Throwable failure) {
                    write.failure = failure;
                } finally {
                    synchronized (this) {
                        done.enqueue(write);
                        busy = false;
                        notifyAll();
                    }
                }
            }
        }
    }
}
