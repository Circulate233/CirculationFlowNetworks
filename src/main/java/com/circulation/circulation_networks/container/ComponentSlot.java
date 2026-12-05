package com.circulation.circulation_networks.container;

import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.SlotItemHandler;

public class ComponentSlot extends SlotItemHandler {

    private final int relX;
    private final int relY;
    private boolean visible = true;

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

    public boolean isActive() {

        return visible;
    }
}
