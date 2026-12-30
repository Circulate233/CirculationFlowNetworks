package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.HandlerBindingPolicy;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.HandlerTickResult;
import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandler.EnergyType;
import com.circulation.circulation_networks.api.EnergyAmounts;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.network.nodes.HubNode;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TransferSafetyTest {
    private final MachineBindingIndex index = MachineBindingIndex.INSTANCE;
    private final ObjectArrayList<EnergyMachineManager.MachineMembership> slots = new ObjectArrayList<>();
    private long epoch;
    private long position;

    @AfterEach
    void close() {
        Object[] members = slots.elements();
        for (int i = 0, n = slots.size(); i < n; ++i) {
            ((EnergyMachineManager.MachineMembership) members[i]).detachGrid();
        }
        index.onServerStop();
    }

    @Test
    void batchUnbindingKeepsStableRowsStatisticsAndTheLastQueuedDestination() {
        UUID channel = UUID.randomUUID(), next = UUID.randomUUID();
        Grid a = MachineFixture.channelGrid(channel), b = MachineFixture.channelGrid(channel);
        Grid c = MachineFixture.channelGrid(channel), d = MachineFixture.channelGrid(channel);
        Grid empty = MachineFixture.channelGrid(channel);
        MachineFixture a1 = new MachineFixture(1, EnergyType.SEND, true).attach(a, 7);
        MachineFixture b1 = new MachineFixture(2, EnergyType.SEND, false).attach(b, 7);
        MachineFixture c1 = new MachineFixture(3, EnergyType.SEND, true).attach(c, 7);
        MachineFixture d1 = new MachineFixture(4, EnergyType.SEND, true).attach(d, 7);
        MachineFixture a2 = new MachineFixture(5, EnergyType.SEND, false).attach(a, 7);
        MachineFixture b2 = new MachineFixture(6, EnergyType.SEND, true).attach(b, 7);
        MachineFixture high = new MachineFixture(7, EnergyType.SEND, true).attach(c, Integer.MAX_VALUE);
        MachineFixture low = new MachineFixture(8, EnergyType.SEND, false).attach(b, Integer.MIN_VALUE);
        MachineFixture stored = new MachineFixture(9, EnergyType.STORAGE, true).attach(c, 1);
        MachineFixture target = new MachineFixture(10, EnergyType.RECEIVE, false).attach(d, 1);
        var view = a.getMachineInteractions();
        var tracker = view.get(a1.pos.toLong());
        assertNotNull(tracker);
        RoutingIndex routing = RoutingIndex.INSTANCE;
        RoutingGroup source = routing.channel(channel);
        index.queueChannelBinding(c, HubNode.EMPTY);
        index.queueChannelBinding(empty, HubNode.EMPTY);
        index.queueChannelBinding(a, next);
        index.queueChannelBinding(a, HubNode.EMPTY);
        index.queueChannelBinding(d, HubNode.EMPTY);
        index.queueChannelBinding(d, channel);
        source.beginRouting(1);
        try {
            assertThrows(IllegalStateException.class, index::commitPendingUpdates);
            assertEquals(5, source.gridCount());
            assertEquals(8, source.send().size());
        } finally {
            source.endRouting(1);
        }
        index.commitPendingUpdates();
        assertSame(view, a.getMachineInteractions());
        assertSame(tracker, view.get(a1.pos.toLong()));
        assertNull(routing.channel(next));
        assertEquals(2, source.gridCount());
        assertEquals(3, routing.size());
        assertSame(c.getParticipantIndex().group, routing.at(0));
        assertSame(a.getParticipantIndex().group, routing.at(1));
        assertEquals(-1, empty.getParticipantIndex().group.routingIndex);
        assertNull(empty.getParticipantIndex().channelId());
        assertEquals(4, source.send().size());
        assertEquals(2, source.send().parallelCandidates());
        assertSame(b1.slot, source.send().firstBucket().participantAt(0));
        assertSame(d1.slot, source.send().firstBucket().participantAt(1));
        assertSame(b2.slot, source.send().firstBucket().participantAt(2));
        assertSame(low.slot, source.send().firstBucket().next().participantAt(0));
        assertSame(high.slot, c.getParticipantIndex().send().firstBucket().participantAt(0));
        assertSame(c1.slot, c.getParticipantIndex().send().firstBucket().next().participantAt(0));
        assertSame(stored.slot, c.getParticipantIndex().storage().firstBucket().participantAt(0));
        assertSame(a1.slot, a.getParticipantIndex().send().firstBucket().participantAt(0));
        assertSame(a2.slot, a.getParticipantIndex().send().firstBucket().participantAt(1));
        for (var machine : new MachineFixture[]{a1, a2, b1, b2, c1, d1, high, low, stored, target}) {
            machine.slot.validatePriority(machine.priority);
        }
        MachineFixture.tick(2);
        assertEquals(100, target.received);
        assertEquals(100, b1.sent);
        assertEquals(0, d1.sent);
        index.queueChannelBinding(d, next);
        index.queueChannelBinding(b, next);
        index.commitPendingUpdates();
        assertNull(routing.channel(channel));
        assertSame(d1.slot, routing.channel(next).send().firstBucket().participantAt(0));
        assertSame(b1.slot, routing.channel(next).send().firstBucket().participantAt(1));
        index.queueChannelBinding(b, HubNode.EMPTY);
        index.queueChannelBinding(d, HubNode.EMPTY);
        index.commitPendingUpdates();
        assertNull(routing.channel(next));
        assertEquals(4, routing.routingGridCount());
        assertEquals(4, routing.size());
    }

    @Test
    void policyChangesOnExistingSlotsAdjustBothRoleCounts() {
        Grid grid = new Grid(UUID.randomUUID());
        var owner = grid.getParticipantIndex();
        var machine = new MachineFixture(1, EnergyType.SEND, true).attach(grid, 2);
        var policy = HandlerBindingPolicy.of(HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
            HandlerBindingPolicy.RoleScope.FIXED, HandlerBindingPolicy.MappingScope.NONE,
            HandlerBindingPolicy.PairMatching.REQUIRED);
        assertFalse(owner.send().hasPairMatchingParticipant());
        machine.slot.configure(grid, machine.binding.account(), policy, null, grid.getInteraction(),
            EnergyType.SEND, 2, EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        assertTrue(owner.send().hasPairMatchingParticipant());
        assertEquals(1, owner.send().parallelCandidates());
        machine.slot.configure(grid, machine.binding.account(), machine.policy, null, grid.getInteraction(),
            EnergyType.STORAGE, 3, EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        assertFalse(owner.send().hasPairMatchingParticipant());
        assertFalse(owner.storage().hasPairMatchingParticipant());
        assertEquals(0, owner.send().parallelCandidates());
        assertEquals(1, owner.storage().parallelCandidates());
        machine.slot.configure(grid, machine.binding.account(), policy, null, grid.getInteraction(),
            EnergyType.RECEIVE, 0, EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
        assertFalse(owner.storage().hasPairMatchingParticipant());
        assertTrue(owner.receive().hasPairMatchingParticipant());
        machine.slot.detachGrid();
        assertFalse(owner.receive().hasPairMatchingParticipant());
        assertEquals(0, owner.receive().parallelCandidates());
    }

    @Test
    void channelSwitchAtTheSamePositionInTwoDimensionsOnlyMovesTheSelectedGrid() {
        Grid overworld = new Grid(UUID.randomUUID());
        Grid end = new Grid(UUID.randomUUID());
        IHubNode sourceHub = hub(overworld, 0);
        IHubNode targetHub = hub(end, 1);
        var linked = new MachineFixture(10, EnergyType.SEND, false);
        index.bindBlockEntity(linked, linked, null);
        var handle = index.registerSupply(targetHub, linked.state);
        clearInvocations(targetHub);
        UUID channel = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        index.onHubChannelBindingChanged(sourceHub, HubNode.EMPTY, channel);
        index.onHubChannelBindingChanged(targetHub, HubNode.EMPTY, channel);
        tick(() -> {});
        verify(targetHub).isActive();
        Endpoint source = new Endpoint(100, 0, false);
        Endpoint machine = new Endpoint(0, 100, false);
        slot(overworld, source, EnergyType.STORAGE, 0);
        slot(end, machine, EnergyType.RECEIVE, 0);

        index.onHubChannelBindingChanged(targetHub, channel, HubNode.EMPTY);
        index.onHubChannelBindingChanged(targetHub, HubNode.EMPTY, other);
        tick(() -> {
            assertEquals(channel, overworld.getParticipantIndex().channelId());
            assertEquals(other, end.getParticipantIndex().channelId());
            assertTrue(RoutingIndex.INSTANCE.channel(channel).receive().isEmpty());
        });
        index.onHubChannelBindingChanged(targetHub, other, channel);
        tick(() -> {
            var joined = RoutingIndex.INSTANCE.channel(channel);
            assertNull(RoutingIndex.INSTANCE.channel(other));
            EnergyScheduler.transferEnergy(joined.storage(), joined.receive(),
                EnergyMachineManager.Status.EXTRACT, epoch);
        });
        assertEquals(100, machine.accepted);
        assertEquals(100, source.sent);
        verify(targetHub, times(1)).isActive();
        handle.unregister();
    }

    private static IHubNode hub(Grid grid, int dimension) {
        IHubNode hub = mock(IHubNode.class);
        when(hub.getPos()).thenReturn(new BlockPos(0, 64, 0));
        when(hub.getDimensionId()).thenReturn(dimension);
        when(hub.isActive()).thenReturn(true);
        when(hub.getGrid()).thenReturn(grid);
        grid.setHubNode(hub);
        return hub;
    }

    private static long readAmount(EnergyAmount snapshot) {
        try {
            return snapshot.asLongExact();
        } finally {
            if (snapshot != EnergyAmounts.ZERO) snapshot.recycle();
        }
    }

    @Test
    void channelMigrationKeepsLocalOrderAndAccountsForBothStorageDirections() {
        Grid left = new Grid(UUID.randomUUID());
        Grid right = new Grid(UUID.randomUUID());
        UUID id = UUID.randomUUID();
        RoutingIndex registry = RoutingIndex.INSTANCE;
        registry.migrateGrid(left, HubNode.EMPTY, id);
        registry.migrateGrid(right, HubNode.EMPTY, id);
        var channel = registry.channel(id);
        Endpoint source = new Endpoint(80, 0, false);
        Endpoint storage = new Endpoint(40, 80, false);
        Endpoint deferred = new Endpoint(0, 40, false, true);
        deferred.acceptLimit = 30;
        var first = slot(left, source, EnergyType.SEND, 0);
        slot(right, storage, EnergyType.STORAGE, 0);
        slot(right, new Endpoint(0, 0, true), EnergyType.SEND, 0);
        var second = slot(left, new Endpoint(0, 0, false), EnergyType.SEND, 0);
        slot(right, new Endpoint(0, 0, false), EnergyType.SEND, 10);
        slot(left, deferred, EnergyType.RECEIVE, 0);
        assertEquals(0, RoutingIndex.INSTANCE.routingGridCount());
        tick(() -> {
            EnergyScheduler.transferEnergy(channel.storage(), channel.receive(),
                EnergyMachineManager.Status.EXTRACT, epoch);
            EnergyScheduler.transferEnergy(channel.send(), channel.storage(),
                EnergyMachineManager.Status.RECEIVE, epoch);
        });
        assertEquals(80, storage.accepted);
        assertEquals(30, deferred.accepted);
        assertEquals(80, readAmount(left.getInteraction().outputAt(epoch)));
        assertEquals(80, readAmount(right.getInteraction().inputAt(epoch)));
        assertEquals(30, readAmount(right.getInteraction().outputAt(epoch)));
        assertEquals(30, readAmount(left.getInteraction().inputAt(epoch)));

        registry.migrateGrid(right, id, HubNode.EMPTY);
        assertEquals(1, RoutingIndex.INSTANCE.routingGridCount());
        assertEquals(2, channel.send().size());
        assertFalse(channel.send().hasPairMatchingParticipant());
        assertSame(first, channel.send().firstBucket().participantAt(0));
        assertSame(second, channel.send().firstBucket().participantAt(1));
        assertTrue(channel.storage().isEmpty());
        assertEquals(1, right.getParticipantIndex().storage().size());
        registry.migrateGrid(right, HubNode.EMPTY, id);
        assertEquals(4, channel.send().size());
        assertTrue(channel.send().hasPairMatchingParticipant());
        assertEquals(1, channel.storage().size());

        deferred.receive = 10;
        tick(() -> EnergyScheduler.transferEnergy(channel.storage(), channel.receive(),
            EnergyMachineManager.Status.EXTRACT, epoch));
        assertEquals(40, deferred.accepted);
        assertEquals(40, storage.sent);
        assertEquals(10, readAmount(left.getInteraction().inputAt(epoch)));
    }

    @Test
    void sharedBackendCannotConsumeItsOwnBudgetAndStarveAnotherReceiver() {
        selfTransfer(false, false);
    }

    @Test
    void sharedBackendCanReceiveFromALaterSourceWithoutAdvancingTheFirstSource() {
        selfTransfer(false, true);
    }

    private static final HandlerBindingPolicy MATCH = HandlerBindingPolicy.of(
        HandlerBindingPolicy.TickLifecycle.BEGIN_TICK, HandlerBindingPolicy.RoleScope.FIXED,
        HandlerBindingPolicy.MappingScope.NONE, HandlerBindingPolicy.PairMatching.REQUIRED);

    @Test
    void aReceiveExceptionEndsThisReceiverAndPreservesEveryCreditForTheTail() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture a = new MachineFixture(1, EnergyType.SEND, false).attach(grid, 3);
        MachineFixture b = new MachineFixture(2, EnergyType.SEND, false).attach(grid, 2);
        MachineFixture c = new MachineFixture(3, EnergyType.SEND, false).attach(grid, 1);
        a.budget = 11;
        b.budget = 23;
        c.budget = 37;
        MachineFixture prime = new MachineFixture(4, EnergyType.RECEIVE, false).attach(grid, 3);
        prime.reject = true;
        var attempts = new IntArrayList();
        MachineFixture unstable = new MachineFixture(5, EnergyType.RECEIVE, false) {
            @Override public int receiveInt(int n, HubMetadata m) {
                requireServer();
                attempts.add(n);
                if (n == 23) throw new IllegalStateException("receiver failed on its second source");
                return super.receiveInt(n, m);
            }
        }.attach(grid, 2);
        MachineFixture tail = new MachineFixture(6, EnergyType.RECEIVE, false).attach(grid, 1);
        MachineFixture.tick(1);
        assertArrayEquals(new int[]{11, 23}, attempts.toIntArray());
        assertEquals(1, prime.refused);
        assertEquals(11, unstable.received);
        assertEquals(60, tail.received);
        for (MachineFixture source : new MachineFixture[]{a, b, c}) {
            assertEquals(source.budget, source.sent);
            assertFalse(source.binding.account().hasReservedExtract());
        }
    }

    @Test
    void directTransferObservesInvalidationOfTheNextSenderOrCurrentReceiverInsideACallback() {
        for (boolean nextSender : new boolean[]{false, true}) {
            Grid grid = new Grid(UUID.randomUUID());
            MachineFixture a = new MachineFixture(1, EnergyType.SEND, false).attach(grid, 4);
            MachineFixture b = new MachineFixture(2, EnergyType.SEND, false).attach(grid, 3);
            MachineFixture c = new MachineFixture(3, EnergyType.SEND, false).attach(grid, 2);
            MachineFixture d = new MachineFixture(4, EnergyType.SEND, false).attach(grid, 1);
            a.budget = 11;
            b.budget = 17;
            c.budget = 23;
            d.budget = 37;
            MachineFixture prime = new MachineFixture(5, EnergyType.RECEIVE, false).attach(grid, 2);
            prime.reject = true;
            var attempts = new IntArrayList();
            MachineFixture target = new MachineFixture(6, EnergyType.RECEIVE, false) {
                @Override public int receiveInt(int n, HubMetadata m) {
                    requireServer();
                    attempts.add(n);
                    if (n == 17) (nextSender ? c.sink : sink).invalidate();
                    return super.receiveInt(n, m);
                }
            }.attach(grid, 1);
            MachineFixture tail = new MachineFixture(7, EnergyType.RECEIVE, false).attach(grid, 0);
            MachineFixture.tick(1);
            assertEquals(1, prime.refused);
            assertArrayEquals(nextSender ? new int[]{11, 17, 37} : new int[]{11, 17}, attempts.toIntArray());
            assertEquals(nextSender ? 65 : 28, target.received);
            assertEquals(nextSender ? 0 : 60, tail.received);
            assertEquals(nextSender ? 0 : 23, c.sent);
            assertEquals(target.received + tail.received, a.sent + b.sent + c.sent + d.sent);
            index.onServerStop();
        }
    }

    @Test
    void clearingThrottleAfterSkippingASourceDoesNotRewindThePriorityWalk() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture a = new MachineFixture(1, EnergyType.SEND, false).attach(grid, 3);
        MachineFixture b = new MachineFixture(2, EnergyType.SEND, false).attach(grid, 2);
        MachineFixture c = new MachineFixture(3, EnergyType.SEND, false).attach(grid, 1);
        a.budget = 11;
        b.budget = 23;
        c.budget = 37;
        MachineFixture prime = new MachineFixture(4, EnergyType.RECEIVE, false).attach(grid, 3);
        prime.reject = true;
        MachineFixture r = new MachineFixture(5, EnergyType.RECEIVE, false) {
            @Override public int receiveInt(int n, HubMetadata m) {
                requireServer();
                if (n == 11) {
                    b.cfn_setEnergyThrottleTimer(1);
                    return super.receiveInt(n, m);
                }
                if (n == 37) b.cfn_setEnergyThrottleTimer(0);
                return 0;
            }
        }.attach(grid, 2);
        var attempts = new IntArrayList();
        MachineFixture retry = new MachineFixture(6, EnergyType.RECEIVE, false) {
            @Override public int receiveInt(int n, HubMetadata m) {
                requireServer();
                attempts.add(n);
                return n == 11 ? 0 : super.receiveInt(n, m);
            }
        }.attach(grid, 1);
        MachineFixture tail = new MachineFixture(7, EnergyType.RECEIVE, false).attach(grid, 0);
        MachineFixture.tick(1);
        assertArrayEquals(new int[]{37}, attempts.toIntArray());
        assertEquals(1, prime.refused);
        assertEquals(11, r.received);
        assertEquals(37, retry.received);
        assertEquals(0, tail.received);
        assertEquals(0, b.sent);
        assertEquals(48, a.sent + b.sent + c.sent);
    }

    @Test
    void refusalStopsAtOneCallAndRetriesNextTickAcrossAllNumericModes() {
        int id = 0;
        for (boolean match : new boolean[]{false, true}) {
            for (EnergyNumericType width : EnergyNumericType.values()) {
                Grid grid = new Grid(UUID.randomUUID());
                MachineFixture first = new MachineFixture(id++, EnergyType.SEND, true, EnergyNumericType.INT);
                if (match) first.policy = MATCH;
                first.attach(grid, 2);
                MachineFixture equal = new MachineFixture(id++, EnergyType.SEND, true, EnergyNumericType.LONG).attach(grid, 1);
                MachineFixture small = new MachineFixture(id++, EnergyType.SEND, true, EnergyNumericType.BIG).attach(grid, 0);
                small.budget = 30;
                MachineFixture refuse = new MachineFixture(id++, EnergyType.RECEIVE, false).attach(grid, 3);
                refuse.reject = true;
                var offers = new IntArrayList();
                class Retry extends MachineFixture {
                    private int attempt;
                    Retry(int key) { super(key, EnergyType.RECEIVE, false, width); }
                    private boolean accept(long amount) {
                        requireServer();
                        offers.add(Math.toIntExact(amount));
                        return ++attempt == 2;
                    }
                    @Override public int receiveInt(int n, HubMetadata m) {
                        return accept(n) ? super.receiveInt(n, m) : 0;
                    }
                    @Override public long receiveLong(long n, HubMetadata m) {
                        return accept(n) ? super.receiveLong(n, m) : 0;
                    }
                    @Override public EnergyAmount receiveBig(EnergyAmount n, HubMetadata m) {
                        return accept(n.asLongExact()) ? super.receiveBig(n, m) : EnergyAmount.obtain(0);
                    }
                }
                MachineFixture same = new Retry(id++).attach(grid, 2);
                MachineFixture smaller = new Retry(id++).attach(grid, 1);
                MachineFixture tail = new MachineFixture(id++, EnergyType.RECEIVE, false).attach(grid, 0);
                index.useWorkers(new EnergyWorkers(-1, 4, 2, 1, 8, 1));
                MachineFixture.tick(1);
                assertEquals(1, refuse.refused);
                assertArrayEquals(new int[]{100, 100}, offers.toIntArray());
                assertEquals(0L, same.received + same.wideReceived.longValueExact());
                assertEquals(0L, smaller.received + smaller.wideReceived.longValueExact());
                assertEquals(100L, tail.received);
                assertEquals(100L, first.sent);
                assertEquals(0L, equal.sent);
                assertEquals(0L, small.wideSent.longValueExact());
                smaller.budget = 30;
                MachineFixture.tick(2);
                assertEquals(2, refuse.refused);
                assertArrayEquals(new int[]{100, 100, 100, 30}, offers.toIntArray());
                assertEquals(100L, same.received + same.wideReceived.longValueExact());
                assertEquals(30L, smaller.received + smaller.wideReceived.longValueExact());
                assertEquals(200L, tail.received);
                assertEquals(200L, first.sent);
                assertEquals(100L, equal.sent);
                assertEquals(30L, small.wideSent.longValueExact());
                for (MachineFixture source : new MachineFixture[]{first, equal, small}) {
                    assertFalse(source.binding.account().hasReservedExtract());
                    assertEquals(2, source.queries);
                }
                index.onServerStop();
            }
        }
    }

    @Test
    void refusalCallbackCanRemoveASourceOrReceiverBeforeOfferingTheBalanceToTheTail() {
        for (boolean removeSource : new boolean[]{false, true}) {
            Grid grid = new Grid(UUID.randomUUID());
            boolean[] removed = {false};
            MachineFixture first = new MachineFixture(1, EnergyType.SEND, false).attach(grid, 2);
            MachineFixture second = new MachineFixture(2, EnergyType.SEND, false) {
                @Override public boolean cfn_isRemoved() { return removeSource && removed[0]; }
            }.attach(grid, 1);
            MachineFixture third = new MachineFixture(3, EnergyType.SEND, false).attach(grid, 0);
            first.budget = 13;
            second.budget = 31;
            third.budget = 47;
            MachineFixture prime = new MachineFixture(4, EnergyType.RECEIVE, false).attach(grid, 2);
            prime.reject = true;
            var offers = new IntArrayList();
            MachineFixture dynamic = new MachineFixture(5, EnergyType.RECEIVE, false) {
                @Override public boolean cfn_isRemoved() { return !removeSource && removed[0]; }
                @Override public int receiveInt(int n, HubMetadata m) {
                    requireServer();
                    offers.add(n);
                    if (removed[0]) return super.receiveInt(n, m);
                    removed[0] = true;
                    return 0;
                }
            }.attach(grid, 1);
            MachineFixture last = new MachineFixture(6, EnergyType.RECEIVE, false).attach(grid, 0);
            MachineFixture.tick(1);
            assertEquals(1, prime.refused);
            assertArrayEquals(new int[]{13}, offers.toIntArray());
            assertEquals(0, dynamic.received);
            assertEquals(removeSource ? 60 : 91, last.received);
            assertEquals(removeSource ? 0 : 31, second.sent);
            assertEquals(0, second.binding.account().reservedAmount().longValueExact());
            assertEquals(last.received, first.sent + second.sent + third.sent);
            index.onServerStop();
        }
    }

    @Test
    void partialAcceptanceContinuesFromTheSameEscrowUntilTheBudgetIsSpent() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture[] sources = new MachineFixture[4];
        for (int i = 0; i < sources.length; ++i) {
            sources[i] = new MachineFixture(i, EnergyType.SEND, false).attach(grid, 1);
        }
        MachineFixture prime = new MachineFixture(4, EnergyType.RECEIVE, false).attach(grid, 1);
        prime.reject = true;
        var offers = new IntArrayList();
        MachineFixture load = new MachineFixture(5, EnergyType.RECEIVE, false) {
            @Override public int receiveInt(int n, HubMetadata m) {
                requireServer();
                offers.add(n);
                return super.receiveInt(Math.min(n, 40), m);
            }
        }.attach(grid, 0);
        MachineFixture.tick(1);
        assertArrayEquals(new int[]{100, 60, 20}, offers.toIntArray());
        assertEquals(100, load.received);
        assertEquals(1, prime.refused);
        assertFalse(sources[0].binding.account().hasReservedExtract());
        assertEquals(1, load.queries);
        assertEquals(100, sources[0].sent);
        for (int i = 1; i < sources.length; ++i) assertEquals(0L, sources[i].sent);
    }

    @Test
    void directPacketLimitsMatchAnIndependentPriorityRescanAcrossTicks() {
        int count = 30;
        Grid grid = new Grid(UUID.randomUUID());
        index.useWorkers(new EnergyWorkers(3, 4, 4, 2, 10, 1));
        var random = new java.util.Random(746211);
        var sources = new MachineFixture[count];
        var loads = new MachineFixture[count];
        int[] minimum = new int[count], limit = new int[count], held = new int[count], budget = new int[count];
        int[] outputPerCall = new int[count];
        boolean[] combine = new boolean[count];
        boolean[] funded = new boolean[count];
        long[] drawn = new long[count], delivered = new long[count];
        var actual = new IntArrayList();
        var expected = new IntArrayList();
        for (int i = 0; i < count; ++i) {
            int id = i;
            sources[i] = new MachineFixture(i, EnergyType.SEND, i % 4 != 0) {
                @Override public int extractInt(int amount, HubMetadata metadata) {
                    return super.extractInt(Math.min(outputPerCall[id], amount), metadata);
                }
            }.attach(grid, 3 - i / 10);
            loads[i] = new MachineFixture(i + count, EnergyType.RECEIVE, i % 3 != 0) {
                @Override public int receiveInt(int amount, HubMetadata metadata) {
                    requireServer();
                    actual.add(id * 256 + amount);
                    return amount < minimum[id] ? 0 : super.receiveInt(Math.min(limit[id], amount), metadata);
                }
            }.attach(grid, 3 - i / 10);
        }
        for (int tick = 1; tick <= 144; ++tick) {
            actual.clear();
            expected.clear();
            for (int i = 0; i < count; ++i) {
                sources[i].budget = budget[i] = 1 + random.nextInt(128);
                loads[i].budget = 1 + random.nextInt(160);
                minimum[i] = tick % 6 == 0 ? 1 : random.nextInt(70);
                limit[i] = 1 + random.nextInt(90);
                outputPerCall[i] = tick <= 72 ? Integer.MAX_VALUE : 1 + random.nextInt(47);
            }
            // Every receiver starts at the highest priority. A rejection preserves that source's escrow.
            for (int i = 0; i < count; ++i) {
                int demand = (int) loads[i].budget;
                while (demand > 0) {
                    int first = 0;
                    while (first < count && held[first] + budget[first] == 0) ++first;
                    if (first == count) break;
                    boolean reuse = funded[i] && held[first] > 0;
                    funded[i] = false;
                    int offer = 0;
                    for (int j = first; j < count && offer < demand; ++j) {
                        if (reuse && held[j] == 0) break;
                        int request = reuse ? 0 : Math.min(budget[j], Math.max(0, demand - offer - held[j]));
                        // An ordinary offer makes one withdrawal. For a combined
                        // packet the entire remaining source budget is usable.
                        if (!combine[i]) request = Math.min(request, outputPerCall[j]);
                        budget[j] -= request;
                        drawn[j] += request;
                        held[j] += request;
                        offer += Math.min(demand - offer, held[j]);
                        if (!combine[i] && offer > 0) break;
                    }
                    if (offer == 0) break;
                    expected.add(i * 256 + offer);
                    if (offer < minimum[i]) {
                        funded[i] = combine[i] && offer == demand;
                        combine[i] |= offer < demand;
                        break;
                    }
                    int accepted = Math.min(offer, limit[i]);
                    demand -= accepted;
                    delivered[i] += accepted;
                    int rest = accepted;
                    for (int j = 0; rest > 0; ++j) {
                        int debit = Math.min(rest, held[j]);
                        held[j] -= debit;
                        rest -= debit;
                    }
                }
            }
            MachineFixture.tick(tick);
            assertEquals(expected, actual, "offer sequence at tick " + tick);
            for (int i = 0; i < count; ++i) {
                assertEquals(drawn[i], sources[i].sent);
                assertEquals(delivered[i], loads[i].received);
                assertEquals(held[i], sources[i].binding.account().reservedAmount().intValueExact());
            }
        }
    }

    @Test
    void rejectedSmallPacketsKeepTheirPriorityWithoutRescanningSpentSources() {
        Grid grid = new Grid(UUID.randomUUID());
        int count = 512;
        int[] visits = {0}, refusals = {0};
        var small = new MachineFixture[5];
        for (int i = 0; i < small.length; ++i) {
            small[i] = new MachineFixture(i, EnergyType.SEND, false).attach(grid, 2);
            small[i].budget = i + 1;
        }
        for (int i = 0; i < count; ++i) {
            new MachineFixture(10 + i, EnergyType.SEND, false) {
                @Override public boolean cfn_isRemoved() { ++visits[0]; return false; }
            }.attach(grid, 1);
            new MachineFixture(1000 + i, EnergyType.RECEIVE, false) {
                @Override public int receiveInt(int n, HubMetadata m) {
                    if (n < 100) { ++refusals[0]; return 0; }
                    return super.receiveInt(n, m);
                }
            }.attach(grid, 1);
        }
        var accepted = new IntArrayList();
        for (int i = 0; i < small.length; ++i) {
            var load = new MachineFixture(2000 + i, EnergyType.RECEIVE, false) {
                @Override public int receiveInt(int n, HubMetadata m) {
                    accepted.add(n);
                    return super.receiveInt(n, m);
                }
            }.attach(grid, 0);
            load.budget = i + 1;
        }
        MachineFixture.tick(1);
        assertEquals(count, refusals[0]);
        assertArrayEquals(new int[]{1, 2, 3, 4, 5}, accepted.toIntArray());
        for (int i = 0; i < small.length; ++i) {
            assertEquals(i + 1, small[i].sent);
            assertFalse(small[i].binding.account().hasReservedExtract());
        }
        assertTrue(visits[0] < count * 12, "Repeated visits to spent senders: " + visits[0]);
    }

    @Test
    void refusalRetainsTheHeadUntilATargetAcceptsItAndAliasesDoNotRespend() {
        UUID channel = UUID.randomUUID();
        Grid grid = MachineFixture.channelGrid(channel);
        Grid alias = MachineFixture.channelGrid(channel);
        var first = new MachineFixture(0, EnergyType.SEND, true).attach(grid, 3);
        first.join(alias, first.binding.account(), 3);
        first.budget = 3;
        var next = new MachineFixture(1, EnergyType.SEND, true).attach(grid, 2);
        next.budget = 5;
        var last = new MachineFixture(2, EnergyType.SEND, false).attach(grid, 1);
        last.budget = 200;
        int[] sizes = {100, 3, 100, 5};
        var offered = new IntArrayList();
        for (int i = 0; i < sizes.length; ++i) {
            var load = new MachineFixture(i + 10, EnergyType.RECEIVE, false) {
                @Override public int receiveInt(int amount, HubMetadata m) {
                    offered.add(amount);
                    return amount == budget ? super.receiveInt(amount, m) : 0;
                }
            }.attach(grid, 0);
            load.budget = sizes[i];
        }
        MachineFixture.tick(1);
        assertArrayEquals(new int[]{3, 3, 5, 5}, offered.toIntArray());
        assertEquals(3, first.sent);
        assertEquals(5, next.sent);
        assertEquals(0, last.sent);
    }

    @Test
    void aBlockedFirstSourceDoesNotRestartTheExhaustedPrefixForEveryConsumer() {
        Grid grid = new Grid(UUID.randomUUID());
        int count = 512;
        int[] visits = {0};
        MachineFixture first = new MachineFixture(0, EnergyType.SEND, false) {
            @Override public boolean canExtract(IEnergyHandler peer, HubMetadata metadata) {
                return ((MachineFixture) peer).pos.getX() == 2 * count - 1;
            }
        };
        first.policy = MATCH;
        first.attach(grid, 1);
        for (int i = 1; i < count; ++i) {
            new MachineFixture(i, EnergyType.SEND, false) {
                @Override public boolean cfn_isRemoved() { ++visits[0]; return false; }
            }.attach(grid, 0);
        }
        MachineFixture[] consumers = new MachineFixture[count];
        for (int i = 0; i < count; ++i) {
            consumers[i] = new MachineFixture(i + count, EnergyType.RECEIVE, false).attach(grid, 0);
        }
        MachineFixture.tick(1);
        assertEquals(100, first.sent);
        for (var consumer : consumers) assertEquals(100, consumer.received);
        assertTrue(visits[0] < 10 * count, "Repeated visits to spent senders: " + visits[0]);
    }

    @Test
    void matchingReplaysOnlyLiveSourcesInOriginalOrderIncludingRejectedEscrow() {
        int n = 42;
        Grid grid = new Grid(UUID.randomUUID());
        index.useWorkers(new EnergyWorkers(4, 8, 8, 4, 32, 2));
        var random = new java.util.Random(820710);
        var sources = new MachineFixture[n];
        var consumers = new MachineFixture[n];
        var checks = new IntArrayList();
        var expected = new IntArrayList();
        int[] held = new int[n], maxReceive = new int[n];
        long[] extracted = new long[n], received = new long[n];
        boolean[][] allow = new boolean[n][n];
        for (int i = 0; i < n; ++i) {
            final int id = i;
            sources[i] = new MachineFixture(i, EnergyType.SEND, i % 3 != 0) {
                @Override public boolean canExtract(IEnergyHandler peer, HubMetadata metadata) {
                    requireServer();
                    int j = ((MachineFixture) peer).pos.getX() - n;
                    checks.add(id * n + j);
                    return allow[id][j];
                }
            };
            sources[i].policy = MATCH;
            sources[i].attach(grid, 2 - i / 14);
            consumers[i] = new MachineFixture(n + i, EnergyType.RECEIVE, i % 4 != 0) {
                @Override public int receiveInt(int maximum, HubMetadata metadata) {
                    return super.receiveInt(Math.min(maximum, maxReceive[id]), metadata);
                }
            }.attach(grid, 2 - i / 14);
        }
        for (int round = 1; round <= 64; ++round) {
            checks.clear();
            expected.clear();
            int[] left = new int[n];
            for (int i = 0; i < n; ++i) {
                left[i] = 1 + random.nextInt(140);
                sources[i].budget = left[i];
                consumers[i].budget = 1 + random.nextInt(140);
                maxReceive[i] = random.nextInt(5) == 0 ? 0 : 1 + random.nextInt(180);
                for (int j = 0; j < n; ++j) allow[i][j] = j > 0 && random.nextBoolean();
            }
            // Each eligible pair is visited once. Positive partials leave demand
            // for later pairs. A real zero ends the receiver's turn.
            for (int j = 0; j < n; ++j) {
                int demand = (int) consumers[j].budget;
                for (int i = 0; i < n && demand > 0; ++i) {
                    if (held[i] + left[i] == 0) continue;
                    expected.add(i * n + j);
                    if (!allow[i][j]) continue;
                    int take = Math.min(left[i], Math.max(0, demand - held[i]));
                    left[i] -= take;
                    held[i] += take;
                    extracted[i] += take;
                    int offered = Math.min(demand, held[i]);
                    int accepted = Math.min(offered, maxReceive[j]);
                    held[i] -= accepted;
                    demand -= accepted;
                    received[j] += accepted;
                    if (accepted == 0) break;
                }
            }
            MachineFixture.tick(round);
            assertEquals(expected, checks, "pair order at " + round);
            for (int i = 0; i < n; ++i) {
                assertEquals(extracted[i], sources[i].sent);
                assertEquals(received[i], consumers[i].received);
                assertEquals(java.math.BigInteger.valueOf(held[i]), sources[i].binding.account().reservedAmount());
            }
        }
    }

    @Test
    void pairMatchingAlsoSkipsSelfTransfer() {
        selfTransfer(true, false);
    }

    private void selfTransfer(boolean pairs, boolean anotherSource) {
        Grid grid = new Grid(UUID.randomUUID());
        Endpoint shared = new Endpoint(100, 100, pairs);
        slot(grid, shared, EnergyType.SEND, 0);
        slot(grid, shared, EnergyType.RECEIVE, 10);
        Endpoint other = new Endpoint(100, 0, pairs);
        if (anotherSource) slot(grid, other, EnergyType.SEND, 0);
        Endpoint receiver = new Endpoint(0, 100, pairs);
        slot(grid, receiver, EnergyType.RECEIVE, 0);
        tick(() -> EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(),
            grid.getParticipantIndex().receive(), EnergyMachineManager.Status.INTERACTION, epoch));
        assertEquals(100, receiver.accepted);
        assertEquals(100, shared.sent);
        assertEquals(anotherSource ? 100 : 0, shared.accepted);
        assertEquals(anotherSource ? 100 : 0, other.sent);
        assertEquals(shared.sent + other.sent, shared.accepted + receiver.accepted);
    }

    @Test
    void partialAndRejectedReceivesPreserveEscrowForTheNextConsumer() {
        Grid grid = new Grid(UUID.randomUUID());
        Endpoint sender = new Endpoint(100, 0, false);
        Endpoint partial = new Endpoint(0, 100, false);
        partial.acceptLimit = 30;
        Endpoint rejected = new Endpoint(0, 100, false);
        rejected.acceptLimit = 0;
        Endpoint last = new Endpoint(0, 100, false);
        slot(grid, sender, EnergyType.SEND, 0);
        slot(grid, partial, EnergyType.RECEIVE, 20);
        slot(grid, rejected, EnergyType.RECEIVE, 10);
        slot(grid, last, EnergyType.RECEIVE, 0);
        tick(() -> EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(),
            grid.getParticipantIndex().receive(), EnergyMachineManager.Status.INTERACTION, epoch));
        assertEquals(30, partial.accepted);
        assertEquals(0, rejected.accepted);
        assertEquals(70, last.accepted);
        assertEquals(partial.accepted + last.accepted, sender.sent);
        verify(sender.handler, times(1)).extractBig(any(), any());
    }

    @Test
    void exactFillDoesNotProbeUnusedSources() {
        Grid grid = new Grid(UUID.randomUUID());
        Endpoint sender = new Endpoint(100, 0, false);
        Endpoint spare = new Endpoint(100, 0, false);
        Endpoint receiver = new Endpoint(0, 100, false);
        slot(grid, sender, EnergyType.SEND, 1);
        slot(grid, spare, EnergyType.SEND, 0);
        slot(grid, receiver, EnergyType.RECEIVE, 0);
        tick(() -> EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(),
            grid.getParticipantIndex().receive(), EnergyMachineManager.Status.INTERACTION, epoch));
        assertEquals(100, receiver.accepted);
        verify(spare.handler, never()).canExtractBig(any());
    }

    @Test
    void rejectedDeferredCommitKeepsSourceEscrowForTheNextTick() {
        retryDeferredCommit(false);
    }

    @Test
    void pairMatchingReusesEscrowEvenWhenThePhysicalSourceIsEmpty() {
        retryDeferredCommit(true);
    }

    private void retryDeferredCommit(boolean pairs) {
        Grid grid = new Grid(UUID.randomUUID());
        Endpoint sender = new Endpoint(100, 0, pairs);
        Endpoint receiver = new Endpoint(0, 100, false, true);
        receiver.acceptLimit = 40;
        slot(grid, sender, EnergyType.SEND, 0);
        var deferredSlot = slot(grid, receiver, EnergyType.RECEIVE, 0);
        tick(() -> EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(),
            grid.getParticipantIndex().receive(), EnergyMachineManager.Status.INTERACTION, epoch));
        assertEquals(100, sender.sent);
        assertEquals(40, receiver.accepted);
        deferredSlot.detachGrid();
        Endpoint next = new Endpoint(0, 100, false);
        slot(grid, next, EnergyType.RECEIVE, 0);
        tick(() -> EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(),
            grid.getParticipantIndex().receive(), EnergyMachineManager.Status.INTERACTION, epoch));
        assertEquals(60, next.accepted);
        assertEquals(receiver.accepted + next.accepted, sender.sent);
        verify(sender.handler, times(1)).extractBig(any(), any());
    }

    @Test
    void suspendedReceiverKeepsFaultWarningUntilRecoveryOrDetach() throws Exception {
        Grid grid = new Grid(UUID.randomUUID());
        Endpoint endpoint = new Endpoint(0, 100, false);
        var slot = slot(grid, endpoint, EnergyType.RECEIVE, 0);
        slot.suspendTransfer(true);
        assertTrue(grid.getParticipantIndex().receive().isEmpty());
        assertEquals(1, faultWarnings());
        slot.suspendTransfer(); // Route rebuild during retry backoff must retain the fault.
        assertEquals(1, faultWarnings());
        verify(endpoint.handler, never()).canReceiveBig(any());
        configure(grid, slot, endpoint, EnergyType.RECEIVE, 0);
        assertEquals(0, faultWarnings());
        slot.suspendTransfer(true);
        assertEquals(1, faultWarnings());
        slot.detachGrid();
        assertEquals(0, faultWarnings());
    }

    @Test
    void normalBudgetBackoffAndSendOnlyFailureDoNotCreateFaultWarnings() throws Exception {
        Grid grid = new Grid(UUID.randomUUID());
        var receiver = slot(grid, new Endpoint(0, 0, false), EnergyType.RECEIVE, 0);
        receiver.suspendTransfer();
        var sender = slot(grid, new Endpoint(0, 0, false), EnergyType.SEND, 0);
        sender.suspendTransfer(true);
        assertEquals(0, faultWarnings());
    }

    @Test
    void warningsShareOneBudgetReadAcrossAliasesAndRespectObserverWindow() {
        Grid grid = new Grid(UUID.randomUUID());
        Endpoint endpoint = new Endpoint(0, 100, false);
        for (int i = 0; i < 100; i++) slot(grid, endpoint, EnergyType.RECEIVE, 0);
        var observers = observers();
        tick(() -> { for (var slot : slots) slot.prepareWarning(epoch, observers); });
        verify(endpoint.handler, times(1)).canReceiveBig(any());
        observers.clear();
        tick(() -> { for (var slot : slots) slot.prepareWarning(epoch, observers); });
        verify(endpoint.handler, times(1)).canReceiveBig(any());
    }

    private int faultWarnings() throws Exception {
        var warnings = new Object2ObjectOpenHashMap<String, LongSet>();
        var collect = EnergyMachineManager.class.getDeclaredMethod("collectBindingWarnings",
            it.unimi.dsi.fastutil.objects.Object2ObjectMap.class,
            it.unimi.dsi.fastutil.objects.Object2ObjectMap.class);
        collect.setAccessible(true);
        collect.invoke(EnergyMachineManager.INSTANCE, warnings, observers());
        LongSet positions = warnings.get("test");
        return positions == null ? 0 : positions.size();
    }

    private Object2ObjectOpenHashMap<String, LongSet> observers() {
        var observers = new Object2ObjectOpenHashMap<String, LongSet>();
        observers.put("test", new LongOpenHashSet(new long[]{0L}));
        return observers;
    }

    private EnergyMachineManager.MachineMembership slot(Grid grid, Endpoint endpoint, EnergyType role, int priority) {
        var slot = new EnergyMachineManager.MachineMembership(endpoint.entity, ++position,
            new EnergyMachineManager.Interaction());
        slot.attachGridTracking(grid, grid.getInteraction());
        configure(grid, slot, endpoint, role, priority);
        slots.add(slot);
        return slot;
    }

    private void configure(Grid grid, EnergyMachineManager.MachineMembership slot,
                           Endpoint endpoint, EnergyType role, int priority) {
        slot.configure(grid, endpoint.binding.account(), endpoint.handler.bindingPolicy(), null,
            grid.getInteraction(), role, priority, EnergyHandlerRuntime.FailureContext.UNKNOWN,
            role == EnergyType.RECEIVE ? "test" : null);
    }

    private void tick(Runnable run) {
        index.beginServerTick(++epoch);
        try { run.run(); } finally { index.endServerTick(epoch); }
    }

    private class Endpoint {
        final CFNBlockEntityEx entity = mock(CFNBlockEntityEx.class);
        final IEnergyHandler handler;
        final MachineBindingIndex.Binding binding;
        int throttleTimer, throttleStage;
        long extract, receive, sent, accepted;
        long acceptLimit = Long.MAX_VALUE, pending, rejected;

        Endpoint(long extract, long receive, boolean pairs) {
            this(extract, receive, pairs, false);
        }

        Endpoint(long extract, long receive, boolean pairs, boolean deferred) {
            handler = deferred ? mock(IEnergyHandler.class, withSettings().extraInterfaces(DeferredReceiveCommit.class))
                : mock(IEnergyHandler.class);
            when(entity.cfn_getEnergyThrottleTimer()).thenAnswer(call -> throttleTimer);
            when(entity.cfn_getEnergyLastThrottleTimer()).thenAnswer(call -> throttleStage);
            doAnswer(call -> { throttleTimer = call.getArgument(0); return null; })
                .when(entity).cfn_setEnergyThrottleTimer(anyInt());
            doAnswer(call -> { throttleStage = call.getArgument(0); return null; })
                .when(entity).cfn_setEnergyLastThrottleTimer(anyInt());
            this.extract = extract;
            this.receive = receive;
            var policy = HandlerBindingPolicy.of(deferred ? HandlerBindingPolicy.TickLifecycle.BEGIN_END_TICK
                : HandlerBindingPolicy.TickLifecycle.BEGIN_TICK,
                HandlerBindingPolicy.RoleScope.FIXED, HandlerBindingPolicy.MappingScope.NONE,
                pairs ? HandlerBindingPolicy.PairMatching.REQUIRED : HandlerBindingPolicy.PairMatching.NONE);
            when(handler.bindingPolicy()).thenReturn(policy);
            when(handler.beginServerTick(anyLong())).thenReturn(HandlerTickResult.UNCHANGED);
            when(handler.canReceive(any(), any())).thenReturn(true);
            when(handler.canExtract(any(), any())).thenReturn(true);
            when(handler.hasReadOnlyLimits()).thenReturn(true);
            when(handler.getNumericType(any())).thenReturn(EnergyNumericType.BIG);
            when(handler.canExtractBig(any())).thenAnswer(call -> EnergyAmount.obtain(this.extract));
            when(handler.canReceiveBig(any())).thenAnswer(call -> EnergyAmount.obtain(this.receive));
            when(handler.extractBig(any(), any())).thenAnswer(call -> {
                long amount = Math.min(this.extract, ((EnergyAmount) call.getArgument(0)).asLongExact());
                this.extract -= amount; sent += amount;
                return EnergyAmount.obtain(amount);
            });
            when(handler.receiveBig(any(), any())).thenAnswer(call -> {
                long amount = Math.min(this.receive, ((EnergyAmount) call.getArgument(0)).asLongExact());
                if (deferred) pending += amount;
                else {
                    amount = Math.min(amount, acceptLimit);
                    acceptLimit -= amount;
                    accepted += amount;
                }
                this.receive -= amount;
                return EnergyAmount.obtain(amount);
            });
            if (deferred) {
                doAnswer(call -> {
                    long committed = Math.min(pending, acceptLimit);
                    accepted += committed;
                    rejected = pending - committed;
                    pending = 0;
                    return null;
                }).when(handler).endServerTick(anyLong());
                when(((DeferredReceiveCommit) handler).drainRejectedReceive()).thenAnswer(call -> {
                    EnergyAmount amount = EnergyAmount.obtain(rejected);
                    rejected = 0;
                    return amount;
                });
            }
            if (deferred) {
                IEnergyHandler endpoint = mock(IEnergyHandler.class);
                when(endpoint.bindingPolicy()).thenReturn(HandlerBindingPolicy.of(
                    HandlerBindingPolicy.TickLifecycle.STATIC, HandlerBindingPolicy.RoleScope.FIXED,
                    HandlerBindingPolicy.MappingScope.SHARED_BACKEND, HandlerBindingPolicy.PairMatching.NONE));
                MappedEnergyHandlerProvider provider = mock(MappedEnergyHandlerProvider.class);
                when(provider.acquireSharedBackend(endpoint)).thenReturn(handler);
                binding = index.bindBlockEntity(entity, endpoint, provider);
            } else {
                binding = index.bindBlockEntity(entity, handler, null);
            }
        }
    }
}
