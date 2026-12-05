package com.circulation.circulation_networks.container;

import net.minecraft.inventory.IInventory;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.SlotItemHandler;
import net.minecraftforge.items.wrapper.InvWrapper;

public class ComponentSlot extends SlotItemHandler {

    private final int relX;
    private final int relY;
    private boolean visible = true;

    public ComponentSlot(IInventory inventory, int index, int relX, int relY) {
        this(new InvWrapper(inventory), index, relX, relY);
    }

    public ComponentSlot(IItemHandler inventory, int index, int relX, int relY) {
        super(inventory, index, relX, relY);
        this.relX = relX;
        this.relY = relY;
    }

    public int getRelX() {
        return relX;
    }

    public int getRelY() {
        return relY;
    }

    public void setVisible(boolean visible) {
        this.visible = visible;
    }

    @Override

    public boolean isEnabled() {

        return visible;
    }
}
