package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel;
import com.circulation.circulation_networks.items.CirculationConfiguratorState;
import com.circulation.circulation_networks.packets.UpdateItemModeMessage;
import com.circulation.circulation_networks.registry.CFNItems;
import net.minecraft.client.Minecraft;

import net.minecraft.world.item.ItemStack;

import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import net.minecraftforge.client.event.InputEvent;

@OnlyIn(Dist.CLIENT)

public class ItemToolHandler {
    public static final ItemToolHandler INSTANCE = new ItemToolHandler();

    private final Minecraft mc = Minecraft.getInstance();

    @SubscribeEvent

    public void onMouseEvent(InputEvent.MouseScrollingEvent event) {
        if (mc.player != null && mc.player.isShiftKeyDown()) {
            ItemStack stack = mc.player.getMainHandItem();
            int delta = CirculationConfiguratorModeModel.normalizeScrollDelta((int) event.getScrollDelta());

            if (delta != 0 && stack.getItem() == CFNItems.circulationConfigurator) {
                int mode = CirculationConfiguratorState.getSubMode(stack) + delta;
                CirculationConfiguratorState.setSubMode(stack, mode);

                CirculationFlowNetworks.sendToServer(new UpdateItemModeMessage(mode));

                event.setCanceled(true);
            }
        }
    }
}
