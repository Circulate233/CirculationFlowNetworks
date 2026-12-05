package com.circulation.circulation_networks.events;

import com.circulation.circulation_networks.api.node.INode;

import net.minecraft.world.level.block.entity.BlockEntity;

import net.minecraftforge.eventbus.api.Cancelable;

import org.jetbrains.annotations.Nullable;

// Shared node-add event whose attached world object may come from a block entity or a virtual host.
public class AddNodeEvent extends NodeEvent {

    @Nullable
    private final BlockEntity blockEntity;

    public AddNodeEvent(INode node, @Nullable BlockEntity blockEntity) {
        super(node);
        this.blockEntity = blockEntity;
    }

    public @Nullable BlockEntity getBlockEntity() {
        return blockEntity;
    }

    @Cancelable
    public static class Pre extends AddNodeEvent {

        public Pre(INode node, BlockEntity blockEntity) {
            super(node, blockEntity);
        }
    }

    public static class Post extends AddNodeEvent {

        public Post(INode node, @Nullable BlockEntity blockEntity) {
            super(node, blockEntity);
        }

    }
}
