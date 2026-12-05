package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.ICirculationShielderBlockEntity;

import com.circulation.circulation_networks.client.render.LegacyWorldRenderStateGuard;

import com.circulation.circulation_networks.utils.AnimationUtils;
import com.circulation.circulation_networks.utils.RenderingUtils;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.client.Minecraft;

import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.util.Map;
import java.util.WeakHashMap;

@SideOnly(Side.CLIENT)

public final class CirculationShielderRenderingHandler {

    public static final CirculationShielderRenderingHandler INSTANCE = new CirculationShielderRenderingHandler();

    private static final float ORANGE_R = 1.0f;
    private static final float ORANGE_G = 0.647f;
    private static final float ORANGE_B = 0.0f;
    private static final float ALPHA = 0.5f;
    private static final float RANGE_EXPANSION = 0.01f;
    private static final float ANIMATION_DURATION = 2.0f;

    private final ReferenceSet<ICirculationShielderBlockEntity> clientShielders = new ReferenceOpenHashSet<>();
    private final Map<ICirculationShielderBlockEntity, Float> animProgress = new WeakHashMap<>();
    private final Map<ICirculationShielderBlockEntity, Float> lastAnimProgress = new WeakHashMap<>();

    public void clear() {
        clientShielders.clear();
        animProgress.clear();
        lastAnimProgress.clear();
    }

    public void addShielder(ICirculationShielderBlockEntity shielder) {
        clientShielders.add(shielder);
    }

    public void removeShielder(ICirculationShielderBlockEntity shielder) {
        clientShielders.remove(shielder);
    }

    /** Returns whether a client-side shielder can currently request range rendering. */
    public boolean hasClientShielders() {
        return !clientShielders.isEmpty();
    }

    private boolean hasShowingRanges() {
        for (ICirculationShielderBlockEntity shielder : clientShielders) {
            if (shielder.isShowingRange()) {
                return true;
            }
        }
        return false;
    }

    @SubscribeEvent

    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;

        lastAnimProgress.putAll(animProgress);
        animProgress.replaceAll((tile, progress) -> {
            if (tile.isShowingRange()) {
                return AnimationUtils.advanceTowardsOne(progress, 1.0f / (ANIMATION_DURATION * 20.0f));
            } else {
                return 0.0f;
            }
        });
    }

    private void renderShielderRange(ICirculationShielderBlockEntity shielder, double playerX, double playerY, double playerZ, float partialTicks) {

        GlStateManager.pushMatrix();
        GlStateManager.translate(-playerX, -playerY, -playerZ);

        GlStateManager.enableBlend();
        GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        GlStateManager.disableTexture2D();
        GlStateManager.disableLighting();
        GlStateManager.disableCull();
        GlStateManager.enableDepth();
        GlStateManager.depthMask(false);

        try {
            int scope = shielder.getScope();
            double x = shielder.getBEPos().getX();
            double y = shielder.getBEPos().getY();
            double z = shielder.getBEPos().getZ();

            float progress = animProgress.getOrDefault(shielder, 0.0f);
            float lastProgress = lastAnimProgress.getOrDefault(shielder, progress);
            float interpolatedProgress = lastProgress + (progress - lastProgress) * partialTicks;
            float easedProgress = AnimationUtils.easeOutCubic(interpolatedProgress);
            float expandedScope = scope * easedProgress + RANGE_EXPANSION;

            RenderingUtils.drawFilledBox(
                x - expandedScope, y - expandedScope, z - expandedScope,
                x + expandedScope + 1, y + expandedScope + 1, z + expandedScope + 1,
                ORANGE_R, ORANGE_G, ORANGE_B, ALPHA
            );
        } finally {

            GlStateManager.popMatrix();

        }
    }

    @SubscribeEvent

    public void onRenderWorldLast(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.player == null) return;

        double playerX = RenderingUtils.getPlayerRenderX(event.getPartialTicks());
        double playerY = RenderingUtils.getPlayerRenderY(event.getPartialTicks());
        double playerZ = RenderingUtils.getPlayerRenderZ(event.getPartialTicks());
        float partialTicks = event.getPartialTicks();

        if (!hasShowingRanges()) return;

        // Capture once for the whole pass, including failures in per-shielder setup or drawing.
        try (LegacyWorldRenderStateGuard ignored = LegacyWorldRenderStateGuard.openHudPass("shielder range")) {
            renderRanges(playerX, playerY, playerZ, partialTicks);
        }

    }

    private void renderRanges(double playerX, double playerY, double playerZ, float partialTicks) {
        for (ICirculationShielderBlockEntity shielder : clientShielders) {
            if (shielder.isShowingRange()) {
                animProgress.putIfAbsent(shielder, 0.0f);
                lastAnimProgress.putIfAbsent(shielder, animProgress.getOrDefault(shielder, 0.0f));
                renderShielderRange(shielder, playerX, playerY, playerZ, partialTicks);
            }
        }
    }
}
