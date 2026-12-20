package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.client.render.OverlayBatch;
import com.circulation.circulation_networks.client.render.OverlayRenderer;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.ToolFunction;
import com.circulation.circulation_networks.items.CirculationConfiguratorState;
import com.circulation.circulation_networks.registry.CFNItems;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

@OnlyIn(Dist.CLIENT)
public final class ConfigOverrideRenderingHandler {

    public static final ConfigOverrideRenderingHandler INSTANCE = new ConfigOverrideRenderingHandler();

    private static final float BOX_SIZE = 1.0F - 2 * 0.01F;
    private final OverlayBatch fills = new OverlayBatch(OverlayBatch.Shape.BOX);
    private final OverlayBatch edges = new OverlayBatch(OverlayBatch.Shape.OUTLINE);
    private static final double MAX_RENDER_DIST_SQ = 256 * 256;

    private final Long2ObjectMap<IEnergyHandler.EnergyType> overrides = new Long2ObjectLinkedOpenHashMap<>();

    public void addOverride(long pos, IEnergyHandler.EnergyType type) {
        overrides.put(pos, type);
    }

    public void removeOverride(long pos) {
        overrides.remove(pos);
    }

    public void clear() {
        overrides.clear();
    }

    @SubscribeEvent
    public void renderLevelStageEvent(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        if (overrides.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        var stack = mc.player.getMainHandItem();
        if (stack.getItem() != CFNItems.circulationConfigurator
            || CirculationConfiguratorState.getFunction(stack) != ToolFunction.CONFIGURATION) return;

        var camera = event.getCamera().getPosition();
        double cameraX = camera.x;
        double cameraY = camera.y;
        double cameraZ = camera.z;
        fills.reset();
        edges.reset();
        for (var entry : overrides.long2ObjectEntrySet()) {
            BlockPos pos = BlockPos.of(entry.getLongKey());
            double x = pos.getX() + 0.5D - cameraX;
            double y = pos.getY() + 0.5D - cameraY;
            double z = pos.getZ() + 0.5D - cameraZ;
            if (x * x + y * y + z * z > MAX_RENDER_DIST_SQ) continue;

            switch (entry.getValue()) {
                case SEND -> addBox(x, y, z, 1.0F, 0.2F, 0.2F);
                case RECEIVE -> addBox(x, y, z, 0.2F, 1.0F, 0.2F);
                case STORAGE -> addBox(x, y, z, 0.2F, 0.4F, 1.0F);
                case INVALID -> {
                    fills.addScaled(x, y, z, BOX_SIZE, 0.08F, 0.08F, 0.08F, 0.15F);
                    edges.addScaled(x, y, z, BOX_SIZE, 1.0F, 0.15F, 0.15F, 0.6F);
                }
                default -> addBox(x, y, z, 1.0F, 1.0F, 1.0F);
            }
        }
        OverlayRenderer.drawOverlay(event.getPoseStack().last().pose(), fills, edges);
    }

    private void addBox(double x, double y, double z, float r, float g, float b) {
        fills.addScaled(x, y, z, BOX_SIZE, r, g, b, 0.15F);
        edges.addScaled(x, y, z, BOX_SIZE, r, g, b, 0.6F);
    }
}
