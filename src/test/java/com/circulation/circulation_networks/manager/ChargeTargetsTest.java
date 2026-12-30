package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.api.IEnergyHandlerManager;
import com.circulation.circulation_networks.api.hub.ChargingPreference;
import com.circulation.circulation_networks.api.hub.HubMetadata;
import com.circulation.circulation_networks.api.hub.HubPermissionLevel;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.network.nodes.HubNode;
import com.circulation.circulation_networks.registry.RegistryEnergyHandler;
import com.circulation.circulation_networks.network.Grid;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerList;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.circulation.circulation_networks.api.IEnergyHandler.EnergyType.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChargeTargetsTest {
    private final ChargeTargets a = new ChargeTargets();
    private final ChargeTargets b = new ChargeTargets();
    private final ChargingManager.ReusableItemManager owner = mock(ChargingManager.ReusableItemManager.class);
    private final int[] stored = new int[1];

    @AfterEach void close() {
        a.release();
        b.release();
        MachineFixture.INDEX.onServerStop();
    }

    @Test void cleanItemUnbindsBeforeNumericSelectionAndIsReusedWhenItNeedsPower() {
        var item = new ItemReceiver(77) {
            int checks;
            @Override public boolean isClean() {
                requireServer();
                ++checks;
                return stored[0] == 100;
            }
        };
        when(owner.newItemInstance()).thenReturn(item);
        stored[0] = 100;
        a.bind(14, ItemStack.EMPTY, owner);
        assertEquals(0, a.count);
        assertEquals(0, item.numericCalls);
        assertEquals(1, item.unbinds);
        assertNull(item.stack);
        stored[0] = 80;
        a.bind(14, ItemStack.EMPTY, owner);
        assertEquals(1, a.count);
        assertEquals(1, item.numericCalls);
        assertEquals(20, a.demand(14).limit());
        assertEquals(2, item.checks);
        a.release();
        assertEquals(2, item.unbinds);
        verify(owner).newItemInstance();
    }

    @Test void anUnmeteredItemStopsAfterRealRefusalEvenWhenStorageFollowsGeneration() {
        Grid grid = new Grid(UUID.randomUUID());
        var source = new MachineFixture(1, SEND, false).attach(grid, 1);
        var battery = new MachineFixture(2, STORAGE, false).attach(grid, 1);
        var item = new MachineFixture(3, RECEIVE, false) {
            @Override public boolean hasReadOnlyLimits() { return false; }
        };
        item.reject = true;
        item.onSample = () -> fail("No trial charge is permitted");
        when(owner.newItemInstance()).thenReturn(item);
        a.bind(0, ItemStack.EMPTY, owner);
        var targets = new ObjectArrayList<ChargeTargets>();
        targets.add(a);
        MachineFixture.INDEX.beginServerTick(1);
        try {
            EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(), targets, EnergyMachineManager.Status.EXTRACT, 1);
            EnergyScheduler.transferEnergy(grid.getParticipantIndex().storage(), targets, EnergyMachineManager.Status.EXTRACT, 1);
        } finally {
            MachineFixture.INDEX.endServerTick(1);
        }
        assertEquals(1, item.refused);
        assertEquals(0, item.queries);
        assertEquals(0, battery.sent);
        assertEquals(100L, source.binding.account().reservedAmount().longValueExact());
    }

    @Test void chargedItemsKeepTheRemainingBudgetAcrossSourcesAndStorageAfterPartialInputs() {
        Grid grid = new Grid(UUID.randomUUID());
        var first = new MachineFixture(1, SEND, false).attach(grid, 2);
        var second = new MachineFixture(2, SEND, false).attach(grid, 1);
        var battery = new MachineFixture(3, STORAGE, false).attach(grid, 1);
        var offered = new IntArrayList();
        var item = new MachineFixture(4, RECEIVE, false) {
            @Override public int receiveInt(int amount, HubMetadata m) {
                offered.add(amount);
                return super.receiveInt(Math.min(35, amount), m);
            }
        };
        when(owner.newItemInstance()).thenReturn(item);
        a.bind(0, ItemStack.EMPTY, owner);
        var targets = new ObjectArrayList<ChargeTargets>();
        targets.add(a);
        MachineFixture.INDEX.beginServerTick(1);
        try {
            EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(), targets, EnergyMachineManager.Status.EXTRACT, 1);
            EnergyScheduler.transferEnergy(grid.getParticipantIndex().storage(), targets, EnergyMachineManager.Status.EXTRACT, 1);
        } finally {
            MachineFixture.INDEX.endServerTick(1);
        }
        assertArrayEquals(new int[]{100, 65, 30}, offered.toIntArray());
        assertEquals(100L, item.received);
        assertEquals(65L, first.binding.account().reservedLimit());
        assertEquals(30L, second.binding.account().reservedLimit());
        assertEquals(30L, battery.sent);
        assertEquals(item.received + 95, first.sent + second.sent + battery.sent);
    }

    @Test void channelChargingPreservesGridThenPlayerOrderAndConsumesSourcesBeforeStorage() {
        UUID id = UUID.randomUUID();
        Grid[] grids = new Grid[12];
        for (int i = 0; i < grids.length; ++i) grids[i] = MachineFixture.channelGrid(id);
        var generator = new MachineFixture(1, SEND, false).attach(grids[1], 0);
        generator.budget = 300;
        var storage = new MachineFixture(2, STORAGE, false).attach(grids[2], 0);
        storage.budget = 5000;
        var group = grids[0].getParticipantIndex().group;
        var charging = ChargingManager.INSTANCE;
        var order = new IntArrayList();
        var expected = new IntArrayList();
        var targets = new ChargeTargets[48];
        try {
            for (int n : new int[]{48, 8, 1, 12}) {
                order.clear();
                expected.clear();
                long epoch = generator.begins + 1L;
                long generated = generator.sent;
                long buffered = storage.sent;
                MachineFixture.INDEX.beginServerTick(epoch);
                group.beginRouting(epoch);
                try {
                    for (int i = 0; i < n; ++i) {
                        int entry = i;
                        var receiver = new MachineFixture(100 + i, RECEIVE, false) {
                            @Override public int canReceiveInt(HubMetadata m) { return (int) (100 - received); }
                            @Override public int receiveInt(int amount, HubMetadata m) {
                                order.add(entry);
                                assertEquals(Math.min(300, 100 * order.size()), generator.sent - generated);
                                return super.receiveInt(amount, m);
                            }
                        };
                        when(owner.newItemInstance()).thenReturn(receiver);
                        ChargeTargets target = targets[i] = new ChargeTargets();
                        target.bind(0, ItemStack.EMPTY, owner);
                        charging.queueTargets(grids[(i * 5 + 9) % grids.length], target);
                    }
                    for (int grid = 0; grid < grids.length; ++grid) {
                        for (int i = 0; i < n; ++i) if ((i * 5 + 9) % grids.length == grid) expected.add(i);
                    }
                    charging.transferEnergyToTargets(epoch);
                    charging.transferEnergyToTargets(epoch);
                    assertEquals(expected, order);
                    assertEquals(Math.min(300, n * 100), generator.sent - generated);
                    assertEquals(Math.max(0, n * 100 - 300), storage.sent - buffered);
                } finally {
                    charging.recycleChargeTargets();
                    for (int i = 0; i < n; ++i) if (targets[i] != null) targets[i].release();
                    group.endRouting(epoch);
                    MachineFixture.INDEX.endServerTick(epoch);
                }
                assertTrue(group.chargeTargets.isEmpty());
                assertFalse(group.needsChargeOrdering);
            }
        } finally {
            charging.onServerStop();
        }
    }

    @Test void twoGridBindingsHaveIndependentMetadataAndObserveOnePhysicalStack() {
        ItemStack stack = ItemStack.EMPTY;
        a.metadata = mock(HubMetadata.class);
        b.metadata = mock(HubMetadata.class);
        ItemReceiver first = new ItemReceiver(2), second = new ItemReceiver(3);
        when(owner.newItemInstance()).thenReturn(first, second);
        a.bind(43, stack, owner);
        b.bind(43, stack, owner);
        assertSame(first, a.handler(43));
        assertSame(second, b.handler(43));
        assertNotSame(first.hub, second.hub);
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture source = new MachineFixture(1, SEND, false).attach(grid, 0);
        source.budget = 500;
        var items = new ObjectArrayList<ChargeTargets>();
        items.add(a);
        items.add(b);
        MachineFixture.INDEX.beginServerTick(1);
        try {
            EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(), items,
                EnergyMachineManager.Status.EXTRACT, 1);
        } finally {
            MachineFixture.INDEX.endServerTick(1);
        }
        assertEquals(100, source.sent);
        assertEquals(100, first.received);
        assertEquals(0, second.received);
        assertEquals(100, stored[0]);
        a.release();
        b.release();
        assertEquals(1, first.unbinds);
        assertEquals(1, second.unbinds);
        assertNull(first.hub);
        assertNull(second.hub);
        assertNull(a.metadata);
        a.bind(43, stack, owner);
        assertEquals(0, a.count);
        assertEquals(2, first.unbinds);
        stored[0] = 0;
        a.bind(43, stack, owner);
        assertEquals(1, a.count);
        assertSame(first, a.handler(43));
        verify(owner, times(2)).newItemInstance();
    }

    @Test void aThirdPartyManagerGetsANewHandlerUnlessItExplicitlySupportsRebinding() {
        IEnergyHandlerManager extension = mock(IEnergyHandlerManager.class);
        ItemReceiver first = new ItemReceiver(1), second = new ItemReceiver(2);
        when(extension.newItemInstance()).thenReturn(first, second);
        a.bind(0, ItemStack.EMPTY, extension);
        a.release();
        assertNull(a.handler(0));
        a.bind(0, ItemStack.EMPTY, extension);
        assertSame(second, a.handler(0));
        assertEquals(1, first.unbinds);
        verify(extension, times(2)).newItemInstance();
    }

    @Test void failedBindAndUnbindCannotLeaveAHandlerOrStackInTheNextPass() {
        ItemReceiver broken = new ItemReceiver(1) {
            @Override public void bindItem(ItemStack stack, HubMetadata metadata) {
                super.bindItem(stack, metadata);
                throw new IllegalStateException("failed bind");
            }
            @Override public void unbindItem() {
                super.unbindItem();
                throw new IllegalStateException("failed cleanup");
            }
        };
        ItemReceiver healthy = new ItemReceiver(2);
        when(owner.newItemInstance()).thenReturn(broken, healthy);
        assertThrows(IllegalStateException.class, () -> a.bind(0, ItemStack.EMPTY, owner));
        assertNull(a.handler(0));
        assertEquals(1, broken.unbinds);
        assertEquals(0, a.count);
        a.bind(0, ItemStack.EMPTY, owner);
        assertSame(healthy, a.handler(0));
    }

    private class ItemReceiver extends MachineFixture {
        HubMetadata hub;
        ItemStack stack;

        ItemReceiver(int id) { super(id, IEnergyHandler.EnergyType.RECEIVE, false); }
        @Override public void bindItem(ItemStack stack, HubMetadata metadata) {
            requireServer();
            assertNull(this.stack);
            this.stack = stack;
            hub = metadata;
            ++binds;
        }
        @Override public void unbindItem() {
            requireServer();
            stack = null;
            hub = null;
            ++unbinds;
        }
        @Override public int canReceiveInt(HubMetadata m) {
            requireServer();
            assertSame(hub, m);
            return 100 - stored[0];
        }
        @Override public int receiveInt(int n, HubMetadata m) {
            requireServer();
            assertSame(hub, m);
            stored[0] += n;
            assertTrue(stored[0] <= 100);
            return super.receiveInt(n, m);
        }
    }

    @Test void chargingOnlySkipsAnExhaustedPrefixAndRetainsRejectedSourcesForLaterSlots() {
        var pool = new EnergyWorkers(2, 4, 1, 1, 8, 1);
        MachineFixture.INDEX.useWorkers(pool);
        Grid grid = new Grid(UUID.randomUUID());
        MachineFixture first = new MachineFixture(1, SEND, true).attach(grid, 3);
        MachineFixture small = new MachineFixture(2, SEND, true).attach(grid, 2);
        MachineFixture large = new MachineFixture(3, SEND, true).attach(grid, 1);
        first.budget = 50;
        small.budget = 20;
        large.budget = 100;
        MachineFixture receiver = new MachineFixture(4, RECEIVE, false) {
            @Override public int canReceiveInt(HubMetadata m) { return (int) (150 - received); }
            @Override public int receiveInt(int n, HubMetadata m) { return n < 50 ? 0 : super.receiveInt(n, m); }
        };
        MachineFixture last = new MachineFixture(5, RECEIVE, false) {
            @Override public int canReceiveInt(HubMetadata m) { return (int) (20 - received); }
        };
        when(owner.newItemInstance()).thenReturn(receiver, last);
        a.bind(0, ItemStack.EMPTY, owner);
        a.bind(1, ItemStack.EMPTY, owner);
        var items = new ObjectArrayList<ChargeTargets>();
        items.add(a);
        MachineFixture.INDEX.beginServerTick(1);
        try {
            EnergyScheduler.transferEnergy(grid.getParticipantIndex().send(), items,
                EnergyMachineManager.Status.EXTRACT, 1);
        } finally {
            MachineFixture.INDEX.endServerTick(1);
        }
        assertEquals(50, receiver.received);
        assertEquals(0, large.sent, "the first item's refusal closes it for this tick");
        assertEquals(20, last.received);
        assertEquals(20, small.sent);
        assertFalse(small.binding.account().hasReservedExtract());
        assertFalse(first.workerQuery || small.workerQuery || large.workerQuery);
        assertEquals(1, first.queries);
    }

    @Test void successfulCleanupOfAPartialBindStillDiscardsTheDamagedInstance() {
        ItemReceiver broken = new ItemReceiver(1) {
            @Override public void bindItem(ItemStack stack, HubMetadata metadata) {
                super.bindItem(stack, metadata);
                throw new IllegalStateException("partly bound");
            }
        };
        ItemReceiver healthy = new ItemReceiver(2);
        when(owner.newItemInstance()).thenReturn(broken, healthy);
        assertThrows(IllegalStateException.class, () -> a.bind(0, ItemStack.EMPTY, owner));
        assertEquals(1, broken.unbinds);
        assertNull(broken.stack);
        assertNull(a.handler(0));
        a.bind(0, ItemStack.EMPTY, owner);
        assertSame(healthy, a.handler(0));
    }

    @Test void liveHotbarChangesPermissionAndLogoutUpdateTheNextChargingPass() throws Exception {
        Bootstrap.register();
        var server = mock(MinecraftServer.class);
        var list = mock(PlayerList.class);
        var player = mock(EntityPlayerMP.class);
        var players = new ObjectArrayList<EntityPlayerMP>();
        players.add(player);
        when(server.getPlayerList()).thenReturn(list);
        when(list.getPlayers()).thenReturn(players);
        UUID id = UUID.randomUUID();
        BlockPos position = new BlockPos(1, 64, 1);
        when(player.getUniqueID()).thenReturn(id);
        when(player.getPosition()).thenReturn(position);
        player.inventory = new InventoryPlayer(player);
        var main = new ItemStack(Items.APPLE);
        var replacement = new ItemStack(Items.BOOK);
        var off = new ItemStack(Items.BOW);
        player.inventory.mainInventory.set(0, main);
        player.inventory.mainInventory.set(1, replacement);
        when(player.getHeldItemMainhand()).thenAnswer(call -> player.inventory.getCurrentItem());
        when(player.getHeldItemOffhand()).thenReturn(off);
        var hub = mock(IHubNode.class);
        Grid grid = new Grid(UUID.randomUUID());
        grid.setHubNode(hub);
        when(hub.getGrid()).thenReturn(grid);
        when(hub.getPos()).thenReturn(position);
        when(hub.chargingScopeCheck(position)).thenReturn(true);
        when(hub.getOwner()).thenReturn(id);
        when(hub.getChannelId()).thenReturn(HubNode.EMPTY);
        when(hub.getPermissionLevel(id)).thenReturn(HubPermissionLevel.OWNER);
        var preference = new ChargingPreference((byte) 0x04);
        when(hub.getChargingPreference(id)).thenReturn(preference);
        var bindings = new ObjectArrayList<ItemStack>();
        var source = new MachineFixture(1, SEND, false).attach(grid, 0);
        when(owner.isAvailable(any(ItemStack.class))).thenReturn(true);
        when(owner.newItemInstance()).thenAnswer(call -> new ItemReceiver(2) {
            @Override public void bindItem(ItemStack stack, HubMetadata metadata) {
                super.bindItem(stack, metadata);
                bindings.add(stack);
            }
        });

        // Emulate postInit for the duration of this test without changing registered integrations.
        var array = RegistryEnergyHandler.class.getDeclaredField("managerArray");
        var locked = RegistryEnergyHandler.class.getDeclaredField("locked");
        array.setAccessible(true);
        locked.setAccessible(true);
        Object original = array.get(null);
        boolean wasLocked = locked.getBoolean(null);
        var charging = ChargingManager.INSTANCE;
        try {
            array.set(null, new IEnergyHandlerManager[]{owner});
            locked.setBoolean(null, true);
            charging.addNode(hub);
            chargeTick(server, 1);
            assertSame(main, bindings.get(0));
            assertEquals(100, source.sent);
            player.inventory.currentItem = 1;
            stored[0] = 0;
            chargeTick(server, 2);
            assertSame(replacement, bindings.get(1));
            assertEquals(200, source.sent);
            when(hub.getPermissionLevel(id)).thenReturn(HubPermissionLevel.NONE);
            stored[0] = 0;
            chargeTick(server, 3);
            assertEquals(2, bindings.size());
            assertEquals(200, source.sent);
            when(hub.getPermissionLevel(id)).thenReturn(HubPermissionLevel.MEMBER);
            preference.setPrefs((byte) 0x0E);
            chargeTick(server, 4);
            assertEquals(5, bindings.size(), "hotbar includes the selected hand just once");
            assertSame(off, bindings.get(2));
            assertSame(main, bindings.get(3));
            assertSame(replacement, bindings.get(4));
            assertEquals(300, source.sent);
            charging.onPlayerLogout(player);
            players.clear();
            chargeTick(server, 5);
            assertEquals(5, bindings.size());
            assertEquals(300, source.sent);
        } finally {
            locked.setBoolean(null, wasLocked);
            array.set(null, original);
            charging.onServerStop();
        }
    }

    private static void chargeTick(MinecraftServer server, long epoch) {
        MachineFixture.INDEX.beginServerTick(epoch);
        try {
            EnergyScheduler.INSTANCE.route(epoch);
            ChargingManager.INSTANCE.onServerTick(server, epoch);
        } finally {
            try { EnergyScheduler.INSTANCE.endRouting(epoch); }
            finally { MachineFixture.INDEX.endServerTick(epoch); }
        }
    }
}
