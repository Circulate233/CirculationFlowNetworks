package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.api.hub.PermissionMode;
import com.circulation.circulation_networks.manager.HubChannelManager;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import org.jetbrains.annotations.Nullable;

public final class UpdateHubChannelSettings implements Packet<UpdateHubChannelSettings> {

    private static final PermissionMode[] PERMISSION_MODES = PermissionMode.values();
    private String name;
    private byte permissionModeId;

    public UpdateHubChannelSettings() {
    }

    public UpdateHubChannelSettings(String name, PermissionMode permissionMode) {
        this.name = name == null ? "" : name;
        this.permissionModeId = (byte) (permissionMode != null ? permissionMode.getId() : PermissionMode.PRIVATE.getId());
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        name = ByteBufUtils.readUTF8String(buf);
        permissionModeId = buf.readByte();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, name == null ? "" : name);
        buf.writeByte(permissionModeId);
    }

    @Override
    public @Nullable IMessage onMessage(UpdateHubChannelSettings message, MessageContext ctx) {
        HubChannelAction.schedule(ctx, (player, hub) -> {
            if (!PacketPayloads.validOrdinal(message.permissionModeId, PERMISSION_MODES.length)) return;
            HubChannelManager.INSTANCE.updateChannelSettings(
                hub,
                player.getUniqueID(),
                message.name,
                PERMISSION_MODES[message.permissionModeId],
                HubChannelManager.hasChannelManagementOverride(player)
            );
        });
        return null;
    }
}
