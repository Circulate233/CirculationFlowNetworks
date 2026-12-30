package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.IInteraction;
import com.circulation.circulation_networks.api.IGrid;
import it.unimi.dsi.fastutil.longs.AbstractLong2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.AbstractObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectCollection;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import it.unimi.dsi.fastutil.objects.AbstractObjectSet;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.AbstractMap;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;

import com.circulation.circulation_networks.api.IEnergyHandler.EnergyType;
import com.circulation.circulation_networks.manager.EnergyMachineManager.MachineMembership;
import com.circulation.circulation_networks.network.Grid;

/** Per-grid statistics and structural ownership. Transfer queues belong exclusively to the current group. */
public final class GridParticipantIndex {
    final IGrid grid;
    RoutingGroup group;
    int groupIndex;
    @Nullable UUID pendingChannelId;
    private int size;
    private final Long2ObjectMap<IInteraction> machineInteractions =
        new Long2ObjectOpenHashMap<>();
    private final Long2ObjectMap<IInteraction> machineInteractionsView =
        new MachineInteractionReadView(machineInteractions);

    public GridParticipantIndex(IGrid grid) {
        this.grid = Objects.requireNonNull(grid, "grid");
        new RoutingGroup(null).attach(this);
    }

    static GridParticipantIndex of(IGrid grid) { return ((Grid) grid).getParticipantIndex(); }
    int size() { return size; }
    @Nullable UUID channelId() { return group.channelId(); }
    PriorityRoleIndex send() { return group.send(); }
    PriorityRoleIndex storage() { return group.storage(); }
    PriorityRoleIndex receive() { return group.receive(); }
    boolean isRoutingActive() { return group.isRoutingActive(); }

    /**
     * Returns the pre-created read-only position index exposed by the owning grid.
     * Per-machine accounting is demand-driven, so handing out this view renews the accounting window.
     */
    public Long2ObjectMap<IInteraction> machineInteractions() {
        EnergyMachineManager.INSTANCE.renewMachineInteractionDemand();
        return machineInteractionsView;
    }

    /** Reads one registered tracker for internal consistency checks without renewing the accounting window. */
    @Nullable
    IInteraction machineInteraction(long packedPosition) {
        return machineInteractions.get(packedPosition);
    }

    void registerMachineInteraction(long packedPosition, IInteraction interaction) {
        Objects.requireNonNull(interaction, "interaction");
        IInteraction current = machineInteractions.get(packedPosition);
        if (current == interaction) {
            return;
        }
        if (current != null) {
            throw new IllegalStateException("Grid machine interaction position is already owned by another tracker");
        }
        machineInteractions.put(packedPosition, interaction);
    }

    void unregisterMachineInteraction(long packedPosition, IInteraction interaction) {
        Objects.requireNonNull(interaction, "interaction");
        IInteraction current = machineInteractions.get(packedPosition);
        if (current != interaction) {
            throw new IllegalStateException("Grid machine interaction removal does not match the registered tracker");
        }
        machineInteractions.remove(packedPosition);
    }

    void add(EnergyType role, MachineMembership member, int priority) {
        group.requireMutable();
        if (member.owner != null || member.bucket != null) throw new IllegalStateException("Duplicate machine membership");
        group.role(role).add(member, priority);
        member.owner = this;
        if (++size == 1) RoutingIndex.INSTANCE.refresh(group);
    }

    void remove(MachineMembership member) {
        validate(member);
        group.role(member.bucket.role()).remove(member);
        member.owner = null;
        if (--size == 0) RoutingIndex.INSTANCE.refresh(group);
    }

    void validate(MachineMembership member) {
        group.requireMutable();
        if (member.owner != this || member.bucket == null) throw new IllegalStateException("Invalid machine membership");
        group.role(member.bucket.role()).validate(member);
    }

    void move(MachineMembership member, EnergyType role, int priority) {
        validate(member);
        group.role(member.bucket.role()).move(member, group.role(role), priority, -1);
    }

    MoveRollback move(MachineMembership member, int priority) {
        validate(member);
        MoveRollback rollback = new MoveRollback(this, member);
        move(member, member.bucket.role(), priority);
        return rollback;
    }

    void rollbackMove(MoveRollback rollback) {
        MachineMembership member = rollback.member;
        validate(member);
        group.role(member.bucket.role()).move(member, group.role(rollback.role), rollback.priority, rollback.index);
    }

    static final class MoveRollbackException extends IllegalStateException {
        MoveRollbackException(RuntimeException cause) { super("Inconsistent priority membership", cause); }
    }

    /** Cold path only, retained until the whole multi-grid priority change succeeds. */
    static final class MoveRollback {
        private final GridParticipantIndex owner;
        private final MachineMembership member;
        private final EnergyType role;
        private final int priority;
        private final int index;

        MoveRollback(GridParticipantIndex owner, MachineMembership member) {
            this.owner = owner;
            this.member = member;
            this.role = member.bucket.role();
            this.priority = member.bucket.priority();
            this.index = member.bucketIndex;
        }

        GridParticipantIndex owner() { return owner; }
    }

    /**
     * Live read-only map whose entry objects cannot replace values. Fastutil's standard unmodifiable map leaves the
     * wrapped mutable entries exposed, so this view owns an immutable entry-set facade as well as map-level guards.
     */
    private static final class MachineInteractionReadView
        extends AbstractMap<Long, IInteraction>
        implements Long2ObjectMap<IInteraction> {

        private final Long2ObjectMap<IInteraction> source;
        private final LongSet readOnlyKeys;
        private final ObjectCollection<IInteraction> readOnlyValues;
        private final ObjectSet<Long2ObjectMap.Entry<IInteraction>> readOnlyEntries;
        private final ObjectSet<Map.Entry<Long, IInteraction>> readOnlyBoxedEntries;

        private MachineInteractionReadView(Long2ObjectMap<IInteraction> source) {
            this.source = Objects.requireNonNull(source, "source");
            Long2ObjectMap<IInteraction> readOnlyDelegate =
                Long2ObjectMaps.unmodifiable(source);
            readOnlyKeys = readOnlyDelegate.keySet();
            readOnlyValues = readOnlyDelegate.values();
            readOnlyEntries = new ReadOnlyEntrySet(source);
            readOnlyBoxedEntries = new ReadOnlyBoxedEntrySet(source);
        }

        @Override
        public int size() {
            return source.size();
        }

        @Override
        public boolean isEmpty() {
            return source.isEmpty();
        }

        @Override
        public boolean containsKey(long key) {
            return source.containsKey(key);
        }

        @Override
        public boolean containsKey(Object key) {
            return source.containsKey(key);
        }

        @Override
        public boolean containsValue(Object value) {
            return source.containsValue(value);
        }

        @Override
        public IInteraction get(long key) {
            return source.get(key);
        }

        @Override
        public IInteraction get(Object key) {
            return source.get(key);
        }

        @Override
        public IInteraction defaultReturnValue() {
            return source.defaultReturnValue();
        }

        @Override
        public @NotNull LongSet keySet() {
            return readOnlyKeys;
        }

        @Override
        public @NotNull ObjectCollection<IInteraction> values() {
            return readOnlyValues;
        }

        @Override
        public @NotNull ObjectSet<Long2ObjectMap.Entry<IInteraction>> long2ObjectEntrySet() {
            return readOnlyEntries;
        }

        @Override
        public @NotNull ObjectSet<Map.Entry<Long, IInteraction>> entrySet() {
            return readOnlyBoxedEntries;
        }

        @Override
        public int hashCode() {
            return source.hashCode();
        }

        @Override
        public boolean equals(Object candidate) {
            if (!(candidate instanceof Map)) {
                return false;
            }
            return source.equals(candidate);
        }

        @Override
        public @NotNull String toString() {
            return source.toString();
        }

        @Override
        public IInteraction put(long key, IInteraction value) {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction put(Long key, IInteraction value) {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction remove(long key) {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction remove(Object key) {
            throw readOnlyMutation();
        }

        @Override
        public void defaultReturnValue(IInteraction value) {
            throw readOnlyMutation();
        }

        @Override
        public void putAll(@NotNull Map<? extends Long, ? extends IInteraction> mappings) {
            throw readOnlyMutation();
        }

        @Override
        public void clear() {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction putIfAbsent(Long key, IInteraction value) {
            throw readOnlyMutation();
        }

        @Override
        public boolean remove(Object key, Object value) {
            throw readOnlyMutation();
        }

        @Override
        public boolean replace(Long key,
                               IInteraction oldValue,
                               IInteraction newValue) {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction replace(Long key, IInteraction value) {
            throw readOnlyMutation();
        }

        @Override
        public void replaceAll(@NotNull BiFunction<? super Long, ? super IInteraction,
            ? extends IInteraction> function) {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction computeIfAbsent(
            Long key,
            @NotNull Function<? super Long, ? extends IInteraction> mappingFunction) {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction computeIfPresent(
            Long key,
            @NotNull BiFunction<? super Long, ? super IInteraction,
                ? extends IInteraction> remappingFunction) {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction compute(
            Long key,
            @NotNull BiFunction<? super Long, ? super IInteraction,
                ? extends IInteraction> remappingFunction) {
            throw readOnlyMutation();
        }

        @Override
        public IInteraction merge(
            Long key,
            @NotNull IInteraction value,
            @NotNull BiFunction<? super IInteraction, ? super IInteraction,
                ? extends IInteraction> remappingFunction) {
            throw readOnlyMutation();
        }

        private static UnsupportedOperationException readOnlyMutation() {
            return new UnsupportedOperationException("Machine interaction view is read-only");
        }
    }

    private static final class ImmutableMachineInteractionEntry
        extends AbstractLong2ObjectMap.BasicEntry<IInteraction> {

        private ImmutableMachineInteractionEntry(long key, IInteraction value) {
            super(key, value);
        }

        @Override
        public IInteraction setValue(@NotNull IInteraction value) {
            throw new UnsupportedOperationException("Machine interaction entry is read-only");
        }
    }

    private static final class ReadOnlyEntryIterator
        extends AbstractObjectIterator<Long2ObjectMap.Entry<IInteraction>> {

        private final ObjectIterator<Long2ObjectMap.Entry<IInteraction>> delegate;

        private ReadOnlyEntryIterator(
            ObjectIterator<Long2ObjectMap.Entry<IInteraction>> delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean hasNext() {
            return delegate.hasNext();
        }

        @Override
        public @NotNull Long2ObjectMap.Entry<IInteraction> next() {
            Long2ObjectMap.Entry<IInteraction> entry = delegate.next();
            return new ImmutableMachineInteractionEntry(entry.getLongKey(), entry.getValue());
        }

        @Override
        public int skip(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("Skip count must not be negative");
            }
            return delegate.skip(count);
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }
    }

    private static final class ReadOnlyBoxedEntryIterator
        extends AbstractObjectIterator<Map.Entry<Long, IInteraction>> {

        private final ObjectIterator<Long2ObjectMap.Entry<IInteraction>> delegate;

        private ReadOnlyBoxedEntryIterator(
            ObjectIterator<Long2ObjectMap.Entry<IInteraction>> delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean hasNext() {
            return delegate.hasNext();
        }

        @Override
        public @NotNull Map.Entry<Long, IInteraction> next() {
            Long2ObjectMap.Entry<IInteraction> entry = delegate.next();
            return new ImmutableMachineInteractionEntry(entry.getLongKey(), entry.getValue());
        }

        @Override
        public int skip(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("Skip count must not be negative");
            }
            return delegate.skip(count);
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }
    }

    private static class ReadOnlyEntrySet
        extends AbstractObjectSet<Long2ObjectMap.Entry<IInteraction>> {

        private final Long2ObjectMap<IInteraction> source;

        private ReadOnlyEntrySet(Long2ObjectMap<IInteraction> source) {
            this.source = source;
        }

        @Override
        public @NotNull ObjectIterator<Long2ObjectMap.Entry<IInteraction>> iterator() {
            return new ReadOnlyEntryIterator(source.long2ObjectEntrySet().iterator());
        }

        @Override
        public int size() {
            return source.size();
        }

        @Override
        public boolean contains(Object candidate) {
            if (!(candidate instanceof Map.Entry)) {
                return false;
            }
            return source.long2ObjectEntrySet().contains(candidate);
        }

        @Override
        public boolean add(Long2ObjectMap.Entry<IInteraction> entry) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean addAll(
            @NotNull Collection<? extends Long2ObjectMap.Entry<IInteraction>> entries) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean remove(Object entry) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean removeAll(@NotNull Collection<?> entries) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean retainAll(@NotNull Collection<?> entries) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean removeIf(
            @NotNull Predicate<? super Long2ObjectMap.Entry<IInteraction>> filter) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public void clear() {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        protected final Object clone() throws CloneNotSupportedException {
            throw new CloneNotSupportedException("Machine interaction view is read-only");
        }
    }

    private static class ReadOnlyBoxedEntrySet
        extends AbstractObjectSet<Map.Entry<Long, IInteraction>> {

        private final Long2ObjectMap<IInteraction> source;

        private ReadOnlyBoxedEntrySet(Long2ObjectMap<IInteraction> source) {
            this.source = source;
        }

        @Override
        public @NotNull ObjectIterator<Map.Entry<Long, IInteraction>> iterator() {
            return new ReadOnlyBoxedEntryIterator(source.long2ObjectEntrySet().iterator());
        }

        @Override
        public int size() {
            return source.size();
        }

        @Override
        public boolean contains(Object candidate) {
            if (!(candidate instanceof Map.Entry)) {
                return false;
            }
            return source.entrySet().contains(candidate);
        }

        @Override
        public boolean add(Map.Entry<Long, IInteraction> entry) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean addAll(
            @NotNull Collection<? extends Map.Entry<Long, IInteraction>> entries) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean remove(Object entry) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean removeAll(@NotNull Collection<?> entries) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean retainAll(@NotNull Collection<?> entries) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public boolean removeIf(
            @NotNull Predicate<? super Map.Entry<Long, IInteraction>> filter) {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        public void clear() {
            throw new UnsupportedOperationException("Machine interaction view is read-only");
        }

        @Override
        protected final Object clone() throws CloneNotSupportedException {
            throw new CloneNotSupportedException("Machine interaction view is read-only");
        }
    }
}
