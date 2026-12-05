package com.circulation.circulation_networks.api;

import com.circulation.circulation_networks.api.node.INode;

import net.minecraft.nbt.NBTTagCompound;
import org.jetbrains.annotations.NotNull;

import java.util.function.Function;

@FunctionalInterface

public interface NodeDeserializer extends Function<NBTTagCompound, INode> {
    @Override
    @NotNull
    INode apply(NBTTagCompound tag);
}
