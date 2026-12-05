package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.blocks.MultiblockShellBlock;
import com.circulation.circulation_networks.blocks.nodes.BlockLongDistanceRelayNode;
import com.circulation.circulation_networks.network.nodes.LongDistanceRelayNode;

import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/** Clears links on an empty-hand sneak click; tools retain their normal item interaction. */
public final class LongDistanceRelayInteractionHandler {
    public static final LongDistanceRelayInteractionHandler INSTANCE = new LongDistanceRelayInteractionHandler();

    private LongDistanceRelayInteractionHandler() {
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event.getHand() != InteractionHand.MAIN_HAND) return;
        var world = event.getLevel();
        var player = event.getEntity();
        var stack = player.getMainHandItem();
        if (!player.isShiftKeyDown() || !stack.isEmpty()) return;
        var origin = MultiblockShellBlock.resolveRedirectedPos(world, event.getPos());
        if (!(world.getBlockState(origin).getBlock() instanceof BlockLongDistanceRelayNode)) return;

        if (!world.isClientSide()) {
            var node = API.getNodeAt(world, origin);
            String message = LongDistanceRelayInteraction.clear(player,
                node instanceof LongDistanceRelayNode relay ? relay : null);
            player.displayClientMessage(Component.translatable(message), false);
        }
        event.setCancellationResult(InteractionResult.SUCCESS);
        event.setCanceled(true);
    }

}
