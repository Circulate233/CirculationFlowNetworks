package com.circulation.circulation_networks.gui;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.container.CFNBaseContainer;
import com.circulation.circulation_networks.gui.component.base.Component;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import com.circulation.circulation_networks.gui.component.base.ComponentScreenController;
import com.circulation.circulation_networks.gui.component.base.RenderPhase;
import net.minecraft.client.Minecraft;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import it.unimi.dsi.fastutil.objects.ObjectLists;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.world.entity.player.Inventory;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import java.util.Optional;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import java.awt.Rectangle;
import java.io.IOException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Base class for all CFN GUI screens that need interactive components.
 *
 * <p>Rendering layers (bottom → top):
 * <ol>
 *   <li>Background texture — implement {@link #drawBG}.</li>
 *   <li>Component-owned slot and item rendering.</li>
 *   <li>Foreground labels — implement {@link #drawFG}.</li>
 *   <li>Component layer — all {@link Component} instances registered via
 *       {@link #buildComponents}, sorted ascending by z-index.</li>
 *   <li>Component tooltip — collected from the topmost hovered component.</li>
 * </ol>
 *
 * <p>Event routing: Mouse and key events are delivered to components in descending
 * z-index order (highest z-index first). The first component that returns {@code true}
 * from its handler consumes the event; remaining components and the default
 * behavior are skipped.
 */
@SuppressWarnings("unused")

@OnlyIn(Dist.CLIENT)

    public abstract class CFNBaseGui<T extends CFNBaseContainer> extends AbstractContainerScreen<T> {

    protected final T container;
    private final ComponentScreenController componentController = new ComponentScreenController();
    @Nullable
    protected Slot hoveredSlot;

    // -------------------------------------------------------------------------
    // Constructor
    // -------------------------------------------------------------------------

    protected CFNBaseGui(@NotNull T container, Inventory playerInventory, net.minecraft.network.chat.Component title) {
        super(container, playerInventory, title);
        this.container = container;
    }

    public int getGuiLeft() {

        return leftPos;

    }

    public int getGuiTop() {

        return topPos;

    }

    public void setHoveredSlot(@Nullable Slot hoveredSlot) {
        this.hoveredSlot = hoveredSlot;
    }

    public void focusComponentInput(@Nullable GuiEventListener listener) {
        this.setFocused(listener);
    }

    public void clearComponentInputFocus(@Nullable GuiEventListener listener) {
        if (this.getFocused() == listener) {
            this.setFocused(null);
        }
    }

    public List<String> getContainerItemTooltipLines(ItemStack stack) {
        List<net.minecraft.network.chat.Component> lines = getTooltipFromContainerItem(stack);
        if (lines.isEmpty()) {
            return ObjectLists.emptyList();
        }

        List<String> tooltip = new ObjectArrayList<>(lines.size());
        for (net.minecraft.network.chat.Component line : lines) {
            tooltip.add(line.getString());
        }
        return tooltip;
    }

    public boolean isTopComponent(Component component, int mouseX, int mouseY) {
        return componentController.getTopComponentAt(mouseX, mouseY) == component;
    }

    public void bringComponentToFront(Component component) {
        componentController.bringToFront(component);
    }

    // -------------------------------------------------------------------------
    // Component registration
    // -------------------------------------------------------------------------

    /**
     * Override this method to register all root-level components for this GUI.
     * Add components into the map under the appropriate {@link RenderPhase}.
     */
    protected void buildComponents(Map<RenderPhase, List<Component>> components) {
    }

    // -------------------------------------------------------------------------
    // GUI lifecycle
    // -------------------------------------------------------------------------

    @Override

    protected void init() {
        super.init();

        Map<RenderPhase, List<Component>> phaseMap = new EnumMap<>(RenderPhase.class);
        buildComponents(phaseMap);
        componentController.initializeComponents(phaseMap);
        ComponentAtlas.INSTANCE.awaitReady();
    }

    // -------------------------------------------------------------------------
    // Abstract rendering hooks
    // -------------------------------------------------------------------------

    /**
     * Draw the GUI background texture.
     */
    public abstract void drawBG(int offsetX, int offsetY, int mouseX, int mouseY);

    /**
     * Draw GUI foreground elements (labels, overlays, etc.).
     */
    public abstract void drawFG(int offsetX, int offsetY, int mouseX, int mouseY);

    // -------------------------------------------------------------------------
    // Rendering
    // -------------------------------------------------------------------------

    private void resetColor() {

        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

    }

    private void renderBGPhase(int mouseX, int mouseY, float partialTicks) {
        resetColor();
        componentController.renderPhase(RenderPhase.BACKGROUND, mouseX, mouseY, partialTicks);
    }

    private void renderComponentPhase(GuiGraphics guiGraphics, RenderPhase phase, int mouseX, int mouseY, float partialTicks) {
        resetGuiRenderState();
        resetColor();
        Component.setCurrentGuiGraphics(guiGraphics);
        try {
            componentController.renderPhase(phase, mouseX, mouseY, partialTicks);
        } finally {
            Component.setCurrentGuiGraphics(null);
        }
    }

    private void renderComponentTooltip(int mouseX, int mouseY) {
        List<String> componentTooltip = componentController.collectTooltip(mouseX, mouseY);
        if (componentTooltip == null || componentTooltip.isEmpty()) return;

        List<net.minecraft.network.chat.Component> mcTooltip = new ObjectArrayList<>();
        for (String line : componentTooltip) {
            mcTooltip.add(net.minecraft.network.chat.Component.literal(line));
        }
        // guiGraphics is not available here — tooltip rendered inline below

    }

    private void renderCarriedStack(GuiGraphics guiGraphics, int mouseX, int mouseY) {
        ItemStack carried = this.menu.getCarried();
        if (carried.isEmpty()) return;
        guiGraphics.pose().pushPose();
        guiGraphics.pose().translate(0, 0, 300);
        guiGraphics.renderItem(carried, mouseX - 8, mouseY - 8);
        guiGraphics.renderItemDecorations(this.font, carried, mouseX - 8, mouseY - 8);
        guiGraphics.pose().popPose();
    }

    private void resetGuiRenderState() {
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    @Override
    protected final void renderBg(GuiGraphics guiGraphics, float partialTick, int mouseX, int mouseY) {
        renderComponentPhase(guiGraphics, RenderPhase.BACKGROUND, mouseX, mouseY, partialTick);
        resetColor();
        this.drawBG(this.leftPos, this.topPos, mouseX, mouseY);
    }

    @Override
    protected final void renderLabels(GuiGraphics guiGraphics, int mouseX, int mouseY) {
        resetColor();
        this.drawFG(this.leftPos, this.topPos, mouseX, mouseY);
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(guiGraphics, mouseX, mouseY, partialTick);
        componentController.handleActiveDrag(mouseX, mouseY);
        this.hoveredSlot = null;
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        renderComponentPhase(guiGraphics, RenderPhase.NORMAL, mouseX, mouseY, partialTick);
        renderComponentPhase(guiGraphics, RenderPhase.FOREGROUND, mouseX, mouseY, partialTick);
        renderCarriedStack(guiGraphics, mouseX, mouseY);

        List<String> componentTooltip = componentController.collectTooltip(mouseX, mouseY);
        if (componentTooltip != null && !componentTooltip.isEmpty()) {
            List<net.minecraft.network.chat.Component> mcTooltip = new ObjectArrayList<>();
            for (String line : componentTooltip) {
                mcTooltip.add(net.minecraft.network.chat.Component.literal(line));
            }
            guiGraphics.renderTooltip(this.font, mcTooltip, Optional.empty(), mouseX, mouseY);
        } else {
            this.renderTooltip(guiGraphics, mouseX, mouseY);
        }
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        componentController.updateComponents();
    }

    // -------------------------------------------------------------------------
    // Event handling
    // -------------------------------------------------------------------------

    @Override

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (componentController.mouseClicked((int) mouseX, (int) mouseY, button)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override

    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (componentController.mouseReleased((int) mouseX, (int) mouseY, button)) {
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override

    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (componentController.keyTyped((char) 0, keyCode)) {
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (componentController.keyTyped(codePoint, 0)) {
            return true;
        }
        return super.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0) {
            int d = scrollY > 0 ? 1 : -1;
            componentController.mouseScrolled((int) mouseX, (int) mouseY, d);
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    public List<Rect2i> getGuiExtraAreas() {
        var list = new ObjectArrayList<Rect2i>();
        for (Component component : componentController.getAllComponents()) {
            if (!component.isVisible()) continue;
            list.add(new Rect2i(component.getAbsoluteX(), component.getAbsoluteY(), component.width, component.height));
        }
        return list;
    }

}
