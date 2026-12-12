package com.circulation.circulation_networks.inventory;

import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.ItemStackHandler;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;

@SuppressWarnings("unused")
public class CFNInternalInventory extends ItemStackHandler implements Iterable<ItemStack> {

    protected final int[] maxStack;
    protected ItemStack previousStack = ItemStack.EMPTY;
    @Nullable
    protected CFNInternalInventoryInputFilter inFilter;
    @Nullable
    protected CFNInternalInventoryOutputFilter outFilter;
    @Nullable
    protected CFNInternalInventoryHost host;
    protected boolean ignoreItemStackLimit;
    protected boolean dirtyFlag = false;

    public CFNInternalInventory(@Nullable CFNInternalInventoryHost host,
                                int size,
                                int maxStack,
                                boolean ignoreItemStackLimit) {
        super(size);
        this.host = host;
        this.ignoreItemStackLimit = ignoreItemStackLimit;
        this.maxStack = new int[size];
        Arrays.fill(this.maxStack, maxStack);
    }

    public CFNInternalInventory(@Nullable CFNInternalInventoryHost host, int size, int maxStack) {
        this(host, size, maxStack, false);
    }

    public CFNInternalInventory(@Nullable CFNInternalInventoryHost host, int size) {
        this(host, size, 64, false);
    }

    public CFNInternalInventory(@Nullable CFNInternalInventoryHost host, int size, boolean ignoreItemStackLimit) {
        this(host, size, 64, ignoreItemStackLimit);
    }

    private static ItemStack copyStackWithSize(ItemStack stack, int size) {

        return ItemHandlerHelper.copyStackWithSize(stack, size);

    }

    private static boolean canItemStacksStack(ItemStack left, ItemStack right) {

        return ItemHandlerHelper.canItemStacksStack(left, right);

    }

    private static boolean sameStackType(ItemStack left, ItemStack right) {

        return ItemStack.areItemsEqual(left, right) && ItemStack.areItemStackTagsEqual(left, right);

    }

    public CFNInternalInventory setInputFilter(@Nullable CFNInternalInventoryInputFilter filter) {
        this.inFilter = filter;
        return this;
    }

    public CFNInternalInventory setOutputFilter(@Nullable CFNInternalInventoryOutputFilter filter) {
        this.outFilter = filter;
        return this;
    }

    /** Persist an in-place data edit without firing a plugin removal and reinstallation. */
    public void markStackDataChanged(int slot) {
        if (host instanceof net.minecraft.tileentity.TileEntity blockEntity) blockEntity.markDirty();
    }

    public void setHost(@Nullable CFNInternalInventoryHost host) {
        this.host = host;
    }

    public boolean isIgnoringItemStackLimit() {
        return ignoreItemStackLimit;
    }

    public void setIgnoreItemStackLimit(boolean ignoreItemStackLimit) {
        this.ignoreItemStackLimit = ignoreItemStackLimit;
    }

    @Override
    public int getSlotLimit(int slot) {
        return maxStack[slot];
    }

    public void setMaxStackSize(int slot, int size) {
        this.maxStack[slot] = size;
    }

    @Override
    public void setStackInSlot(int slot, @NotNull ItemStack stack) {
        if (stack != getStackInSlot(slot)) {
            previousStack = getStackInSlot(slot).copy();
        }
        ItemStack toSet = stack;
        if (!stack.isEmpty()) {
            int limit = getEffectiveStackLimit(slot, stack);
            if (stack.getCount() > limit) {
                toSet = copyStackWithSize(stack, limit);
            }
        }
        super.setStackInSlot(slot, toSet);
    }

    @Override
    public boolean isItemValid(int slot, @NotNull ItemStack stack) {
        if (maxStack[slot] == 0) {
            return false;
        }
        return inFilter == null || inFilter.allowInsert(this, slot, stack);
    }

    @Override
    @NotNull
    public ItemStack insertItem(int slot, @NotNull ItemStack stack, boolean simulate) {
        if (stack.isEmpty()) {
            return ItemStack.EMPTY;
        }

        if (inFilter != null && !inFilter.allowInsert(this, slot, stack)) {
            return stack;
        }

        validateSlotIndex(slot);

        if (!simulate) {
            previousStack = getStackInSlot(slot).copy();
        }

        ItemStack existing = stacks.get(slot);
        int limit = getEffectiveStackLimit(slot, stack);

        if (!existing.isEmpty()) {
            if (!canItemStacksStack(stack, existing)) {
                return stack;
            }
            limit -= existing.getCount();
        }

        if (limit <= 0) {
            return stack;
        }

        boolean reachedLimit = stack.getCount() > limit;

        if (!simulate) {
            if (existing.isEmpty()) {
                stacks.set(slot, reachedLimit ? copyStackWithSize(stack, limit) : stack.copy());
            } else {
                existing.grow(reachedLimit ? limit : stack.getCount());
            }
            onContentsChanged(slot);
        }

        return reachedLimit ? copyStackWithSize(stack, stack.getCount() - limit) : ItemStack.EMPTY;
    }

    @Override
    @NotNull
    public ItemStack extractItem(int slot, int amount, boolean simulate) {
        if (amount == 0) {
            return ItemStack.EMPTY;
        }

        if (outFilter != null && !outFilter.allowExtract(this, slot, amount)) {
            return ItemStack.EMPTY;
        }

        validateSlotIndex(slot);

        if (!simulate) {
            previousStack = getStackInSlot(slot).copy();
        }

        ItemStack existing = stacks.get(slot);
        if (existing.isEmpty()) {
            return ItemStack.EMPTY;
        }

        int toExtract = Math.min(amount, existing.getCount());
        if (!ignoreItemStackLimit) {
            toExtract = Math.min(toExtract, existing.getMaxStackSize());
        }

        if (existing.getCount() <= toExtract) {
            if (!simulate) {
                stacks.set(slot, ItemStack.EMPTY);
                onContentsChanged(slot);
            }
            return existing.copy();
        }

        ItemStack extracted = copyStackWithSize(existing, toExtract);
        if (!simulate) {
            stacks.set(slot, copyStackWithSize(existing, existing.getCount() - toExtract));
            onContentsChanged(slot);
        }

        return extracted;
    }

    @Override
    protected void onContentsChanged(int slot) {
        if (host != null && !dirtyFlag) {
            dirtyFlag = true;
            ItemStack newStack = getStackInSlot(slot).copy();
            ItemStack oldStack = previousStack.copy();
            CFNInventoryChangeOperation operation = CFNInventoryChangeOperation.SET;

            if (oldStack.isEmpty() && !newStack.isEmpty()) {
                operation = CFNInventoryChangeOperation.INSERT;
            } else if (!oldStack.isEmpty() && newStack.isEmpty()) {
                operation = CFNInventoryChangeOperation.EXTRACT;
            } else if (sameStackType(oldStack, newStack) && oldStack.getCount() != newStack.getCount()) {
                if (newStack.getCount() > oldStack.getCount()) {
                    ItemStack inserted = newStack.copy();
                    inserted.shrink(oldStack.getCount());
                    oldStack = ItemStack.EMPTY;
                    newStack = inserted;
                    operation = CFNInventoryChangeOperation.INSERT;
                } else {
                    ItemStack extracted = oldStack.copy();
                    extracted.shrink(newStack.getCount());
                    oldStack = extracted;
                    newStack = ItemStack.EMPTY;
                    operation = CFNInventoryChangeOperation.EXTRACT;
                }
            }

            host.onChangeInventory(this, slot, operation, oldStack, newStack);
            previousStack = ItemStack.EMPTY;
            dirtyFlag = false;
        }
        super.onContentsChanged(slot);
    }

    public void writeToNBT(final NBTTagCompound data, final String name) {
        data.setTag(name, serializeNBT());
    }

    public void readFromNBT(final NBTTagCompound data, final String name) {
        final NBTTagCompound compound = data.getCompoundTag(name);
        if (compound != null) {
            readFromNBT(compound);
        }
    }

    public void readFromNBT(final NBTTagCompound data) {
        deserializeNBT(data);
    }

    @Override
    public NBTTagCompound serializeNBT() {
        NBTTagList itemList = new NBTTagList();
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack stack = stacks.get(i);
            if (!stack.isEmpty()) {
                NBTTagCompound itemTag = stack.serializeNBT();
                itemTag.setInteger("Slot", i);
                itemList.appendTag(itemTag);
            }
        }
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setTag("Items", itemList);
        nbt.setInteger("Size", stacks.size());
        return nbt;
    }

    @Override
    public @NotNull Iterator<ItemStack> iterator() {
        return Collections.unmodifiableList(stacks).iterator();
    }

    private int getEffectiveStackLimit(int slot, @NotNull ItemStack stack) {
        return ignoreItemStackLimit ? getSlotLimit(slot) : Math.min(getSlotLimit(slot), stack.getMaxStackSize());
    }

    public interface CFNInternalInventoryInputFilter {

        boolean allowInsert(CFNInternalInventory inventory, int slot, ItemStack stack);

    }

    public interface CFNInternalInventoryOutputFilter {

        boolean allowExtract(CFNInternalInventory inventory, int slot, int amount);

    }
}
