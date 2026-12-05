package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.client.render.PocketNodeModelCache;
import com.circulation.circulation_networks.client.render.PocketNodeItemStackRenderer;
import com.circulation.circulation_networks.pocket.PocketNodeClientHost;
import com.circulation.circulation_networks.pocket.PocketNodeRecord;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectList;
import net.minecraft.client.Minecraft;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.lwjgl.opengl.GL11;

import org.jetbrains.annotations.Nullable;

@SideOnly(Side.CLIENT)

public final class PocketNodeRenderingHandler {

    public static final PocketNodeRenderingHandler INSTANCE = new PocketNodeRenderingHandler();
    // Keep a visible but tiny bias away from the host face to avoid Z-fighting.
    private static final double FACE_OFFSET = 0.503D;
    private static final float FACE_SCALE = 0.03125F;
    private static final double MAX_RENDER_DISTANCE_SQ = 96.0D * 96.0D;
    private final Int2ObjectMap<Long2ObjectMap<PocketNodeClientHost>> hosts = new Int2ObjectOpenHashMap<>();

    private PocketNodeRenderingHandler() {
    }

    private static void unregisterHost(PocketNodeClientHost host) {
        if (host != null) {
            host.invalidateNode();
        }
    }

    private static long pack(BlockPos pos) {

        return pos.toLong();

    }

    private static void applyFullBrightLight() {
        OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240.0F, 240.0F);
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
    }

    private static void applyFaceTransform(EnumFacing face) {
        EnumFacing resolved = face == null ? EnumFacing.UP : face;
        switch (resolved) {
            case DOWN -> {
                GlStateManager.translate(0.0D, -FACE_OFFSET, 0.0D);
                GlStateManager.rotate(90.0F, 1.0F, 0.0F, 0.0F);
                GlStateManager.rotate(180.0F, 0.0F, 0.0F, 1.0F);
            }
            case NORTH -> {
                GlStateManager.translate(0.0D, 0.0D, -FACE_OFFSET);
                GlStateManager.rotate(180.0F, 0.0F, 1.0F, 0.0F);
            }
            case SOUTH -> GlStateManager.translate(0.0D, 0.0D, FACE_OFFSET);
            case WEST -> {
                GlStateManager.translate(-FACE_OFFSET, 0.0D, 0.0D);
                GlStateManager.rotate(-90.0F, 0.0F, 1.0F, 0.0F);
            }
            case EAST -> {
                GlStateManager.translate(FACE_OFFSET, 0.0D, 0.0D);
                GlStateManager.rotate(90.0F, 0.0F, 1.0F, 0.0F);
            }
            default -> {
                GlStateManager.translate(0.0D, FACE_OFFSET, 0.0D);
                GlStateManager.rotate(-90.0F, 1.0F, 0.0F, 0.0F);
            }
        }
        GlStateManager.scale(FACE_SCALE, FACE_SCALE, FACE_SCALE);
    }

    private Long2ObjectMap<PocketNodeClientHost> getDimHosts(int dimId) {
        return hosts.computeIfAbsent(dimId, ignored -> new Long2ObjectOpenHashMap<>());
    }

    @Nullable
    private PocketNodeClientHost getHost(

        World world,

        BlockPos pos
    ) {
        if (pos == null) {
            return null;
        }
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get((world.provider.getDimension()));
        return dimHosts == null ? null : dimHosts.get(pack(pos));
    }

    public void setDimensionState(int dimId, ObjectList<PocketNodeRecord> records) {
        clearDimension(dimId);
        for (var record : records) {
            add(record);
        }
    }

    public void add(PocketNodeRecord record) {
        long posLong = pack(record.pos());
        Long2ObjectMap<PocketNodeClientHost> dimHosts = getDimHosts(record.dimensionId());
        unregisterHost(dimHosts.put(posLong, new PocketNodeClientHost(record)));
    }

    public void remove(int dimId, BlockPos pos) {
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(dimId);
        if (dimHosts == null) {
            return;
        }
        unregisterHost(dimHosts.remove(pack(pos)));
        if (dimHosts.isEmpty()) {
            hosts.remove(dimId);
        }
    }

    public void clearDimension(int dimId) {
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.remove(dimId);
        if (dimHosts == null) {
            return;
        }
        for (var host : dimHosts.values()) {
            unregisterHost(host);
        }
    }

    public void clear() {
        for (var dimHosts : hosts.values()) {
            for (var host : dimHosts.values()) {
                unregisterHost(host);
            }
        }
        hosts.clear();
    }

    /** Returns whether the current client dimension owns any pocket-node host records. */
    public boolean hasWorldRenderHosts() {
        Minecraft minecraft = Minecraft.getMinecraft();
        EntityPlayerSP player = minecraft.player;
        if (player == null) {
            return false;
        }
        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(player.dimension);
        return dimHosts != null && !dimHosts.isEmpty();
    }

    @Nullable
    public INode getNode(

        World world,

        BlockPos pos
    ) {
        PocketNodeClientHost host = getHost(world, pos);
        return host == null ? null : host.getNode(world);
    }

    @SubscribeEvent
    public void renderWorldLastEvent(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayerSP player = mc.player;
        if (player == null || mc.world == null) {
            return;
        }

        Long2ObjectMap<PocketNodeClientHost> dimHosts = hosts.get(player.dimension);
        if (dimHosts == null || dimHosts.isEmpty()) {
            return;
        }

        double cameraX = player.lastTickPosX + (player.posX - player.lastTickPosX) * event.getPartialTicks();
        double cameraY = player.lastTickPosY + (player.posY - player.lastTickPosY) * event.getPartialTicks();
        double cameraZ = player.lastTickPosZ + (player.posZ - player.lastTickPosZ) * event.getPartialTicks();

        for (var host : dimHosts.values()) {
            if (host.getRenderStack().isEmpty()) {
                continue;
            }

            BlockPos pos = host.getRecord().pos();
            EnumFacing face = host.getRecord().attachmentFace();
            double dx = pos.getX() + 0.5D - cameraX;
            double dy = pos.getY() + 0.5D - cameraY;
            double dz = pos.getZ() + 0.5D - cameraZ;
            if (dx * dx + dy * dy + dz * dz > MAX_RENDER_DISTANCE_SQ) {
                continue;
            }
            GlStateManager.pushMatrix();
            try {
                GlStateManager.enableRescaleNormal();
                GlStateManager.enableBlend();
                GlStateManager.tryBlendFuncSeparate(
                    GL11.GL_SRC_ALPHA,
                    GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE,
                    GL11.GL_ZERO
                );
                GlStateManager.disableCull();
                GlStateManager.depthMask(true);
                GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
                GlStateManager.translate(pos.getX() + 0.5D - cameraX, pos.getY() + 0.5D - cameraY, pos.getZ() + 0.5D - cameraZ);
                applyFaceTransform(face);
                mc.getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
                GlStateManager.enableAlpha();
                GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1F);
                GlStateManager.scale(16.0F, 16.0F, 16.0F);
                if (host.isGui3d()) {
                    GlStateManager.scale(1.0F, 1.0F, 0.002F);
                }
                IBakedModel model = PocketNodeItemStackRenderer.toBrightItemModel(PocketNodeModelCache.get(host.getRenderStack()));
                model = ForgeHooksClient.handleCameraTransforms(model, ItemCameraTransforms.TransformType.GUI, false);
                GlStateManager.disableLighting();
                applyFullBrightLight();
                mc.getRenderItem().renderItem(host.getRenderStack(), model);
            } finally {
                GlStateManager.popMatrix();
            }
        }
    }

}
