package com.circulation.circulation_networks.handlers;

import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.api.node.IEnergySupplyNode;
import com.circulation.circulation_networks.manager.EnergyMachineManager;

import com.circulation.circulation_networks.tiles.MultiblockShellBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

public final class NodeRescanHandler {

    public static final NodeRescanHandler INSTANCE = new NodeRescanHandler();

    private NodeRescanHandler() {
    }

    @SubscribeEvent
    public void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!isMainHand(event)) {
            return;
        }

        var player = event.getEntity();
        if (!isSneaking(player) || !isMainHandEmpty(player)) {
            return;
        }

        var world = event.getLevel();
        if (world.isClientSide) {
            return;
        }

        var node = API.getNodeAt(world, resolveTargetPos(world, getPos(event)));
        if (!(node instanceof IEnergySupplyNode energySupplyNode)) {
            return;
        }

        if (EnergyMachineManager.INSTANCE.rescanMachinesAroundNode(energySupplyNode)) {
            sendRescanSuccess(player);
        }
        markHandled(event);
    }



    private static BlockPos getPos(PlayerInteractEvent.RightClickBlock event) {
        return event.getPos();
    }

    private static BlockPos resolveTargetPos(Level world, BlockPos pos) {
        var blockEntity = world.getBlockEntity(pos);
        if (blockEntity instanceof MultiblockShellBlockEntity shell && shell.canRedirect()) {
            return shell.getOriginPos();
        }
        return pos;
    }

    private static boolean isMainHand(PlayerInteractEvent.RightClickBlock event) {
        return event.getHand() == InteractionHand.MAIN_HAND;
    }

    private static boolean isSneaking(Player player) {
        return player.isShiftKeyDown();
    }

    private static boolean isMainHandEmpty(Player player) {
        return player.getMainHandItem().isEmpty();
    }

    private static void sendRescanSuccess(Player player) {
        if (player instanceof ServerPlayer serverPlayer) {
            serverPlayer.sendSystemMessage(Component.translatable("message.circulation_networks.node_rescan_success"));
        }
    }

    private static void markHandled(PlayerInteractEvent.RightClickBlock event) {
        event.setCancellationResult(InteractionResult.SUCCESS);
        event.setCanceled(true);
    }

}
