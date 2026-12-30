package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.node.INode;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NodeNetworkSnapshotTest {
    private final ByteBuf buffer = Unpooled.buffer();
    private final EntityPlayerMP player = mock(EntityPlayerMP.class);

    @AfterEach void close() {
        buffer.release();
        NodeNetworkRendering.clearPlayers();
    }

    @Test void fullUpdateCapturesReciprocalAndOneWayLinksBeforeEncoding() {
        IGrid grid = mock(IGrid.class);
        INode a = mock(INode.class), b = mock(INode.class), c = mock(INode.class);
        ReferenceOpenHashSet<INode> nodes = new ReferenceOpenHashSet<>(new INode[]{a, b, c});
        when(grid.getNodes()).thenReturn(nodes);
        when(a.getPos()).thenReturn(new BlockPos(0, 64, 0));
        when(b.getPos()).thenReturn(new BlockPos(1, 64, 0));
        when(c.getPos()).thenReturn(new BlockPos(2, 64, 0));
        when(a.getNeighbors()).thenReturn(new ReferenceOpenHashSet<>(new INode[]{b}));
        when(b.getNeighbors()).thenReturn(new ReferenceOpenHashSet<>(new INode[]{a}));
        when(c.getNeighbors()).thenReturn(new ReferenceOpenHashSet<>(new INode[]{a}));
        NodeNetworkRendering packet = new NodeNetworkRendering(player, grid);
        nodes.clear();
        reset(a, b, c, grid);
        packet.toBytes(buffer);
        verifyNoInteractions(a, b, c, grid);
        assertEquals(NodeNetworkRendering.SET, buffer.readByte());
        assertEquals(2, buffer.readInt());
        buffer.skipBytes(4 * Long.BYTES);
        assertEquals(0, buffer.readInt());
        assertFalse(buffer.isReadable());
    }

    @Test void machineLinkRoundTripsEvenAfterServerReferencesAreReleased() {
        CFNBlockEntityEx machine = mock(CFNBlockEntityEx.class);
        INode node = mock(INode.class);
        BlockPos a = new BlockPos(3, 78, 4), b = new BlockPos(15, 55, 318);
        when(machine.cfn_getBlockPos()).thenReturn(a);
        when(node.getPos()).thenReturn(b);
        NodeNetworkRendering packet = new NodeNetworkRendering(player, machine, node, NodeNetworkRendering.MACHINE_REMOVE);
        reset(machine, node);
        packet.toBytes(buffer);
        NodeNetworkRendering decoded = new NodeNetworkRendering();
        decoded.fromBytes(buffer);
        buffer.clear();
        decoded.toBytes(buffer);
        verifyNoInteractions(machine, node);
        assertEquals(NodeNetworkRendering.MACHINE_REMOVE, buffer.readByte());
        assertEquals(1, buffer.readInt());
        assertEquals(a.toLong(), buffer.readLong());
        assertEquals(b.toLong(), buffer.readLong());
        assertFalse(buffer.isReadable());
    }

    @Test void changingWatchedGridAndDisconnectDropOldReferences() {
        IGrid first = mock(IGrid.class), second = mock(IGrid.class);
        NodeNetworkRendering.addPlayer(first, player);
        NodeNetworkRendering.addPlayer(second, player);
        assertNull(NodeNetworkRendering.getPlayers(first));
        assertTrue(NodeNetworkRendering.getPlayers(second).contains(player));
        NodeNetworkRendering.removePlayer(player);
        assertNull(NodeNetworkRendering.getPlayers(second));
    }
}
