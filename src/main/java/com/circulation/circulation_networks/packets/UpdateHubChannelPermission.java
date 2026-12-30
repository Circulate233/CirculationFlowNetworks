package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.api.hub.HubPermissionLevel;
import com.circulation.circulation_networks.manager.HubChannelManager;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

public final class UpdateHubChannelPermission implements Packet<UpdateHubChannelPermission> {

    private static final HubPermissionLevel[] PERMISSION_LEVELS = HubPermissionLevel.values();
    private long mostSigBits;
    private long leastSigBits;
    private byte permissionId;

    public UpdateHubChannelPermission() {
    }

    public UpdateHubChannelPermission(UUID targetPlayerId, HubPermissionLevel permissionLevel) {
        this.mostSigBits = targetPlayerId.getMostSignificantBits();
        this.leastSigBits = targetPlayerId.getLeastSignificantBits();
        this.permissionId = (byte) (permissionLevel != null ? permissionLevel.getId() : HubPermissionLevel.NONE.getId());
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        mostSigBits = buf.readLong();
        leastSigBits = buf.readLong();
        permissionId = buf.readByte();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeLong(mostSigBits);
        buf.writeLong(leastSigBits);
        buf.writeByte(permissionId);
    }

    @Override
    public @Nullable IMessage onMessage(UpdateHubChannelPermission message, MessageContext ctx) {
        HubChannelAction.schedule(ctx, (player, hub) -> {
            if (!PacketPayloads.validOrdinal(message.permissionId, PERMISSION_LEVELS.length)) return;
            HubChannelManager.INSTANCE.updateExplicitPermission(
                hub,
                player.getUniqueID(),
                new UUID(message.mostSigBits, message.leastSigBits),
                PERMISSION_LEVELS[message.permissionId],
                HubChannelManager.hasChannelManagementOverride(player)
            );
        });
        return null;
    }
}
