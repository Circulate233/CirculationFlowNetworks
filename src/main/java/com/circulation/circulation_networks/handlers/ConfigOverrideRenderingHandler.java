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
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

@SideOnly(Side.CLIENT)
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
    public void renderWorldLastEvent(RenderWorldLastEvent event) {
        if (overrides.isEmpty()) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null) return;
        var stack = mc.player.getHeldItemMainhand();
        if (stack.getItem() != CFNItems.circulationConfigurator
            || CirculationConfiguratorState.getFunction(stack) != ToolFunction.CONFIGURATION) return;

        float partial = event.getPartialTicks();
        double cameraX = mc.player.lastTickPosX + (mc.player.posX - mc.player.lastTickPosX) * partial;
        double cameraY = mc.player.lastTickPosY + (mc.player.posY - mc.player.lastTickPosY) * partial;
        double cameraZ = mc.player.lastTickPosZ + (mc.player.posZ - mc.player.lastTickPosZ) * partial;
        fills.reset();
        edges.reset();
        for (var entry : overrides.long2ObjectEntrySet()) {
            BlockPos pos = BlockPos.fromLong(entry.getLongKey());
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
        OverlayRenderer.drawOverlay(fills, edges);
    }

    private void addBox(double x, double y, double z, float r, float g, float b) {
        fills.addScaled(x, y, z, BOX_SIZE, r, g, b, 0.15F);
        edges.addScaled(x, y, z, BOX_SIZE, r, g, b, 0.6F);
    }
}
