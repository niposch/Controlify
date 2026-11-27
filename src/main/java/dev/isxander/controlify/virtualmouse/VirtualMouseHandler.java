package dev.isxander.controlify.virtualmouse;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.datafixers.util.Pair;
import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.InputMode;
import dev.isxander.controlify.api.vmousesnapping.ISnapBehaviour;
import dev.isxander.controlify.api.vmousesnapping.SnapPoint;
import dev.isxander.controlify.bindings.ControlifyBindings;
import dev.isxander.controlify.api.bind.InputBinding;
import dev.isxander.controlify.config.settings.profile.TouchpadSettings;
import dev.isxander.controlify.controller.*;
import dev.isxander.controlify.controller.input.GamepadInputs;
import dev.isxander.controlify.controller.input.InputComponent;
import dev.isxander.controlify.controller.touchpad.TouchpadComponent;
import dev.isxander.controlify.controller.touchpad.Touchpads;
import dev.isxander.controlify.debug.DebugProperties;
import dev.isxander.controlify.driver.steam.SteamHapticReports;
import dev.isxander.controlify.screenop.ScreenProcessor;
import dev.isxander.controlify.screenop.ScreenProcessorProvider;
import dev.isxander.controlify.api.event.ControlifyEvents;
import dev.isxander.controlify.mixins.feature.virtualmouse.MouseHandlerAccessor;
import dev.isxander.controlify.utils.*;
import dev.isxander.controlify.utils.render.Blit;
import dev.isxander.controlify.utils.render.CGuiPose;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenAxis;
import net.minecraft.client.gui.navigation.ScreenDirection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import org.joml.*;
import org.lwjgl.glfw.GLFW;

import java.lang.Math;
import java.util.*;

public class VirtualMouseHandler {
    private static final Identifier CURSOR_TEXTURE = CUtil.rl("textures/gui/virtual_mouse.png");

    private double targetX, targetY;
    private double currentX, currentY;

    private double scrollX, scrollY;
    private boolean hadStickImpulse;
    private boolean preventScrollThisTick;

    private int activeTouchpadMouseButton = -1;
    private float vmouseTrackpadHapticAccum = 0f;
    private float scrollTrackpadHapticAccum = 0f;

    private final Minecraft minecraft;
    private boolean virtualMouseEnabled;

    private Set<SnapPoint> snapPoints;
    private SnapPoint lastSnappedPoint;

    private final HoldRepeatHelper holdRepeatHelper = new HoldRepeatHelper(10, 3);

    public VirtualMouseHandler() {
        this.minecraft = Minecraft.getInstance();
        this.snapPoints = collectSnapPoints();

        ControlifyEvents.INPUT_MODE_CHANGED.register(event -> {
            if (Controlify.instance().virtualMouseHandler() == this) {
                this.onInputModeChanged(event.mode());
            }
        });
    }

    public void handleControllerInput(ControllerEntity controller) {
        this.preventScrollThisTick = false;

        if (ControlifyBindings.VMOUSE_TOGGLE.on(controller).justPressed()) {
            toggleVirtualMouse();
        }

        if (!virtualMouseEnabled) {
            return;
        }

        this.snapPoints = collectSnapPoints();

        if (holdRepeatHelper.shouldAction(ControlifyBindings.VMOUSE_SNAP_UP.on(controller))) {
            snapInDirection(ScreenDirection.UP);
            holdRepeatHelper.onNavigate();
        } else if (holdRepeatHelper.shouldAction(ControlifyBindings.VMOUSE_SNAP_DOWN.on(controller))) {
            snapInDirection(ScreenDirection.DOWN);
            holdRepeatHelper.onNavigate();
        } else if (holdRepeatHelper.shouldAction(ControlifyBindings.VMOUSE_SNAP_LEFT.on(controller))) {
            snapInDirection(ScreenDirection.LEFT);
            holdRepeatHelper.onNavigate();
        } else if (holdRepeatHelper.shouldAction(ControlifyBindings.VMOUSE_SNAP_RIGHT.on(controller))) {
            snapInDirection(ScreenDirection.RIGHT);
            holdRepeatHelper.onNavigate();
        }

        VirtualMouseBehaviour vmouseBehaviour = ScreenProcessorProvider.provide(minecraft.screen)
                .virtualMouseBehaviour();
        if (vmouseBehaviour.isDefaultOr(VirtualMouseBehaviour.ENABLED)) {
            handleCompatibilityBinds(controller);
        }

        if (ControlifyBindings.GUI_BACK.on(controller).justPressed() && minecraft.screen != null) {
            ScreenProcessor.playClackSound();
            minecraft.screen.onClose();
        }
    }

    public void handleCompatibilityBinds(ControllerEntity controller) {
        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
        *///?}

        if (ControlifyBindings.VMOUSE_LCLICK.on(controller).justPressed()) {
            this.simulateMousePress(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.PRESS, 0);
        } else if (ControlifyBindings.VMOUSE_LCLICK.on(controller).justReleased()) {
            this.simulateMousePress(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.RELEASE, 0);
        }

        if (ControlifyBindings.VMOUSE_RCLICK.on(controller).justPressed()) {
            this.simulateMousePress(InputConstants.MOUSE_BUTTON_RIGHT, InputConstants.PRESS, 0);
        } else if (ControlifyBindings.VMOUSE_RCLICK.on(controller).justReleased()) {
            this.simulateMousePress(InputConstants.MOUSE_BUTTON_RIGHT, InputConstants.RELEASE, 0);
        }

        handleTouchpadClick(controller);

        if (ControlifyBindings.VMOUSE_SHIFT_CLICK.on(controller).justPressed()) {
            this.simulateMousePress(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.PRESS, GLFW.GLFW_MOD_SHIFT);
            this.simulateMousePress(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.RELEASE, GLFW.GLFW_MOD_SHIFT);
        }
    }

    public void handleTouchpadClick(ControllerEntity controller) {
        if (!controller.settings().touchpad.virtualMouseEnabled) {
            return;
        }
        InputComponent input = controller.input().orElseThrow();
        Optional<TouchpadComponent> touchpadOpt = controller.touchpad();
        boolean touchpadPressed = input.stateNow().isButtonDown(GamepadInputs.TOUCHPAD_1_BUTTON);
        boolean prevTouchpadPressed = input.stateThen().isButtonDown(GamepadInputs.TOUCHPAD_1_BUTTON);

        if (touchpadPressed && !prevTouchpadPressed) {
            int button = InputConstants.MOUSE_BUTTON_LEFT;
            byte hapticSide = SteamHapticReports.Output.TRACKPAD_RIGHT;
            if (touchpadOpt.isPresent()) {
                Touchpads.Touchpad[] pads = touchpadOpt.get().touchpads();
                if (pads.length >= 2) {
                    // Left trackpad click -> right mouse button; right trackpad click -> left mouse button
                    if (!pads[0].fingersNow().isEmpty() && pads[1].fingersNow().isEmpty()) {
                        button = InputConstants.MOUSE_BUTTON_RIGHT;
                        hapticSide = SteamHapticReports.Output.TRACKPAD_LEFT;
                    }
                } else if (pads.length == 1 && pads[0].fingersNow().size() >= 2) {
                    button = InputConstants.MOUSE_BUTTON_RIGHT;
                }
            }
            activeTouchpadMouseButton = button;
            this.simulateMousePress(button, InputConstants.PRESS, 0);
            if (controller.settings().touchpad.hapticFeedback) {
                byte side = hapticSide;
                controller.steamHaptics().ifPresent(h -> h.playClick(
                        side, 0.7f, dev.isxander.controlify.rumble.RumbleSource.GUI
                ));
            }
        } else if (!touchpadPressed && prevTouchpadPressed && activeTouchpadMouseButton != -1) {
            this.simulateMousePress(activeTouchpadMouseButton, InputConstants.RELEASE, 0);
            activeTouchpadMouseButton = -1;
        }
    }

    /** Releases any held simulated mouse buttons before pausing virtual mouse (e.g. opening keyboard overlay). */
    public void releaseSimulatedButtons() {
        if (this.activeTouchpadMouseButton != -1) {
            int btn = this.activeTouchpadMouseButton;
            this.activeTouchpadMouseButton = -1;
            this.simulateMousePress(btn, InputConstants.RELEASE, 0);
        }
        if (minecraft.mouseHandler.isLeftPressed()) {
            this.simulateMousePress(InputConstants.MOUSE_BUTTON_LEFT, InputConstants.RELEASE, 0);
        }
        if (minecraft.mouseHandler.isRightPressed()) {
            this.simulateMousePress(InputConstants.MOUSE_BUTTON_RIGHT, InputConstants.RELEASE, 0);
        }
    }

    public void handleScroll(ControllerEntity controller) {
        scrollY += ControlifyBindings.VMOUSE_SCROLL_UP.on(controller).analogueNow()
                   - ControlifyBindings.VMOUSE_SCROLL_DOWN.on(controller).analogueNow();

        TouchpadSettings tpSettings = controller.settings().touchpad;
        if (tpSettings.scrollEnabled && controller.touchpad().isPresent()) {
            Touchpads.Touchpad[] pads = controller.touchpad().get().touchpads();
            Vector2f scrollDelta = null;
            if (pads.length >= 2) {
                // Dual-trackpad controllers: left trackpad scrolls
                scrollDelta = pads[0].primaryFingerDelta();
            } else if (pads.length == 1) {
                // Single-trackpad controllers: two-finger swipe scrolls
                scrollDelta = pads[0].twoFingerDelta();
            }

            if (scrollDelta != null && (scrollDelta.x != 0f || scrollDelta.y != 0f)) {
                double scale = 12.0 * tpSettings.scrollSensitivity;
                scrollY += -scrollDelta.y * scale;
                scrollX += -scrollDelta.x * scale;

                if (tpSettings.hapticFeedback) {
                    scrollTrackpadHapticAccum += (float) Math.hypot(scrollDelta.x, scrollDelta.y);
                    if (scrollTrackpadHapticAccum >= 0.055f) {
                        scrollTrackpadHapticAccum %= 0.055f;
                        controller.steamHaptics().ifPresent(h -> h.playTrackpadTick(
                                SteamHapticReports.Output.TRACKPAD_LEFT, 0.35f
                        ));
                    }
                }
            }
        }
    }

    private void simulateMousePress(int button, int action, int modifiers) {
        var mouseHandler = (MouseHandlerAccessor) minecraft.mouseHandler;
        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        mouseHandler.invokeOnButton(windowHandle, new net.minecraft.client.input.MouseButtonInfo(button, modifiers), action);
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
        mouseHandler.invokeOnPress(windowHandle, button, action, modifiers);
        *///?}
    }

    public void updateMouse() {
        if (!virtualMouseEnabled || minecraft.screen == null) return;
        if (Controlify.instance().keyboardOverlay().isOpenFor(minecraft.screen)) return;

        //? if >=1.21.2 {
        float delta = minecraft.getDeltaTracker().getRealtimeDeltaTicks();
        //?} else {
        /*float delta = minecraft.getTimer().getRealtimeDeltaTicks();
        *///?}
        delta = Mth.clamp(delta, 0f, 1f);
        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
         *///?}

        VirtualMouseBehaviour vmouseBehaviour = ScreenProcessorProvider.provide(minecraft.screen)
                .virtualMouseBehaviour();

        Optional<ControllerEntity> controllerOpt = Controlify.instance().getCurrentController();
        if (controllerOpt.isPresent()) {
            ControllerEntity controller = controllerOpt.get();
            Optional<InputComponent> inputOpt = controller.input();
            if (inputOpt.isPresent()) {
                if (vmouseBehaviour.hasCursor()) {
                    updateCursorPerFrame(controller, inputOpt.get(), delta, windowHandle);
                }
                if (!preventScrollThisTick
                        && (vmouseBehaviour.isDefaultOr(VirtualMouseBehaviour.ENABLED)
                            || vmouseBehaviour.isDefaultOr(VirtualMouseBehaviour.CURSOR_SCROLL))) {
                    updateScrollPerFrame(controller, delta, windowHandle);
                }
            }
        }

        // Flush any externally queued scroll (e.g. direct handleScroll calls)
        if (!preventScrollThisTick && (Math.abs(scrollX) >= 0.01 || Math.abs(scrollY) >= 0.01)) {
            var currentScrollY = scrollY * delta;
            scrollY -= currentScrollY;
            var currentScrollX = scrollX * delta;
            scrollX -= currentScrollX;

            ((MouseHandlerAccessor) minecraft.mouseHandler).invokeOnScroll(windowHandle, currentScrollX, currentScrollY);
        } else {
            scrollX = scrollY = 0;
        }
    }

    private void updateCursorPerFrame(ControllerEntity controller, InputComponent input, float delta, long windowHandle) {
        Optional<TouchpadComponent> touchpad = controller.touchpad();
        TouchpadSettings tpSettings = controller.settings().touchpad;

        Vector2f touchpadCursorDelta = new Vector2f();
        if (tpSettings.virtualMouseEnabled && touchpad.isPresent()) {
            Touchpads.Touchpad[] pads = touchpad.get().touchpads();
            if (pads.length >= 2) {
                // Dual-trackpad controllers (Steam Controller, Steam Deck): right trackpad moves cursor
                touchpadCursorDelta = pads[1].framePrimaryDelta();
            } else if (pads.length == 1 && pads[0].liveFingersNow().size() == 1) {
                // Single-trackpad controllers (DualSense, DS4): single-finger swipe moves cursor
                touchpadCursorDelta = pads[0].framePrimaryDelta();
            }
        }

        InputBinding moveRight = ControlifyBindings.VMOUSE_MOVE_RIGHT.on(controller);
        InputBinding moveLeft = ControlifyBindings.VMOUSE_MOVE_LEFT.on(controller);
        InputBinding moveDown = ControlifyBindings.VMOUSE_MOVE_DOWN.on(controller);
        InputBinding moveUp = ControlifyBindings.VMOUSE_MOVE_UP.on(controller);

        // Apply easing directly to the vector's length to preserve circularity
        Vector2d impulse = ControllerUtils.applyEasingToLength(
                moveRight.liveAnalogueNow() - moveLeft.liveAnalogueNow(),
                moveDown.liveAnalogueNow() - moveUp.liveAnalogueNow(),
                x -> Math.pow(x, 3)
        );

        boolean stickActive = impulse.x != 0.0 || impulse.y != 0.0;
        boolean touchpadActive = touchpadCursorDelta.x != 0f || touchpadCursorDelta.y != 0f;

        // If the stick was just released (and not moving via trackpad), snap immediately to nearest point
        if (!stickActive && !touchpadActive) {
            if (hadStickImpulse) {
                hadStickImpulse = false;
                this.snapPoints = collectSnapPoints();
                snapToClosestPoint();
            }
            return;
        }

        if (stickActive) {
            hadStickImpulse = true;
        }

        var sensitivity = input.settings().sensitivity.virtualMouseSensitivity;
        double moveX = 0.0;
        double moveY = 0.0;

        if (stickActive && delta > 0f) {
            if (!input.settings().sensitivity.isLCE) {
                float windowSizeModifier = Math.max(minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight()) / 800f;
                moveX += impulse.x * 20f * sensitivity * windowSizeModifier * delta;
                moveY += impulse.y * 20f * sensitivity * windowSizeModifier * delta;
            } else {
                float windowSizeModifier = (float) minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth();
                moveX += impulse.x * 10f * sensitivity * windowSizeModifier * delta;
                moveY += impulse.y * 10f * sensitivity * windowSizeModifier * delta;
            }
        }

        // Apply 1:1 aspect-preserving trackpad displacement directly (not velocity-scaled)
        if (touchpadActive) {
            float padScale = Math.max(minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight())
                    * 0.85f * sensitivity * tpSettings.virtualMouseSensitivity;
            moveX += touchpadCursorDelta.x * padScale;
            moveY += touchpadCursorDelta.y * padScale;

            if (tpSettings.hapticFeedback) {
                vmouseTrackpadHapticAccum += (float) Math.hypot(touchpadCursorDelta.x, touchpadCursorDelta.y);
                if (vmouseTrackpadHapticAccum >= 0.08f) {
                    vmouseTrackpadHapticAccum %= 0.08f;
                    controller.steamHaptics().ifPresent(h -> h.playTrackpadTick(
                            SteamHapticReports.Output.TRACKPAD_RIGHT, 0.25f
                    ));
                }
            }
        }

        double nextX = Mth.clamp(currentX + moveX, 0, minecraft.getWindow().getWidth());
        double nextY = Mth.clamp(currentY + moveY, 0, minecraft.getWindow().getHeight());
        if (nextX != currentX || nextY != currentY) {
            currentX = targetX = nextX;
            currentY = targetY = nextY;
            ((MouseHandlerAccessor) minecraft.mouseHandler).invokeOnMove(windowHandle, currentX, currentY);
        }
    }

    private void updateScrollPerFrame(ControllerEntity controller, float delta, long windowHandle) {
        double frameScrollX = 0.0;
        double frameScrollY = (ControlifyBindings.VMOUSE_SCROLL_UP.on(controller).liveAnalogueNow()
                - ControlifyBindings.VMOUSE_SCROLL_DOWN.on(controller).liveAnalogueNow()) * delta;

        TouchpadSettings tpSettings = controller.settings().touchpad;
        if (tpSettings.scrollEnabled && controller.touchpad().isPresent()) {
            Touchpads.Touchpad[] pads = controller.touchpad().get().touchpads();
            Vector2f scrollDelta = null;
            if (pads.length >= 2) {
                // Dual-trackpad controllers: left trackpad scrolls
                scrollDelta = pads[0].framePrimaryDelta();
            } else if (pads.length == 1) {
                // Single-trackpad controllers: two-finger swipe scrolls
                scrollDelta = pads[0].frameTwoFingerDelta();
            }

            if (scrollDelta != null && (scrollDelta.x != 0f || scrollDelta.y != 0f)) {
                double scale = 12.0 * tpSettings.scrollSensitivity;
                frameScrollY += -scrollDelta.y * scale;
                frameScrollX += -scrollDelta.x * scale;

                if (tpSettings.hapticFeedback) {
                    scrollTrackpadHapticAccum += (float) Math.hypot(scrollDelta.x, scrollDelta.y);
                    if (scrollTrackpadHapticAccum >= 0.055f) {
                        scrollTrackpadHapticAccum %= 0.055f;
                        controller.steamHaptics().ifPresent(h -> h.playTrackpadTick(
                                SteamHapticReports.Output.TRACKPAD_LEFT, 0.35f
                        ));
                    }
                }
            }
        }

        if (Math.abs(frameScrollX) >= 0.001 || Math.abs(frameScrollY) >= 0.001) {
            ((MouseHandlerAccessor) minecraft.mouseHandler).invokeOnScroll(windowHandle, frameScrollX, frameScrollY);
        }
    }

    public void snapToClosestPoint() {
        var window = minecraft.getWindow();
        var scaleFactor = new Vector2d((double)window.getGuiScaledWidth() / (double)window.getScreenWidth(), (double)window.getGuiScaledHeight() / (double)window.getScreenHeight());
        var target = new Vector2d(targetX, targetY).mul(scaleFactor);

        if (lastSnappedPoint != null) {
            if (lastSnappedPoint.position().distanceSquared(new Vector2i(target, RoundingMode.FLOOR)) > (long) lastSnappedPoint.range() * lastSnappedPoint.range()) {
                lastSnappedPoint = null;
            }
        }

        var closestSnapPoint = snapPoints.stream()
                .filter(snapPoint -> !snapPoint.equals(lastSnappedPoint)) // don't snap to the point currently over snapped point
                .map(snapPoint -> new Pair<>(snapPoint, snapPoint.position().distanceSquared(new Vector2i(target, RoundingMode.FLOOR)))) // map with distance to current pos
                .filter(point -> point.getSecond() <= (long) point.getFirst().range() * point.getFirst().range()) // filter out of range options
                .min(Comparator.comparingLong(Pair::getSecond)) // find the closest point
                .orElse(new Pair<>(null, Long.MAX_VALUE)).getFirst(); // retrieve point

        if (closestSnapPoint != null) {
            snapToPoint(closestSnapPoint, scaleFactor);
        }
    }

    public void snapInDirection(ScreenDirection direction) {
        var window = minecraft.getWindow();
        var scaleFactor = new Vector2d((double)window.getGuiScaledWidth() / (double)window.getScreenWidth(), (double)window.getGuiScaledHeight() / (double)window.getScreenHeight());
        var target = new Vector2d(targetX, targetY).mul(scaleFactor);

        Optional<SnapPoint> closestSnapPoint = findOrthogonalSnapPoint(lastSnappedPoint, direction, target, snapPoints)
                .or(() -> {
                    Vector2d orthogonalTarget = new Vector2d(target);
                    switch (direction) {
                        case UP -> orthogonalTarget.y = window.getGuiScaledHeight();
                        case DOWN -> orthogonalTarget.y = 0;
                        case LEFT -> orthogonalTarget.x = window.getGuiScaledWidth();
                        case RIGHT -> orthogonalTarget.x = 0;
                    }

                    return findOrthogonalSnapPoint(lastSnappedPoint, direction, orthogonalTarget, snapPoints);
                });

        closestSnapPoint.ifPresent(snapPoint -> {
            snapToPoint(snapPoint, scaleFactor);
        });
    }

    private static Optional<SnapPoint> findOrthogonalSnapPoint(SnapPoint from, ScreenDirection direction, Vector2d target, Collection<SnapPoint> snapPoints) {
        return snapPoints.stream()
                .filter(snapPoint -> !snapPoint.equals(from)) // don't snap to the point currently over snapped point
                .map(snapPoint -> new Pair<>(snapPoint, new Vector2d(snapPoint.position().x() - target.x(), snapPoint.position().y() - target.y()))) // map with distance to current pos
                // filter points that are not in the correct direction
                .filter(pair -> {
                    Vector2d dist = pair.getSecond();

                    double axis = direction.getAxis() == ScreenAxis.HORIZONTAL ? dist.x : dist.y;
                    double positive = direction.isPositive() ? 1 : -1;

                    return axis * positive > 0;
                })
                .filter(pair -> {
                    SnapPoint snapPoint = pair.getFirst();
                    Vector2d dist = pair.getSecond();

                    // distance in the correct orthogonal direction
                    double distance = Math.abs(direction.getAxis() == ScreenAxis.HORIZONTAL ? dist.x : dist.y);
                    // distance in the incorrect orthogonal direction
                    double deviation = Math.abs(direction.getAxis() == ScreenAxis.HORIZONTAL ? dist.y : dist.x);

                    // punish deviation significantly
                    pair.getSecond().set(distance, deviation * 4);

                    // reject if the deviation is double the correct direction away
                    return distance >= snapPoint.range() && (deviation < distance * 2);
                })
                // pick the closest point
                .min(Comparator.comparingDouble(pair -> {
                    Vector2d distDev = pair.getSecond();
                    // x = dist, y = deviation
                    return distDev.x + distDev.y;
                }))
                .map(Pair::getFirst);
    }

    public void snapToPoint(SnapPoint snapPoint, Vector2dc scaleFactor) {
        lastSnappedPoint = snapPoint;

        targetX = currentX = snapPoint.position().x() / scaleFactor.x();
        targetY = currentY = snapPoint.position().y() / scaleFactor.y();

        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
         *///?}
        ((MouseHandlerAccessor) minecraft.mouseHandler).invokeOnMove(windowHandle, currentX, currentY);
    }

    public void onScreenChanged() {
        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
         *///?}

        if (minecraft.screen != null) {
            if (requiresVirtualMouse()) {
                enableVirtualMouse();
            } else {
                disableVirtualMouse();
            }
            if (Controlify.instance().currentInputMode().isController() && Controlify.instance().isActiveKeyboardFallbackAllowed())
                GLFW.glfwSetInputMode(windowHandle, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_HIDDEN);
        } else if (virtualMouseEnabled) {
            disableVirtualMouse();

            minecraft.mouseHandler.grabMouse(); // re-grab mouse after vmouse disable
        }
    }

    public void onInputModeChanged(InputMode mode) {
        if (mode.isController()) {
            if (requiresVirtualMouse()) {
                enableVirtualMouse();
            }
        } else if (virtualMouseEnabled) {
            disableVirtualMouse();
        }
    }

    public void renderVirtualMouse(GuiGraphics graphics) {
        if (!virtualMouseEnabled) return;

        if (DebugProperties.DEBUG_SNAPPING) {
            for (var snapPoint : snapPoints) {
                graphics.fill(snapPoint.position().x() - snapPoint.range(), snapPoint.position().y() - snapPoint.range(), snapPoint.position().x() + snapPoint.range(), snapPoint.position().y() + snapPoint.range(), 0x33FFFFFF);
                graphics.fill(snapPoint.position().x() - 1, snapPoint.position().y() - 1, snapPoint.position().x() + 1, snapPoint.position().y() + 1, snapPoint.equals(lastSnappedPoint) ? 0xFFFFFF00 : 0xFFFF0000);
            }
        }

        var scaledX = currentX * (double)this.minecraft.getWindow().getGuiScaledWidth() / (double)this.minecraft.getWindow().getScreenWidth();
        var scaledY = currentY * (double)this.minecraft.getWindow().getGuiScaledHeight() / (double)this.minecraft.getWindow().getScreenHeight();

        var pose = CGuiPose.ofPush(graphics);
        pose.translate((float) scaledX, (float) scaledY);
        pose.nextLayer(1000f);
        pose.scale(0.5f, 0.5f);

        Blit.tex(graphics, CURSOR_TEXTURE, -16, -16, 0, 0, 32, 32, 32, 32);

        pose.pop();
    }

    public void enableVirtualMouse() {
        if (virtualMouseEnabled) return;

        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
         *///?}

        if (Controlify.instance().isActiveKeyboardFallbackAllowed()) {
            GLFW.glfwSetInputMode(windowHandle, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_DISABLED);
        }
        virtualMouseEnabled = true;
        hadStickImpulse = false;
        preventScrollThisTick = false;

        double curX = minecraft.mouseHandler.xpos();
        double curY = minecraft.mouseHandler.ypos();
        int screenW = minecraft.getWindow().getScreenWidth();
        int screenH = minecraft.getWindow().getScreenHeight();
        if ((curX == -50 && curY == -50) || curX < 0 || curY < 0 || curX > screenW || curY > screenH) {
            targetX = currentX = screenW / 2f;
            targetY = currentY = screenH / 2f;
        } else {
            targetX = currentX = curX;
            targetY = currentY = curY;
        }
        setMousePosition();

        ControlifyEvents.VIRTUAL_MOUSE_TOGGLED.invoke(new ControlifyEvents.VirtualMouseToggled(true));
        if (minecraft.screen != null) {
            ScreenProcessorProvider.provide(minecraft.screen).onVirtualMouseToggled(true);
        }
    }

    public void disableVirtualMouse() {
        if (!virtualMouseEnabled) return;

        if (activeTouchpadMouseButton != -1) {
            this.simulateMousePress(activeTouchpadMouseButton, InputConstants.RELEASE, 0);
            activeTouchpadMouseButton = -1;
        }
        vmouseTrackpadHapticAccum = 0f;
        scrollTrackpadHapticAccum = 0f;
        hadStickImpulse = false;
        preventScrollThisTick = false;

        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
         *///?}

        // make sure minecraft doesn't think the mouse is grabbed when it isn't
        ((MouseHandlerAccessor) minecraft.mouseHandler).setMouseGrabbed(false);

        Controlify.instance().hideMouse(true, true);
        if (Controlify.instance().isActiveKeyboardFallbackAllowed()) {
            GLFW.glfwSetInputMode(windowHandle, GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);
        } else {
            targetX = currentX = -1000;
            targetY = currentY = -1000;
        }
        setMousePosition();
        virtualMouseEnabled = false;
        targetX = currentX = minecraft.mouseHandler.xpos();
        targetY = currentY = minecraft.mouseHandler.ypos();

        ControlifyEvents.VIRTUAL_MOUSE_TOGGLED.invoke(new ControlifyEvents.VirtualMouseToggled(false));
        if (minecraft.screen != null) {
            ScreenProcessorProvider.provide(minecraft.screen).onVirtualMouseToggled(false);
        }
    }

    private void setMousePosition() {
        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
        *///?}
        if (Controlify.instance().isActiveKeyboardFallbackAllowed()) {
            GLFW.glfwSetCursorPos(
                    windowHandle,
                    targetX,
                    targetY
            );
        } else {
            ((MouseHandlerAccessor) minecraft.mouseHandler).invokeOnMove(windowHandle, targetX, targetY);
        }
    }

    public boolean requiresVirtualMouse() {
        var isController = Controlify.instance().currentInputMode().isController();
        var hasScreen = minecraft.screen != null;

        if (isController && hasScreen) {
            return switch (ScreenProcessorProvider.provide(minecraft.screen).virtualMouseBehaviour()) {
                case DEFAULT -> Controlify.instance().config()
                        .getSettings()
                        .globalSettings()
                        .virtualMouseScreens
                        .stream()
                        .anyMatch(s -> s.isAssignableFrom(minecraft.screen.getClass()));
                case ENABLED, CURSOR_ONLY, CURSOR_SCROLL -> true;
                case DISABLED -> false;
            };
        }

        return false;
    }

    public void toggleVirtualMouse() {
        if (minecraft.screen == null) return;

        if (ScreenProcessorProvider.provide(minecraft.screen).virtualMouseBehaviour() != VirtualMouseBehaviour.DEFAULT) {
            ToastUtils.sendToast(
                    Component.translatable("controlify.toast.vmouse_unavailable.title"),
                    Component.translatable("controlify.toast.vmouse_unavailable.description"),
                    false
            );
            return;
        }

        var screens = Controlify.instance().config().getSettings().globalSettings().virtualMouseScreens;
        var screenClass = minecraft.screen.getClass();
        if (screens.contains(screenClass)) {
            screens.remove(screenClass);
            disableVirtualMouse();
            Controlify.instance().hideMouse(true, false);

            ToastUtils.sendToast(
                    Component.translatable("controlify.toast.vmouse_disabled.title"),
                    Component.translatable("controlify.toast.vmouse_disabled.description"),
                    false
            );
        } else {
            screens.add(screenClass);
            enableVirtualMouse();

            ToastUtils.sendToast(
                    Component.translatable("controlify.toast.vmouse_enabled.title"),
                    Component.translatable("controlify.toast.vmouse_enabled.description"),
                    false
            );
        }

        Controlify.instance().config().saveSafely();
    }

    public boolean isVirtualMouseEnabled() {
        return virtualMouseEnabled;
    }

    public int getCurrentX(float deltaTime) {
        return (int) Mth.lerp(deltaTime, currentX, targetX);
    }

    public int getCurrentY(float deltaTime) {
        return (int) Mth.lerp(deltaTime, currentY, targetY);
    }

    public void preventScrollingThisTick() {
        scrollX = 0;
        scrollY = 0;
        preventScrollThisTick = true;
    }

    private Set<SnapPoint> collectSnapPoints() {
        if (minecraft.screen instanceof ISnapBehaviour snapBehaviour) {
            Set<SnapPoint> points = new HashSet<>();
            snapBehaviour.controlify$collectSnapPoints(points::add);
            return points;
        } else {
            return Set.of();
        }
    }
}
