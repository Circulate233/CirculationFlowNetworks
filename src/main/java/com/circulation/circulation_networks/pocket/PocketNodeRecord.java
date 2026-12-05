package com.circulation.circulation_networks.pocket;

import com.circulation.circulation_networks.api.node.NodeContext;
import com.circulation.circulation_networks.api.node.NodeType;
import com.circulation.circulation_networks.registry.NodeTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;


@SuppressWarnings("unused")
public record PocketNodeRecord(String dimensionId, BlockPos pos, NodeType<?> nodeType,
                               @Nullable Direction attachmentFace,
                               @Nullable String customName, @Nullable String hostBlockId) {

    public static @Nullable PocketNodeRecord deserialize(@Nullable CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        if (!tag.contains("dim") || !tag.contains("pos") || !tag.contains("type")) {
            return null;
        }
        NodeType<?> nodeType = NodeTypes.getById(tag.getString("type").orElse(""));
        if (nodeType == null || !nodeType.allowsPocketNode()) {
            return null;
        }
        String customName = tag.contains("customName") ? tag.getString("customName").orElse("") : null;
        return new PocketNodeRecord(
            tag.getString("dim").orElse("minecraft:overworld"),
            BlockPos.of(tag.getLong("pos").orElse(0L)),
            nodeType,
            deserializeFace(tag.contains("face") ? tag.getString("face").orElse("") : null),
            customName == null || customName.isEmpty() ? null : customName,
            tag.contains("hostBlockId") ? tag.getString("hostBlockId").orElse("") : null
        );
    }

    private static String serializeFace(Direction face) {
        return face.getName();
    }

    private static @Nullable Direction deserializeFace(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        return Direction.byName(name);
    }

    public String getDimensionId() {
        return dimensionId;
    }

    public BlockPos getPos() {
        return pos;
    }

    public NodeType<?> getNodeType() {
        return nodeType;
    }

    public @Nullable Direction getAttachmentFace() {
        return attachmentFace;
    }

    public @Nullable String getCustomName() {
        return customName;
    }

    public @Nullable String getHostBlockId() {
        return hostBlockId;
    }

    public NodeContext createNodeContext(Level world) {
        return NodeContext.of(world, pos, null, "");
    }

    public PocketNodeRecord withHostBlockId(@Nullable String newHostBlockId) {
        return new PocketNodeRecord(dimensionId, pos, nodeType, attachmentFace, customName, newHostBlockId);
    }

    public CompoundTag serialize() {
        CompoundTag tag = new CompoundTag();
        tag.putString("dim", dimensionId);
        tag.putLong("pos", pos.asLong());
        tag.putString("type", nodeType.id());
        if (attachmentFace != null) {
            tag.putString("face", serializeFace(attachmentFace));
        }
        if (customName != null && !customName.isEmpty()) {
            tag.putString("customName", customName);
        }
        if (hostBlockId != null && !hostBlockId.isEmpty()) {
            tag.putString("hostBlockId", hostBlockId);
        }
        return tag;
    }
}
