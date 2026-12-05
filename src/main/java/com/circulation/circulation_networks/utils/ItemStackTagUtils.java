package com.circulation.circulation_networks.utils;

import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.CompoundTag;

import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.CustomData;

import org.jetbrains.annotations.NotNull;

public final class ItemStackTagUtils {

    private ItemStackTagUtils() {
    }

    @NotNull
    public static CompoundTag getOrCreateTagCompound(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    public static void saveTagCompound(ItemStack stack, CompoundTag tag) {
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

}
