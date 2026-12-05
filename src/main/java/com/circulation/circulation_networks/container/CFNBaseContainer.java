package com.circulation.circulation_networks.container;

import com.circulation.circulation_networks.utils.GuiSyncManager;
import com.circulation.circulation_networks.utils.SyncSender;
import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.packets.ContainerProgressBar;
import com.circulation.circulation_networks.packets.ContainerValueConfig;

import com.github.bsideup.jabel.Desugar;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectList;

import net.minecraft.item.ItemStack;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.ClickType;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.IContainerListener;
import net.minecraft.inventory.Slot;

import org.jetbrains.annotations.NotNull;

public abstract class CFNBaseContainer extends Container {

    protected final EntityPlayer player;

    private final GuiSyncManager guiSyncManager = new GuiSyncManager();
    private final ObjectList<LayoutEntry> layouts = new ObjectArrayList<>();

    {
        guiSyncManager.scan(this, this::onUpdate);
    }

    public CFNBaseContainer(EntityPlayer player) {
        this.player = player;
    }

    protected void registerLayout(ComponentSlotLayout layout) {
        registerLayoutInternal(layout, false);
    }

    public ComponentSlotLayout registerPlayerLayout(ComponentSlotLayout layout) {
        registerLayoutInternal(layout, true);
        return layout;
    }

    private void registerLayoutInternal(ComponentSlotLayout layout, boolean isPlayerInventory) {

        int start = inventorySlots.size();
        layout.registerInto(this::addSlotToContainer);
        int end = inventorySlots.size();

        layouts.add(new LayoutEntry(layout, start, end, isPlayerInventory));
    }

    @Override

    public @NotNull ItemStack transferStackInSlot(@NotNull EntityPlayer playerIn, int index) {
        Slot slot = inventorySlots.get(index);
        if (slot == null || !slot.getHasStack()) return ItemStack.EMPTY;

        ItemStack stack = slot.getStack();

        ItemStack result = stack.copy();

        if (slot instanceof FilterComponentSlot) return result;
        if (slot instanceof HubPluginSlot pluginSlot && !pluginSlot.canModify()) return result;

        LayoutEntry source = null;
        for (LayoutEntry e : layouts) {
            if (index >= e.start && index < e.end) {
                source = e;
                break;
            }
        }

        boolean merged = false;
        if (slot instanceof OutputComponentSlot) {
            for (LayoutEntry e : layouts) {
                if (e.isPlayerInventory) {
                    merged = mergeStack(stack, e.start, e.end, true);
                    if (merged) break;
                }
            }

            if (merged) slot.onSlotChange(stack, result);

        } else if (source != null && source.isPlayerInventory) {
            for (LayoutEntry e : layouts) {
                if (!e.isPlayerInventory) {
                    merged = mergeStack(stack, e.start, e.end, false);
                    if (merged) break;
                }
            }
        } else {
            for (LayoutEntry e : layouts) {
                if (e.isPlayerInventory) {
                    merged = mergeStack(stack, e.start, e.end, false);
                    if (merged) break;
                }
            }
        }

        if (!merged) return ItemStack.EMPTY;

        if (stack.isEmpty()) slot.putStack(ItemStack.EMPTY);
        else slot.onSlotChanged();

        if (stack.getCount() == result.getCount()) return ItemStack.EMPTY;
        slot.onTake(playerIn, stack);
        return result;
    }

    private boolean mergeStack(ItemStack stack, int start, int end, boolean reverseDirection) {

        return mergeItemStack(stack, start, end, reverseDirection);

    }

    private boolean handleFilterSlotClick(int slotId, int button, ClickType clickType, ItemStack carried) {

        if (slotId < 0 || slotId >= inventorySlots.size()) return false;
        Slot slot = inventorySlots.get(slotId);

        if (!(slot instanceof FilterComponentSlot)) return false;
        if (clickType == ClickType.PICKUP) {
            ((FilterComponentSlot) slot).ghostClickWith(carried, button);
        }
        return true;
    }

    @Override

    public @NotNull ItemStack slotClick(int slotId, int dragType, @NotNull ClickType clickTypeIn, @NotNull EntityPlayer player) {
        if (handleFilterSlotClick(slotId, dragType, clickTypeIn, player.inventory.getItemStack()))
            return ItemStack.EMPTY;
        return super.slotClick(slotId, dragType, clickTypeIn, player);
    }

    @Override

    public boolean canInteractWith(@NotNull EntityPlayer playerIn) {

        return true;
    }

    public void detectAndSendChanges() {
        if (isServer()) {
            for (IContainerListener listener : this.listeners) {
                guiSyncManager.detectAndSendChanges(createSyncSender(listener));
            }
        }
        super.detectAndSendChanges();
    }

    private SyncSender createSyncSender(IContainerListener listener) {
        return new SyncSender() {
            @Override
            public void sendInt(int channel, int value) {
                listener.sendWindowProperty(CFNBaseContainer.this, channel, value);
            }

            @Override
            public void sendLong(int channel, long value) {
                if (listener instanceof EntityPlayerMP) {
                    CirculationFlowNetworks.sendToPlayer(
                        new ContainerProgressBar((short) channel, value),
                        (EntityPlayerMP) listener
                    );
                }
            }

            @Override
            public void sendByte(int channel, byte value) {
                listener.sendWindowProperty(CFNBaseContainer.this, channel, value);
            }

            @Override
            public void sendShort(int channel, short value) {
                listener.sendWindowProperty(CFNBaseContainer.this, channel, value);
            }

            @Override
            public void sendString(int channel, String value) {
                if (listener instanceof EntityPlayerMP) {
                    CirculationFlowNetworks.sendToPlayer(
                        new ContainerValueConfig((short) channel, value),
                        (EntityPlayerMP) listener
                    );
                }
            }

            @Override
            public void sendBytes(int channel, byte[] value) {
                if (listener instanceof EntityPlayerMP) {
                    CirculationFlowNetworks.sendToPlayer(
                        new ContainerValueConfig((short) channel, value),
                        (EntityPlayerMP) listener
                    );
                }
            }
        };
    }

    protected final boolean isServer() {

        return !this.player.world.isRemote;

    }

    public final void updateFullProgressBar(int idx, long value) {
        if (guiSyncManager.hasChannel(idx)) {
            guiSyncManager.updateField(idx, value);
        } else {

            this.updateProgressBar(idx, (int) value);

        }
    }

    public final void stringSync(int idx, String value) {
        guiSyncManager.updateField(idx, value);
    }

    public final void bytesSync(int idx, byte[] value) {
        guiSyncManager.updateField(idx, value);
    }

    public final void updateProgressBar(int idx, int value) {

        guiSyncManager.updateField(idx, (long) value);
    }

    public void init() {
        guiSyncManager.init();
    }

    public void onUpdate(final String field, final Object oldValue, final Object newValue) {

    }

    @Desugar
    private record LayoutEntry(ComponentSlotLayout layout, int start, int end, boolean isPlayerInventory) {
    }
}
