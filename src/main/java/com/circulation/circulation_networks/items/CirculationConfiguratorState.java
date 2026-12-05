package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.ToolFunction;
import com.circulation.circulation_networks.utils.ItemStackTagUtils;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import com.github.bsideup.jabel.Desugar;

public final class CirculationConfiguratorState {

    private static final String FUNCTION_KEY = "function";
    private static final String MODE_KEY = "mode";

    private CirculationConfiguratorState() {
    }

    public static ToolFunction getFunction(ItemStack stack) {
        var nbt = getTag(stack);
        if (nbt == null) {
            return ToolFunction.INSPECTION;
        }
        return ToolFunction.fromID(getInt(nbt, FUNCTION_KEY));
    }

    public static int getSubMode(ItemStack stack) {
        var nbt = getTag(stack);
        if (nbt == null) {
            return 0;
        }
        return getInt(nbt, MODE_KEY);
    }

    public static void setSubMode(ItemStack stack, int subMode) {
        int normalizedSubMode = CirculationConfiguratorModeModel.wrapSubMode(subMode, getFunction(stack));

        putInt(ItemStackTagUtils.getOrCreateTagCompound(stack), MODE_KEY, normalizedSubMode);

    }

    public static ToggleResult toggleFunction(ItemStack stack) {
        var nbt = ItemStackTagUtils.getOrCreateTagCompound(stack);
        ToolFunction previousFunction = ToolFunction.fromID(getInt(nbt, FUNCTION_KEY));
        ToolFunction currentFunction = ToolFunction.fromID(CirculationConfiguratorModeModel.nextFunctionId(previousFunction.ordinal()));
        putInt(nbt, FUNCTION_KEY, currentFunction.ordinal());
        putInt(nbt, MODE_KEY, 0);

        return new ToggleResult(previousFunction, currentFunction);
    }

    private static NBTTagCompound getTag(ItemStack stack) {
        return stack.getTagCompound();
    }

    private static int getInt(NBTTagCompound nbt, String key) {
        return nbt.getInteger(key);
    }

    private static void putInt(NBTTagCompound nbt, String key, int value) {
        nbt.setInteger(key, value);
    }

    @Desugar
    public record ToggleResult(ToolFunction previousFunction, ToolFunction currentFunction) {

    }
}
