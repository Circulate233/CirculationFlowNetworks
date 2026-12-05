package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.api.node.IEnergySupplyNode;
import com.circulation.circulation_networks.manager.EnergyMachineManager;

import com.circulation.circulation_networks.tiles.MultiblockShellBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerPlayer;

import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

public final class NodeRescanHandler {

    public static final NodeRescanHandler INSTANCE = new NodeRescanHandler();

    private NodeRescanHandler() {
    }

    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }

        var player = event.getEntity();
        if (!player.isShiftKeyDown() || !player.getMainHandItem().isEmpty()) {
            return;
        }

        var world = event.getLevel();
        if (world.isClientSide) {
            return;
        }

        var node = API.getNodeAt(world, resolveTargetPos(world, event.getPos()));
        if (!(node instanceof IEnergySupplyNode energySupplyNode)) {
            return;
        }

        if (EnergyMachineManager.INSTANCE.rescanMachinesAroundNode(energySupplyNode)) {
            if (player instanceof ServerPlayer serverPlayer) {
                serverPlayer.sendSystemMessage(Component.translatable("message.circulation_networks.node_rescan_success"));
            }
        }
        event.setCancellationResult(InteractionResult.SUCCESS);
        event.setCanceled(true);
    }

    private static BlockPos resolveTargetPos(Level world, BlockPos pos) {
        var blockEntity = world.getBlockEntity(pos);
        if (blockEntity instanceof MultiblockShellBlockEntity shell && shell.canRedirect()) {
            return shell.getOriginPos();
        }
        return pos;
    }

}
