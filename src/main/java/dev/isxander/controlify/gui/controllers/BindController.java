package dev.isxander.controlify.gui.controllers;

import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.bindings.ControlifyBindings;
import dev.isxander.controlify.bindings.input.*;
import dev.isxander.controlify.controller.*;
import dev.isxander.controlify.controller.input.ControllerStateView;
import dev.isxander.controlify.controller.input.HatState;
import dev.isxander.controlify.controller.input.InputComponent;
import dev.isxander.controlify.gui.screen.BindConsumerScreen;
import dev.isxander.controlify.screenop.ComponentProcessor;
import dev.isxander.controlify.screenop.ScreenProcessor;
import dev.isxander.yacl3.api.Controller;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.utils.Dimension;
import dev.isxander.yacl3.gui.YACLScreen;
import dev.isxander.yacl3.gui.controllers.ControllerWidget;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.Optional;

public class BindController implements Controller<Input> {
    private final Option<Input> option;
    public final ControllerEntity controller;
    private boolean conflicting;

    public BindController(Option<Input> option, ControllerEntity controller) {
        this.option = option;
        this.controller = controller;
    }

    @Override
    public Option<Input> option() {
        return this.option;
    }

    @Override
    public Component formatValue() {
        return Component.empty();
    }

    public void setConflicting(boolean conflicting) {
        this.conflicting = conflicting;
    }

    public boolean getConflicting() {
        return this.conflicting;
    }

    @Override
    public BindControllerElement provideWidget(YACLScreen yaclScreen, Dimension<Integer> dimension) {
        return new BindControllerElement(this, yaclScreen, dimension);
    }

    public static class BindControllerElement extends ControllerWidget<BindController> implements ComponentProcessor {
        public boolean awaitingControllerInput = false;
        private boolean awaitingAppend = false;
        private final Component awaitingText = Component.translatable("controlify.gui.bind_input_awaiting").withStyle(ChatFormatting.ITALIC);
        private final Component awaitingAddText = Component.translatable("controlify.gui.bind_input_awaiting_add").withStyle(ChatFormatting.ITALIC);

        public BindControllerElement(BindController control, YACLScreen screen, Dimension<Integer> dim) {
            super(control, screen, dim);
        }

        private Component currentAwaitingText() {
            return awaitingAppend ? awaitingAddText : awaitingText;
        }

        @Override
        protected void drawValueText(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
            if (awaitingControllerInput) {
                Component prompt = currentAwaitingText();
                graphics.drawString(textRenderer, prompt, getDimension().xLimit() - textRenderer.width(prompt) - getXPadding(), (int)(getDimension().centerY() - textRenderer.lineHeight / 2f), 0xFFFFFFFF, true);
            } else {
                var bind = control.option().pendingValue();
                if (EmptyInput.equals(bind)) return;

                Component text = Controlify.instance().inputFontMapper()
                        .getComponentFromBind(control.controller.info().type().namespace(), bind);
                int width = textRenderer.width(text);

                graphics.drawString(textRenderer, text, getDimension().xLimit() - width - 1, (int)(getDimension().centerY() - textRenderer.lineHeight / 2f + 1), -1, false);
            }
        }

        @Override
        //? if >=1.21.9 {
        public boolean keyPressed(net.minecraft.client.input.KeyEvent keyEvent) {
            int keyCode = keyEvent.key();
            boolean shift = keyEvent.hasShiftDown();
        //?} else {
        /*public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            boolean shift = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
        *///?}
            if (isFocused()) {
                if (keyCode == GLFW.GLFW_KEY_ENTER) {
                    openConsumerScreen(shift);
                    return true;
                }
                if (keyCode == GLFW.GLFW_KEY_DELETE || keyCode == GLFW.GLFW_KEY_BACKSPACE) {
                    control.option().requestSet(EmptyInput.INSTANCE);
                    return true;
                }
            }

            return false;
        }

        @Override
        //? if >=1.21.9 {
        public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent mouseButtonEvent, boolean doubleClick) {
            double mouseX = mouseButtonEvent.x();
            double mouseY = mouseButtonEvent.y();
            int button = mouseButtonEvent.button();
            boolean shift = mouseButtonEvent.hasShiftDown();
        //?} else {
        /*public boolean mouseClicked(double mouseX, double mouseY, int button) {
            boolean shift = Screen.hasShiftDown();
        *///?}
            if (getDimension().isPointInside((int)mouseX, (int)mouseY)) {
                if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
                    control.option().requestSet(EmptyInput.INSTANCE);
                    return true;
                }
                boolean append = button == GLFW.GLFW_MOUSE_BUTTON_RIGHT || shift;
                openConsumerScreen(append);
                return true;
            }

            return false;
        }

        private void openConsumerScreen(boolean appendMode) {
            awaitingControllerInput = true;
            awaitingAppend = appendMode;
            Minecraft.getInstance().setScreen(new BindConsumerScreen(this::getPressedBind, control.option(), this, Minecraft.getInstance().screen, appendMode));
        }

        @Override
        public boolean overrideControllerButtons(ScreenProcessor<?> screen, ControllerEntity controller) {
            if (controller != control.controller) return true;

            if (ControlifyBindings.GUI_PRESS.on(controller).justPressed()) {
                openConsumerScreen(false);
                return true;
            }
            if (ControlifyBindings.GUI_ABSTRACT_ACTION_1.on(controller).justPressed()) {
                openConsumerScreen(true);
                return true;
            }
            if (ControlifyBindings.GUI_ABSTRACT_ACTION_2.on(controller).justPressed()) {
                control.option().requestSet(EmptyInput.INSTANCE);
                return true;
            }

            return false;
        }

        @Override
        protected int getHoveredControlWidth() {
            return getUnhoveredControlWidth();
        }

        @Override
        protected int getUnhoveredControlWidth() {
            if (awaitingControllerInput)
                return textRenderer.width(currentAwaitingText());

            var bind = control.option().pendingValue();
            if (EmptyInput.equals(bind)) return 0;

            Component text = Controlify.instance().inputFontMapper()
                    .getComponentFromBind(control.controller.info().type().namespace(), bind);
            return textRenderer.width(text);
        }

        @Override
        protected int getValueColor() {
            return control.conflicting ? 0xFFFF5555 : super.getValueColor();
        }

        public Optional<Input> getPressedBind() {
            InputComponent input = control.controller.input().orElseThrow();
            ControllerStateView state = input.stateNow();
            ControllerStateView prevState = input.stateThen();

            for (Identifier button : state.getButtons()) {
                if (state.isButtonDown(button) && !prevState.isButtonDown(button)) {
                    return Optional.of(new ButtonInput(button));
                }
            }

            for (Identifier axis : state.getAxes()) {
                if (state.getAxisState(axis) > 0.5f && prevState.getAxisState(axis) <= 0.5f) {
                    return Optional.of(new AxisInput(axis));
                }
            }

            for (Identifier hat : state.getHats()) {
                HatState hatState = state.getHatState(hat);
                if (hatState != HatState.CENTERED && prevState.getHatState(hat) == HatState.CENTERED) {
                    return Optional.of(new HatInput(hat, hatState));
                }
            }

            return Optional.empty();
        }
    }
}
