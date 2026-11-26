package dev.isxander.controlify.screenop.keyboard;

import com.mojang.blaze3d.platform.InputConstants;
import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.api.bind.InputBinding;
import dev.isxander.controlify.bindings.ControlifyBindings;
import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.controller.input.ControllerStateView;
import dev.isxander.controlify.controller.input.GamepadInputs;
import dev.isxander.controlify.controller.input.InputComponent;
import dev.isxander.controlify.screenop.ScreenProcessor;
import dev.isxander.controlify.screenop.ScreenProcessorProvider;
import dev.isxander.controlify.screenop.compat.vanilla.EditBoxComponentProcessor;
import dev.isxander.controlify.utils.HoldRepeatHelper;
import dev.isxander.controlify.utils.render.CGuiPose;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.gui.navigation.ScreenDirection;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;

/**
 * Renders and drives the on-screen keyboard as a pure overlay on top of the active {@link Screen}
 * without replacing {@link Minecraft#screen}. This preserves full compatibility with screen
 * overlays (JEI, EMI, REI), modded container live search (e.g. Create Stock Keeper), and screen
 * lifecycle hooks (NeoForge {@code ScreenEvent}, Fabric Screen API / Sinytra Connector).
 */
public class KeyboardOverlayManager {
    private @Nullable Screen targetScreen;
    private @Nullable KeyboardWidget keyboardWidget;
    private @Nullable KeyboardOverlayScreen.KeyboardPositioner positioner;
    private @Nullable InputTarget wrappedInputTarget;

    private boolean flipVertical = false;
    private int horizontalDock = 0; // 0 = auto, -1 = left, 1 = right
    private int lastScreenWidth = -1;
    private int lastScreenHeight = -1;
    private int ignoreInputTicks = 0;

    private final HoldRepeatHelper navRepeatHelper = new HoldRepeatHelper(10, 3);

    public void open(
            Screen screen,
            KeyboardLayoutWithId layout,
            InputTarget inputTarget,
            KeyboardOverlayScreen.KeyboardPositioner positioner
    ) {
        this.targetScreen = screen;
        this.positioner = positioner;
        this.flipVertical = false;
        this.horizontalDock = 0;
        this.ignoreInputTicks = 2;
        this.navRepeatHelper.reset();

        if (inputTarget instanceof EditBoxComponentProcessor.EditBoxInputTarget editBoxTarget) {
            editBoxTarget.focusIn(screen);
        }

        this.wrappedInputTarget = new CloseOnSubmitInputTarget(inputTarget);
        buildKeyboardWidget(layout, screen.width, screen.height);

        Controlify.instance().virtualMouseHandler().releaseSimulatedButtons();
        Controlify.instance().getCurrentController()
                .flatMap(ControllerEntity::input)
                .ifPresent(InputComponent::notifyGuiPressOutputsOfNavigate);
    }

    public void close() {
        this.targetScreen = null;
        this.keyboardWidget = null;
        this.positioner = null;
        this.wrappedInputTarget = null;
        this.ignoreInputTicks = 0;
    }

    public boolean isOpen() {
        return this.keyboardWidget != null && this.targetScreen != null;
    }

    public boolean isOpenFor(@Nullable Screen screen) {
        return isOpen() && screen != null && screen == this.targetScreen;
    }

    public void toggleVerticalDock() {
        if (!isOpen()) return;
        this.flipVertical = !this.flipVertical;
        repositionKeyboardWidget();
    }

    public void cycleHorizontalDock() {
        if (!isOpen()) return;
        this.horizontalDock = switch (this.horizontalDock) {
            case 0 -> -1;
            case -1 -> 1;
            default -> 0;
        };
        repositionKeyboardWidget();
    }

    public void onControllerUpdate(ControllerEntity controller) {
        Minecraft mc = Minecraft.getInstance();
        if (!isOpenFor(mc.screen)) {
            close();
            return;
        }

        ensurePositioned();
        if (this.keyboardWidget != null && this.keyboardWidget.getFocused() == null && !this.keyboardWidget.children().isEmpty()) {
            this.keyboardWidget.setFocused(this.keyboardWidget.children().get(0));
        }

        if (this.ignoreInputTicks > 0) {
            this.ignoreInputTicks--;
            return;
        }

        handleNavigation(controller);

        ScreenProcessor<?> screenProcessor = ScreenProcessorProvider.provide(this.targetScreen);
        this.keyboardWidget.overrideControllerButtons(screenProcessor, controller);

        if (ControlifyBindings.GUI_BACK.on(controller).guiPressed().get()) {
            ScreenProcessor.playClackSound();
            close();
        }
    }

    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (!isOpenFor(mc.screen)) {
            close();
            return;
        }

        ensurePositioned();

        //? if <1.21.6 {
        /*graphics.flush();
        *///?}

        var pose = CGuiPose.ofPush(graphics);
        pose.nextLayer(1000f);
        this.keyboardWidget.render(graphics, mouseX, mouseY, partialTick);
        pose.pop();
    }

    private void ensurePositioned() {
        if (this.targetScreen != null
                && (this.targetScreen.width != this.lastScreenWidth || this.targetScreen.height != this.lastScreenHeight)) {
            repositionKeyboardWidget();
        }
    }

    private void repositionKeyboardWidget() {
        if (this.targetScreen == null || this.keyboardWidget == null || this.positioner == null || this.wrappedInputTarget == null) {
            return;
        }
        KeyboardLayoutWithId layout = Controlify.instance().keyboardLayoutManager()
                .getLayout(this.keyboardWidget.getCurrentLayoutId());
        buildKeyboardWidget(layout, this.targetScreen.width, this.targetScreen.height);
    }

    private void buildKeyboardWidget(KeyboardLayoutWithId layout, int screenWidth, int screenHeight) {
        this.lastScreenWidth = screenWidth;
        this.lastScreenHeight = screenHeight;

        ScreenRectangle rect = applyDockOverrides(
                this.positioner.positionKeyboard(screenWidth, screenHeight),
                screenWidth,
                screenHeight
        );
        this.keyboardWidget = new KeyboardWidget(
                rect.left(),
                rect.top(),
                rect.width(),
                rect.height(),
                layout,
                this.wrappedInputTarget
        );

        if (this.keyboardWidget.getFocused() == null && !this.keyboardWidget.children().isEmpty()) {
            KeyWidget initial = this.keyboardWidget.children().stream()
                    .filter(k -> "initial_focus".equals(k.getKey().identifier()))
                    .findFirst()
                    .orElse(this.keyboardWidget.children().get(0));
            this.keyboardWidget.setFocused(initial);
        }
    }

    private ScreenRectangle applyDockOverrides(ScreenRectangle rect, int screenWidth, int screenHeight) {
        int left = rect.left();
        int top = rect.top();
        int w = rect.width();
        int h = rect.height();
        int margin = 4;

        if (this.flipVertical) {
            boolean currentlyBottom = top + h / 2 >= screenHeight / 2;
            top = currentlyBottom ? margin : Math.max(margin, screenHeight - h - margin);
        }
        if (this.horizontalDock == -1) {
            left = margin;
        } else if (this.horizontalDock == 1) {
            left = Math.max(margin, screenWidth - w - margin);
        }
        return new ScreenRectangle(left, top, w, h);
    }

    private void handleNavigation(ControllerEntity controller) {
        if (this.keyboardWidget == null) return;

        boolean repeatEventAvailable = navRepeatHelper.canNavigate();
        InputComponent input = controller.input().orElseThrow();
        ControllerStateView state = input.stateNow();
        ControllerStateView prevState = input.stateThen();

        InputBinding guiNaviRight = ControlifyBindings.GUI_NAVI_RIGHT.on(controller);
        InputBinding guiNaviLeft = ControlifyBindings.GUI_NAVI_LEFT.on(controller);
        InputBinding guiNaviUp = ControlifyBindings.GUI_NAVI_UP.on(controller);
        InputBinding guiNaviDown = ControlifyBindings.GUI_NAVI_DOWN.on(controller);

        ScreenDirection direction = null;
        if (guiNaviRight.digitalNow() && (repeatEventAvailable || !guiNaviRight.digitalPrev())) {
            direction = ScreenDirection.RIGHT;
            if (!guiNaviRight.digitalPrev()) navRepeatHelper.reset();
        } else if (guiNaviLeft.digitalNow() && (repeatEventAvailable || !guiNaviLeft.digitalPrev())) {
            direction = ScreenDirection.LEFT;
            if (!guiNaviLeft.digitalPrev()) navRepeatHelper.reset();
        } else if (guiNaviUp.digitalNow() && (repeatEventAvailable || !guiNaviUp.digitalPrev())) {
            direction = ScreenDirection.UP;
            if (!guiNaviUp.digitalPrev()) navRepeatHelper.reset();
        } else if (guiNaviDown.digitalNow() && (repeatEventAvailable || !guiNaviDown.digitalPrev())) {
            direction = ScreenDirection.DOWN;
            if (!guiNaviDown.digitalPrev()) navRepeatHelper.reset();
        } else if (state.isButtonDown(GamepadInputs.DPAD_RIGHT_BUTTON) && (repeatEventAvailable || !prevState.isButtonDown(GamepadInputs.DPAD_RIGHT_BUTTON))) {
            direction = ScreenDirection.RIGHT;
            if (!prevState.isButtonDown(GamepadInputs.DPAD_RIGHT_BUTTON)) navRepeatHelper.reset();
        } else if (state.isButtonDown(GamepadInputs.DPAD_LEFT_BUTTON) && (repeatEventAvailable || !prevState.isButtonDown(GamepadInputs.DPAD_LEFT_BUTTON))) {
            direction = ScreenDirection.LEFT;
            if (!prevState.isButtonDown(GamepadInputs.DPAD_LEFT_BUTTON)) navRepeatHelper.reset();
        } else if (state.isButtonDown(GamepadInputs.DPAD_UP_BUTTON) && (repeatEventAvailable || !prevState.isButtonDown(GamepadInputs.DPAD_UP_BUTTON))) {
            direction = ScreenDirection.UP;
            if (!prevState.isButtonDown(GamepadInputs.DPAD_UP_BUTTON)) navRepeatHelper.reset();
        } else if (state.isButtonDown(GamepadInputs.DPAD_DOWN_BUTTON) && (repeatEventAvailable || !prevState.isButtonDown(GamepadInputs.DPAD_DOWN_BUTTON))) {
            direction = ScreenDirection.DOWN;
            if (!prevState.isButtonDown(GamepadInputs.DPAD_DOWN_BUTTON)) navRepeatHelper.reset();
        }

        if (direction != null) {
            ComponentPath path = this.keyboardWidget.nextFocusPath(new FocusNavigationEvent.ArrowNavigation(direction));
            if (path != null) {
                path.applyFocus(true);
                navRepeatHelper.onNavigate();
                controller.input().ifPresent(InputComponent::notifyGuiPressOutputsOfNavigate);

                if (Controlify.instance().config().getSettings().globalSettings().extraUiSounds) {
                    ScreenProcessor.playFocusChangeSound();
                }
                controller.playNavigateHaptic();
            }
        }
    }

    private class CloseOnSubmitInputTarget extends InputTarget.Delegated {
        public CloseOnSubmitInputTarget(InputTarget target) {
            super(target);
        }

        @Override
        public boolean acceptKeyCode(int keycode, int scancode, int modifiers) {
            if (keycode == InputConstants.KEY_RETURN || keycode == InputConstants.KEY_ESCAPE) {
                KeyboardOverlayManager.this.close();
                return true;
            }
            return super.acceptKeyCode(keycode, scancode, modifiers);
        }
    }
}
