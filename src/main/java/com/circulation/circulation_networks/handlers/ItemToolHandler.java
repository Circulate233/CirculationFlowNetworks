package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel;
import com.circulation.circulation_networks.items.CirculationConfiguratorState;
import com.circulation.circulation_networks.packets.UpdateItemModeMessage;
import com.circulation.circulation_networks.registry.CFNItems;
import net.minecraft.client.Minecraft;

import net.minecraft.item.ItemStack;

import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import net.minecraftforge.client.event.MouseEvent;
import org.lwjgl.input.Mouse;

@SideOnly(Side.CLIENT)

public class ItemToolHandler {
    public static final ItemToolHandler INSTANCE = new ItemToolHandler();

    private final Minecraft mc = Minecraft.getMinecraft();

    @SubscribeEvent

    public void onMouseEvent(MouseEvent event) {
        if (mc.player != null && mc.player.isSneaking()) {
            ItemStack stack = mc.player.getHeldItemMainhand();
            int delta = CirculationConfiguratorModeModel.normalizeScrollDelta(Mouse.getEventDWheel());

            if (delta != 0 && stack.getItem() == CFNItems.circulationConfigurator) {
                int mode = CirculationConfiguratorState.getSubMode(stack) + delta;
                CirculationConfiguratorState.setSubMode(stack, mode);

                CirculationFlowNetworks.sendToServer(new UpdateItemModeMessage(mode));

                event.setCanceled(true);
            }
        }
    }
}
