package com.circulation.circulation_networks.api;

import com.circulation.circulation_networks.api.node.IHubNode;

import net.neoforged.neoforge.items.IItemHandler;

public interface IHubNodeBlockEntity extends INodeBlockEntity<IHubNode> {

    IItemHandler getPlugins();
}
