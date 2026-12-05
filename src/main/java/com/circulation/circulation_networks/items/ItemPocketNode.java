package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.api.node.NodeType;
import com.circulation.circulation_networks.manager.PocketNodeManager;
import com.circulation.circulation_networks.manager.PocketNodeManager.RegisterPocketNodeResult;
import com.circulation.circulation_networks.registry.NodeTypes;
import com.circulation.circulation_networks.tooltip.LocalizedComponent;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.ActionResult;
import net.minecraft.util.EnumActionResult;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.text.TextComponentTranslation;

import org.jetbrains.annotations.NotNull;

import java.util.List;

public class ItemPocketNode extends BaseItem {

    private static final String TOOLTIP_ATTACH_ON_BLOCK = "tooltip.circulation_networks.pocket_node_attach_on_block";
    private static final String TOOLTIP_DETACH_WITH_CONFIGURATOR = "tooltip.circulation_networks.pocket_node_detach_with_configurator";
    private static final String TOOLTIP_RESCAN_NEARBY_ENERGY_DEVICES = "tooltip.circulation_networks.node_rescan";
    private final NodeType<?> nodeType;

    public ItemPocketNode(String name, NodeType<?> nodeType) {
        super(name);
        this.nodeType = nodeType;
    }

    @Override
    protected List<LocalizedComponent> buildTooltips(ItemStack stack) {
        var tooltips = new ObjectArrayList<>(super.buildTooltips(stack));
        tooltips.add(LocalizedComponent.of(TOOLTIP_ATTACH_ON_BLOCK));
        tooltips.add(LocalizedComponent.of(TOOLTIP_DETACH_WITH_CONFIGURATOR));
        if (nodeType == NodeTypes.PORT_NODE) {
            tooltips.add(LocalizedComponent.of(TOOLTIP_RESCAN_NEARBY_ENERGY_DEVICES));
        }
        return tooltips;
    }

    @Override
    public @NotNull EnumActionResult onItemUse(@NotNull EntityPlayer player, @NotNull World worldIn, @NotNull BlockPos pos, @NotNull EnumHand hand, @NotNull EnumFacing facing, float hitX, float hitY, float hitZ) {
        if (!(player instanceof EntityPlayerMP serverPlayer)) {
            return EnumActionResult.SUCCESS;
        }
        ItemStack stack = player.getHeldItem(hand);
        RegisterPocketNodeResult result = PocketNodeManager.INSTANCE.registerPocketNodeDetailed(worldIn, pos, nodeType, facing, null);
        if (!result.isSuccess()) {
            if (result == RegisterPocketNodeResult.OCCUPIED) {
                serverPlayer.sendMessage(new TextComponentTranslation("message.circulation_networks.pocket_node_occupied"));
            } else if (result == RegisterPocketNodeResult.HUB_CONFLICT) {
                serverPlayer.sendMessage(new TextComponentTranslation("message.circulation_networks.hub_conflict"));
            }
            return EnumActionResult.FAIL;
        }
        if (!player.capabilities.isCreativeMode) {
            stack.shrink(1);
        }
        return EnumActionResult.SUCCESS;
    }

    @Override
    public @NotNull ActionResult<ItemStack> onItemRightClick(@NotNull World worldIn, @NotNull EntityPlayer player, @NotNull EnumHand hand) {
        return new ActionResult<>(EnumActionResult.PASS, player.getHeldItem(hand));
    }

}
