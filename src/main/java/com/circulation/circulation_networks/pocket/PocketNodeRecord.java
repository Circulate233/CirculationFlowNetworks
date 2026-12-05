package com.circulation.circulation_networks.pocket;

import com.circulation.circulation_networks.api.node.NodeContext;
import com.circulation.circulation_networks.api.node.NodeType;
import com.circulation.circulation_networks.registry.NodeTypes;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraft.util.EnumFacing;

import org.jetbrains.annotations.Nullable;

import com.github.bsideup.jabel.Desugar;

@Desugar

public record PocketNodeRecord(int dimensionId, BlockPos pos, NodeType<?> nodeType, @Nullable EnumFacing attachmentFace,
                               @Nullable String customName, @Nullable String hostBlockId) {

    public int getDimensionId() {
        return dimensionId;
    }

    public BlockPos getPos() {
        return pos;
    }

    public NodeType<?> getNodeType() {
        return nodeType;
    }

    public @Nullable EnumFacing getAttachmentFace() {
        return attachmentFace;
    }

    public static @Nullable PocketNodeRecord deserialize(@Nullable NBTTagCompound tag) {
        if (tag == null) {
            return null;
        }
        if (!tag.hasKey("dim") || !tag.hasKey("pos") || !tag.hasKey("type")) {
            return null;
        }
        NodeType<?> nodeType = NodeTypes.getById(tag.getString("type"));
        if (nodeType == null || !nodeType.allowsPocketNode()) {
            return null;
        }
        String customName = tag.hasKey("customName") ? tag.getString("customName") : null;
        return new PocketNodeRecord(
            tag.getInteger("dim"),
            BlockPos.fromLong(tag.getLong("pos")),
            nodeType,
            deserializeFace(tag.hasKey("face") ? tag.getString("face") : null),
            customName == null || customName.isEmpty() ? null : customName,
            tag.hasKey("hostBlockId") ? tag.getString("hostBlockId") : null
        );
    }

    private static String serializeFace(EnumFacing face) {

        return face.getName2();

    }

    private static @Nullable EnumFacing deserializeFace(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }

        return EnumFacing.byName(name);

    }

    public NodeContext createNodeContext(World world) {
        return NodeContext.fromWorld(world, pos);
    }

    public PocketNodeRecord withHostBlockId(@Nullable String newHostBlockId) {
        return new PocketNodeRecord(dimensionId, pos, nodeType, attachmentFace, customName, newHostBlockId);
    }

    public NBTTagCompound serialize() {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("dim", dimensionId);
        tag.setLong("pos", pos.toLong());
        tag.setString("type", nodeType.id());
        if (attachmentFace != null) {
            tag.setString("face", serializeFace(attachmentFace));
        }
        if (customName != null && !customName.isEmpty()) {
            tag.setString("customName", customName);
        }
        if (hostBlockId != null && !hostBlockId.isEmpty()) {
            tag.setString("hostBlockId", hostBlockId);
        }
        return tag;
    }

}
