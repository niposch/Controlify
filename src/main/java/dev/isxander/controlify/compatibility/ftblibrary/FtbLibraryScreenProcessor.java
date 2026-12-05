package dev.isxander.controlify.compatibility.ftblibrary;

import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.bindings.ControlifyBindings;
import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.screenop.ScreenProcessor;
import dev.isxander.controlify.screenop.ScreenProcessorProvider;
import dev.isxander.controlify.screenop.keyboard.InputTarget;
import dev.isxander.controlify.screenop.keyboard.KeyboardLayouts;
import dev.isxander.controlify.screenop.keyboard.KeyboardOverlayScreen;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.virtualmouse.VirtualMouseBehaviour;
import dev.isxander.controlify.virtualmouse.VirtualMouseHandler;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Optional, zero-hard-dependency {@link ScreenProcessor} for FTB Library's {@code ScreenWrapper}
 * (used by FTB Quests, FTB Chunks, FTB Teams, FTB Filter System, etc.).
 * <ul>
 *     <li>Automatically enables Virtual Mouse so cursor movement, click-drag panning, right-click menus,
 *         and scroll zooming work out of the box with a controller.</li>
 *     <li>Routes {@code GUI_BACK} (B) through {@code ESC} so modal panels, context menus, and quest
 *         detail popups close one layer at a time instead of force-closing the entire screen.</li>
 *     <li>Automatically opens Controlify's on-screen keyboard overlay whenever an FTB Library
 *         {@code TextBox} (such as the FTB Quests search bar) receives focus.</li>
 * </ul>
 */
public class FtbLibraryScreenProcessor extends ScreenProcessor<Screen> {
    private static final String SCREEN_WRAPPER_CLASS = "dev.ftb.mods.ftblibrary.ui.ScreenWrapper";
    private static final String BASE_SCREEN_CLASS = "dev.ftb.mods.ftblibrary.ui.BaseScreen";
    private static final String TEXT_BOX_CLASS = "dev.ftb.mods.ftblibrary.ui.TextBox";
    private static final String WIDGET_CLASS = "dev.ftb.mods.ftblibrary.ui.Widget";

    private static @Nullable Method getGuiMethod;
    private static @Nullable Field focusedWidgetField;
    private static @Nullable Class<?> textBoxClass;
    private static @Nullable Method textBoxIsFocusedMethod;
    private static @Nullable Method textBoxAllowInputMethod;
    private static @Nullable Method widgetGetXMethod;
    private static @Nullable Method widgetGetYMethod;
    private static @Nullable Method widgetGetWidthMethod;
    private static @Nullable Method widgetGetHeightMethod;

    private @Nullable Object lastKeyboardTextBox;

    public FtbLibraryScreenProcessor(Screen screen) {
        super(screen);
    }

    @SuppressWarnings("unchecked")
    public static void register() {
        try {
            Class<?> wrapperCls = Class.forName(SCREEN_WRAPPER_CLASS);
            if (!Screen.class.isAssignableFrom(wrapperCls)) {
                return;
            }
            initReflection(wrapperCls);
            ScreenProcessorProvider.registerProvider((Class<? extends Screen>) wrapperCls, FtbLibraryScreenProcessor::new);
            CUtil.LOGGER.log("Registered Controlify virtual mouse & keyboard support for FTB Library screens");
        } catch (ClassNotFoundException ignored) {
            // FTB Library not installed
        } catch (Throwable t) {
            CUtil.LOGGER.warn("Failed to register FTB Library screen processor", t);
        }
    }

    private static void initReflection(Class<?> wrapperCls) {
        try {
            getGuiMethod = wrapperCls.getMethod("getGui");
            Class<?> baseScreenCls = Class.forName(BASE_SCREEN_CLASS);
            focusedWidgetField = baseScreenCls.getDeclaredField("focusedWidget");
            focusedWidgetField.setAccessible(true);

            textBoxClass = Class.forName(TEXT_BOX_CLASS);
            textBoxIsFocusedMethod = textBoxClass.getMethod("isFocused");
            textBoxAllowInputMethod = textBoxClass.getMethod("allowInput");

            Class<?> widgetCls = Class.forName(WIDGET_CLASS);
            widgetGetXMethod = widgetCls.getMethod("getX");
            widgetGetYMethod = widgetCls.getMethod("getY");
            widgetGetWidthMethod = widgetCls.getMethod("getWidth");
            widgetGetHeightMethod = widgetCls.getMethod("getHeight");
        } catch (Throwable t) {
            CUtil.LOGGER.debugLog("FTB Library TextBox OSK reflection partially unavailable ({}); basic virtual mouse still active", t.getMessage());
        }
    }

    @Override
    public VirtualMouseBehaviour virtualMouseBehaviour() {
        return VirtualMouseBehaviour.ENABLED;
    }

    @Override
    public void onVirtualMouseBack(ControllerEntity controller) {
        playClackSound();
        //? if >=1.21.9 {
        boolean handled = screen.keyPressed(new net.minecraft.client.input.KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
        //?} else {
        /*boolean handled = screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
        *///?}
        if (!handled && screen.shouldCloseOnEsc() && minecraft.screen == screen) {
            screen.onClose();
        }
    }

    @Override
    protected void handleScreenVMouse(ControllerEntity controller, VirtualMouseHandler vmouse) {
        super.handleScreenVMouse(controller, vmouse);
        checkFocusedFtbTextBox(controller);
    }

    private void checkFocusedFtbTextBox(ControllerEntity controller) {
        Object focusedTextBox = getFocusedTextBox();
        if (focusedTextBox == null) {
            this.lastKeyboardTextBox = null;
            return;
        }
        if (focusedTextBox == this.lastKeyboardTextBox) {
            boolean reclicked = ControlifyBindings.VMOUSE_LCLICK.on(controller).justPressed();
            if (!reclicked) {
                return;
            }
            ScreenRectangle rect = getWidgetRectangle(focusedTextBox);
            var win = minecraft.getWindow();
            double guiX = minecraft.mouseHandler.xpos() * win.getGuiScaledWidth() / Math.max(1, win.getScreenWidth());
            double guiY = minecraft.mouseHandler.ypos() * win.getGuiScaledHeight() / Math.max(1, win.getScreenHeight());
            if (guiX < rect.left() || guiX > rect.right() || guiY < rect.top() || guiY > rect.bottom()) {
                return;
            }
        }
        this.lastKeyboardTextBox = focusedTextBox;

        if (!controller.settings().generic.keyboard.showOnScreenKeyboard) {
            return;
        }
        if (Controlify.instance().keyboardOverlay().isOpenFor(screen)) {
            return;
        }

        int kbWidth = Math.min((int) (screen.width * 0.52f), 280);
        int kbHeight = Math.min((int) (screen.height * 0.30f), 110);
        KeyboardOverlayScreen.KeyboardPositioner positioner = KeyboardOverlayScreen.aboveOrBelowWidgetPositioner(
                kbWidth,
                kbHeight,
                4,
                () -> getWidgetRectangle(focusedTextBox)
        );

        Controlify.instance().keyboardOverlay().open(
                screen,
                KeyboardLayouts.simple(),
                new ScreenForwardingInputTarget(screen),
                positioner
        );
    }

    private @Nullable Object getFocusedTextBox() {
        if (getGuiMethod == null || focusedWidgetField == null || textBoxClass == null) {
            return null;
        }
        try {
            Object baseScreen = getGuiMethod.invoke(screen);
            if (baseScreen == null) return null;
            Object focused = focusedWidgetField.get(baseScreen);
            if (focused == null || !textBoxClass.isInstance(focused)) {
                return null;
            }
            if (textBoxIsFocusedMethod != null && !(boolean) textBoxIsFocusedMethod.invoke(focused)) {
                return null;
            }
            if (textBoxAllowInputMethod != null && !(boolean) textBoxAllowInputMethod.invoke(focused)) {
                return null;
            }
            return focused;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private ScreenRectangle getWidgetRectangle(Object widget) {
        try {
            if (widgetGetXMethod != null && widgetGetYMethod != null
                    && widgetGetWidthMethod != null && widgetGetHeightMethod != null) {
                int x = (int) widgetGetXMethod.invoke(widget);
                int y = (int) widgetGetYMethod.invoke(widget);
                int w = (int) widgetGetWidthMethod.invoke(widget);
                int h = (int) widgetGetHeightMethod.invoke(widget);
                return new ScreenRectangle(x, y, Math.max(1, w), Math.max(1, h));
            }
        } catch (Throwable ignored) {
        }
        return new ScreenRectangle(screen.width / 2 - 60, 16, 120, 16);
    }

    private record ScreenForwardingInputTarget(Screen targetScreen) implements InputTarget {
        @Override
        public boolean supportsCharInput() {
            return true;
        }

        @Override
        public boolean acceptChar(char ch, int modifiers) {
            //? if >=1.21.9 {
            return targetScreen.charTyped(new net.minecraft.client.input.CharacterEvent(ch, modifiers));
            //?} else {
            /*return targetScreen.charTyped(ch, modifiers);
            *///?}
        }

        @Override
        public boolean supportsKeyCodeInput() {
            return true;
        }

        @Override
        public boolean acceptKeyCode(int keycode, int scancode, int modifiers) {
            //? if >=1.21.9 {
            return targetScreen.keyPressed(new net.minecraft.client.input.KeyEvent(keycode, scancode, modifiers));
            //?} else {
            /*return targetScreen.keyPressed(keycode, scancode, modifiers);
            *///?}
        }
    }
}
