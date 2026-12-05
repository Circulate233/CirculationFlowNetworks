package com.circulation.circulation_networks.gui.component;

import com.circulation.circulation_networks.gui.CFNBaseGui;
import com.circulation.circulation_networks.gui.component.base.Component;
import net.minecraft.client.Minecraft;

import net.minecraft.client.gui.components.EditBox;

import org.jetbrains.annotations.Nullable;
import java.util.function.Predicate;

@SuppressWarnings("unused")
public class TextFieldComponent extends Component {

    private static final Predicate<Character> ALLOW_ALL_INPUT = ignored -> true;

    private final EditBox textField;

    private Predicate<Character> inputAllowed = ALLOW_ALL_INPUT;
    private int maxLength;
    private int textInsetLeft = 0;
    private int textInsetTop = 0;
    private int textInsetRight = 0;
    private int textInsetBottom = 0;


    @Nullable
    private Boolean backgroundDrawing;

    public TextFieldComponent(int x, int y, int width, int height, CFNBaseGui<?> gui) {
        this(x, y, width, height, gui, 10, null);
    }

    public TextFieldComponent(int x, int y, int width, int height, CFNBaseGui<?> gui, int maxLength) {
        this(x, y, width, height, gui, maxLength, null);
    }

    public TextFieldComponent(int x, int y, int width, int height, CFNBaseGui<?> gui, int maxLength, @Nullable Boolean backgroundDrawing) {
        super(x, y, width, height, gui);
        this.backgroundDrawing = backgroundDrawing;
        this.maxLength = Math.max(0, maxLength);
        this.textField = new EditBox(Minecraft.getInstance().font, getInnerTextX(), getInnerTextY(), getInnerTextWidth(),
            getInnerTextHeight(), net.minecraft.network.chat.Component.empty());
        this.textField.setCanLoseFocus(true);
        this.textField.setMaxLength(this.maxLength);
        applyNativeState();

    }

    private static boolean shouldFilterCharacter(char typedChar) {
        return typedChar != 0 && !Character.isISOControl(typedChar);
    }

    public String getText() {
        return textField.getValue();

    }

    public TextFieldComponent setText(String text) {
        textField.setValue(text != null ? text : "");
        return this;
    }

    /**
     * Sets the validator for the complete edited value. This is used when
     * character-level filtering cannot express constraints such as numeric range.
     */
    public TextFieldComponent setTextFilter(Predicate<String> textFilter) {
        this.textField.setFilter(textFilter != null ? textFilter : ignored -> true);
        return this;
    }

    /** Selects the complete current value. */
    public TextFieldComponent selectAll() {
        textField.setCursorPosition(textField.getValue().length());
        textField.setHighlightPos(0);
        return this;
    }

    public int getMaxLength() {
        return maxLength;
    }

    public TextFieldComponent setMaxLength(int maxLength) {
        this.maxLength = Math.max(0, maxLength);
        textField.setMaxLength(this.maxLength);
        return this;
    }

    public boolean isFocused() {
        return textField.isFocused();

    }

    public TextFieldComponent setFocused(boolean focused) {
        textField.setFocused(focused);
        syncScreenFocus();
        return this;
    }

    public Predicate<Character> getInputAllowed() {
        return inputAllowed;
    }

    public TextFieldComponent setInputAllowed(Predicate<Character> inputAllowed) {
        this.inputAllowed = inputAllowed != null ? inputAllowed : ALLOW_ALL_INPUT;
        return this;
    }

    private boolean isCharacterInputAllowed(char typedChar) {
        return !shouldFilterCharacter(typedChar) || inputAllowed.test(typedChar);
    }

    public TextFieldComponent setTextInsets(int left, int top, int right, int bottom) {
        this.textInsetLeft = Math.max(0, left);
        this.textInsetTop = Math.max(0, top);
        this.textInsetRight = Math.max(0, right);
        this.textInsetBottom = Math.max(0, bottom);
        syncTextFieldBounds();
        applyNativeState();
        return this;
    }

    protected final int getInnerTextX() {
        return getAbsoluteX() + textInsetLeft;
    }

    protected final int getInnerTextY() {
        return getAbsoluteY() + textInsetTop;
    }

    protected final int getInnerTextWidth() {
        return Math.max(1, width - textInsetLeft - textInsetRight);
    }

    protected final int getInnerTextHeight() {
        return Math.max(1, height - textInsetTop - textInsetBottom);
    }

    @Nullable
    public Boolean getBackgroundDrawing() {
        return backgroundDrawing;
    }

    public TextFieldComponent setBackgroundDrawing(@Nullable Boolean backgroundDrawing) {
        this.backgroundDrawing = backgroundDrawing;
        applyNativeState();
        return this;
    }

    @Override
    protected void render(int mouseX, int mouseY, float partialTicks) {
        syncTextFieldBounds();
        applyNativeState();
        var guiGraphics = getCurrentGuiGraphics();
        if (guiGraphics != null) {
            textField.renderWidget(guiGraphics, mouseX, mouseY, partialTicks);
        }

    }

    @Override
    public void update() {
        syncTextFieldBounds();
        applyNativeState();

    }

    @Override
    protected boolean onMouseClicked(int mouseX, int mouseY, int button) {
        syncTextFieldBounds();
        applyNativeState();
        boolean handled = textField.mouseClicked(mouseX, mouseY, button);
        if (handled) {
            textField.setFocused(true);
            syncScreenFocus();
            return true;
        }
        if (button == 0 && super.contains(mouseX, mouseY) && isEnabled()) {
            textField.setFocused(true);
            syncScreenFocus();
            return true;
        }
        syncScreenFocus();
        return false;

    }

    @Override
    protected boolean onKeyTyped(char typedChar, int keyCode) {

        if (!isCharacterInputAllowed(typedChar)) {
            return false;
        }
        applyNativeState();
        if (typedChar != 0 && textField.charTyped(typedChar, 0)) {
            return true;
        }
        return keyCode != 0 && textField.keyPressed(keyCode, 0, 0);

    }

    @Override
    protected void onGlobalMouseClicked(int mouseX, int mouseY, int button) {

        if (!textField.isFocused() || super.contains(mouseX, mouseY)) {
            return;
        }
        textField.setFocused(false);
        syncScreenFocus();

    }

    @Override
    public void setSize(int width, int height) {
        super.setSize(width, height);
        syncTextFieldBounds();
        applyNativeState();

    }

    private void syncTextFieldBounds() {
        textField.setX(getInnerTextX());
        textField.setY(getInnerTextY());
        textField.setSize(getInnerTextWidth(), getInnerTextHeight());
    }

    private void applyNativeState() {
        textField.setEditable(isEnabled());
        textField.setVisible(isVisible());
        if (!isEnabled() && textField.isFocused()) {
            textField.setFocused(false);
        }
        if (backgroundDrawing != null) {
            textField.setBordered(backgroundDrawing);
        }
        syncScreenFocus();
    }

    private void syncScreenFocus() {
        if (textField.isFocused() && isVisible() && isEnabled()) {
            gui.focusComponentInput(textField);
        } else {
            gui.clearComponentInputFocus(textField);
        }
    }

}
