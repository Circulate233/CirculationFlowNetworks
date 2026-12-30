package com.circulation.circulation_networks.manager;

import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.network.nodes.Node;
import com.circulation.circulation_networks.registry.NodeTypes;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class NetworkConnectivityTest {
    @AfterEach void stop() { MachineFixture.INDEX.onServerStop(); }

    private static Node node(int x) {
        var tag = new NBTTagCompound();
        tag.setLong("pos", new BlockPos(x, 64, 0).toLong());
        var node = new Node(NodeTypes.RELAY_NODE, tag);
        node.setActive(true);
        return node;
    }

    @Test void neighborKeysAreReadOnlyLiveAndDistancesSurviveDuplicateLinks() {
        Node a = node(0), b = node(11), c = node(-4);
        ReferenceSet<INode> view = a.getNeighbors();
        assertEquals(121D, a.distanceSq(b));
        a.addNeighbor(b);
        a.addNeighbor(b);
        a.addNeighbor(c);
        assertSame(view, a.getNeighbors());
        assertEquals(2, view.size());
        assertEquals(121D, a.distanceSq(b));
        assertEquals(16D, a.distanceSq(c));
        assertThrows(UnsupportedOperationException.class, () -> view.remove(b));
        assertThrows(UnsupportedOperationException.class, view::clear);
        assertThrows(UnsupportedOperationException.class, () -> view.add(a));
        assertEquals(2, a.serialize().getTagList("neighbors", 4).tagCount());
        a.removeNeighbor(b);
        assertFalse(view.contains(b));
        assertEquals(121D, a.distanceSq(b));
        a.clearNeighbors();
        assertTrue(view.isEmpty());
        assertTrue(b.getNeighbors().isEmpty());
    }

    @Test void equalSizeComponentsStartWithTheOriginalIdentitySetSeed() {
        for (int n : new int[]{4, 8, 24, 50, 128}) {
            var members = new ReferenceOpenHashSet<INode>();
            for (int i = 0; i < n; i += 2) {
                Node a = node(n * 2 + i), b = node(n * 2 + i + 1);
                a.addNeighbor(b);
                members.add(a);
                members.add(b);
            }
            INode seed = new ReferenceOpenHashSet<>(members).iterator().next();
            var groups = NetworkManager.connectedComponents(members);
            assertNotNull(groups);
            assertEquals(n / 2, groups.size());
            assertTrue(groups.get(0).contains(seed));
        }
    }

    @Test void directedLinksMatchUndirectedReachabilityAcrossRandomGraphs() {
        int n = 25;
        Node[] nodes = new Node[n];
        var members = new ReferenceOpenHashSet<INode>();
        assertNull(NetworkManager.connectedComponents(members));
        for (int i = 0; i < n; ++i) {
            members.add(nodes[i] = node(i));
            if (i == 0) assertNull(NetworkManager.connectedComponents(members));
        }
        Node outside = node(n);
        Random random = new Random(10927);
        for (int round = 0; round < 160; ++round) {
            boolean[][] connected = new boolean[n][n];
            for (int i = 0; i < n; ++i) {
                nodes[i].clearNeighbors();
                nodes[i].addNeighbor(outside);
                connected[i][i] = true;
            }
            for (int edge = 0; edge < round % (n * 3); ++edge) {
                int from = random.nextInt(n), to = random.nextInt(n);
                nodes[from].addNeighbor(nodes[to]);
                connected[from][to] = connected[to][from] = true;
            }
            for (int k = 0; k < n; ++k) {
                for (int i = 0; i < n; ++i) {
                    if (!connected[i][k]) continue;
                    for (int j = 0; j < n; ++j) connected[i][j] |= connected[k][j];
                }
            }
            var components = NetworkManager.connectedComponents(members);
            if (components == null) {
                for (int i = 0; i < n; ++i) assertTrue(connected[0][i]);
                continue;
            }
            assertTrue(components.size() >= 2);
            var seen = new ReferenceOpenHashSet<INode>();
            Object[] groups = components.elements();
            for (int group = 0, count = components.size(); group < count; ++group) {
                var component = (ReferenceSet<?>) groups[group];
                assertFalse(component.contains(outside));
                assertFalse(component.isEmpty());
                for (int i = 0; i < n; ++i) {
                    if (!component.contains(nodes[i])) continue;
                    assertTrue(seen.add(nodes[i]));
                    for (int j = 0; j < n; ++j) assertEquals(connected[i][j], component.contains(nodes[j]));
                }
            }
            assertEquals(n, seen.size());
        }
    }
}
