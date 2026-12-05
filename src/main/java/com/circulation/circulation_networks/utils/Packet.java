package com.circulation.circulation_networks.utils;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

public interface Packet<T extends Packet<T>> {

    T decode(FriendlyByteBuf buf);

    void encode(FriendlyByteBuf buf);

    void handle(T message, Supplier<NetworkEvent.Context> contextSupplier);

}
