package dev.isxander.controlify.screenop.compat.vanilla;

import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.screenop.ComponentProcessor;
import dev.isxander.controlify.screenop.ScreenProcessor;
import dev.isxander.controlify.screenop.keyboard.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;

public class EditBoxComponentProcessor implements ComponentProcessor {

    private final EditBox editBox;
    private final int screenWidth, screenHeight;
    private ComponentKeyboardBehaviour keyboardBehaviour;

    private KeyboardLayoutWithId keyboardLayout;
    private InputTarget inputTarget;
    private KeyboardOverlayScreen.KeyboardPositioner positioner;

    public EditBoxComponentProcessor(EditBox editBox, int screenWidth, int screenHeight) {
        this.editBox = editBox;
        this.screenWidth = screenWidth;
        this.screenHeight = screenHeight;
        this.keyboardLayout = KeyboardLayouts.simple();
        this.inputTarget = new EditBoxInputTarget(editBox);
        int kbWidth = Math.min((int) (screenWidth * 0.52f), 280);
        int kbHeight = Math.min((int) (screenHeight * 0.30f), 110);
        this.positioner = KeyboardOverlayScreen.aboveOrBelowWidgetPositioner(
                kbWidth, kbHeight,
                4,
                editBox::getRectangle
        );
        this.keyboardBehaviour = createBehaviourWithLayout();
    }

    @Override
    public ComponentKeyboardBehaviour getKeyboardBehaviour(ScreenProcessor<?> screen, ControllerEntity controller) {
        return this.getKeyboardBehaviour();
    }

    public ComponentKeyboardBehaviour getKeyboardBehaviour() {
        return this.keyboardBehaviour;
    }

    public void setKeyboardBehaviour(ComponentKeyboardBehaviour keyboardBehaviour) {
        this.keyboardBehaviour = keyboardBehaviour;
    }

    public void setKeyboardLayout(KeyboardLayoutWithId layout) {
        this.keyboardLayout = layout;
        this.keyboardBehaviour = createBehaviourWithLayout();
    }

    public void setInputTarget(InputTarget inputTarget) {
        this.inputTarget = inputTarget;
        this.keyboardBehaviour = createBehaviourWithLayout();
    }

    public void setPositioner(KeyboardOverlayScreen.KeyboardPositioner positioner) {
        this.positioner = positioner;
        this.keyboardBehaviour = createBehaviourWithLayout();
    }

    @Override
    public boolean shouldKeepFocusOnKeyboardMode(ScreenProcessor<?> screen) {
        return true;
    }

    private ComponentKeyboardBehaviour createBehaviourWithLayout() {
        return new ComponentKeyboardBehaviour.Handled(
                this.keyboardLayout,
                this.inputTarget,
                this.positioner
        );
    }

    public record EditBoxInputTarget(EditBox editBox) implements InputTarget {

        public void focusIn(Screen backgroundScreen) {
            if (isChildOf(backgroundScreen, this.editBox)) {
                if (backgroundScreen.getFocused() != this.editBox) {
                    backgroundScreen.setFocused(this.editBox);
                }
            }
            this.editBox.setFocused(true);
        }

        private static boolean isChildOf(ContainerEventHandler container, GuiEventListener target) {
            for (GuiEventListener child : container.children()) {
                if (child == target) return true;
                if (child instanceof ContainerEventHandler nested && isChildOf(nested, target)) return true;
            }
            return false;
        }

        @Override
        public boolean supportsCharInput() {
            return true;
        }

        @Override
        public boolean acceptChar(char ch, int modifiers) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen instanceof KeyboardOverlayScreen overlay) {
                Screen bg = overlay.backgroundScreen();
                Screen prevScreen = mc.screen;
                mc.screen = bg;
                try {
                    if (isChildOf(bg, this.editBox)) {
                        if (bg.getFocused() != this.editBox) {
                            bg.setFocused(this.editBox);
                        }
                        this.editBox.setFocused(true);
                        String before = this.editBox.getValue();
                        int cursorBefore = this.editBox.getCursorPosition();
                        //? if >=1.21.9 {
                        boolean handled = bg.charTyped(new net.minecraft.client.input.CharacterEvent(ch, modifiers));
                        if (!handled && this.editBox.getValue().equals(before) && this.editBox.getCursorPosition() == cursorBefore) {
                            this.editBox.charTyped(new net.minecraft.client.input.CharacterEvent(ch, modifiers));
                        }
                        //?} else {
                        /*boolean handled = bg.charTyped(ch, modifiers);
                        if (!handled && this.editBox.getValue().equals(before) && this.editBox.getCursorPosition() == cursorBefore) {
                            this.editBox.charTyped(ch, modifiers);
                        }
                        *///?}
                    } else {
                        this.editBox.setFocused(true);
                        //? if >=1.21.9 {
                        this.editBox.charTyped(new net.minecraft.client.input.CharacterEvent(ch, modifiers));
                        //?} else {
                        /*this.editBox.charTyped(ch, modifiers);
                        *///?}
                    }
                } finally {
                    if (mc.screen == bg) {
                        mc.screen = prevScreen;
                    }
                }
                return true;
            }
            this.editBox.setFocused(true);
            //? if >=1.21.9 {
            this.editBox.charTyped(new net.minecraft.client.input.CharacterEvent(ch, modifiers));
            //?} else {
            /*this.editBox.charTyped(ch, modifiers);
            *///?}
            return true;
        }

        @Override
        public boolean supportsKeyCodeInput() {
            return true;
        }

        @Override
        public boolean acceptKeyCode(int keycode, int scancode, int modifiers) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen instanceof KeyboardOverlayScreen overlay) {
                Screen bg = overlay.backgroundScreen();
                Screen prevScreen = mc.screen;
                mc.screen = bg;
                try {
                    if (isChildOf(bg, this.editBox)) {
                        if (bg.getFocused() != this.editBox) {
                            bg.setFocused(this.editBox);
                        }
                        this.editBox.setFocused(true);
                        String before = this.editBox.getValue();
                        int cursorBefore = this.editBox.getCursorPosition();
                        //? if >=1.21.9 {
                        boolean handled = bg.keyPressed(new net.minecraft.client.input.KeyEvent(keycode, scancode, modifiers));
                        if (!handled && this.editBox.getValue().equals(before) && this.editBox.getCursorPosition() == cursorBefore) {
                            this.editBox.keyPressed(new net.minecraft.client.input.KeyEvent(keycode, scancode, modifiers));
                        }
                        //?} else {
                        /*boolean handled = bg.keyPressed(keycode, scancode, modifiers);
                        if (!handled && this.editBox.getValue().equals(before) && this.editBox.getCursorPosition() == cursorBefore) {
                            this.editBox.keyPressed(keycode, scancode, modifiers);
                        }
                        *///?}
                    } else {
                        this.editBox.setFocused(true);
                        //? if >=1.21.9 {
                        this.editBox.keyPressed(new net.minecraft.client.input.KeyEvent(keycode, scancode, modifiers));
                        //?} else {
                        /*this.editBox.keyPressed(keycode, scancode, modifiers);
                        *///?}
                    }
                } finally {
                    if (mc.screen == bg) {
                        mc.screen = prevScreen;
                    }
                }
                return true;
            }
            this.editBox.setFocused(true);
            //? if >=1.21.9 {
            this.editBox.keyPressed(new net.minecraft.client.input.KeyEvent(keycode, scancode, modifiers));
            //?} else {
            /*this.editBox.keyPressed(keycode, scancode, modifiers);
            *///?}
            return true;
        }

        @Override
        public boolean supportsCursorMovement() {
            return true;
        }

        @Override
        public boolean moveCursor(int amount) {
            this.editBox.moveCursor(amount, false);
            return true;
        }

        @Override
        public boolean supportsCopying() {
            return true;
        }

        @Override
        public boolean copy() {
            Minecraft.getInstance().keyboardHandler.setClipboard(this.editBox.getValue());
            return true;
        }
    }
}
