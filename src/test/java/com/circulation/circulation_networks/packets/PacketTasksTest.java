package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.Container;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.NetworkManager;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerList;
import net.minecraft.world.WorldServer;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.relauncher.Side;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class PacketTasksTest {

    private MinecraftServer originalServer;
    private MinecraftServer server;
    private EntityPlayerMP player;
    private NetHandlerPlayServer connection;
    private NetworkManager network;
    private PlayerList players;
    private MessageContext context;
    private Container window;
    private UUID playerId;

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        originalServer = CirculationFlowNetworks.server;
        server = mock(MinecraftServer.class);
        player = mock(EntityPlayerMP.class);
        connection = mock(NetHandlerPlayServer.class);
        network = mock(NetworkManager.class);
        players = mock(PlayerList.class);
        window = mock(Container.class);
        var constructor = MessageContext.class.getDeclaredConstructor(net.minecraft.network.INetHandler.class, Side.class);
        constructor.setAccessible(true);
        context = constructor.newInstance(connection, Side.SERVER);
        playerId = UUID.randomUUID();

        Field serverField = EntityPlayerMP.class.getDeclaredField("server");
        serverField.setAccessible(true);
        serverField.set(player, server);
        player.world = mock(WorldServer.class);
        player.connection = connection;
        player.openContainer = window;
        window.windowId = 1;
        connection.player = player;
        CirculationFlowNetworks.server = server;

        when(server.isServerRunning()).thenReturn(true);
        when(server.getPlayerList()).thenReturn(players);
        when(player.getUniqueID()).thenReturn(playerId);
        when(players.getPlayerByUUID(playerId)).thenReturn(player);
        when(player.isEntityAlive()).thenReturn(true);
        when(connection.getNetworkManager()).thenReturn(network);
        when(network.isChannelOpen()).thenReturn(true);
    }

    @AfterEach
    void restoreServer() {
        CirculationFlowNetworks.server = originalServer;
    }

    @Test
    void workRunsOnlyWhenTheScheduledTaskExecutes() {
        AtomicInteger calls = new AtomicInteger();
        PacketTasks.serverWindow(context, Container.class, (sender, current) -> calls.incrementAndGet());
        assertEquals(0, calls.get());
        queuedTask().run();
        assertEquals(1, calls.get());
    }

    @Test
    void queuedWorkDropsAfterWorldChange() {
        AtomicInteger calls = new AtomicInteger();
        PacketTasks.server(context, sender -> calls.incrementAndGet());
        player.world = mock(WorldServer.class);
        queuedTask().run();
        assertEquals(0, calls.get());
    }

    @Test
    void queuedWorkDropsAfterServerReplacement() {
        AtomicInteger calls = new AtomicInteger();
        PacketTasks.server(context, sender -> calls.incrementAndGet());
        CirculationFlowNetworks.server = null;
        queuedTask().run();
        assertEquals(0, calls.get());
    }

    @Test
    void queuedWorkDropsAfterDisconnectOrPlayerReplacement() {
        AtomicInteger calls = new AtomicInteger();
        PacketTasks.server(context, sender -> calls.incrementAndGet());
        when(network.isChannelOpen()).thenReturn(false);
        Runnable task = queuedTask();
        task.run();
        when(network.isChannelOpen()).thenReturn(true);
        EntityPlayerMP replacement = mock(EntityPlayerMP.class);
        when(players.getPlayerByUUID(playerId)).thenReturn(replacement);
        task.run();
        assertEquals(0, calls.get());
    }

    @Test
    void aDifferentContainerCannotReceiveAQueuedCommandEvenWithTheSameWindowId() {
        AtomicInteger calls = new AtomicInteger();
        PacketTasks.serverWindow(context, Container.class, (sender, current) -> calls.incrementAndGet());
        Container differentWindow = mock(Container.class);
        differentWindow.windowId = window.windowId;
        player.openContainer = differentWindow;
        queuedTask().run();
        assertEquals(0, calls.get());
    }

    private Runnable queuedTask() {
        ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
        verify(server).addScheduledTask(captor.capture());
        return captor.getValue();
    }
}
