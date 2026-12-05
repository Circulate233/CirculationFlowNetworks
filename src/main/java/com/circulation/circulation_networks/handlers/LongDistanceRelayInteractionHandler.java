package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.blocks.MultiblockShellBlock;
import com.circulation.circulation_networks.blocks.nodes.BlockLongDistanceRelayNode;
import com.circulation.circulation_networks.network.nodes.LongDistanceRelayNode;

import net.minecraft.util.EnumActionResult;
import net.minecraft.util.EnumHand;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/** Clears links on an empty-hand sneak click; tools retain their normal item interaction. */
public final class LongDistanceRelayInteractionHandler {
    public static final LongDistanceRelayInteractionHandler INSTANCE = new LongDistanceRelayInteractionHandler();

    private LongDistanceRelayInteractionHandler() {
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event.getHand() != EnumHand.MAIN_HAND) return;
        var world = event.getWorld();
        var player = event.getEntityPlayer();
        var stack = player.getHeldItemMainhand();
        if (!player.isSneaking() || !stack.isEmpty()) return;
        var origin = MultiblockShellBlock.resolveRedirectedPos(world, event.getPos());
        if (!(world.getBlockState(origin).getBlock() instanceof BlockLongDistanceRelayNode)) return;

        if (!world.isRemote) {
            var node = API.getNodeAt(world, origin);
            String message = LongDistanceRelayInteraction.clear(player,
                node instanceof LongDistanceRelayNode relay ? relay : null);
            player.sendMessage(new TextComponentTranslation(message));
        }
        event.setCancellationResult(EnumActionResult.SUCCESS);
        event.setCanceled(true);
    }

}
