package com.circulation.circulation_networks.container;

import net.minecraft.item.ItemStack;

import net.minecraft.entity.player.EntityPlayer;

import net.minecraftforge.items.IItemHandler;

import org.jetbrains.annotations.NotNull;

import java.util.function.BooleanSupplier;

public class HubPluginSlot extends ComponentSlot {

    private final BooleanSupplier canModifySupplier;

    public HubPluginSlot(BooleanSupplier canModifySupplier, IItemHandler inventory, int index, int relX, int relY) {
        super(inventory, index, relX, relY);
        this.canModifySupplier = canModifySupplier;
    }

    public boolean canModify() {
        return canModifySupplier.getAsBoolean();
    }

    @Override
    public boolean canTakeStack(@NotNull EntityPlayer player) {
        return canModify();
    }

    @Override
    public boolean isItemValid(@NotNull ItemStack stack) {
        return canModify() && super.isItemValid(stack);
    }

}
