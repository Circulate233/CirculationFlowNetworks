package com.circulation.circulation_networks.network.nodes;

import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.api.node.IHubNode;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.handlers.LongDistanceRelayInteraction;
import com.circulation.circulation_networks.manager.NetworkManager;
import com.circulation.circulation_networks.manager.MachineBindingIndex;
import com.circulation.circulation_networks.network.Grid;
import com.circulation.circulation_networks.registry.NodeTypes;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceMap;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceSet;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraft.world.chunk.IChunkProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LongDistanceRelayNodeTest {

    private World topologyWorld;

    @AfterEach
    void resetTopology() {
        NetworkManager.INSTANCE.onServerStop();
        MachineBindingIndex.INSTANCE.onServerStop();
    }

    private static NBTTagCompound tag(int x, boolean otherDimension) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("dim", otherDimension ? -1 : 0);
        tag.setLong("pos", new BlockPos(x, 64, 0).toLong());
        tag.setDouble("linkScope", 16);
        return tag;
    }

    private static LongDistanceRelayNode relay(int x) {
        return new LongDistanceRelayNode(tag(x, false));
    }

    private static void pair(LongDistanceRelayNode a, LongDistanceRelayNode b) {
        a.rememberPeer(b);
        b.rememberPeer(a);
    }

    @Test
    void ordinaryNodesMayReachRelayButRelayDoesNotInitiateOrdinaryLinks() {
        LongDistanceRelayNode relay = relay(0);
        Node nearby = new Node(NodeTypes.RELAY_NODE, tag(8, false));
        assertEquals(0, relay.getLinkScope());
        assertEquals(0, relay.getLinkScopeSq());
        assertEquals(INode.LinkType.B_TO_A, relay.linkScopeCheck(nearby));
        assertEquals(INode.LinkType.A_TO_B, nearby.linkScopeCheck(relay));
        assertEquals(INode.LinkType.DISCONNECT, relay.linkScopeCheck(relay(1)));
    }

    @Test
    void explicitPairHasNoDistanceLimitAndRequiresBothIdentities() {
        LongDistanceRelayNode a = relay(-29_000_000);
        LongDistanceRelayNode b = relay(29_000_000);
        a.rememberPeer(b);
        assertFalse(a.canLinkTo(b));
        b.rememberPeer(a);
        assertEquals(INode.LinkType.DOUBLY, a.linkScopeCheck(b));
        assertEquals(INode.LinkType.DOUBLY, b.linkScopeCheck(a));
    }

    @Test
    void threeConnectionsFillEitherEndpointButRepeatedPairDoesNotUseAnotherSlot() {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode first = relay(1000);
        pair(a, first);
        pair(a, relay(2000));
        assertTrue(a.hasFreeConnection());
        pair(a, relay(3000));
        assertFalse(a.hasFreeConnection());
        assertEquals(NetworkManager.RelayLinkResult.FULL, NetworkManager.checkRelayConnection(a, relay(4000)));
        assertEquals(NetworkManager.RelayLinkResult.FULL, NetworkManager.checkRelayConnection(relay(4000), a));
        assertEquals(NetworkManager.RelayLinkResult.ALREADY_CONNECTED, NetworkManager.checkRelayConnection(a, first));
        pair(a, first);
        assertEquals(3, a.getPeerPositions().size());
        a.forgetPeer(first);
        assertTrue(a.hasFreeConnection());
    }

    @Test
    void savedPairRestoresItsIdentityAndUnboundedLink() {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(100000);
        pair(a, b);
        LongDistanceRelayNode restoredA = new LongDistanceRelayNode(a.serialize());
        LongDistanceRelayNode restoredB = new LongDistanceRelayNode(b.serialize());
        assertEquals(a.getRelayId(), restoredA.getRelayId());
        assertEquals(b.getRelayId(), restoredB.getRelayId());
        assertEquals(INode.LinkType.DOUBLY, restoredA.linkScopeCheck(restoredB));
        assertEquals(1, restoredA.getPeerPositions().size());
        assertEquals(0, restoredA.getLinkScope());
    }

    @org.junit.jupiter.api.BeforeAll
    static void initializeHeadlessChargingManager() throws Exception {
        // Forge's mod discovery is absent in this runtime; no accessory mods are loaded.
        var loader = net.minecraftforge.fml.common.Loader.instance();
        Field modsField = loader.getClass().getDeclaredField("namedMods");
        modsField.setAccessible(true);
        Object previousMods = modsField.get(loader);
        modsField.set(loader, java.util.Collections.emptyMap());
        try {
            assertNotNull(com.circulation.circulation_networks.manager.ChargingManager.INSTANCE);
        } finally {
            modsField.set(loader, previousMods);
        }
    }

    @Test
    void addingTheSameBlockEntityAgainKeepsRestoredRelayBindings() throws Exception {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(100000);
        pair(a, b);
        a = new LongDistanceRelayNode(a.serialize());
        b = new LongDistanceRelayNode(b.serialize());
        registerTopology(a, b);
        a.addNeighbor(b);
        b.addNeighbor(a);
        var blockEntity = mock(net.minecraft.tileentity.TileEntity.class, withSettings().extraInterfaces(
            com.circulation.circulation_networks.api.INodeBlockEntity.class,
            com.circulation.circulation_networks.api.CFNBlockEntityEx.class));
        IGrid grid = a.getGrid();

        notifyChunkReplacement(a.getPos(), blockEntity, blockEntity);

        assertTrue(a.canLinkTo(b));
        assertTrue(a.isActive());
        assertTrue(b.isActive());
        assertTrue(a.getNeighbors().contains(b));
        assertTrue(b.getNeighbors().contains(a));
        assertSame(grid, a.getGrid());
        assertSame(grid, b.getGrid());
        verifyNoInteractions(blockEntity);
    }

    @Test
    void delayedRemovalCannotRetireTheReplacementAtTheSamePosition() throws Exception {
        LongDistanceRelayNode original = relay(0);
        LongDistanceRelayNode replacement = relay(0);
        registerTopology(replacement);
        NetworkManager.INSTANCE.removeNode(original);
        assertSame(replacement, NetworkManager.INSTANCE.getNodeFromPos(topologyWorld, replacement.getPos()));
        assertTrue(replacement.isActive());
    }

    @Test
    void replacingTheBlockEntityStillClearsRelayBindings() throws Exception {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(100000);
        registerTopology(a, b);
        pair(a, b);
        a.addNeighbor(b);
        b.addNeighbor(a);
        var previous = mock(net.minecraft.tileentity.TileEntity.class, withSettings().extraInterfaces(
            com.circulation.circulation_networks.api.INodeBlockEntity.class,
            com.circulation.circulation_networks.api.CFNBlockEntityEx.class));

        notifyChunkReplacement(a.getPos(), previous, mock(net.minecraft.tileentity.TileEntity.class));

        assertFalse(a.isActive());
        assertTrue(b.isActive());
        assertTrue(a.getPeerPositions().isEmpty());
        assertTrue(b.getPeerPositions().isEmpty());
        assertTrue(b.getNeighbors().isEmpty());
        verify((com.circulation.circulation_networks.api.INodeBlockEntity<?>) previous).nodeInvalidate();
    }

    private void notifyChunkReplacement(BlockPos pos, net.minecraft.tileentity.TileEntity previous,
                                         net.minecraft.tileentity.TileEntity incoming) throws Exception {
        // Invoke the real injection callback; the headless test runtime does not apply Mixins to Chunk.
        var hook = new com.circulation.circulation_networks.mixins.mc.MixinChunk();
        Field worldField = hook.getClass().getDeclaredField("world");
        worldField.setAccessible(true);
        worldField.set(hook, topologyWorld);
        Field entitiesField = hook.getClass().getDeclaredField("tileEntities");
        entitiesField.setAccessible(true);
        entitiesField.set(hook, java.util.Collections.singletonMap(pos, previous));
        var method = hook.getClass().getDeclaredMethod("addTileEntityRemove", BlockPos.class,
            net.minecraft.tileentity.TileEntity.class, org.spongepowered.asm.mixin.injection.callback.CallbackInfo.class);
        method.setAccessible(true);
        try {
            method.invoke(hook, pos, incoming, null);
        } finally {
            com.circulation.circulation_networks.manager.EnergyMachineManager.INSTANCE.onServerStop();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void savedGridRebindsRelaysWhenOnlyOneEndpointChunkIsLoaded() throws Exception {
        var saveDirectory = new java.io.File("").getAbsoluteFile().toPath();
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(100000);
        registerTopology(a, b);
        pair(a, b);
        a.addNeighbor(b);
        b.addNeighbor(a);
        Field saveFileField = NetworkManager.class.getDeclaredField("saveFile");
        saveFileField.setAccessible(true);
        saveFileField.set(null, saveDirectory.toFile());
        var file = saveDirectory.resolve(a.getGrid().getId() + ".dat");
        b.setCustomName("远端中继");
        assertTrue(NetworkManager.INSTANCE.saveGrid());
        NetworkManager.INSTANCE.onServerStop();
        saveFileField.set(null, saveDirectory.toFile());

        net.minecraft.world.WorldServer world = mock(net.minecraft.world.WorldServer.class);
        Field providerField = World.class.getDeclaredField("provider");
        providerField.setAccessible(true);
        providerField.set(world, mock(net.minecraft.world.WorldProvider.class));
        var chunks = mock(net.minecraft.world.gen.ChunkProviderServer.class);
        when(world.getChunkProvider()).thenReturn(chunks);
        when(chunks.getLoadedChunk(0, 0)).thenReturn(mock(net.minecraft.world.chunk.Chunk.class));
        Field worldsField = net.minecraftforge.common.DimensionManager.class.getDeclaredField("worlds");
        worldsField.setAccessible(true);
        var worlds = (Int2ObjectMap<net.minecraft.world.WorldServer>) worldsField.get(null);
        net.minecraft.world.WorldServer previous = worlds.put(0, world);
        try {
            var tile = new com.circulation.circulation_networks.tiles.nodes.TileEntityLongDistanceRelayNode();
            NBTTagCompound blockTag = new NBTTagCompound();
            blockTag.setInteger("y", 64);
            blockTag.setTag("longDistanceRelay", new NBTTagCompound());
            tile.readFromNBT(blockTag);
            tile.setWorld(world);
            when(world.getTileEntity(a.getPos())).thenReturn(tile);
            NetworkManager.INSTANCE.initGrid();
            LongDistanceRelayNode restoredA = (LongDistanceRelayNode) NetworkManager.INSTANCE.getNodeFromPos(world, a.getPos());
            LongDistanceRelayNode restoredB = (LongDistanceRelayNode) NetworkManager.INSTANCE.getNodeFromPos(world, b.getPos());

            assertSame(restoredA, tile.getNode());
            assertEquals("远端中继", restoredB.getCustomName());
            assertEquals(a.getRelayId(), restoredA.getRelayId());
            assertTrue(restoredA.canLinkTo(restoredB));
            assertTrue(restoredA.getNeighbors().contains(restoredB));
            assertTrue(restoredB.getNeighbors().contains(restoredA));
            assertSame(restoredA.getGrid(), restoredB.getGrid());
        } finally {
            NetworkManager.INSTANCE.onServerStop();
            if (previous == null) worlds.remove(0);
            else worlds.put(0, previous);
            if (java.nio.file.Files.exists(file)) {
                java.nio.file.Files.move(file, file.resolveSibling(file.getFileName() + ".recycled"));
            }
        }
    }

    @Test
    void aReplacementAtTheSamePositionDoesNotInheritTheOldConnection() {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(1000);
        pair(a, b);
        LongDistanceRelayNode replacement = relay(1000);
        replacement.rememberPeer(a);
        assertFalse(a.canLinkTo(replacement));
        assertFalse(replacement.canLinkTo(a));
    }

    @Test
    void differentDimensionsNeverLinkEvenWithManuallyRestoredPeerData() {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = new LongDistanceRelayNode(tag(1000, true));
        pair(a, b);
        assertFalse(a.canLinkTo(b));
        assertEquals(NetworkManager.RelayLinkResult.DIFFERENT_DIMENSION, NetworkManager.checkRelayConnection(a, b));
    }

    @Test
    void relayHasNoPocketFormAndCannotConnectToItself() {
        LongDistanceRelayNode a = relay(0);
        assertFalse(a.getNodeType().allowsPocketNode());
        assertFalse(a.canLinkTo(a));
        assertEquals(NetworkManager.RelayLinkResult.UNAVAILABLE, NetworkManager.checkRelayConnection(a, a));
    }

    @Test
    void twoHubGridsCannotMergeButLinksInsideOneHubGridAreAllowed() throws Exception {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(1000);
        Field grid = Node.class.getDeclaredField("grid");
        grid.setAccessible(true);
        IGrid first = hubGrid();
        grid.set(a, first);
        grid.set(b, hubGrid());
        assertEquals(NetworkManager.RelayLinkResult.HUB_CONFLICT, NetworkManager.checkRelayConnection(a, b));
        grid.set(b, first);
        assertEquals(NetworkManager.RelayLinkResult.CONNECTED, NetworkManager.checkRelayConnection(a, b));
    }

    private static IGrid hubGrid() {
        IHubNode hub = (IHubNode) Proxy.newProxyInstance(IHubNode.class.getClassLoader(), new Class<?>[] {IHubNode.class},
            (proxy, method, arguments) -> null);
        return (IGrid) Proxy.newProxyInstance(IGrid.class.getClassLoader(), new Class<?>[] {IGrid.class},
            (proxy, method, arguments) -> method.getName().equals("getHubNode") ? hub : null);
    }

    @SuppressWarnings("unchecked")
    private void registerTopology(Node... nodes) throws Exception {

        // Keep world/chunk I/O outside this graph test while exercising real node lifecycle callbacks.

        topologyWorld = mock(World.class);
        Field providerField = World.class.getDeclaredField("provider");
        providerField.setAccessible(true);
        providerField.set(topologyWorld, mock(net.minecraft.world.WorldProvider.class));
        when(topologyWorld.getChunkProvider()).thenReturn(mock(IChunkProvider.class));

        Field worldField = Node.class.getDeclaredField("world");
        worldField.setAccessible(true);
        NetworkManager manager = NetworkManager.INSTANCE;
        Field activeField = NetworkManager.class.getDeclaredField("activeNodes");
        activeField.setAccessible(true);
        var active = (ReferenceSet<INode>) activeField.get(manager);
        Field positionsField = NetworkManager.class.getDeclaredField("posNodes");
        positionsField.setAccessible(true);
        var positions = (Int2ObjectMap<Long2ReferenceMap<INode>>) positionsField.get(manager);
        Field gridsField = NetworkManager.class.getDeclaredField("grids");
        gridsField.setAccessible(true);
        var grids = (Map<UUID, IGrid>) gridsField.get(manager);
        Grid grid = new Grid(UUID.randomUUID());
        grids.put(grid.getId(), grid);
        for (Node node : nodes) {
            worldField.set(node, new WeakReference<>(topologyWorld));
            node.setActive(true);
            node.setGrid(grid);
            grid.getNodes().add(node);
            active.add(node);
            var dimension = positions.get(node.getDimensionId());
            if (dimension == positions.defaultReturnValue()) {
                dimension = new Long2ReferenceOpenHashMap<>();
                positions.put(node.getDimensionId(), dimension);
            }

            dimension.put(node.getPos().toLong(), node);

        }
    }

    @Test
    void clearingBindingsSplitsTheGridAndPreservesOrdinaryIncomingConnections() throws Exception {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(1000);
        LongDistanceRelayNode c = relay(2000);
        Node ordinary = new Node(NodeTypes.RELAY_NODE, tag(8, false));
        registerTopology(a, b, c, ordinary);
        pair(a, b);
        pair(a, c);
        a.addNeighbor(b);
        b.addNeighbor(a);
        a.addNeighbor(c);
        c.addNeighbor(a);
        ordinary.addNeighbor(a);
        UUID identity = a.getRelayId();

        assertEquals(2, NetworkManager.INSTANCE.clearLongDistanceRelayLinks(a));
        for (LongDistanceRelayNode relay : new LongDistanceRelayNode[] {a, b, c}) {
            assertTrue(relay.isActive());
            assertTrue(relay.getPeerPositions().isEmpty());
            assertTrue(relay.getNeighbors().isEmpty());
            assertTrue(relay.hasFreeConnection());
            assertTrue(new LongDistanceRelayNode(relay.serialize()).getPeerPositions().isEmpty());
        }
        assertEquals(identity, a.getRelayId());
        assertTrue(ordinary.getNeighbors().contains(a));
        assertSame(a.getGrid(), ordinary.getGrid());
        assertNotSame(a.getGrid(), b.getGrid());
        assertNotSame(a.getGrid(), c.getGrid());
        assertNotSame(b.getGrid(), c.getGrid());
    }

    @Test
    void clearingBindingsKeepsAnAlternateOrdinaryPathConnected() throws Exception {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(10);
        Node ordinary = new Node(NodeTypes.RELAY_NODE, tag(5, false));
        registerTopology(a, b, ordinary);
        pair(a, b);
        a.addNeighbor(b);
        b.addNeighbor(a);
        ordinary.addNeighbor(a);
        ordinary.addNeighbor(b);
        IGrid grid = a.getGrid();

        assertEquals(1, NetworkManager.INSTANCE.clearLongDistanceRelayLinks(a));
        assertSame(grid, a.getGrid());
        assertSame(grid, b.getGrid());
        assertSame(grid, ordinary.getGrid());
        assertEquals(2, ordinary.getNeighbors().size());
        assertFalse(a.canLinkTo(b));
        assertFalse(b.canLinkTo(a));
    }

    @Test
    void clearingMissingPeersCancelsPendingSelectionsAndKeepsTheNodeUsable() throws Exception {
        LongDistanceRelayNode a = relay(0);
        registerTopology(a);
        a.rememberPeer(relay(3000));
        Object player = new Object();
        Object otherPlayer = new Object();
        String prefix = "message.circulation_networks.long_distance_relay.";
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, a));
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(otherPlayer, a));

        assertEquals(prefix + "cleared", LongDistanceRelayInteraction.clear(player, a));
        assertTrue(a.getPeerPositions().isEmpty());
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, a));
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(otherPlayer, a));
        assertEquals(prefix + "cleared", LongDistanceRelayInteraction.clear(player, a));
        assertTrue(a.isActive());
    }

    @Test
    void clearingAnUnavailableNodeDoesNotModifyBindings() {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(1000);
        pair(a, b);
        assertEquals(-1, NetworkManager.INSTANCE.clearLongDistanceRelayLinks(a));
        assertEquals(-1, NetworkManager.INSTANCE.clearLongDistanceRelayLinks(null));
        assertTrue(a.canLinkTo(b));
        assertTrue(b.canLinkTo(a));
    }

    @Test
    void eachTwoClickRoundEndsAndClickingTheOriginCancels() throws Exception {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = new LongDistanceRelayNode(tag(1000, true));
        Field active = Node.class.getDeclaredField("active");
        active.setAccessible(true);
        active.setBoolean(a, true);
        active.setBoolean(b, true);
        Object player = new Object();
        String prefix = "message.circulation_networks.long_distance_relay.";
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, a));
        assertEquals(prefix + "different_dimension", LongDistanceRelayInteraction.select(player, b));
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, a));
        assertEquals(prefix + "cancelled", LongDistanceRelayInteraction.select(player, a));
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, b));
        assertEquals(prefix + "cancelled", LongDistanceRelayInteraction.select(player, b));
    }

    @Test
    void unavailableSecondClickEndsTheSelection() throws Exception {
        LongDistanceRelayNode a = relay(0);
        LongDistanceRelayNode b = relay(1000);
        registerTopology(a, b);
        Object player = new Object();
        String prefix = "message.circulation_networks.long_distance_relay.";
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, a));
        assertEquals(prefix + "unavailable", LongDistanceRelayInteraction.select(player, null));
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, b));
        assertTrue(a.getPeerPositions().isEmpty());
        assertTrue(b.getPeerPositions().isEmpty());

        assertEquals(prefix + "unavailable", LongDistanceRelayInteraction.select(player, relay(2000)));
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, a));
    }

    @Test
    void clearingAnUnboundRelayDoesNotRescanOrDirtyTheGrid() throws Exception {
        LongDistanceRelayNode a = relay(0);
        registerTopology(a);
        IGrid grid = mock(IGrid.class);
        Field nodeGrid = Node.class.getDeclaredField("grid");
        nodeGrid.setAccessible(true);
        nodeGrid.set(a, grid);

        assertEquals(0, NetworkManager.INSTANCE.clearLongDistanceRelayLinks(a));
        verifyNoInteractions(grid);
    }

    @Test
    void serverStopDropsPendingSavesAndSelectionsFromThePreviousWorld() throws Exception {
        LongDistanceRelayNode a = relay(0);
        registerTopology(a);
        NetworkManager manager = NetworkManager.INSTANCE;
        manager.markGridDirty(a.getGrid());
        Object player = new Object();
        String prefix = "message.circulation_networks.long_distance_relay.";
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, a));

        manager.onServerStop();
        Field dirty = NetworkManager.class.getDeclaredField("dirtyGrids");
        dirty.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) dirty.get(manager)).isEmpty());
        assertTrue(manager.getAllGrids().isEmpty());
        assertTrue(manager.getActiveNodes().isEmpty());
        assertEquals(prefix + "start", LongDistanceRelayInteraction.select(player, a));
    }

    @Test
    void relayLinkAndClearWaitForOutermostCallbackAndRecheckEndpointIdentity() throws Exception {
        LongDistanceRelayNode a = relay(0), b = relay(1000);
        registerTopology(a, b);
        NetworkManager networks = NetworkManager.INSTANCE;
        var begin = NetworkManager.class.getDeclaredMethod("beginCallbacks");
        var end = NetworkManager.class.getDeclaredMethod("endCallbacks");
        begin.setAccessible(true);
        end.setAccessible(true);
        begin.invoke(networks);
        try {
            assertEquals(NetworkManager.RelayLinkResult.CONNECTED, networks.connectLongDistanceRelays(a, b));
            assertTrue(a.getPeerPositions().isEmpty());
            assertTrue(b.getPeerPositions().isEmpty());
        } finally {
            end.invoke(networks);
        }
        assertTrue(a.canLinkTo(b));
        begin.invoke(networks);
        try {
            assertEquals(1, networks.clearLongDistanceRelayLinks(a));
            assertTrue(a.canLinkTo(b));
        } finally {
            end.invoke(networks);
        }
        assertTrue(a.getPeerPositions().isEmpty());
        assertTrue(b.getPeerPositions().isEmpty());
        assertNotSame(a.getGrid(), b.getGrid());

        // Retiring the last node in this split grid also queues its save file for recycling.
        Field saveDirectory = NetworkManager.class.getDeclaredField("saveFile");
        saveDirectory.setAccessible(true);
        saveDirectory.set(null, new java.io.File("").getAbsoluteFile());
        begin.invoke(networks);
        try {
            networks.removeNode(b);
            assertEquals(NetworkManager.RelayLinkResult.CONNECTED, networks.connectLongDistanceRelays(a, b));
        } finally {
            end.invoke(networks);
        }
        assertFalse(b.isActive());
        assertTrue(a.getPeerPositions().isEmpty());
        assertFalse(networks.deferringMutations());
    }
}
