package dev.isxander.controlify.screenop.keyboard;

import com.mojang.blaze3d.platform.InputConstants;
import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.platform.client.PlatformClientUtil;
import dev.isxander.controlify.utils.render.CGuiPose;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenAxis;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;

import java.util.function.Supplier;

/**
 * A screen with a single widget: the keyboard widget.
 * Renders this screen on top of the previous screen, and
 * quietly closes and returns to the previous screen without
 * reinitialisation when the keyboard is closed.
 * <p>
 * This is done to be minimally invasive to the underlying screen,
 * instead of adding and removing widgets, where focus to the keyboard could
 * be lost without the keyboard closing.
 *
 * @see dev.isxander.controlify.mixins.feature.screenop.MinecraftMixin#preventRemovingOldScreen(Screen, Screen)
 * this mixin prevents calling removed() on the underlying screen when this overlay is presented, since it will be restored
 */
public class KeyboardOverlayScreen extends Screen {
    private static boolean renderingBackgroundScreen = false;

    private final Screen backgroundScreen;
    private final KeyboardLayoutWithId initialKeyboardLayout;
    private final InputTarget rawInputTarget;
    private final InputTarget inputTarget;
    private final KeyboardPositioner keyboardPositioner;

    private KeyboardWidget keyboardWidget;
    private boolean flipVertical = false;
    private int horizontalDock = 0; // 0 = auto, -1 = left, 1 = right

    public static boolean isRenderingBackgroundScreen() {
        return renderingBackgroundScreen;
    }

    public Screen backgroundScreen() {
        return this.backgroundScreen;
    }

    /**
     * Opens this keyboard overlay without invoking {@link Minecraft#setScreen(Screen)} or firing
     * screen init/open events, so container overlays like JEI/EMI remain active and visible.
     */
    public void openSilently(Minecraft mc) {
        this.minecraft = mc;
        this.font = mc.font;
        this.width = mc.getWindow().getGuiScaledWidth();
        this.height = mc.getWindow().getGuiScaledHeight();
        if (this.rawInputTarget instanceof dev.isxander.controlify.screenop.compat.vanilla.EditBoxComponentProcessor.EditBoxInputTarget editBoxTarget) {
            editBoxTarget.focusIn(this.backgroundScreen);
        }
        this.clearWidgets();
        this.init();
        mc.screen = this;
        mc.noRender = false;
        Controlify.instance().virtualMouseHandler().onScreenChanged();
    }

    public KeyboardOverlayScreen(
            Screen backgroundScreen,
            KeyboardLayoutWithId initialKeyboardLayout,
            InputTarget inputTarget,
            KeyboardPositioner keyboardPositioner
    ) {
        super(backgroundScreen.getTitle());
        this.backgroundScreen = backgroundScreen;
        this.initialKeyboardLayout = initialKeyboardLayout;
        this.rawInputTarget = inputTarget;
        this.inputTarget = new WrappedInputTarget(inputTarget);
        this.keyboardPositioner = keyboardPositioner;
    }

    @Override
    protected void init() {
        KeyboardLayoutWithId layout = this.keyboardWidget != null
                ? Controlify.instance().keyboardLayoutManager().getLayout(this.keyboardWidget.getCurrentLayoutId())
                : this.initialKeyboardLayout;

        ScreenRectangle keyboardRect = applyDockOverrides(this.keyboardPositioner.positionKeyboard(this.width, this.height));

        this.keyboardWidget = this.addRenderableWidget(
                new KeyboardWidget(
                        keyboardRect.left(),
                        keyboardRect.top(),
                        keyboardRect.width(),
                        keyboardRect.height(),
                        layout,
                        this.inputTarget
                )
        );
        this.setFocused(this.keyboardWidget);
    }

    public void toggleVerticalDock() {
        this.flipVertical = !this.flipVertical;
        repositionKeyboardWidget();
    }

    public void cycleHorizontalDock() {
        this.horizontalDock = switch (this.horizontalDock) {
            case 0 -> -1;
            case -1 -> 1;
            default -> 0;
        };
        repositionKeyboardWidget();
    }

    private void repositionKeyboardWidget() {
        if (this.keyboardWidget == null) return;
        KeyboardLayoutWithId layout = Controlify.instance().keyboardLayoutManager().getLayout(this.keyboardWidget.getCurrentLayoutId());
        ScreenRectangle rect = applyDockOverrides(this.keyboardPositioner.positionKeyboard(this.width, this.height));
        this.removeWidget(this.keyboardWidget);
        this.keyboardWidget = this.addRenderableWidget(
                new KeyboardWidget(rect.left(), rect.top(), rect.width(), rect.height(), layout, this.inputTarget)
        );
        this.setFocused(this.keyboardWidget);
    }

    private ScreenRectangle applyDockOverrides(ScreenRectangle rect) {
        int left = rect.left();
        int top = rect.top();
        int w = rect.width();
        int h = rect.height();
        int margin = 4;

        if (flipVertical) {
            boolean currentlyBottom = top + h / 2 >= this.height / 2;
            top = currentlyBottom ? margin : Math.max(margin, this.height - h - margin);
        }
        if (horizontalDock == -1) {
            left = margin;
        } else if (horizontalDock == 1) {
            left = Math.max(margin, this.width - w - margin);
        }
        return new ScreenRectangle(left, top, w, h);
    }

    //? if >=1.21.11 {
    @Override
    protected void repositionElements() {
        super.repositionElements();
        Screen prevScreen = this.minecraft.screen;
        this.minecraft.screen = this.backgroundScreen;
        try {
            this.backgroundScreen.init(width, height);
        } finally {
            this.minecraft.screen = prevScreen;
        }
    }
    //?} else {
    /*@Override
    public void resize(Minecraft minecraft, int width, int height) {
        Screen prevScreen = minecraft.screen;
        minecraft.screen = this.backgroundScreen;
        try {
            this.backgroundScreen.resize(minecraft, width, height);
        } finally {
            minecraft.screen = prevScreen;
        }
        this.minecraft = minecraft;
        this.font = minecraft.font;
        this.width = width;
        this.height = height;
        repositionKeyboardWidget();
    }
    *///?}

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        boolean hoveringKeyboard = this.keyboardWidget != null && this.keyboardWidget.isMouseOver(mouseX, mouseY);
        int bgMouseX = hoveringKeyboard ? -1 : mouseX;
        int bgMouseY = hoveringKeyboard ? -1 : mouseY;

        var pose = CGuiPose.ofPush(guiGraphics);
        Screen prevScreen = this.minecraft.screen;
        renderingBackgroundScreen = true;
        this.minecraft.screen = this.backgroundScreen;
        try {
            PlatformClientUtil.renderScreenWithEvents(this.backgroundScreen, guiGraphics, bgMouseX, bgMouseY, partialTick);
        } finally {
            this.minecraft.screen = prevScreen;
            renderingBackgroundScreen = false;
        }
        //? if <1.21.6 {
        /*guiGraphics.flush();
        *///?}
        pose.nextLayer(1000f);
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        pose.pop();
    }

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        // Background screen renders its own background (and mod overlays) inside render(...)
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        } else {
            Screen prevScreen = this.minecraft.screen;
            this.minecraft.screen = this.backgroundScreen;
            try {
                return this.backgroundScreen.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
            } finally {
                if (this.minecraft.screen == this.backgroundScreen) {
                    this.minecraft.screen = prevScreen;
                }
            }
        }
    }

    //? if >=1.21.9 {
    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent mouseButtonEvent, boolean doubleClick) {
        if (super.mouseClicked(mouseButtonEvent, doubleClick)) {
            return true;
        } else {
            Screen prevScreen = this.minecraft.screen;
            this.minecraft.screen = this.backgroundScreen;
            boolean handled;
            try {
                handled = this.backgroundScreen.mouseClicked(mouseButtonEvent, doubleClick);
            } finally {
                if (this.minecraft.screen == this.backgroundScreen) {
                    this.minecraft.screen = prevScreen;
                }
            }
            if (handled && this.minecraft.screen == this) {
                onClose();
            }
            return handled;
        }
    }
    //?} else {
    /*@Override
    public boolean mouseClicked(double x, double y, int button) {
        if (super.mouseClicked(x, y, button)) {
            return true;
        } else {
            Screen prevScreen = this.minecraft.screen;
            this.minecraft.screen = this.backgroundScreen;
            boolean handled;
            try {
                handled = this.backgroundScreen.mouseClicked(x, y, button);
            } finally {
                if (this.minecraft.screen == this.backgroundScreen) {
                    this.minecraft.screen = prevScreen;
                }
            }
            if (handled && this.minecraft.screen == this) {
                onClose();
            }
            return handled;
        }
    }
    *///?}

    @Override
    public void tick() {
        Screen prevScreen = this.minecraft.screen;
        this.minecraft.screen = this.backgroundScreen;
        try {
            this.backgroundScreen.tick();
        } finally {
            if (this.minecraft.screen == this.backgroundScreen) {
                this.minecraft.screen = prevScreen;
            }
        }
        super.tick();
    }

    @Override
    public void onClose() {
        // restore the previous screen without calling minecraft.setScreen
        // so the screen is not reinitialised
        this.minecraft.screen = this.backgroundScreen;

        Controlify.instance().virtualMouseHandler().onScreenChanged();
    }

    /**
     * An input target that captures {@link InputConstants#KEY_RETURN} and {@link InputConstants#KEY_ESCAPE}
     * key presses to close the keyboard overlay screen.
     */
    private class WrappedInputTarget extends InputTarget.Delegated {
        public WrappedInputTarget(InputTarget target) {
            super(target);
        }

        @Override
        public boolean acceptKeyCode(int keycode, int scancode, int modifiers) {
            if (keycode == InputConstants.KEY_RETURN || keycode == InputConstants.KEY_ESCAPE) {
                // Close the keyboard overlay when pressing Enter or Escape
                KeyboardOverlayScreen.this.onClose();
                return true;
            }

            return super.acceptKeyCode(keycode, scancode, modifiers);
        }
    }

    @FunctionalInterface
    public interface KeyboardPositioner {
        ScreenRectangle positionKeyboard(int screenWidth, int screenHeight);
    }

    public static KeyboardPositioner aboveOrBelowWidgetPositioner(int desiredKeyboardWidth, int desiredKeyboardHeight, int padding, Supplier<ScreenRectangle> widgetRectSupplier) {
        return (screenWidth, screenHeight) -> {
            ScreenRectangle widgetRect = widgetRectSupplier.get();

            int keyboardWidth = Math.min(desiredKeyboardWidth, screenWidth);
            int keyboardLeft = Math.clamp(
                    widgetRect.getCenterInAxis(ScreenAxis.HORIZONTAL) - keyboardWidth / 2,
                    0, screenWidth - keyboardWidth
            );

            int spaceBelow = screenHeight - widgetRect.bottom() - padding;
            int spaceAbove = widgetRect.top() - padding;

            // Determine the best vertical position for the keyboard.
            // 1. Prefer placing the keyboard below the widget, if it fits.
            // 2. If there's not enough space below, check space above.
            // 3. If neither fits fully, pick the side with more space and shrink the height.
            int keyboardHeight;
            boolean above;
            if (spaceBelow >= desiredKeyboardHeight) {
                keyboardHeight = desiredKeyboardHeight;
                above = false;
            } else if (spaceAbove >= desiredKeyboardHeight) {
                keyboardHeight = desiredKeyboardHeight;
                above = true;
            } else if (spaceBelow >= spaceAbove) {
                keyboardHeight = spaceBelow;
                above = false;
            } else {
                keyboardHeight = spaceAbove;
                above = true;
            }
            int keyboardTop = above
                    ? Math.clamp(Math.min(widgetRect.top() - keyboardHeight - padding, padding), 0, Math.max(0, screenHeight - keyboardHeight))
                    : Math.clamp(Math.max(widgetRect.bottom() + padding, screenHeight - keyboardHeight - padding), 0, Math.max(0, screenHeight - keyboardHeight));

            return new ScreenRectangle(
                    keyboardLeft,
                    keyboardTop,
                    keyboardWidth,
                    keyboardHeight
            );
        };
    }
}
