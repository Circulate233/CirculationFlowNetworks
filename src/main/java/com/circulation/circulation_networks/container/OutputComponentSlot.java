package com.circulation.circulation_networks.container;

import net.minecraft.world.item.ItemStack;

import net.neoforged.neoforge.items.IItemHandler;

import org.jetbrains.annotations.NotNull;

public class OutputComponentSlot extends ComponentSlot {

    public OutputComponentSlot(IItemHandler inventory, int index, int relX, int relY) {
        super(inventory, index, relX, relY);
    }

    @Override

    public boolean mayPlace(@NotNull ItemStack stack) {

        return false;
    }
}
