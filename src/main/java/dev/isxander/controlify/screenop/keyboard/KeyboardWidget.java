package dev.isxander.controlify.screenop.keyboard;

import com.google.common.collect.ImmutableList;
import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.bindings.ControlifyBindings;
import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.controller.input.ControllerStateView;
import dev.isxander.controlify.controller.input.GamepadInputs;
import dev.isxander.controlify.controller.touchpad.Touchpads;
import dev.isxander.controlify.driver.steam.SteamHapticReports;
import dev.isxander.controlify.rumble.RumbleSource;
import dev.isxander.controlify.screenop.ComponentProcessor;
import dev.isxander.controlify.screenop.ScreenProcessor;
import dev.isxander.controlify.utils.HoldRepeatHelper;
import dev.isxander.controlify.utils.render.Blit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Predicate;

/**
 * A widget that represents an on-screen keyboard, which can be used to submit
 * input events to a {@link InputTarget} consumer.
 * This widget is a container for {@link KeyWidget} instances, this widget is responsible for
 * arranging the keys based on a {@link KeyboardLayout} as well as coordinating inputs and global
 * state between keys.
 */
public class KeyboardWidget extends AbstractWidget implements ContainerEventHandler, ComponentProcessor {
    private Identifier currentLayout;
    private @Nullable Identifier previousLayout;

    private InputTarget inputConsumer;

    private List<KeyWidget> keys = ImmutableList.of();

    private boolean shifted, shiftLocked;

    private @Nullable KeyWidget focused;
    private boolean isDragging;

    private final HoldRepeatHelper fwdCursorHelper = new HoldRepeatHelper(10, 2);
    private final HoldRepeatHelper bwdCursorHelper = new HoldRepeatHelper(10, 2);

    // Steam-style dual-trackpad split touch typing state (left 56% / right 56% overlap)
    private static final float SPLIT_COVERAGE = 0.56f;
    private static final float TRIGGER_PRESS_THRESHOLD = 0.45f;
    private static final float TRIGGER_RELEASE_THRESHOLD = 0.25f;

    private boolean leftPadActive, rightPadActive;
    private float leftCursorX, leftCursorY;
    private float rightCursorX, rightCursorY;
    private @Nullable KeyWidget leftHoveredKey, rightHoveredKey;
    private boolean leftTriggerHeld, rightTriggerHeld;
    private int leftTriggerRepeatTicks, rightTriggerRepeatTicks;
    private int padClickDebounceTicks;

    public KeyboardWidget(int x, int y, int width, int height, KeyboardLayoutWithId layout, InputTarget inputConsumer) {
        super(x, y, width, height, Component.literal("On-Screen Keyboard"));
        this.inputConsumer = inputConsumer;
        this.updateLayout(layout, "initial_focus", null);
    }

    public void updateLayout(KeyboardLayoutWithId layout) {
        Identifier oldLayoutId = this.getCurrentLayoutId();
        @Nullable String oldIdentifier = Optional.ofNullable(getFocused())
                .map(k -> k.getKey().identifier())
                .orElse(null);

        this.updateLayout(layout, oldIdentifier, oldLayoutId);
    }

    public void updateLayout(KeyboardLayoutWithId layout, @Nullable String identifierToFocus, @Nullable Identifier oldLayoutChangerToFocus) {
        this.previousLayout = this.currentLayout;
        this.currentLayout = layout.id();

        this.arrangeKeys(layout.layout());

        findKey(
                identifierToFocus != null,
                k -> Objects.equals(k.getKey().identifier(), identifierToFocus)
        ).or(() -> findKey(
                oldLayoutChangerToFocus != null,
                k -> {
                    boolean isOldLayout = k.getKeyFunction() instanceof KeyboardLayout.KeyFunction.ChangeLayoutFunc changeLayoutKey
                            && changeLayoutKey.layout().equals(oldLayoutChangerToFocus);
                    boolean isPrevLayout = k.getKeyFunction() instanceof KeyboardLayout.KeyFunction.SpecialFunc specialFunc
                            && specialFunc.action() == KeyboardLayout.KeyFunction.SpecialFunc.Action.PREVIOUS_LAYOUT;
                    return isOldLayout || isPrevLayout;
                })
        );
    }

    private void arrangeKeys(KeyboardLayout layout) {
        int keyCount = layout.keys().stream()
                .mapToInt(List::size)
                .sum();
        this.keys = new ArrayList<>(keyCount);

        float unitWidth = this.getWidth() / layout.width();
        float keyHeight = (float) this.getHeight() / layout.keys().size();

        int renderScale = Mth.floor(Math.max(0, Math.min(unitWidth, keyHeight) / 60f)) + 1;

        float y = this.getY();
        for (List<KeyboardLayout.Key> row : layout.keys()) {
            float x = this.getX();
            for (KeyboardLayout.Key key : row) {
                float keyWidth = key.width() * unitWidth;

                var keyWidget = new KeyWidget(
                        (int) x, (int) y, (int) keyWidth, (int) keyHeight,
                        renderScale,
                        key, this
                );

                this.keys.add(keyWidget);

                x += keyWidth;
            }
            y += keyHeight;
        }
    }

    @Override
    protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        for (KeyWidget key : keys) {
            // vanilla widget render does other stuff like mouse hover update etc
            // render method of keys are empty - this doesn't actually do any rendering
            key.render(guiGraphics, mouseX, mouseY, partialTick);
        }

        // draw in a managed context so we can batch render calls
        // everything within here is rendered in a single draw call
        Blit.batchDraw(guiGraphics, () -> {
            guiGraphics.fill(getX(), getY(), getX() + getWidth(), getY() + getHeight(), 0x66000000);
            guiGraphics./*? if >=1.21.9 && <1.21.11 {*//*submitOutline*//*?} else {*/renderOutline/*?}*/(getX(), getY(), getWidth(), getHeight(), 0xFFAAAAAA);

            for (KeyWidget key : keys) {
                // every key background is rendered into the same vertex buffer to upload at once
                key.renderKeyBackground(guiGraphics, mouseX, mouseY, partialTick);
            }

            // Highlight keys hovered by the dual-trackpad cursors (cyan = left pad, gold = right pad)
            if (leftPadActive && leftHoveredKey != null) {
                guiGraphics./*? if >=1.21.9 && <1.21.11 {*//*submitOutline*//*?} else {*/renderOutline/*?}*/(
                        leftHoveredKey.getX(), leftHoveredKey.getY(),
                        leftHoveredKey.getWidth(), leftHoveredKey.getHeight(),
                        0xEE55DDFF
                );
            }
            if (rightPadActive && rightHoveredKey != null) {
                guiGraphics./*? if >=1.21.9 && <1.21.11 {*//*submitOutline*//*?} else {*/renderOutline/*?}*/(
                        rightHoveredKey.getX(), rightHoveredKey.getY(),
                        rightHoveredKey.getWidth(), rightHoveredKey.getHeight(),
                        0xEEFFAA33
                );
            }

            // renders all foreground after background to prevent context switching
            for (KeyWidget key : keys) {
                // text rendering is batched by default in managed mode
                key.renderKeyForeground(guiGraphics, mouseX, mouseY, partialTick);
            }

            // Render dual-trackpad thumb cursor indicators on top of keys
            if (leftPadActive) {
                drawTrackpadCursor(guiGraphics, (int) leftCursorX, (int) leftCursorY, 0xFF55DDFF);
            }
            if (rightPadActive) {
                drawTrackpadCursor(guiGraphics, (int) rightCursorX, (int) rightCursorY, 0xFFFFAA33);
            }
        });
    }

    private static void drawTrackpadCursor(GuiGraphics graphics, int cx, int cy, int color) {
        graphics.fill(cx - 3, cy - 3, cx + 4, cy + 4, 0xAA000000);
        graphics.fill(cx - 2, cy - 2, cx + 3, cy + 3, color);
        graphics.fill(cx - 1, cy - 1, cx + 2, cy + 2, 0xFFFFFFFF);
    }

    @Override
    public boolean overrideControllerButtons(ScreenProcessor<?> screen, ControllerEntity controller) {
        InputTarget inputTarget = this.getInputTarget();
        var settings = controller.settings().generic;

        if (inputTarget.supportsCursorMovement()) {
            if (this.fwdCursorHelper.shouldAction(ControlifyBindings.GUI_NEXT_TAB.on(controller))) {
                if (inputTarget.moveCursor(1)) {
                    ScreenProcessor.playFocusChangeSound();
                    this.fwdCursorHelper.onNavigate();
                    this.bwdCursorHelper.reset();

                    if (settings.keyboard.hintCursor && settings.guide.showScreenGuides) {
                        settings.keyboard.hintCursor = false;
                        Controlify.instance().config().saveSafely();
                    }

                    return true;
                }
            }
            if (this.bwdCursorHelper.shouldAction(ControlifyBindings.GUI_PREV_TAB.on(controller))) {
                if (inputTarget.moveCursor(-1)) {
                    ScreenProcessor.playFocusChangeSound();
                    this.bwdCursorHelper.onNavigate();
                    this.fwdCursorHelper.reset();

                    if (settings.keyboard.hintCursor && settings.guide.showScreenGuides) {
                        settings.keyboard.hintCursor = false;
                        Controlify.instance().config().saveSafely();
                    }

                    return true;
                }
            }
        }

        this.keys.forEach(k -> {
            k.tickTrackpadPress();
            k.onControllerInput(controller);
        });

        handleDockShortcuts(controller);
        handleDualTrackpadTyping(controller);

        // prevent default button handling for gui press which would send enter which is most likely submit
        return ControlifyBindings.GUI_PRESS.on(controller).guiPressed().get();
    }

    private void handleDockShortcuts(ControllerEntity controller) {
        var inputOpt = controller.input();
        if (inputOpt.isEmpty()) return;
        ControllerStateView now = inputOpt.get().stateNow();
        ControllerStateView prev = inputOpt.get().stateThen();

        boolean flipPressed = now.isButtonDown(GamepadInputs.LEFT_STICK_BUTTON) && !prev.isButtonDown(GamepadInputs.LEFT_STICK_BUTTON);
        boolean dockPressed = now.isButtonDown(GamepadInputs.RIGHT_STICK_BUTTON) && !prev.isButtonDown(GamepadInputs.RIGHT_STICK_BUTTON);
        if (!flipPressed && !dockPressed) return;

        KeyboardOverlayManager overlayManager = Controlify.instance().keyboardOverlay();
        if (overlayManager.isOpen()) {
            if (flipPressed) {
                overlayManager.toggleVerticalDock();
                controller.playNavigateHaptic();
            } else {
                overlayManager.cycleHorizontalDock();
                controller.playNavigateHaptic();
            }
        } else if (Minecraft.getInstance().screen instanceof KeyboardOverlayScreen overlay) {
            if (flipPressed) {
                overlay.toggleVerticalDock();
                controller.playNavigateHaptic();
            } else {
                overlay.cycleHorizontalDock();
                controller.playNavigateHaptic();
            }
        }
    }

    private void handleDualTrackpadTyping(ControllerEntity controller) {
        var touchpadOpt = controller.touchpad();
        var inputOpt = controller.input();
        if (touchpadOpt.isEmpty() || inputOpt.isEmpty()) {
            leftPadActive = false;
            rightPadActive = false;
            leftHoveredKey = null;
            rightHoveredKey = null;
            return;
        }
        Touchpads.Touchpad[] pads = touchpadOpt.get().touchpads();
        if (pads.length < 2) {
            leftPadActive = false;
            rightPadActive = false;
            return;
        }

        if (padClickDebounceTicks > 0) {
            padClickDebounceTicks--;
        }

        boolean haptics = controller.settings().touchpad.hapticFeedback;

        // Left trackpad -> left 56% of keyboard
        List<Touchpads.Finger> leftFingers = pads[0].fingersNow();
        if (!leftFingers.isEmpty()) {
            Touchpads.Finger f = leftFingers.get(0);
            leftPadActive = true;
            leftCursorX = getX() + Mth.clamp(f.position().x(), 0f, 1f) * (getWidth() * SPLIT_COVERAGE);
            leftCursorY = getY() + Mth.clamp(f.position().y(), 0f, 1f) * getHeight();
            KeyWidget under = keyAt(leftCursorX, leftCursorY);
            if (under != leftHoveredKey && under != null && haptics) {
                controller.steamHaptics().ifPresent(h -> h.playTrackpadTick(SteamHapticReports.Output.TRACKPAD_LEFT, 0.28f));
            }
            leftHoveredKey = under;
        } else {
            leftPadActive = false;
            leftHoveredKey = null;
        }

        // Right trackpad -> right 56% of keyboard (overlapping center 12%)
        List<Touchpads.Finger> rightFingers = pads[1].fingersNow();
        if (!rightFingers.isEmpty()) {
            Touchpads.Finger f = rightFingers.get(0);
            rightPadActive = true;
            float rightStart = 1f - SPLIT_COVERAGE;
            rightCursorX = getX() + (rightStart + Mth.clamp(f.position().x(), 0f, 1f) * SPLIT_COVERAGE) * getWidth();
            rightCursorY = getY() + Mth.clamp(f.position().y(), 0f, 1f) * getHeight();
            KeyWidget under = keyAt(rightCursorX, rightCursorY);
            if (under != rightHoveredKey && under != null && haptics) {
                controller.steamHaptics().ifPresent(h -> h.playTrackpadTick(SteamHapticReports.Output.TRACKPAD_RIGHT, 0.28f));
            }
            rightHoveredKey = under;
        } else {
            rightPadActive = false;
            rightHoveredKey = null;
        }

        ControllerStateView now = inputOpt.get().stateNow();
        ControllerStateView prev = inputOpt.get().stateThen();

        // Left Trigger -> type left trackpad hovered key (with hysteresis & hold-repeat)
        float lt = now.getAxisState(GamepadInputs.LEFT_TRIGGER_AXIS);
        if (!leftTriggerHeld && lt >= TRIGGER_PRESS_THRESHOLD) {
            leftTriggerHeld = true;
            leftTriggerRepeatTicks = 10;
            fireTrackpadKey(controller, leftHoveredKey, SteamHapticReports.Output.TRACKPAD_LEFT, haptics);
        } else if (leftTriggerHeld && lt < TRIGGER_RELEASE_THRESHOLD) {
            leftTriggerHeld = false;
            leftTriggerRepeatTicks = 0;
        } else if (leftTriggerHeld) {
            leftTriggerRepeatTicks--;
            if (leftTriggerRepeatTicks <= 0) {
                leftTriggerRepeatTicks = 3;
                fireTrackpadKey(controller, leftHoveredKey, SteamHapticReports.Output.TRACKPAD_LEFT, haptics);
            }
        }

        // Right Trigger -> type right trackpad hovered key (with hysteresis & hold-repeat)
        float rt = now.getAxisState(GamepadInputs.RIGHT_TRIGGER_AXIS);
        if (!rightTriggerHeld && rt >= TRIGGER_PRESS_THRESHOLD) {
            rightTriggerHeld = true;
            rightTriggerRepeatTicks = 10;
            fireTrackpadKey(controller, rightHoveredKey, SteamHapticReports.Output.TRACKPAD_RIGHT, haptics);
        } else if (rightTriggerHeld && rt < TRIGGER_RELEASE_THRESHOLD) {
            rightTriggerHeld = false;
            rightTriggerRepeatTicks = 0;
        } else if (rightTriggerHeld) {
            rightTriggerRepeatTicks--;
            if (rightTriggerRepeatTicks <= 0) {
                rightTriggerRepeatTicks = 3;
                fireTrackpadKey(controller, rightHoveredKey, SteamHapticReports.Output.TRACKPAD_RIGHT, haptics);
            }
        }

        // Physical trackpad click also types the hovered key (debounced with triggers to avoid double-typing)
        boolean padPressed = now.isButtonDown(GamepadInputs.TOUCHPAD_1_BUTTON);
        boolean prevPadPressed = prev.isButtonDown(GamepadInputs.TOUCHPAD_1_BUTTON);
        if (padPressed && !prevPadPressed && padClickDebounceTicks == 0) {
            if (leftPadActive && !rightPadActive) {
                fireTrackpadKey(controller, leftHoveredKey, SteamHapticReports.Output.TRACKPAD_LEFT, haptics);
            } else if (rightPadActive) {
                fireTrackpadKey(controller, rightHoveredKey, SteamHapticReports.Output.TRACKPAD_RIGHT, haptics);
            }
        }
    }

    private void fireTrackpadKey(ControllerEntity controller, @Nullable KeyWidget key, byte hapticSide, boolean haptics) {
        if (key == null) return;
        padClickDebounceTicks = 4;
        key.pressFromTrackpad();
        if (haptics) {
            controller.steamHaptics().ifPresent(h -> h.playClick(hapticSide, 0.65f, RumbleSource.GUI));
        }
    }

    private @Nullable KeyWidget keyAt(float x, float y) {
        for (KeyWidget key : keys) {
            if (x >= key.getX() && x <= key.getX() + key.getWidth()
                    && y >= key.getY() && y <= key.getY() + key.getHeight()) {
                return key;
            }
        }
        return null;
    }

    public void setShifted(boolean shifted) {
        this.shifted = shifted;
    }

    public boolean isShifted() {
        return shifted;
    }

    public void setShiftLocked(boolean shiftLocked) {
        this.shiftLocked = shiftLocked;
    }

    public boolean isShiftLocked() {
        return shiftLocked;
    }

    public void setInputTarget(InputTarget inputConsumer) {
        this.inputConsumer = inputConsumer;
    }

    public InputTarget getInputTarget() {
        return inputConsumer;
    }

    public Identifier getCurrentLayoutId() {
        return this.currentLayout;
    }

    public Optional<Identifier> getPreviousLayoutId() {
        return Optional.ofNullable(this.previousLayout);
    }

    private Optional<KeyWidget> findKey(boolean skipSearch, Predicate<KeyWidget> predicate) {
        if (skipSearch) {
            return Optional.empty();
        }

        return this.keys.stream()
                .filter(predicate)
                .findFirst();
    }

    @Override
    public @NotNull List<KeyWidget> children() {
        return Collections.unmodifiableList(keys);
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput narrationElementOutput) {

    }

    @Override
    public boolean isDragging() {
        return isDragging;
    }

    @Override
    public void setDragging(boolean dragging) {
        isDragging = dragging;
    }

    @Override
    public @Nullable KeyWidget getFocused() {
        return focused;
    }

    @Override
    public void setFocused(@Nullable GuiEventListener focused) {
        if (focused != null) {
            if (!(focused instanceof KeyWidget)) {
                throw new IllegalArgumentException("Focused widget must be a KeyWidget in this KeyboardWidget");
            }

            // This case happens when mouse clicking on a change_layout key
            // since the action happens first which removes the key from the list,
            // and then the container sets the focus, which is no longer in the key list.
            if (!this.keys.contains(focused)) {
                focused = null;
            }
        }

        if (this.focused != null) {
            this.focused.setFocused(false);
        }

        if (focused != null) {
            focused.setFocused(true);
        }

        this.focused = (KeyWidget) focused;
    }

    @Nullable
    @Override
    public ComponentPath nextFocusPath(FocusNavigationEvent event) {
        return ContainerEventHandler.super.nextFocusPath(event);
    }

    //? if >=1.21.9 {
    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent mouseButtonEvent, boolean doubleClick) {
        return ContainerEventHandler.super.mouseClicked(mouseButtonEvent, doubleClick);
    }
    @Override
    public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent mouseButtonEvent) {
        return ContainerEventHandler.super.mouseReleased(mouseButtonEvent);
    }
    @Override
    public boolean mouseDragged(net.minecraft.client.input.MouseButtonEvent mouseButtonEvent, double dx, double dy) {
        return ContainerEventHandler.super.mouseDragged(mouseButtonEvent, dx, dy);
    }
    //?} else {
    /*@Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return ContainerEventHandler.super.mouseClicked(mouseX, mouseY, button);
    }
    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        return ContainerEventHandler.super.mouseReleased(mouseX, mouseY, button);
    }
    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        return ContainerEventHandler.super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }
    *///?}

    @Override
    public boolean isFocused() {
        return ContainerEventHandler.super.isFocused();
    }

    @Override
    public void setFocused(boolean focused) {
        ContainerEventHandler.super.setFocused(focused);
    }

}
