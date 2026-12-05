package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.client.render.ClientAnimationTicker;

import com.circulation.circulation_networks.gui.component.base.AtlasRegion;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongCollection;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;

import net.minecraft.core.BlockPos;

import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.GameRenderer;

import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;

import java.util.Objects;

@OnlyIn(Dist.CLIENT)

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
    public void onRenderWorldLast(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        expireStaleSnapshots();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        Long2LongMap dimWarnings = warnings.get(mc.level.dimension().location().toString());
        if (dimWarnings == null || dimWarnings.isEmpty()) {
            return;
        }

        var cameraPos = event.getCamera().getPosition();
        double cameraX = cameraPos.x;
        double cameraY = cameraPos.y;
        double cameraZ = cameraPos.z;
        AtlasRegion warningRegion = getWarningRegion();
        if (warningRegion == null) {
            return;
        }

        PoseStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushPose();
        mvStack.last().pose().set(event.getPoseStack().last().pose());
        mvStack.last().normal().set(event.getPoseStack().last().normal());
        mvStack.translate(-cameraX, -cameraY, -cameraZ);

        RenderSystem.applyModelViewMatrix();

        for (var entry : dimWarnings.long2LongEntrySet()) {
            BlockPos pos = BlockPos.of(entry.getLongKey());
            if (distanceSqToPlayer(mc, pos) > MAX_RENDER_DISTANCE_SQ) {
                continue;
            }
            renderWarning(warningRegion, pos);
        }

        mvStack.popPose();

        RenderSystem.applyModelViewMatrix();
    }

    private static double distanceSqToPlayer(Minecraft mc, BlockPos pos) {
        double dx = mc.player.getX() - (pos.getX() + 0.5D);
        double dy = mc.player.getY() - (pos.getY() + ICON_HEIGHT);
        double dz = mc.player.getZ() - (pos.getZ() + 0.5D);
        return dx * dx + dy * dy + dz * dz;
    }

    private void renderWarning(AtlasRegion warningRegion, BlockPos pos) {
        Minecraft mc = Minecraft.getInstance();

        PoseStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushPose();
        mvStack.translate(pos.getX() + 0.5D, pos.getY() + ICON_HEIGHT, pos.getZ() + 0.5D);
        mvStack.mulPose(mc.getEntityRenderDispatcher().cameraOrientation());
        mvStack.scale(-ICON_SIZE, -ICON_SIZE, ICON_SIZE);

        RenderSystem.applyModelViewMatrix();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.disableDepthTest();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        ComponentAtlas.INSTANCE.bind();

        Tesselator tess = Tesselator.getInstance();

        BufferBuilder buffer = tess.getBuilder();

        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);

        buffer.vertex(-1.0F, 1.0F, 0.0F).uv(warningRegion.u0(), warningRegion.v1()).endVertex();
        buffer.vertex(1.0F, 1.0F, 0.0F).uv(warningRegion.u1(), warningRegion.v1()).endVertex();
        buffer.vertex(1.0F, -1.0F, 0.0F).uv(warningRegion.u1(), warningRegion.v0()).endVertex();
        buffer.vertex(-1.0F, -1.0F, 0.0F).uv(warningRegion.u0(), warningRegion.v0()).endVertex();

        tess.end();

        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();
        RenderSystem.disableBlend();

        mvStack.popPose();

        RenderSystem.applyModelViewMatrix();
    }

}
