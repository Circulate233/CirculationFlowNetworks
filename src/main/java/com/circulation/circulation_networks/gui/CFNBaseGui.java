package com.circulation.circulation_networks.gui;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.container.CFNBaseContainer;
import com.circulation.circulation_networks.gui.component.base.Component;
import com.circulation.circulation_networks.gui.component.base.ComponentAtlas;
import com.circulation.circulation_networks.gui.component.base.ComponentScreenController;
import com.circulation.circulation_networks.gui.component.base.RenderPhase;
import net.minecraft.client.Minecraft;

import net.minecraftforge.client.event.GuiContainerEvent;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import com.circulation.circulation_networks.packets.ContainerProgressBar;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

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

@SideOnly(Side.CLIENT)

public abstract class CFNBaseGui<T extends CFNBaseContainer> extends GuiContainer {

    protected final T container;
    private final ComponentScreenController componentController = new ComponentScreenController();
    @Nullable
    protected Slot hoveredSlot;

    // -------------------------------------------------------------------------
    // Constructor
    // -------------------------------------------------------------------------

    protected CFNBaseGui(@NotNull T container) {
        super(container);
        this.container = container;
    }

    public int getGuiLeft() {

        return guiLeft;

    }

    public int getGuiTop() {

        return guiTop;

    }

    public void setHoveredSlot(@Nullable Slot hoveredSlot) {
        this.hoveredSlot = hoveredSlot;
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

    public void initGui() {
        super.initGui();
        Keyboard.enableRepeatEvents(true);

        CirculationFlowNetworks.sendToServer(new ContainerProgressBar());

        Map<RenderPhase, List<Component>> phaseMap = new EnumMap<>(RenderPhase.class);
        buildComponents(phaseMap);
        componentController.initializeComponents(phaseMap);
        ComponentAtlas.INSTANCE.awaitReady();
    }

    @Override
    public void onGuiClosed() {
        super.onGuiClosed();
        Keyboard.enableRepeatEvents(false);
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

        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);

    }

    private void renderBGPhase(int mouseX, int mouseY, float partialTicks) {
        resetColor();
        componentController.renderPhase(RenderPhase.BACKGROUND, mouseX, mouseY, partialTicks);
    }

    private void renderComponentPhase(RenderPhase phase, int mouseX, int mouseY, float partialTicks) {
        resetColor();
        componentController.renderPhase(phase, mouseX, mouseY, partialTicks);
    }

    private void renderComponentTooltip(int mouseX, int mouseY) {
        List<String> componentTooltip = componentController.collectTooltip(mouseX, mouseY);
        if (componentTooltip == null || componentTooltip.isEmpty()) return;

        drawHoveringText(componentTooltip, mouseX, mouseY);

    }

    private void renderCarriedStack(int mouseX, int mouseY) {
        ItemStack carried = Minecraft.getMinecraft().player.inventory.getItemStack();
        if (carried.isEmpty()) return;

        float prevZLevel = this.itemRender.zLevel;
        resetGuiRenderState();
        GlStateManager.enableRescaleNormal();
        OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, 240.0F, 240.0F);
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        RenderHelper.enableGUIStandardItemLighting();
        GlStateManager.pushMatrix();
        GlStateManager.translate(0.0F, 0.0F, 300.0F);
        GlStateManager.enableDepth();
        GlStateManager.enableCull();
        GlStateManager.depthMask(true);
        GlStateManager.enableLighting();
        this.itemRender.zLevel = 300.0F;
        this.itemRender.renderItemAndEffectIntoGUI(Minecraft.getMinecraft().player, carried, mouseX - 8, mouseY - 8);
        this.itemRender.renderItemOverlayIntoGUI(this.fontRenderer, carried, mouseX - 8, mouseY - 8, null);
        this.itemRender.zLevel = prevZLevel;
        GlStateManager.popMatrix();
        resetGuiRenderState();
    }

    private void resetGuiRenderState() {
        RenderHelper.disableStandardItemLighting();
        GlStateManager.disableLighting();
        GlStateManager.disableDepth();
        GlStateManager.disableRescaleNormal();
        GlStateManager.depthMask(true);
        GlStateManager.enableAlpha();
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1F);
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(
            GL11.GL_SRC_ALPHA,
            GL11.GL_ONE_MINUS_SRC_ALPHA,
            GL11.GL_ONE,
            GL11.GL_ZERO
        );
        GlStateManager.colorMask(true, true, true, true);
        GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);

        GlStateManager.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GlStateManager.enableTexture2D();
        GlStateManager.matrixMode(GL11.GL_TEXTURE);
        GlStateManager.loadIdentity();
        GlStateManager.disableTexture2D();

        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GlStateManager.enableTexture2D();
        GlStateManager.matrixMode(GL11.GL_TEXTURE);
        GlStateManager.loadIdentity();
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
    }

    @Override
    protected final void drawGuiContainerBackgroundLayer(float partialTicks, int mouseX, int mouseY) {
        renderBGPhase(mouseX, mouseY, partialTicks);
        resetColor();
        this.drawBG(this.guiLeft, this.guiTop, mouseX, mouseY);
    }

    @Override
    protected final void drawGuiContainerForegroundLayer(int mouseX, int mouseY) {
        resetColor();
        this.drawFG(this.guiLeft, this.guiTop, mouseX, mouseY);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        this.drawDefaultBackground();
        componentController.handleActiveDrag(mouseX, mouseY);
        this.hoveredSlot = null;
        resetGuiRenderState();

        renderBGPhase(mouseX, mouseY, partialTicks);
        resetColor();
        this.drawBG(this.guiLeft, this.guiTop, mouseX, mouseY);

        resetGuiRenderState();

        componentController.renderPhase(RenderPhase.NORMAL, mouseX, mouseY, partialTicks);

        resetGuiRenderState();
        resetColor();
        this.drawFG(this.guiLeft, this.guiTop, mouseX, mouseY);
        RenderHelper.enableGUIStandardItemLighting();
        MinecraftForge.EVENT_BUS.post(new GuiContainerEvent.DrawForeground(this, mouseX, mouseY));

        resetGuiRenderState();
        resetColor();
        componentController.renderPhase(RenderPhase.FOREGROUND, mouseX, mouseY, partialTicks);
        renderCarriedStack(mouseX, mouseY);
        resetGuiRenderState();
        renderComponentTooltip(mouseX, mouseY);
        GlStateManager.enableLighting();
        GlStateManager.enableDepth();
        RenderHelper.enableStandardItemLighting();
    }

    @Override
    public Slot getSlotUnderMouse() {
        return this.hoveredSlot;
    }

    @Override
    public void updateScreen() {
        super.updateScreen();
        componentController.updateComponents();
    }

    // -------------------------------------------------------------------------
    // Event handling
    // -------------------------------------------------------------------------

    @Override

    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws IOException {
        if (componentController.mouseClicked(mouseX, mouseY, mouseButton)) {
            return;
        }
        super.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override

    protected void mouseReleased(int mouseX, int mouseY, int state) {
        if (componentController.mouseReleased(mouseX, mouseY, state)) {
            return;
        }
        super.mouseReleased(mouseX, mouseY, state);
    }

    @Override

    protected void keyTyped(char typedChar, int keyCode) throws IOException {
        if (componentController.keyTyped(typedChar, keyCode)) {
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    private boolean handleComponentMouseScroll() {
        int scrollDelta = Mouse.getEventDWheel();
        if (scrollDelta == 0) {
            return false;
        }
        int mouseX = Mouse.getEventX() * this.width / this.mc.displayWidth;
        int mouseY = this.height - Mouse.getEventY() * this.height / this.mc.displayHeight - 1;
        int delta = scrollDelta > 0 ? 1 : -1;
        return componentController.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public void handleInput() throws IOException {
        if (Mouse.isCreated()) {
            while (Mouse.next()) {
                this.mouseHandled = false;
                if (handleComponentMouseScroll()) {
                    continue;
                }
                if (MinecraftForge.EVENT_BUS.post(new GuiScreenEvent.MouseInputEvent.Pre(this))) {
                    continue;
                }
                super.handleMouseInput();
                if (this.equals(this.mc.currentScreen) && !this.mouseHandled) {
                    MinecraftForge.EVENT_BUS.post(new GuiScreenEvent.MouseInputEvent.Post(this));
                }
            }
        }

        if (Keyboard.isCreated()) {
            while (Keyboard.next()) {
                this.keyHandled = false;
                if (MinecraftForge.EVENT_BUS.post(new GuiScreenEvent.KeyboardInputEvent.Pre(this))) {
                    continue;
                }
                this.handleKeyboardInput();
                if (this.equals(this.mc.currentScreen) && !this.keyHandled) {
                    MinecraftForge.EVENT_BUS.post(new GuiScreenEvent.KeyboardInputEvent.Post(this));
                }
            }
        }
    }

    public List<Rectangle> getGuiExtraAreas() {
        var list = new ObjectArrayList<Rectangle>();
        for (Component component : componentController.getAllComponents()) {
            if (!component.isVisible()) continue;
            var r = component.getBounds();
            r.setLocation(component.getAbsoluteX(), component.getAbsoluteY());
            list.add(r);
        }
        return list;
    }

}
