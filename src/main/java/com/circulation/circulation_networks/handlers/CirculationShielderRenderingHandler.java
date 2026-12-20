package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.ICirculationShielderBlockEntity;
import com.circulation.circulation_networks.client.render.OverlayBatch;
import com.circulation.circulation_networks.client.render.OverlayRenderer;
import com.circulation.circulation_networks.utils.AnimationUtils;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSet;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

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

    private final OverlayBatch ranges = new OverlayBatch(OverlayBatch.Shape.BOX);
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

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        if (clientShielders.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.player == null) return;
        float partial = event.getPartialTicks();
        double cameraX = mc.player.lastTickPosX + (mc.player.posX - mc.player.lastTickPosX) * partial;
        double cameraY = mc.player.lastTickPosY + (mc.player.posY - mc.player.lastTickPosY) * partial;
        double cameraZ = mc.player.lastTickPosZ + (mc.player.posZ - mc.player.lastTickPosZ) * partial;

        ranges.reset();
        for (ICirculationShielderBlockEntity shielder : clientShielders) {
            if (!shielder.isShowingRange()) continue;
            float progress = animProgress.computeIfAbsent(shielder, ignored -> 0.0F);
            float last = lastAnimProgress.getOrDefault(shielder, progress);
            float eased = AnimationUtils.easeOutCubic(last + (progress - last) * partial);
            float size = 1 + 2 * (shielder.getScope() * eased + RANGE_EXPANSION);
            var pos = shielder.getBEPos();
            ranges.addScaled(pos.getX() + 0.5D - cameraX, pos.getY() + 0.5D - cameraY, pos.getZ() + 0.5D - cameraZ,
                size, ORANGE_R, ORANGE_G, ORANGE_B, ALPHA);
        }
        OverlayRenderer.drawRanges(ranges);
    }
}
