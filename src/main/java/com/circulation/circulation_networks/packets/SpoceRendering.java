package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.handlers.SpoceRenderingHandler;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import org.jetbrains.annotations.Nullable;

public final class SpoceRendering implements Packet<SpoceRendering> {

    private BlockPos pos;
    private double l, e, c;

    public SpoceRendering() {

    }

    public SpoceRendering(BlockPos pos, double l, double e, double c) {
        this.pos = pos;
        this.l = l;
        this.e = e;
        this.c = c;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.pos = BlockPos.fromLong(buf.readLong());
        this.l = buf.readDouble();
        this.e = buf.readDouble();
        this.c = buf.readDouble();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeLong(pos.toLong());
        buf.writeDouble(l);
        buf.writeDouble(e);
        buf.writeDouble(c);
    }

    @Override
    public @Nullable IMessage onMessage(SpoceRendering message, MessageContext ctx) {
        PacketTasks.client(ctx, player -> Client.apply(message, player));
        return null;
    }

    private static final class Client {
        static void apply(SpoceRendering message, EntityPlayer player) {
            if (message.pos == null) return;
            SpoceRenderingHandler.INSTANCE.setStaus(player.dimension, message.pos, message.l, message.e, message.c);
        }
    }

}
