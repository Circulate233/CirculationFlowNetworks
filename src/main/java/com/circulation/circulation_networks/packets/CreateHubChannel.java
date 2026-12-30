package com.circulation.circulation_networks.packets;

import com.circulation.circulation_networks.api.hub.PermissionMode;
import com.circulation.circulation_networks.manager.HubChannelManager;
import com.circulation.circulation_networks.network.nodes.HubNode;
import com.circulation.circulation_networks.utils.Packet;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import org.jetbrains.annotations.Nullable;

public final class CreateHubChannel implements Packet<CreateHubChannel> {

    private static final PermissionMode[] PERMISSION_MODES = PermissionMode.values();
    private String name;
    private byte permissionModeId;

    public CreateHubChannel() {
    }

    public CreateHubChannel(String name, PermissionMode permissionMode) {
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
    public @Nullable IMessage onMessage(CreateHubChannel message, MessageContext ctx) {
        HubChannelAction.schedule(ctx, (player, hub) -> {
            if (!PacketPayloads.validOrdinal(message.permissionModeId, PERMISSION_MODES.length)) return;
            if (!hub.getChannelId().equals(HubNode.EMPTY)
                && !hub.canEditPermissions(player.getUniqueID())
                && !HubChannelManager.hasChannelManagementOverride(player)) {
                return;
            }
            HubChannelManager.INSTANCE.createChannel(
                hub,
                player.getUniqueID(),
                message.name,
                PERMISSION_MODES[message.permissionModeId]
            );
        });
        return null;
    }
}
