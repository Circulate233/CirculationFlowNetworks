package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.IEnergyHandler;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.ToolFunction;
import com.circulation.circulation_networks.items.CirculationConfiguratorState;
import com.circulation.circulation_networks.registry.CFNItems;
import com.circulation.circulation_networks.utils.RenderingUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Minecraft;

import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;

import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraftforge.client.event.RenderWorldLastEvent;

@SideOnly(Side.CLIENT)

public final class ConfigOverrideRenderingHandler {

    public static final ConfigOverrideRenderingHandler INSTANCE = new ConfigOverrideRenderingHandler();

    private static final float INSET = 0.01f;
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
        EntityPlayerSP p = mc.player;
        ItemStack stack = p.getHeldItemMainhand();
        double doubleX = RenderingUtils.getPlayerRenderX(event.getPartialTicks());
        double doubleY = RenderingUtils.getPlayerRenderY(event.getPartialTicks());
        double doubleZ = RenderingUtils.getPlayerRenderZ(event.getPartialTicks());

        renderOverrides(stack, doubleX, doubleY, doubleZ);
    }

    private void renderOverrides(ItemStack stack, double doubleX, double doubleY, double doubleZ) {

        if (overrides.isEmpty()) return;
        if (!(stack.getItem() == CFNItems.circulationConfigurator
            && CirculationConfiguratorState.getFunction(stack) == ToolFunction.CONFIGURATION))
            return;

        GlStateManager.pushMatrix();
        GlStateManager.translate(-doubleX, -doubleY, -doubleZ);

        try {
            RenderingUtils.setupWorldRenderState();
            RenderingUtils.setupAdditiveBlend();

            for (var entry : overrides.long2ObjectEntrySet()) {
                BlockPos pos = unpackBlockPos(entry.getLongKey());
                IEnergyHandler.EnergyType type = entry.getValue();

                if (!RenderingUtils.isWithinRenderDistance(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                    doubleX, doubleY, doubleZ, MAX_RENDER_DIST_SQ)) {
                    continue;
                }

                float fillR, fillG, fillB;
                float edgeR, edgeG, edgeB;
                switch (type) {
                    case SEND -> {
                        fillR = 1.0f;
                        fillG = 0.2f;
                        fillB = 0.2f;
                        edgeR = fillR;
                        edgeG = fillG;
                        edgeB = fillB;
                    }
                    case RECEIVE -> {
                        fillR = 0.2f;
                        fillG = 1.0f;
                        fillB = 0.2f;
                        edgeR = fillR;
                        edgeG = fillG;
                        edgeB = fillB;
                    }
                    case STORAGE -> {
                        fillR = 0.2f;
                        fillG = 0.4f;
                        fillB = 1.0f;
                        edgeR = fillR;
                        edgeG = fillG;
                        edgeB = fillB;
                    }
                    case INVALID -> {
                        fillR = 0.08f;
                        fillG = 0.08f;
                        fillB = 0.08f;
                        edgeR = 1.0f;
                        edgeG = 0.15f;
                        edgeB = 0.15f;
                    }
                    default -> {
                        fillR = 1.0f;
                        fillG = 1.0f;
                        fillB = 1.0f;
                        edgeR = fillR;
                        edgeG = fillG;
                        edgeB = fillB;
                    }
                }

                double x0 = pos.getX() + INSET;
                double y0 = pos.getY() + INSET;
                double z0 = pos.getZ() + INSET;
                double x1 = pos.getX() + 1.0 - INSET;
                double y1 = pos.getY() + 1.0 - INSET;
                double z1 = pos.getZ() + 1.0 - INSET;

                RenderingUtils.drawFilledBox(x0, y0, z0, x1, y1, z1, fillR, fillG, fillB, 0.15f);
                RenderingUtils.drawBoxEdges(x0, y0, z0, x1, y1, z1, edgeR, edgeG, edgeB, 0.6f, 2.0f);
            }
        } finally {

            GlStateManager.popMatrix();

        }
    }

    private BlockPos unpackBlockPos(long packedPos) {
        return BlockPos.fromLong(packedPos);
    }

}
