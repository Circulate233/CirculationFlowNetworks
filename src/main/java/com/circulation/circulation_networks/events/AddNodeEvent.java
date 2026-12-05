package com.circulation.circulation_networks.events;

import com.circulation.circulation_networks.api.node.INode;

import net.minecraft.tileentity.TileEntity;

import net.minecraftforge.fml.common.eventhandler.Cancelable;

import org.jetbrains.annotations.Nullable;

// Shared node-add event whose attached world object may come from a block entity or a virtual host.
public class AddNodeEvent extends NodeEvent {

    @Nullable
    private final TileEntity blockEntity;

    public AddNodeEvent(INode node, @Nullable TileEntity blockEntity) {
        super(node);
        this.blockEntity = blockEntity;
    }

    public @Nullable TileEntity getBlockEntity() {
        return blockEntity;
    }

    @Cancelable
    public static class Pre extends AddNodeEvent {

        public Pre(INode node, @Nullable TileEntity blockEntity) {
            super(node, blockEntity);
        }

        @Override
        public boolean isCancelable() {
            return true;
        }
    }

    public static class Post extends AddNodeEvent {

        public Post(INode node, @Nullable TileEntity blockEntity) {
            super(node, blockEntity);
        }

    }
}
