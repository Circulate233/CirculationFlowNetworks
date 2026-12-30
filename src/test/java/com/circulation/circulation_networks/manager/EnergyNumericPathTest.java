package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.CFNConfig;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.api.EnergyNumericType;
import com.circulation.circulation_networks.api.IEnergyHandler.EnergyType;
import com.circulation.circulation_networks.network.Grid;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.UUID;

import static com.circulation.circulation_networks.api.EnergyNumericType.*;
import static com.circulation.circulation_networks.api.IEnergyHandler.EnergyType.*;
import static org.junit.jupiter.api.Assertions.*;

class EnergyNumericPathTest {
    private static final BigInteger HUGE = BigInteger.ONE.shiftLeft(95).add(BigInteger.valueOf(157));

    @AfterEach void stop() { MachineFixture.INDEX.onServerStop(); }

    @Test void aBoundSourceCanBeReadBeforeItsFirstGridMembership() {
        var index = MachineFixture.INDEX;
        var machine = new MachineFixture(1, SEND, false);
        var account = index.bindBlockEntity(machine, machine, null).account();
        index.beginServerTick(1);
        try {
            assertTrue(account.activate(1));
            assertFalse(account.extractExhausted(1));
            assertTrue(account.hasRemainingExtract(1, null));
            assertEquals(100, account.offer(100, 1, null));
            account.spend(100);
            assertTrue(account.extractExhausted(1));
            assertFalse(account.hasRemainingExtract(1, null));
        } finally {
            index.endServerTick(1);
        }
        assertEquals(1, machine.queries);
        assertEquals(100, machine.sent);
        assertTrue(account.isSettled(1));
    }

    @Test void onePhysicalBudgetCanChangeNumericTypeWhenAnotherHubUsesTheRemainder() {
        HubMetadata secondHub = org.mockito.Mockito.mock(HubMetadata.class);
        for (var role : new EnergyType[]{SEND, RECEIVE}) {
            MachineFixture.INDEX.useWorkers(new EnergyWorkers(2, 3, 1, 1, 8, 1));
            Grid a = new Grid(UUID.randomUUID()), b = new Grid(UUID.randomUUID());
            var shared = new MachineFixture(1, role, true) {
                @Override public EnergyNumericType getNumericType(HubMetadata metadata) {
                    mode = metadata == secondHub ? LONG : INT;
                    return super.getNumericType(metadata);
                }

                @Override public int extractInt(int amount, HubMetadata metadata) {
                    assertNull(metadata);
                    return super.extractInt(amount, metadata);
                }

                @Override public long extractLong(long amount, HubMetadata metadata) {
                    assertSame(secondHub, metadata);
                    return super.extractLong(amount, metadata);
                }

                @Override public int receiveInt(int amount, HubMetadata metadata) {
                    assertNull(metadata);
                    return super.receiveInt(amount, metadata);
                }

                @Override public long receiveLong(long amount, HubMetadata metadata) {
                    assertSame(secondHub, metadata);
                    return super.receiveLong(amount, metadata);
                }
            };
            shared.budget = 200;
            shared.attach(a, 0);
            var account = shared.binding.account();
            var other = shared.join(b, account, 0);
            other.configure(b, account, shared.policy, secondHub, b.getInteraction(), role, 0,
                EnergyHandlerRuntime.FailureContext.UNKNOWN, null);
            var peerRole = role == SEND ? RECEIVE : SEND;
            var x = new MachineFixture(2, peerRole, true).attach(a, 0);
            var y = new MachineFixture(3, peerRole, true).attach(b, 0);
            for (int epoch = 1; epoch <= 8; ++epoch) {
                MachineFixture.tick(epoch);
                assertEquals(epoch, shared.queries);
                assertEquals(2 * epoch, shared.numericCalls);
                assertEquals(200L * epoch, shared.sent + shared.received);
                assertEquals(100L * epoch, x.sent + x.received);
                assertEquals(100L * epoch, y.sent + y.received);
                assertEquals(0, account.reservedLimit());
            }
            MachineFixture.INDEX.onServerStop();
        }
    }

    @Test void unmeteredHandlersNeverReceiveNumericProbesAndShareOneBoundAcrossAliases() {
        final int saved = CFNConfig.energyUnknownLimit;
        CFNConfig.energyUnknownLimit = 137;
        try {
            for (EnergyNumericType from : EnergyNumericType.values()) {
                for (EnergyNumericType to : EnergyNumericType.values()) {
                    MachineFixture.INDEX.useWorkers(new EnergyWorkers(-1, 4, 1, 1, 16, 1));
                    Grid a = new Grid(UUID.randomUUID()), b = new Grid(UUID.randomUUID());
                    var sender = new MachineFixture(1, SEND, true, from) {
                        @Override public boolean hasReadOnlyLimits() { return false; }
                    }.attach(a, 1);
                    var receiver = new MachineFixture(2, RECEIVE, true, to) {
                        @Override public boolean hasReadOnlyLimits() { return false; }
                    }.attach(a, 1);
                    sender.onSample = receiver.onSample = () -> fail("simulated a transfer without a read-only limit");
                    sender.join(b, sender.binding.account(), 1);
                    receiver.join(b, receiver.binding.account(), 1);
                    for (int tick = 1; tick <= 3; tick++) {
                        MachineFixture.tick(tick);
                        assertEquals(137L * tick, sender.sent + sender.wideSent.longValueExact());
                        assertEquals(137L * tick, receiver.received + receiver.wideReceived.longValueExact());
                        assertEquals(0, sender.queries + receiver.queries);
                        assertFalse(sender.binding.account().hasReservedExtract());
                    }
                    MachineFixture.INDEX.onServerStop();
                }
            }
        } finally {
            CFNConfig.energyUnknownLimit = saved;
        }
    }

    @Test void partialTransfersAcrossAllNumericFamiliesConsumeOnlyOneFallbackBudget() {
        int saved = CFNConfig.energyUnknownLimit;
        CFNConfig.energyUnknownLimit = 137;
        try {
            for (EnergyNumericType from : EnergyNumericType.values()) {
                for (EnergyNumericType to : EnergyNumericType.values()) {
                    Grid a = new Grid(UUID.randomUUID()), b = new Grid(UUID.randomUUID());
                    int[] calls = new int[2];
                    var source = new MachineFixture(1, SEND, true, from) {
                        @Override public boolean hasReadOnlyLimits() { return false; }
                        @Override public int extractInt(int n, HubMetadata m) {
                            return super.extractInt(Math.min(n, 23), m);
                        }
                        @Override public long extractLong(long n, HubMetadata m) {
                            return super.extractLong(Math.min(n, 23), m);
                        }
                        @Override public EnergyAmount extractBig(EnergyAmount n, HubMetadata m) {
                            return super.extractBig(EnergyAmount.obtain(Math.min(n.asLongExact(), 23)), m);
                        }
                    }.attach(a, 0);
                    var load = new MachineFixture(2, RECEIVE, true, to) {
                        @Override public boolean hasReadOnlyLimits() { return false; }
                        @Override public int receiveInt(int n, HubMetadata m) {
                            return super.receiveInt(Math.min(n, 15), m);
                        }
                        @Override public long receiveLong(long n, HubMetadata m) {
                            return super.receiveLong(Math.min(n, 15), m);
                        }
                        @Override public EnergyAmount receiveBig(EnergyAmount n, HubMetadata m) {
                            return super.receiveBig(EnergyAmount.obtain(Math.min(n.asLongExact(), 15)), m);
                        }
                    }.attach(a, 0);
                    source.onTransfer = () -> ++calls[0];
                    load.onTransfer = () -> ++calls[1];
                    source.join(b, source.binding.account(), 0);
                    load.join(b, load.binding.account(), 0);
                    for (int tick = 1; tick <= 3; ++tick) {
                        MachineFixture.tick(tick);
                        assertEquals(137L * tick, source.sent + source.wideSent.longValueExact());
                        assertEquals(137L * tick, load.received + load.wideReceived.longValueExact());
                        assertEquals(6 * tick, calls[0]);
                        assertEquals(10 * tick, calls[1]);
                        assertEquals(0, source.queries + load.queries);
                        assertFalse(source.binding.account().hasReservedExtract());
                    }
                    MachineFixture.INDEX.onServerStop();
                }
            }
        } finally {
            CFNConfig.energyUnknownLimit = saved;
        }
    }

    @Test void positiveProgressUsesTheEntireBudgetEvenForManySmallOperations() {
        for (boolean tinyOutput : new boolean[]{false, true}) {
            Grid grid = new Grid(UUID.randomUUID());
            var source = new MachineFixture(1, SEND, false, LONG) {
                @Override public long extractLong(long n, HubMetadata m) {
                    return super.extractLong(tinyOutput ? 1L : n, m);
                }
            }.attach(grid, 0);
            var load = new MachineFixture(2, RECEIVE, false) {
                @Override public int receiveInt(int n, HubMetadata m) {
                    return super.receiveInt(tinyOutput ? n : 1, m);
                }
            }.attach(grid, 0);
            int[] calls = new int[2];
            source.onTransfer = () -> ++calls[0];
            load.onTransfer = () -> ++calls[1];
            source.budget = load.budget = 2049;
            MachineFixture.tick(1);
            assertArrayEquals(new int[]{tinyOutput ? 2049 : 1, 2049}, calls);
            assertEquals(2049, load.received);
            assertEquals(load.received, source.sent);
            assertEquals(1, source.queries);
            assertEquals(1, load.queries);
            assertFalse(source.binding.account().hasReservedExtract());
            MachineFixture.INDEX.onServerStop();
        }
    }

    @Test void positivePartialOutputContinuesUntilEmptyAndZeroOnlyStopsOutput() {
        for (int actual : new int[]{0, 23}) {
            Grid first = new Grid(UUID.randomUUID()), second = new Grid(UUID.randomUUID());
            int[] pulls = {0};
            var storage = new MachineFixture(1, STORAGE, false) {
                @Override public int extractInt(int amount, HubMetadata metadata) {
                    ++pulls[0];
                    return super.extractInt(Math.min(amount, actual), metadata);
                }
            }.attach(first, 1);
            storage.join(second, storage.binding.account(), 1);
            var a = new MachineFixture(2, RECEIVE, false).attach(first, 1);
            var b = new MachineFixture(3, RECEIVE, false).attach(second, 1);
            var source = new MachineFixture(4, SEND, false).attach(second, 1);
            source.budget = 150;
            for (int tick = 1; tick < 4; ++tick) {
                MachineFixture.tick(tick);
                assertEquals((actual == 0 ? 1 : 5) * tick, pulls[0]);
                assertEquals((actual == 0 ? 0L : 100L) * tick, a.received);
                assertEquals(100L * tick, b.received);
                assertEquals(50L * tick, storage.received);
                assertEquals(a.received + b.received + storage.received, source.sent + storage.sent);
            }
            MachineFixture.INDEX.onServerStop();
        }
    }

    @Test void partialBigInputContinuesAtLongWidthUntilZeroThenStopsAcrossGrids() {
        Grid a = new Grid(UUID.randomUUID()), b = new Grid(UUID.randomUUID());
        var source = new MachineFixture(1, SEND, false, BIG).attach(a, 0);
        var spare = new MachineFixture(2, SEND, false, BIG).attach(b, 0);
        int[] attempts = {0};
        var target = new MachineFixture(3, RECEIVE, false, BIG) {
            @Override public EnergyAmount receiveBig(EnergyAmount amount, HubMetadata m) {
                requireServer();
                ++attempts[0];
                BigInteger used = amount.asBigInteger().subtract(BigInteger.valueOf(7));
                wideReceived = wideReceived.add(used);
                return EnergyAmount.obtain(used);
            }
        }.attach(a, 0);
        source.wideLimit = spare.wideLimit = target.wideLimit = HUGE;
        target.join(b, target.binding.account(), 0);
        MachineFixture.tick(1);
        assertEquals(2, attempts[0]);
        assertEquals(HUGE.subtract(BigInteger.valueOf(7)), target.wideReceived);
        assertEquals(BigInteger.valueOf(7), source.binding.account().reservedAmount());
        assertEquals(BigInteger.ZERO, spare.wideSent);
        var tail = new MachineFixture(4, RECEIVE, false).attach(a, 3);
        tail.budget = 7;
        MachineFixture.tick(2);
        assertEquals(4, attempts[0]);
        assertEquals(7, tail.received);
        assertEquals(source.wideSent, target.wideReceived.add(BigInteger.valueOf(14)));
    }

    @Test void oneRealPacketPerRecipientDeduplicatesAliasesInAllNineNumericCombinations() {
        for (EnergyNumericType from : EnergyNumericType.values()) {
            for (EnergyNumericType to : EnergyNumericType.values()) {
                MachineFixture.INDEX.useWorkers(new EnergyWorkers(-1, 4, 1, 1, 8, 1));
                UUID channel = UUID.randomUUID();
                Grid a = MachineFixture.channelGrid(channel), b = MachineFixture.channelGrid(channel);
                var first = new MachineFixture(1, SEND, true, from).attach(a, 3);
                first.join(b, first.binding.account(), 2);
                first.budget = 3;
                var second = new MachineFixture(2, SEND, false, LONG).attach(b, 1);
                var load = new MachineFixture(3, RECEIVE, true, to).attach(b, 2);
                load.join(a, load.binding.account(), 1);
                int[] calls = {0};
                load.onTransfer = () -> ++calls[0];
                load.reject = true;
                MachineFixture.tick(1);
                assertEquals(1, calls[0]);
                assertEquals(0, second.sent);
                assertEquals(BigInteger.valueOf(3), first.binding.account().reservedAmount());
                load.reject = false;
                MachineFixture.tick(2);
                assertEquals(2, calls[0]);
                assertEquals(100, load.received + load.wideReceived.longValueExact());
                assertEquals(6, first.sent + first.wideSent.longValueExact());
                assertEquals(94, second.sent);
                assertEquals(2, first.queries);
                assertFalse(first.binding.account().hasReservedExtract());
                assertFalse(second.binding.account().hasReservedExtract());
                checkAmount(BigInteger.valueOf(6), a.getInteraction().outputAt(2));
                checkAmount(BigInteger.valueOf(94), b.getInteraction().outputAt(2));
                checkAmount(BigInteger.valueOf(100), b.getInteraction().inputAt(2));
                MachineFixture.INDEX.onServerStop();
            }
        }
    }

    @Test void combinedInputUsesAllPositiveOutputBeforeVisitingALowerPrioritySource() {
        for (boolean earlyZero : new boolean[]{false, true}) {
            Grid grid = new Grid(UUID.randomUUID());
            int[] pulls = {0};
            var first = new MachineFixture(1, SEND, false) {
                @Override public int extractInt(int maximum, HubMetadata m) {
                    ++pulls[0];
                    if (earlyZero && pulls[0] == 4) return 0;
                    return super.extractInt(Math.min(10, maximum), m);
                }
            }.attach(grid, 2);
            var second = new MachineFixture(2, SEND, false).attach(grid, 1);
            var load = new MachineFixture(3, RECEIVE, false).attach(grid, 1);
            load.reject = true;
            MachineFixture.tick(1);
            assertEquals(1, pulls[0]);
            assertEquals(1, load.refused);
            assertEquals(0, second.sent);
            load.reject = false;
            MachineFixture.tick(2);
            assertEquals(earlyZero ? 4 : 10, pulls[0]);
            assertEquals(earlyZero ? 30 : 100, first.sent);
            assertEquals(earlyZero ? 70 : 0, second.sent);
            assertEquals(earlyZero ? 1 : 0, second.queries);
            assertEquals(100, load.received);
            assertFalse(first.binding.account().hasReservedExtract());
            MachineFixture.INDEX.onServerStop();
        }
    }

    @Test void widePacketCollectsSuccessivePartialWithdrawalsFromTheSameAccount() {
        Grid grid = new Grid(UUID.randomUUID());
        BigInteger part = BigInteger.ONE.shiftLeft(74);
        var first = new MachineFixture(1, SEND, false, BIG) {
            @Override public EnergyAmount extractBig(EnergyAmount maximum, HubMetadata m) {
                return super.extractBig(EnergyAmount.obtain(maximum.asBigInteger().min(part)), m);
            }
        }.attach(grid, 2);
        var second = new MachineFixture(2, SEND, false, BIG).attach(grid, 1);
        var load = new MachineFixture(3, RECEIVE, false, BIG).attach(grid, 1);
        first.wideLimit = second.wideLimit = load.wideLimit = part.multiply(BigInteger.valueOf(3)).add(BigInteger.TEN);
        load.reject = true;
        MachineFixture.tick(1);
        assertEquals(part, first.binding.account().reservedAmount());
        load.reject = false;
        MachineFixture.tick(2);
        assertEquals(load.wideLimit, first.wideSent);
        assertEquals(first.wideSent, load.wideReceived);
        assertEquals(BigInteger.ZERO, second.wideSent);
        assertEquals(0, second.queries);
        assertFalse(first.binding.account().hasReservedExtract());
    }

    @Test void partialCombinedBigAcceptanceDebitsInOrderAndKeepsTheExactRemainderAtItsSource() {
        UUID channel = UUID.randomUUID();
        Grid a = MachineFixture.channelGrid(channel), b = MachineFixture.channelGrid(channel);
        var first = new MachineFixture(1, SEND, true).attach(a, 3);
        first.budget = 7;
        var second = new MachineFixture(2, SEND, false, LONG).attach(a, 2);
        second.budget = Long.MAX_VALUE;
        var third = new MachineFixture(3, SEND, true, BIG).attach(b, 1);
        third.wideLimit = HUGE;
        int[] calls = {0};
        BigInteger narrow = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.valueOf(14));
        BigInteger partial = narrow.add(BigInteger.valueOf(7));
        var load = new MachineFixture(4, RECEIVE, true, BIG) {
            @Override public EnergyAmount receiveBig(EnergyAmount amount, HubMetadata m) {
                requireServer();
                ++calls[0];
                BigInteger actual = amount.asBigInteger();
                if (calls[0] == 1) return EnergyAmount.obtain(0L);
                if (calls[0] == 2) {
                    assertEquals(HUGE, actual);
                    actual = partial;
                }
                if (calls[0] == 3) {
                    assertEquals(HUGE.subtract(partial), actual);
                    return EnergyAmount.obtain(0L);
                }
                wideReceived = wideReceived.add(actual);
                return EnergyAmount.obtain(actual);
            }
        }.attach(b, 0);
        load.wideLimit = HUGE;
        MachineFixture.tick(1);
        MachineFixture.tick(2);
        assertEquals(3, calls[0]);
        assertEquals(14, first.sent);
        assertEquals(Long.MAX_VALUE, second.sent);
        assertEquals(HUGE.subtract(narrow), third.wideSent);
        assertEquals(HUGE.subtract(partial), third.binding.account().reservedAmount());
        checkAmount(narrow, a.getInteraction().outputAt(2));
        checkAmount(BigInteger.valueOf(7), b.getInteraction().outputAt(2));
        checkAmount(partial, b.getInteraction().inputAt(2));
        first.budget = second.budget = 0;
        third.wideLimit = BigInteger.ZERO;
        MachineFixture.tick(3);
        assertEquals(4, calls[0]);
        assertEquals(HUGE, load.wideReceived);
        assertFalse(third.binding.account().hasReservedExtract());
    }

    @Test void aPermanentlyRefusedWholePacketKeepsItsFundingAcrossTicksWithoutToppingUp() {
        for (boolean wide : new boolean[]{false, true}) {
            Grid grid = new Grid(UUID.randomUUID());
            var small = new MachineFixture(1, SEND, false).attach(grid, 1);
            small.budget = 1;
            var large = new MachineFixture(2, SEND, true, wide ? BIG : LONG).attach(grid, 0);
            var load = new MachineFixture(3, RECEIVE, false, wide ? BIG : LONG).attach(grid, 0);
            var amount = wide ? HUGE : BigInteger.valueOf(100);
            if (wide) load.wideLimit = large.wideLimit = amount;
            int[] calls = {0};
            load.onTransfer = () -> ++calls[0];
            load.reject = true;
            MachineFixture.tick(1);
            for (int epoch = 2; epoch <= 100; ++epoch) {
                MachineFixture.tick(epoch);
                assertEquals(epoch, calls[0]);
                assertEquals(2, small.sent);
                assertEquals(amount.subtract(BigInteger.valueOf(2)), large.wideSent.add(BigInteger.valueOf(large.sent)));
                assertEquals(amount, small.binding.account().reservedAmount().add(large.binding.account().reservedAmount()));
            }
            load.reject = false;
            MachineFixture.tick(101);
            assertEquals(101, calls[0]);
            assertEquals(amount, load.wideReceived.add(BigInteger.valueOf(load.received)));
            assertFalse(small.binding.account().hasReservedExtract());
            assertFalse(large.binding.account().hasReservedExtract());
            MachineFixture.INDEX.onServerStop();
        }
    }

    @Test void anExactReplayCanUseFreshOutputIfDemandHasGrown() {
        Grid grid = new Grid(UUID.randomUUID());
        var first = new MachineFixture(1, SEND, false).attach(grid, 1);
        first.budget = 1;
        var second = new MachineFixture(2, SEND, false).attach(grid, 0);
        var load = new MachineFixture(3, RECEIVE, false).attach(grid, 0);
        load.reject = true;
        MachineFixture.tick(1);
        MachineFixture.tick(2);
        load.budget = 200;
        load.reject = false;
        MachineFixture.tick(3);
        assertEquals(200, load.received);
        assertEquals(3, first.sent);
        assertEquals(197, second.sent);
        assertFalse(first.binding.account().hasReservedExtract());
        assertFalse(second.binding.account().hasReservedExtract());
    }

    @Test void invalidatingAReceiverDuringCollectionDoesNotDrawAdditionalSources() {
        Grid grid = new Grid(UUID.randomUUID());
        var first = new MachineFixture(1, SEND, true).attach(grid, 3);
        first.budget = 7;
        var second = new MachineFixture(2, SEND, false).attach(grid, 2);
        var load = new MachineFixture(3, RECEIVE, true).attach(grid, 0);
        load.reject = true;
        MachineFixture.tick(1);
        first.onTransfer = load.sink::invalidate;
        load.reject = false;
        MachineFixture.tick(2);
        assertEquals(0, second.sent);
        assertEquals(0, load.received);
        assertEquals(BigInteger.valueOf(14), first.binding.account().reservedAmount());
    }

    @Test void dispatchesEachOfNinePairsInItsOwnWidth() {
        int id = 0;
        for (EnergyNumericType from : EnergyNumericType.values()) {
            for (EnergyNumericType to : EnergyNumericType.values()) {
                Grid grid = new Grid(UUID.randomUUID());
                MachineFixture sender = new MachineFixture(id++, SEND, false, from).attach(grid, 0);
                MachineFixture receiver = new MachineFixture(id++, RECEIVE, false, to).attach(grid, 0);
                BigInteger available = limit(sender), required = limit(receiver);
                BigInteger expected = available.min(required);
                MachineFixture.tick(1);
                assertEquals(expected, from == BIG ? sender.wideSent : BigInteger.valueOf(sender.sent));
                assertEquals(expected, to == BIG ? receiver.wideReceived : BigInteger.valueOf(receiver.received));
                assertEquals(1, sender.queries);
                assertEquals(1, receiver.queries);
                assertEquals(1, sender.numericCalls);
                assertEquals(1, receiver.numericCalls);
                MachineFixture.INDEX.onServerStop();
            }
        }
    }

    private BigInteger limit(MachineFixture machine) {
        if (machine.mode == BIG) return machine.wideLimit = HUGE;
        machine.budget = machine.mode == INT ? Integer.MAX_VALUE : Long.MAX_VALUE;
        return BigInteger.valueOf(machine.budget);
    }

    @Test void rejectedLargeOfferSurvivesNarrowingAndAnotherTick() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture sender = new MachineFixture(1, SEND, true, BIG).attach(grid, 0);
        MachineFixture receiver = new MachineFixture(2, RECEIVE, true, BIG).attach(grid, 0);
        sender.wideLimit = receiver.wideLimit = HUGE;
        receiver.reject = true;
        MachineFixture.tick(1);
        assertEquals(HUGE, sender.wideSent);
        assertTrue(sender.binding.account().hasReservedExtract());
        sender.mode = receiver.mode = INT;
        receiver.reject = false;
        MachineFixture.tick(2);
        assertEquals(100, receiver.received);
        assertEquals(0, sender.sent);
        sender.mode = receiver.mode = BIG;
        sender.wideLimit = BigInteger.ZERO;
        receiver.wideLimit = HUGE.subtract(BigInteger.valueOf(100));
        MachineFixture.tick(3);
        assertEquals(receiver.wideLimit, receiver.wideReceived);
        assertFalse(sender.binding.account().hasReservedExtract());
        assertEquals(HUGE, sender.wideSent);
    }

    @Test void independentStatisticsPromoteAtThePositiveLongBoundaryAndReset() {
        var stats = new EnergyMachineManager.Interaction();
        stats.recordPositiveInput(Long.MAX_VALUE, null, 1);
        stats.recordPositiveInput(1, null, 1);
        stats.recordPositiveOutput(4, null, 1);
        checkAmount(BigInteger.ONE.shiftLeft(63), stats.inputAt(1));
        checkAmount(BigInteger.valueOf(4), stats.outputAt(1));
        stats.recordPositiveOutput(0, HUGE, 1);
        checkAmount(HUGE.add(BigInteger.valueOf(4)), stats.outputAt(1));
        stats.recordPositiveInput(9, null, 2);
        checkAmount(BigInteger.valueOf(9), stats.inputAt(2));
        checkAmount(BigInteger.ZERO, stats.outputAt(2));
    }

    @Test void oneWideSenderCanFeedSeveralNarrowReceiversWithoutTruncation() {
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture source = new MachineFixture(1, SEND, false, BIG).attach(grid, 0);
        source.wideLimit = BigInteger.ONE.shiftLeft(63).add(BigInteger.valueOf(8));
        MachineFixture first = new MachineFixture(2, RECEIVE, false, LONG).attach(grid, 1);
        first.budget = Long.MAX_VALUE;
        MachineFixture second = new MachineFixture(3, RECEIVE, false, INT).attach(grid, 0);
        MachineFixture.tick(1);
        assertEquals(source.wideLimit, source.wideSent);
        assertEquals(Long.MAX_VALUE, first.received);
        assertEquals(9, second.received);
    }

    private void checkAmount(BigInteger expected, EnergyAmount amount) {
        try { assertEquals(expected, amount.asBigInteger()); }
        finally { amount.recycle(); }
    }

    @Test void serialAndParallelMixedChannelsMatchPerMachineEveryTickAndConserveAllEnergy() {
        BigInteger[][] reference = replayMixedChannel(0);
        MachineFixture.INDEX.onServerStop();
        BigInteger[][] parallel = replayMixedChannel(5);
        for (int tick = 0; tick < reference.length; ++tick) {
            assertArrayEquals(reference[tick], parallel[tick], "first different round " + (tick + 1));
        }
    }

    private BigInteger[][] replayMixedChannel(int workers) {
        EnergyWorkers pool = new EnergyWorkers(workers, 8, 16, 4, 64, 4);
        MachineFixture.INDEX.useWorkers(pool);
        UUID channel = UUID.randomUUID();
        Grid[] grids = {MachineFixture.channelGrid(channel), MachineFixture.channelGrid(channel)};
        java.util.Random random = new java.util.Random(714923);
        MachineFixture[] machines = new MachineFixture[192];
        for (int i = 0; i < machines.length; ++i) {
            var role = i % 5 < 2 ? SEND : i % 5 == 2 ? STORAGE : RECEIVE;
            machines[i] = new MachineFixture(i, role, i % 4 != 0).attach(grids[i % 2], random.nextInt(6));
        }
        BigInteger[][] totals = new BigInteger[96][3 * machines.length + 4];
        EnergyNumericType[] modes = EnergyNumericType.values();
        for (int epoch = 1; epoch <= totals.length; ++epoch) {
            for (MachineFixture tile : machines) {
                tile.mode = modes[random.nextInt(3)];
                tile.budget = random.nextInt(200);
                if (tile.mode == LONG && random.nextBoolean()) tile.budget += 1L << 34;
                tile.wideLimit = tile.mode == BIG && random.nextInt(4) == 0
                    ? HUGE.add(BigInteger.valueOf(tile.budget)) : null;
                tile.reject = tile.role != SEND && random.nextInt(8) == 0;
                if (random.nextInt(8) == 0) {
                    tile.priority = random.nextInt(6);
                    tile.slot.updatePriority(tile.priority);
                }
            }
            MachineFixture.tick(epoch);
            BigInteger[] row = totals[epoch - 1];
            BigInteger debited = BigInteger.ZERO, credited = BigInteger.ZERO, pending = BigInteger.ZERO;
            int cursor = 0;
            for (MachineFixture tile : machines) {
                BigInteger extracted = tile.wideSent.add(BigInteger.valueOf(tile.sent));
                BigInteger received = tile.wideReceived.add(BigInteger.valueOf(tile.received));
                BigInteger held = tile.binding.account().reservedAmount();
                row[cursor++] = extracted;
                row[cursor++] = received;
                row[cursor++] = held;
                debited = debited.add(extracted);
                credited = credited.add(received);
                pending = pending.add(held);
            }
            assertEquals(debited, credited.add(pending), "balance at round " + epoch);
            for (Grid grid : grids) {
                var interaction = grid.getInteraction();
                row[cursor++] = consume(interaction.inputAt(epoch));
                row[cursor++] = consume(interaction.outputAt(epoch));
            }
        }
        assertEquals(workers, pool.startedCount());
        // Allow every source to accept a full refund when closing the replay.
        for (MachineFixture tile : machines) {
            tile.mode = BIG;
            tile.reject = false;
        }
        return totals;
    }

    private static BigInteger consume(EnergyAmount value) {
        try { return value.asBigInteger(); }
        finally { value.recycle(); }
    }

    @Test void largeChannelPreservesCallbackOrderAndBalancesAcrossFullTicksAndReprioritization() {
        long[][] serial = replayLargeChannel(0);
        MachineFixture.INDEX.onServerStop();
        long[][] automatic = replayLargeChannel(-1);
        for (int i = 0; i < serial.length; ++i) {
            assertArrayEquals(serial[i], automatic[i], "first different round " + (i + 1));
        }
    }

    private long[][] replayLargeChannel(int workers) {
        var pool = new EnergyWorkers(workers, 8, 64, 16, 256, 4);
        MachineFixture.INDEX.useWorkers(pool);
        UUID channel = UUID.randomUUID();
        Grid a = MachineFixture.channelGrid(channel), b = MachineFixture.channelGrid(channel);
        int pairs = 25_000;
        MachineFixture[] senders = new MachineFixture[pairs];
        MekSinkFixture[] receivers = new MekSinkFixture[pairs];
        var order = new IntArrayList(2 * pairs);
        for (int i = 0; i < pairs; ++i) {
            final int id = i << 1;
            int priority = i == 0 ? Integer.MAX_VALUE : i == pairs - 1 ? Integer.MIN_VALUE : i % 257;
            senders[i] = new MachineFixture(id, SEND, i % 4 != 0).attach(a, priority);
            receivers[i] = new MekSinkFixture(id + 1, i % 5 != 0).attach(b, priority);
            senders[i].onTransfer = () -> order.add(id);
            receivers[i].onTransfer = () -> order.add(id + 1);
        }
        long[][] trace = new long[9][];
        for (int epoch = 1; epoch <= trace.length; ++epoch) {
            long demand = 0;
            for (int i = 0; i < pairs; ++i) {
                MekSinkFixture receiver = receivers[i];
                // Exactly one receiver at the far tail wakes first. The next
                // round refuses a packet, then the whole queue stays full.
                receiver.budget = switch (epoch) {
                    case 1, 4 -> 0;
                    case 2 -> i == pairs - 1 ? 100 : 0;
                    case 3 -> i == 0 ? 100 : 0;
                    case 6, 7, 8 -> (i + epoch) % 3 == 0 ? 0 : 100;
                    default -> 100;
                };
                receiver.reject = epoch == 3 && i == 0 || epoch == 7 && i % 11 == 0;
                if (!receiver.reject) demand += receiver.budget;
                if (epoch >= 6 && i % 101 == 1) {
                    receiver.slot.updatePriority(receiver.priority = (i * epoch) % 257);
                    senders[i].slot.updatePriority(senders[i].priority = 256 - receiver.priority);
                }
            }
            order.clear();
            MachineFixture.tick(epoch);
            long[] row = trace[epoch - 1] = new long[4 * pairs + order.size()];
            int cursor = 0;
            long drawn = 0, delivered = 0, held = 0;
            for (int i = 0; i < pairs; ++i) {
                var source = senders[i];
                var sink = receivers[i];
                assertEquals(epoch, sink.queries);
                assertEquals(epoch, sink.capacityReads);
                assertEquals(0, sink.timer + sink.stage);
                drawn += row[cursor++] = source.sent;
                delivered += row[cursor++] = sink.received;
                held += row[cursor++] = source.binding.account().reservedLimit();
                row[cursor++] = sink.refused;
            }
            int[] ids = order.elements();
            for (int i = 0, n = order.size(); i < n; ++i) row[cursor++] = ids[i];
            assertEquals(delivered + held, drawn);
            assertEquals(demand, consume(b.getInteraction().inputAt(epoch)).longValueExact());
            assertEquals(demand, consume(a.getInteraction().outputAt(epoch)).longValueExact());
            if (epoch == 3 || epoch == 4) assertEquals(100, held);
            if (epoch == 5 || epoch == 9) assertEquals(0, held);
        }
        assertEquals(workers == 0 ? 0 : 7, pool.startedCount());
        return trace;
    }

    @Test void shutdownDrainsAllPriorityQueuesAndClearsRetainedViewsBeforeUnbinding() {
        UUID channel = UUID.randomUUID();
        Grid[] grids = new Grid[6];
        for (int i = 0; i < grids.length; ++i) {
            grids[i] = i < 2 ? MachineFixture.channelGrid(channel) : new Grid(UUID.randomUUID());
        }
        MachineFixture[] machines = new MachineFixture[8192];
        for (int i = 0; i < machines.length; ++i) {
            Grid grid = grids[i % grids.length];
            int role = (i / grids.length) % 3;
            machines[i] = new MachineFixture(i, role == 0 ? SEND : role == 1 ? RECEIVE : STORAGE, false) {
                @Override public void unbindBlockEntity() {
                    for (Grid current : grids) assertTrue(current.getMachineInteractions().isEmpty());
                    super.unbindBlockEntity();
                }
            }.attach(grid, i < 256 ? i : 0);
        }
        assertEquals(5, RoutingIndex.INSTANCE.size());
        for (Grid grid : grids) assertFalse(grid.getMachineInteractions().isEmpty());
        MachineFixture.INDEX.onServerStop();
        assertEquals(0, RoutingIndex.INSTANCE.size());
        for (Grid grid : grids) {
            var index = grid.getParticipantIndex();
            assertTrue(grid.getMachineInteractions().isEmpty());
            assertTrue(index.send().isEmpty() && index.receive().isEmpty() && index.storage().isEmpty());
        }
        for (MachineFixture machine : machines) {
            assertEquals(1, machine.unbinds);
            assertNull(machine.cfn_getMachineState());
        }
    }
}
