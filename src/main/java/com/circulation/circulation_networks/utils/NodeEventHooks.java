package com.circulation.circulation_networks.utils;

import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.events.AddNodeEvent;
import com.circulation.circulation_networks.events.RemoveNodeEvent;

import net.minecraft.tileentity.TileEntity;

import net.minecraftforge.common.MinecraftForge;

import net.minecraftforge.fml.common.eventhandler.EventBus;

import org.jetbrains.annotations.Nullable;

public final class NodeEventHooks {

    private static final EventBus EVENT_BUS;

    static {

        EVENT_BUS = MinecraftForge.EVENT_BUS;

    }

    private NodeEventHooks() {
    }

    public static void postRemoveNodePre(INode node) {
        EVENT_BUS.post(new RemoveNodeEvent.Pre(node));
    }

    public static void postRemoveNodePost(INode node) {
        EVENT_BUS.post(new RemoveNodeEvent.Post(node));
    }

    public static boolean postAddNodePre(INode node, @Nullable TileEntity blockEntity) {

        return EVENT_BUS.post(new AddNodeEvent.Pre(node, blockEntity));

    }

    public static void postAddNodePost(INode node, @Nullable TileEntity blockEntity) {
        EVENT_BUS.post(new AddNodeEvent.Post(node, blockEntity));
    }

}
