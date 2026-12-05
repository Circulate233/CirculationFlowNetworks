package com.circulation.circulation_networks.utils;

import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.CompoundTag;

import org.jetbrains.annotations.NotNull;

public final class ItemStackTagUtils {

    private ItemStackTagUtils() {
    }

    @NotNull
    public static CompoundTag getOrCreateTagCompound(ItemStack stack) {
        return stack.getOrCreateTag();
    }

}
