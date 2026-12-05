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
import dev.isxander.controlify.controller.touchpad.CursorResponse;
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

    // --- trackpad cursor ergonomics ---
    private static final long HISTORY_NANOS = 300_000_000L;
    private static final long SQUISH_WINDOW_NANOS = 90_000_000L;
    private static final long REST_WINDOW_NANOS = 70_000_000L;
    private static final double REST_MAX_PX = 3.0;
    private static final double SQUISH_MAX_PX = 14.0;
    private static final long PRESS_LOCK_NANOS = 85_000_000L;
    private static final long RELEASE_LOCK_NANOS = 60_000_000L;
    private static final float PRESSURE_RISE_DAMP_DELTA = 0.07f;
    private static final float PRESSURE_HIGH_DAMP_LEVEL = 0.40f;
    private final ArrayDeque<double[]> positionHistory = new ArrayDeque<>(); // {nanos, x, y}
    private long stabilizeUntilNanos;
    private double stabAccumX, stabAccumY;
    private boolean padButtonHeld;
    private boolean draggedDuringPress;
    private final Vector2d cursorPending = new Vector2d();
    private double smoothedPadSpeed;
    private float prevCursorPadPressure;
    private boolean cursorPadWasTouching;

    // visual-only slot hover (cursor position itself is never changed)
    private long lastRenderNanos;
    private float hoverBlend;
    private double hoverRectX = Double.NaN, hoverRectY = Double.NaN;
    private int hoverSlotX, hoverSlotY;
    private boolean hoveringSlot;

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
            ScreenProcessorProvider.provide(minecraft.screen).onVirtualMouseBack(controller);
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
        boolean pad1Now = input.stateNow().isButtonDown(GamepadInputs.TOUCHPAD_1_BUTTON);
        boolean pad1Prev = input.stateThen().isButtonDown(GamepadInputs.TOUCHPAD_1_BUTTON);
        boolean pad2Now = input.stateNow().isButtonDown(GamepadInputs.TOUCHPAD_2_BUTTON);
        boolean pad2Prev = input.stateThen().isButtonDown(GamepadInputs.TOUCHPAD_2_BUTTON);

        boolean touchpadPressed = pad1Now || pad2Now;
        boolean prevTouchpadPressed = pad1Prev || pad2Prev;

        if (touchpadPressed && !prevTouchpadPressed) {
            int button = InputConstants.MOUSE_BUTTON_LEFT;
            byte hapticSide = SteamHapticReports.Output.TRACKPAD_RIGHT;
            if (touchpadOpt.isPresent()) {
                Touchpads.Touchpad[] pads = touchpadOpt.get().touchpads();
                if (pads.length >= 2) {
                    // Dual-trackpad controllers: TOUCHPAD_1 (left pad) -> right click; TOUCHPAD_2 (right pad) -> left click
                    if (pad1Now && !pad2Now) {
                        button = InputConstants.MOUSE_BUTTON_RIGHT;
                        hapticSide = SteamHapticReports.Output.TRACKPAD_LEFT;
                    }
                } else if (pads.length == 1 && pads[0].fingersNow().size() >= 2) {
                    button = InputConstants.MOUSE_BUTTON_RIGHT;
                }
            }
            activeTouchpadMouseButton = button;
            draggedDuringPress = false;
            if (controller.settings().touchpad.clickStabilization) {
                // undo the thumb-squish drift that happened just before the click registered,
                // but only if the cursor was resting there first (never when clicking mid-motion)
                long now = System.nanoTime();
                if (rewindSquishIfRested(now)) {
                    stabilizeUntilNanos = now + PRESS_LOCK_NANOS;
                    stabAccumX = stabAccumY = 0;
                }
            }
            padButtonHeld = true;
            this.simulateMousePress(button, InputConstants.PRESS, 0);
            if (controller.settings().touchpad.hapticFeedback) {
                byte side = hapticSide;
                controller.steamHaptics().ifPresent(h -> h.playClick(
                        side, 0.7f, dev.isxander.controlify.rumble.RumbleSource.GUI
                ));
            }
        } else if (!touchpadPressed && prevTouchpadPressed && activeTouchpadMouseButton != -1) {
            if (controller.settings().touchpad.clickStabilization) {
                long now = System.nanoTime();
                if (!draggedDuringPress && rewindSquishIfRested(now)) {
                    stabilizeUntilNanos = now + RELEASE_LOCK_NANOS;
                    stabAccumX = stabAccumY = 0;
                }
            }
            padButtonHeld = false;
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

    private void recordHistory(long now) {
        positionHistory.addLast(new double[]{now, currentX, currentY});
        while (!positionHistory.isEmpty() && now - (long) positionHistory.peekFirst()[0] > HISTORY_NANOS) {
            positionHistory.removeFirst();
        }
    }

    /**
     * If the cursor was resting before the last ~120ms and then only crept a little (thumb squish while
     * pressing the pad), put it back on the resting spot. Returns whether it was treated as a squish.
     */
    private boolean rewindSquishIfRested(long now) {
        double[] squishStart = null;
        double restMinX = Double.MAX_VALUE, restMaxX = -Double.MAX_VALUE;
        double restMinY = Double.MAX_VALUE, restMaxY = -Double.MAX_VALUE;
        int restSamples = 0;
        for (double[] e : positionHistory) {
            long age = now - (long) e[0];
            if (age >= SQUISH_WINDOW_NANOS) {
                squishStart = e; // newest sample older than the squish window
                if (age <= SQUISH_WINDOW_NANOS + REST_WINDOW_NANOS) {
                    restMinX = Math.min(restMinX, e[1]); restMaxX = Math.max(restMaxX, e[1]);
                    restMinY = Math.min(restMinY, e[2]); restMaxY = Math.max(restMaxY, e[2]);
                    restSamples++;
                }
            }
        }
        if (squishStart == null || restSamples < 2) return false;
        if (Math.hypot(restMaxX - restMinX, restMaxY - restMinY) > REST_MAX_PX) return false; // was moving
        double drift = Math.hypot(squishStart[1] - currentX, squishStart[2] - currentY);
        if (drift > SQUISH_MAX_PX) return false; // a deliberate move, not a squish
        if (drift > 0) {
            moveCursorTo(squishStart[1], squishStart[2]);
        }
        return true;
    }

    private void moveCursorTo(double x, double y) {
        //? if >=1.21.9 {
        var windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*var windowHandle = minecraft.getWindow().getWindow();
         *///?}
        currentX = targetX = x;
        currentY = targetY = y;
        ((MouseHandlerAccessor) minecraft.mouseHandler).invokeOnMove(windowHandle, currentX, currentY);
    }

    private void updateCursorPerFrame(ControllerEntity controller, InputComponent input, float delta, long windowHandle) {
        Optional<TouchpadComponent> touchpad = controller.touchpad();
        TouchpadSettings tpSettings = controller.settings().touchpad;
        long now = System.nanoTime();
        recordHistory(now);

        Vector2f touchpadCursorDelta = new Vector2f();
        boolean padTouching = false;
        float padPressure = 0f;
        if (tpSettings.virtualMouseEnabled && touchpad.isPresent()) {
            Touchpads.Touchpad[] pads = touchpad.get().touchpads();
            if (pads.length >= 2) {
                // Dual-trackpad controllers (Steam Controller, Steam Deck): right trackpad moves cursor
                touchpadCursorDelta = pads[1].framePrimaryDelta();
                var liveFingers = pads[1].liveFingersNow();
                padTouching = !liveFingers.isEmpty();
                if (padTouching) {
                    padPressure = liveFingers.get(0).pressure();
                }
            } else if (pads.length == 1 && pads[0].liveFingersNow().size() == 1) {
                // Single-trackpad controllers (DualSense, DS4): single-finger swipe moves cursor
                touchpadCursorDelta = pads[0].framePrimaryDelta();
                padTouching = true;
                padPressure = pads[0].liveFingersNow().get(0).pressure();
            }
        }

        if (!padTouching && cursorPadWasTouching) {
            // flush the smoother so the cursor ends exactly where the thumb left it
            if (cursorPending.x != 0 || cursorPending.y != 0) {
                moveCursorTo(
                        Mth.clamp(currentX + cursorPending.x, 0, minecraft.getWindow().getWidth()),
                        Mth.clamp(currentY + cursorPending.y, 0, minecraft.getWindow().getHeight()));
                cursorPending.set(0);
            }
            smoothedPadSpeed = 0;
            prevCursorPadPressure = 0f;
        }
        float pressureDelta = padTouching ? (padPressure - prevCursorPadPressure) : 0f;
        prevCursorPadPressure = padPressure;
        cursorPadWasTouching = padTouching;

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
        boolean touchpadActive = touchpadCursorDelta.x != 0f || touchpadCursorDelta.y != 0f
                || cursorPending.lengthSquared() > 1e-6;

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

        if (touchpadActive) {
            // ergonomic thumb-arc compensation so sideways swipes travel straight along inventory rows
            float angle = tpSettings.thumbAngle * Mth.DEG_TO_RAD;
            float cos = Mth.cos(angle), sin = Mth.sin(angle);
            float dx = touchpadCursorDelta.x * cos - touchpadCursorDelta.y * sin;
            float dy = touchpadCursorDelta.x * sin + touchpadCursorDelta.y * cos;

            // precision curve: gentle, speed-smoothed gain so the same thumb motion always lands the same way.
            // Slow deliberate motion is scaled down a bit, fast swipes a bit up.
            float seconds = Math.max(delta, 0.01f) / 20f;
            double instSpeed = Math.hypot(dx, dy) / seconds; // pad widths per second
            smoothedPadSpeed += (instSpeed - smoothedPadSpeed) * (1.0 - Math.exp(-seconds / CursorResponse.SPEED_SMOOTHING_SECONDS));
            float gain = (float) tpSettings.cursorResponse.gain(smoothedPadSpeed);

            float padScale = Math.max(minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight())
                    * 0.48f * sensitivity * tpSettings.virtualMouseSensitivity * gain;
            // light frame smoothing (5ms, preserves total displacement) to remove report/frame-rate stutter
            cursorPending.add(dx * padScale, dy * padScale);
            double alpha = 1.0 - Math.exp(-seconds / 0.005);
            double padMoveX = cursorPending.x * alpha;
            double padMoveY = cursorPending.y * alpha;
            cursorPending.sub(padMoveX, padMoveY);

            // Pre-click pressure-rise dampening: when pressing down on a force-sensing pad (Steam Controller 2nd Gen),
            // dampen small thumb-squish nudges BEFORE the click actuates, even on rapid clicks without prior rest.
            if (tpSettings.clickStabilization
                    && !draggedDuringPress
                    && smoothedPadSpeed < 0.35
                    && (pressureDelta > PRESSURE_RISE_DAMP_DELTA || (!padButtonHeld && padPressure > PRESSURE_HIGH_DAMP_LEVEL))) {
                padMoveX *= 0.15;
                padMoveY *= 0.15;
            }

            // anti click-nudge: hold the cursor still around click press/release, unless a real drag starts
            if (tpSettings.clickStabilization && now < stabilizeUntilNanos) {
                stabAccumX += padMoveX;
                stabAccumY += padMoveY;
                if (Math.hypot(stabAccumX, stabAccumY) > SQUISH_MAX_PX) {
                    padMoveX = stabAccumX;
                    padMoveY = stabAccumY;
                    stabilizeUntilNanos = 0;
                    if (padButtonHeld) draggedDuringPress = true;
                } else {
                    padMoveX = 0;
                    padMoveY = 0;
                }
            }
            moveX += padMoveX;
            moveY += padMoveY;

            if (tpSettings.hapticFeedback) {
                vmouseTrackpadHapticAccum += (float) Math.hypot(dx, dy);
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

        float cursorScale = 0.5f;
        double drawX = scaledX, drawY = scaledY;
        Optional<ControllerEntity> renderController = Controlify.instance().getCurrentController();
        if (renderController.isPresent() && renderController.get().settings().touchpad.snapToItemSlots) {
            updateSlotHover(scaledX, scaledY);
            if (hoverBlend > 0.001f && !Double.isNaN(hoverRectX)) {
                // Android-style hover: the pointer visually leans into the slot and a highlight fades in.
                // Purely cosmetic - the real cursor stays exactly where the thumb put it.
                float e = hoverBlend * hoverBlend * (3f - 2f * hoverBlend);
                drawX = Mth.lerp(e * 0.35, scaledX, hoverRectX);
                drawY = Mth.lerp(e * 0.35, scaledY, hoverRectY);
                cursorScale = Mth.lerp(e, 0.5f, 0.38f);
                renderSlotHighlight(graphics, hoverRectX, hoverRectY, e);
            }
        }

        var pose = CGuiPose.ofPush(graphics);
        pose.translate((float) drawX, (float) drawY);
        pose.nextLayer(1000f);
        pose.scale(cursorScale, cursorScale);

        Blit.tex(graphics, CURSOR_TEXTURE, -16, -16, 0, 0, 32, 32, 32, 32);

        pose.pop();
    }

    private void updateSlotHover(double guiX, double guiY) {
        long now = System.nanoTime();
        float dt = lastRenderNanos == 0 ? 0f : Math.min((now - lastRenderNanos) / 1e9f, 0.1f);
        lastRenderNanos = now;

        SnapPoint hovered = null;
        if (minecraft.screen instanceof ISnapBehaviour snap) {
            List<SnapPoint> slots = new ArrayList<>();
            snap.controlify$collectItemSlotPoints(slots::add);
            for (SnapPoint slot : slots) {
                if (Math.abs(guiX - slot.position().x()) <= slot.range()
                        && Math.abs(guiY - slot.position().y()) <= slot.range()) {
                    hovered = slot;
                    break;
                }
            }
        }

        hoveringSlot = hovered != null;
        if (hovered != null) {
            hoverSlotX = hovered.position().x();
            hoverSlotY = hovered.position().y();
            if (Double.isNaN(hoverRectX) || hoverBlend < 0.01f) {
                hoverRectX = hoverSlotX;
                hoverRectY = hoverSlotY;
            }
        }
        // ~90ms fade in, ~70ms fade out; the highlight glides between neighbouring slots
        float target = hoveringSlot ? 1f : 0f;
        float rate = hoveringSlot ? 11f : 14f;
        hoverBlend += (target - hoverBlend) * (1f - (float) Math.exp(-rate * dt));
        if (!Double.isNaN(hoverRectX) && hoveringSlot) {
            double follow = 1.0 - Math.exp(-28.0 * dt);
            hoverRectX += (hoverSlotX - hoverRectX) * follow;
            hoverRectY += (hoverSlotY - hoverRectY) * follow;
        }
        if (!hoveringSlot && hoverBlend < 0.01f) {
            hoverRectX = hoverRectY = Double.NaN;
        }
    }

    private static void renderSlotHighlight(GuiGraphics graphics, double cx, double cy, float strength) {
        int alphaFill = (int) (strength * 0x30) & 0xFF;
        int alphaEdge = (int) (strength * 0xB0) & 0xFF;
        int fill = (alphaFill << 24) | 0xFFFFFF;
        int edge = (alphaEdge << 24) | 0xFFFFFF;
        var pose = CGuiPose.ofPush(graphics);
        pose.translate((float) cx, (float) cy);
        pose.nextLayer(999f);
        // frame hugging the 16x16 item
        graphics.fill(-8, -8, 8, 8, fill);
        graphics.fill(-8, -9, 8, -8, edge);
        graphics.fill(-8, 8, 8, 9, edge);
        graphics.fill(-9, -8, -8, 8, edge);
        graphics.fill(8, -8, 9, 8, edge);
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
        padButtonHeld = false;
        stabilizeUntilNanos = 0;
        cursorPending.set(0);
        hoverBlend = 0f;
        hoverRectX = hoverRectY = Double.NaN;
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
                        .anyMatch(s -> s.isAssignableFrom(minecraft.screen.getClass()))
                        || isCustomScreenWithoutWidgets(minecraft.screen);
                case ENABLED, CURSOR_ONLY, CURSOR_SCROLL -> true;
                case DISABLED -> false;
            };
        }

        return false;
    }

    private static boolean isCustomScreenWithoutWidgets(net.minecraft.client.gui.screens.Screen screen) {
        String className = screen.getClass().getName();
        if (className.startsWith("net.minecraft.") || className.startsWith("dev.isxander.controlify.")) {
            return false;
        }
        return screen.shouldCloseOnEsc() && screen.children().isEmpty();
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
