package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.ICirculationShielderBlockEntity;

import com.circulation.circulation_networks.utils.AnimationUtils;
import com.circulation.circulation_networks.utils.RenderingUtils;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.client.Minecraft;

import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraftforge.client.event.RenderLevelStageEvent;

import net.minecraftforge.event.TickEvent;

import java.util.Map;
import java.util.WeakHashMap;

@OnlyIn(Dist.CLIENT)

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

    private PoseStack currentWorldPoseStack;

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

        PoseStack modelViewStack = RenderSystem.getModelViewStack();
        modelViewStack.pushPose();
        if (currentWorldPoseStack != null) {
            modelViewStack.last().pose().set(currentWorldPoseStack.last().pose());
            modelViewStack.last().normal().set(currentWorldPoseStack.last().normal());
        }
        modelViewStack.translate(-playerX, -playerY, -playerZ);
        RenderSystem.applyModelViewMatrix();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);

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

            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.enableDepthTest();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.disableBlend();
            modelViewStack.popPose();
            RenderSystem.applyModelViewMatrix();

        }
    }

    @SubscribeEvent

    public void onRenderWorldLast(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRIPWIRE_BLOCKS) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;

        var cameraPos = event.getCamera().getPosition();
        double playerX = cameraPos.x;
        double playerY = cameraPos.y;
        double playerZ = cameraPos.z;
        float partialTicks = event.getPartialTick();

        if (!hasShowingRanges()) return;

        currentWorldPoseStack = event.getPoseStack();

        renderRanges(playerX, playerY, playerZ, partialTicks);
        currentWorldPoseStack = null;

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
