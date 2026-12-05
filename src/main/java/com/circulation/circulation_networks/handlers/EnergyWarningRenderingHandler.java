package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.client.render.ClientAnimationTicker;

import com.circulation.circulation_networks.client.render.LegacyWorldRenderStateGuard;

import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;

import net.minecraft.util.math.BlockPos;

import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import org.lwjgl.opengl.GL11;

import java.util.Objects;

@SideOnly(Side.CLIENT)

public final class EnergyWarningRenderingHandler {

    public static final EnergyWarningRenderingHandler INSTANCE = new EnergyWarningRenderingHandler();
    private static final double MAX_RENDER_DISTANCE_SQ = 48.0D * 48.0D;
    private static final float ICON_SIZE = 0.375F;
    private static final double ICON_HEIGHT = 1.25D;
    private static final String WARNING_SPRITE = "warning";
    private static final long SNAPSHOT_TTL_TICKS = 200L;
    private final Object2ObjectMap<String, Long2LongMap> warnings = new Object2ObjectOpenHashMap<>();
    private final Object2LongOpenHashMap<String> revisions = new Object2LongOpenHashMap<>();
    private final Object2LongOpenHashMap<String> snapshotTicks = new Object2LongOpenHashMap<>();
    private long sessionGeneration = Long.MIN_VALUE;

    private EnergyWarningRenderingHandler() {
        revisions.defaultReturnValue(Long.MIN_VALUE);
        snapshotTicks.defaultReturnValue(Long.MIN_VALUE);
    }

    private static AtlasRegion getWarningRegion() {
        ComponentAtlas atlas = ComponentAtlas.INSTANCE;
        atlas.awaitReady();
        return atlas.getRegion(WARNING_SPRITE);
    }

    /** Atomically applies one complete server snapshot while rejecting stale sessions and revisions. */
    public void applySnapshot(String dimensionKey, long session, long revision, LongCollection positions) {
        Objects.requireNonNull(dimensionKey, "dimensionKey");
        Objects.requireNonNull(positions, "positions");
        if (session < sessionGeneration) {
            return;
        }
        if (session > sessionGeneration) {
            sessionGeneration = session;
            warnings.clear();
            revisions.clear();
            snapshotTicks.clear();
        } else if (revision <= revisions.getLong(dimensionKey)) {
            return;
        }
        long clientTick = ClientAnimationTicker.ticks();
        if (positions.isEmpty()) {
            warnings.remove(dimensionKey);
        } else {
            Long2LongMap updatedWarnings = new Long2LongOpenHashMap(positions.size());
            for (long posLong : positions) {
                updatedWarnings.put(posLong, clientTick);
            }
            warnings.put(dimensionKey, updatedWarnings);
        }
        revisions.put(dimensionKey, revision);
        snapshotTicks.put(dimensionKey, clientTick);
    }

    public void clear() {
        warnings.clear();
        revisions.clear();
        snapshotTicks.clear();
        sessionGeneration = Long.MIN_VALUE;
    }

    /** Returns whether any dimension currently owns a live warning candidate. */
    public boolean hasWarningCandidates() {
        expireStaleSnapshots();
        return !warnings.isEmpty();
    }

    /** Returns whether the current client warning state contains a position in a dimension. */
    boolean hasWarning(String dimensionKey, long posLong) {
        expireStaleSnapshots();
        Long2LongMap dimWarnings = warnings.get(dimensionKey);
        return dimWarnings != null && dimWarnings.containsKey(posLong);
    }

    void expireStaleSnapshots() {
        long clientTick = ClientAnimationTicker.ticks();
        for (var iterator = snapshotTicks.object2LongEntrySet().iterator(); iterator.hasNext(); ) {
            var entry = iterator.next();
            long snapshotTick = entry.getLongValue();
            if (snapshotTick != Long.MIN_VALUE && clientTick - snapshotTick > SNAPSHOT_TTL_TICKS) {
                warnings.remove(entry.getKey());
                iterator.remove();
            }
        }
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        expireStaleSnapshots();
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.player == null) {
            return;
        }
        Long2LongMap dimWarnings = warnings.get("legacy:" + mc.player.dimension);
        if (dimWarnings == null || dimWarnings.isEmpty()) {
            return;
        }

        double cameraX = mc.player.lastTickPosX + (mc.player.posX - mc.player.lastTickPosX) * event.getPartialTicks();
        double cameraY = mc.player.lastTickPosY + (mc.player.posY - mc.player.lastTickPosY) * event.getPartialTicks();
        double cameraZ = mc.player.lastTickPosZ + (mc.player.posZ - mc.player.lastTickPosZ) * event.getPartialTicks();
        AtlasRegion warningRegion = getWarningRegion();
        if (warningRegion == null) {
            return;
        }
        try (LegacyWorldRenderStateGuard ignored = LegacyWorldRenderStateGuard.openHudPass("energy warning")) {
            for (var entry : dimWarnings.long2LongEntrySet()) {
                BlockPos pos = BlockPos.fromLong(entry.getLongKey());
                if (mc.player.getDistanceSq(pos.getX() + 0.5D, pos.getY() + ICON_HEIGHT, pos.getZ() + 0.5D) > MAX_RENDER_DISTANCE_SQ) {
                    continue;
                }
                renderWarning(warningRegion, cameraX, cameraY, cameraZ, pos);
            }
        }
    }

    private void renderWarning(AtlasRegion warningRegion, double cameraX, double cameraY, double cameraZ, BlockPos pos) {
        Minecraft mc = Minecraft.getMinecraft();
        ComponentAtlas.INSTANCE.bind();

        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate(pos.getX() + 0.5D - cameraX, pos.getY() + ICON_HEIGHT - cameraY, pos.getZ() + 0.5D - cameraZ);
            GlStateManager.rotate(-mc.getRenderManager().playerViewY, 0.0F, 1.0F, 0.0F);
            GlStateManager.rotate(mc.getRenderManager().playerViewX, 1.0F, 0.0F, 0.0F);
            GlStateManager.scale(-ICON_SIZE, -ICON_SIZE, ICON_SIZE);
            GlStateManager.enableBlend();
            GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            GlStateManager.disableLighting();
            GlStateManager.disableCull();
            GlStateManager.disableDepth();
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);

            Tessellator tess = Tessellator.getInstance();
            BufferBuilder buffer = tess.getBuffer();
            buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
            buffer.pos(-1.0D, 1.0D, 0.0D).tex(warningRegion.u0(), warningRegion.v1()).endVertex();
            buffer.pos(1.0D, 1.0D, 0.0D).tex(warningRegion.u1(), warningRegion.v1()).endVertex();
            buffer.pos(1.0D, -1.0D, 0.0D).tex(warningRegion.u1(), warningRegion.v0()).endVertex();
            buffer.pos(-1.0D, -1.0D, 0.0D).tex(warningRegion.u0(), warningRegion.v0()).endVertex();
            tess.draw();
        } finally {
            GlStateManager.popMatrix();
        }
    }

}
