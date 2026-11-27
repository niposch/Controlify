package dev.isxander.controlify.ingame;

import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.api.ingameinput.LookInputModifier;
import dev.isxander.controlify.api.event.ControlifyEvents;
import dev.isxander.controlify.bindings.ControlifyBindings;
import dev.isxander.controlify.config.settings.profile.GyroSettings;
import dev.isxander.controlify.config.settings.profile.InputSettings;
import dev.isxander.controlify.config.settings.profile.TouchpadSettings;
import dev.isxander.controlify.controller.capsense.CapSenseComponent;
import dev.isxander.controlify.controller.gyro.GyroState;
import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.controller.gyro.GyroButtonMode;
import dev.isxander.controlify.controller.gyro.GyroComponent;
import dev.isxander.controlify.controller.input.InputComponent;
import dev.isxander.controlify.controller.touchpad.CursorResponse;
import dev.isxander.controlify.controller.touchpad.TrackballMode;
import dev.isxander.controlify.controller.input.GamepadInputs;
import dev.isxander.controlify.controller.touchpad.Touchpads;
import dev.isxander.controlify.ingame.aimassist.AimAssist;
import dev.isxander.controlify.driver.steam.SteamHapticReports;
import dev.isxander.controlify.driver.steamdeck.SteamDeckDriver;
import dev.isxander.controlify.gui.screen.RadialItems;
import dev.isxander.controlify.gui.screen.RadialMenuScreen;
import dev.isxander.controlify.mixins.feature.steamdeck.ScreenshotAccessor;
import dev.isxander.controlify.mixins.feature.virtualmouse.MouseHandlerAccessor;
import dev.isxander.controlify.server.ServerPolicies;
import dev.isxander.controlify.utils.ControllerUtils;
import dev.isxander.controlify.utils.DebugOverlayHelper;
import dev.isxander.controlify.utils.HoldRepeatHelper;
import dev.isxander.controlify.utils.animation.api.Animation;
import dev.isxander.controlify.utils.animation.api.EasingFunction;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector2d;
import org.joml.Vector2f;

import java.io.File;

public class InGameInputHandler {
    private final ControllerEntity controller;
    private final Controlify controlify;
    private final Minecraft minecraft;

    private double lookInputX, lookInputY; // in degrees per tick
    private final GyroState gyroInput = new GyroState();
    private boolean gyroToggledOn;
    private boolean wasAiming;
    private Animation flickAnimation;
    private float trackpadLookHapticAccum;
    // trackpad camera: precision curve, press stabilization, frame smoothing and a short "throw"
    private final java.util.ArrayDeque<double[]> lookPadSamples = new java.util.ArrayDeque<>(); // raw {nanos, yaw, pitch}
    private final java.util.ArrayDeque<double[]> lookPadApplied = new java.util.ArrayDeque<>(); // applied {nanos, yaw, pitch}
    private final Vector2d lookPadPending = new Vector2d();
    private boolean lookPadWasTouching;
    private long lookPadLastMoveNanos;
    private double lookPadSpeed;      // smoothed thumb speed, pad widths / second
    private boolean lookPadClickHeld;
    private long lookPadLockUntil;
    private final Vector2d lookPadLockAccum = new Vector2d();
    // throw: exponential glide that starts at the release speed; distance scales with flick speed
    private final Vector2d throwDirection = new Vector2d(); // unit-ish direction (vertical already reduced)
    private double throwSpeed;                                // current glide speed, deg/s
    private TrackballMode throwActiveMode = TrackballMode.OFF;
    private float throwHapticAccum;
    private final AimAssist aimAssist = new AimAssist();
    private long lastPrecisionAimNanos = Long.MIN_VALUE / 2;
    private float inGameTrackpadScrollAccum;

    private boolean shouldShowPlayerList;

    private final HoldRepeatHelper dropRepeatHelper;
    private boolean dropRepeating;

    private final HoldRepeatHelper hotbarNextRepeatHelper;
    private final HoldRepeatHelper hotbarPrevRepeatHelper;

    public InGameInputHandler(ControllerEntity controller) {
        this.controller = controller;
        this.minecraft = Minecraft.getInstance();
        this.controlify = Controlify.instance();
        this.dropRepeatHelper = new HoldRepeatHelper(20, 1);
        this.hotbarNextRepeatHelper = new HoldRepeatHelper(10, 4);
        this.hotbarPrevRepeatHelper = new HoldRepeatHelper(10, 4);
        this.gyroToggledOn = false;
    }

    public void inputTick() {
        boolean isController = ControllerPlayerMovement.shouldBeControllerInput();

        handleDiscreteLookTick(isController);
        ControllerPlayerMovement.ensureCorrectInput(minecraft.player);

        if (isController) {
            handleKeybinds();
            preventFlyDrifting();
        }
    }

    protected void handleKeybinds() {
        if (minecraft.screen != null)
            return;

        if (ControlifyBindings.PAUSE.on(controller).justPressed()) {
            minecraft.pauseGame(false);
        }
        if (minecraft.player != null) {
            if (hotbarNextRepeatHelper.shouldAction(ControlifyBindings.NEXT_SLOT.on(controller))) {
                hotbarNextRepeatHelper.onNavigate();
                emulateInGameScroll(-1);
                controller.steamHaptics().ifPresent(h -> h.playTick(
                        SteamHapticReports.Output.TRACKPAD_RIGHT,
                        0.45f,
                        dev.isxander.controlify.rumble.RumbleSource.INTERACTION
                ));
            }
            if (hotbarPrevRepeatHelper.shouldAction(ControlifyBindings.PREV_SLOT.on(controller))) {
                hotbarPrevRepeatHelper.onNavigate();
                emulateInGameScroll(1);
                controller.steamHaptics().ifPresent(h -> h.playTick(
                        SteamHapticReports.Output.TRACKPAD_LEFT,
                        0.45f,
                        dev.isxander.controlify.rumble.RumbleSource.INTERACTION
                ));
            }

            handleInGameTrackpadScroll();

            if (!minecraft.player.isSpectator()) {
                if (ControlifyBindings.DROP_STACK.on(controller).justPressed()) {
                    if (minecraft.player.drop(true)) {
                        minecraft.player.swing(InteractionHand.MAIN_HAND);
                    }
                } else {
                    if (ControlifyBindings.DROP_INGAME.on(controller).justPressed()) {
                        dropRepeating = true;
                    } else if (ControlifyBindings.DROP_INGAME.on(controller).justReleased()) {
                        dropRepeating = false;
                    }

                    if (dropRepeating && dropRepeatHelper.shouldAction(ControlifyBindings.DROP_INGAME.on(controller))) {
                        if (minecraft.player.drop(false)) {
                            dropRepeatHelper.onNavigate();
                            minecraft.player.swing(InteractionHand.MAIN_HAND);
                        }
                    }
                }

                if (ControlifyBindings.SWAP_HANDS.on(controller).justPressed()) {
                    minecraft.player.connection.send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ZERO, Direction.DOWN));
                }
            }

            if (ControlifyBindings.INVENTORY.on(controller).justPressed()) {
                if (minecraft.gameMode.isServerControlledInventory()) {
                    minecraft.player.sendOpenInventory();
                } else {
                    minecraft.getTutorial().onOpenInventory();
                    minecraft.setScreen(new InventoryScreen(minecraft.player));
                }
            }

            if (ControlifyBindings.CHANGE_PERSPECTIVE.on(controller).justPressed()) {
                CameraType cameraType = minecraft.options.getCameraType();
                minecraft.options.setCameraType(minecraft.options.getCameraType().cycle());
                if (cameraType.isFirstPerson() != minecraft.options.getCameraType().isFirstPerson()) {
                    minecraft.gameRenderer.checkEntityPostEffect(minecraft.options.getCameraType().isFirstPerson() ? minecraft.getCameraEntity() : null);
                }

                minecraft.levelRenderer.needsUpdate();
            }
        }
        if (ControlifyBindings.TOGGLE_HUD_VISIBILITY.on(controller).justPressed()) {
            minecraft.options.hideGui = !minecraft.options.hideGui;
        }

        if (ControlifyBindings.SHOW_PLAYER_LIST.on(controller).justPressed()) {
            shouldShowPlayerList = !shouldShowPlayerList;
        }


        if (ControlifyBindings.TOGGLE_DEBUG_MENU.on(controller).justPressed()) {
            DebugOverlayHelper.toggleOverlay();
        }
        if (ControlifyBindings.TOGGLE_DEBUG_MENU_FPS.on(controller).justPressed()) {
            DebugOverlayHelper.toggleFpsOverlay();
        }
        if (ControlifyBindings.TOGGLE_DEBUG_MENU_NET.on(controller).justPressed()) {
            DebugOverlayHelper.toggleNetworkOverlay();
        }
        if (ControlifyBindings.TOGGLE_DEBUG_MENU_PROF.on(controller).justPressed()) {
            DebugOverlayHelper.toggleProfilerOverlay();
        }
        if (ControlifyBindings.DEBUG_RADIAL.on(controller).justPressed()) {
            minecraft.setScreen(new RadialMenuScreen(
                    controller,
                    ControlifyBindings.DEBUG_RADIAL.on(controller),
                    RadialItems.createDebug(),
                    Component.empty(),
                    null, null
            ));
        }

        if (ControlifyBindings.TAKE_SCREENSHOT.on(controller).justPressed()) {
            // get file before it takes and writes the screenshot (which changes the next name)
            File screenshotFile = ScreenshotAccessor.invokeGetFile(
                    new File(minecraft.gameDirectory, "screenshots")
            );

            Screenshot.grab(
                    this.minecraft.gameDirectory,
                    this.minecraft.getMainRenderTarget(),
                    component -> this.minecraft.execute(() -> {
                        this.minecraft.gui.getChat().addMessage(component);

                        // TODO: this currently does not work, yet to debug why not
                        SteamDeckDriver.getDeck().ifPresent(deck -> {
                            deck.doSteamScreenshot(screenshotFile.getAbsoluteFile().toPath(), "");
                        });
                    })
            );
        }

        if (ControlifyBindings.PICK_BLOCK.on(controller).justPressed()) {
            ((PickBlockAccessor) minecraft).controlify$pickBlock();
        }
        if (ControlifyBindings.PICK_BLOCK_NBT.on(controller).justPressed()) {
            ((PickBlockAccessor) minecraft).controlify$pickBlockWithNbt();
        }

        if (ControlifyBindings.RADIAL_MENU.on(controller).justPressed()) {
            minecraft.setScreen(new RadialMenuScreen(
                    controller,
                    ControlifyBindings.RADIAL_MENU.on(controller),
                    RadialItems.createBindings(controller),
                    Component.translatable("controlify.radial_menu.configure_hint"),
                    null, null
            ));
        }

        if (ControlifyBindings.GAME_MODE_SWITCHER.on(controller).justPressed()) {
            minecraft.setScreen(new RadialMenuScreen(
                    controller,
                    ControlifyBindings.GAME_MODE_SWITCHER.on(controller),
                    RadialItems.createGameModes(),
                    Component.empty(),
                    null, null)
            );
        }

        if (ControlifyBindings.HOTBAR_SLOT_SELECT.on(controller).justPressed()) {
            minecraft.setScreen(new RadialMenuScreen(
                    controller,
                    ControlifyBindings.HOTBAR_SLOT_SELECT.on(controller),
                    RadialItems.createHotbarItemSelect(),
                    Component.empty(),
                    null, null
            ));
        }

        if (/*? if >=1.21.5 {*/ minecraft.player.hasInfiniteMaterials() /*?} else {*/ /*this.minecraft.gameMode.hasInfiniteItems() *//*?}*/) {
            if (ControlifyBindings.HOTBAR_LOAD_RADIAL.on(controller).justPressed()) {
                minecraft.setScreen(new RadialMenuScreen(
                        controller,
                        ControlifyBindings.HOTBAR_LOAD_RADIAL.on(controller),
                        RadialItems.createHotbarLoad(),
                        Component.translatable("controlify.radial.hotbar_load_hint"),
                        null, null
                ));
            }
            if (ControlifyBindings.HOTBAR_SAVE_RADIAL.on(controller).justPressed()) {
                minecraft.setScreen(new RadialMenuScreen(
                        controller,
                        ControlifyBindings.HOTBAR_SAVE_RADIAL.on(controller),
                        RadialItems.createHotbarSave(),
                        Component.translatable("controlify.radial.hotbar_save_hint"),
                        null, null
                ));
            }
        }
    }

    /**
     * Emulates a discrete mouse scroll notch via {@link net.minecraft.client.MouseHandler#onScroll},
     * allowing mods that intercept in-world scroll events (e.g. value boxes, elevator panels, zoom)
     * to handle the scroll before falling back to vanilla hotbar slot cycling.
     */
    private void emulateInGameScroll(int direction) {
        //? if >=1.21.9 {
        long windowHandle = minecraft.getWindow().handle();
        //?} else {
        /*long windowHandle = minecraft.getWindow().getWindow();
        *///?}
        double step = minecraft.options.discreteMouseScroll().get()
                ? 1.0
                : 1.0 / Math.max(0.01, minecraft.options.mouseWheelSensitivity().get());
        ((MouseHandlerAccessor) minecraft.mouseHandler).invokeOnScroll(windowHandle, 0.0, direction * step);
    }

    private void handleInGameTrackpadScroll() {
        TouchpadSettings tpSettings = controller.settings().touchpad;
        if (!tpSettings.scrollEnabled) {
            return;
        }
        var touchpadOpt = controller.touchpad();
        if (touchpadOpt.isEmpty()) {
            return;
        }
        Touchpads.Touchpad[] pads = touchpadOpt.get().touchpads();
        if (pads.length < 2) {
            // Only dedicate the left trackpad to in-world scroll on dual-trackpad controllers
            return;
        }
        Vector2f delta = pads[0].primaryFingerDelta();
        if (delta.y == 0f) {
            return;
        }
        inGameTrackpadScrollAccum += -delta.y * tpSettings.scrollSensitivity;
        float notchThreshold = 0.12f;
        while (Math.abs(inGameTrackpadScrollAccum) >= notchThreshold) {
            int dir = inGameTrackpadScrollAccum > 0 ? 1 : -1;
            inGameTrackpadScrollAccum -= dir * notchThreshold;
            emulateInGameScroll(dir);
            if (tpSettings.hapticFeedback) {
                controller.steamHaptics().ifPresent(h -> h.playTrackpadTick(
                        SteamHapticReports.Output.TRACKPAD_LEFT, 0.35f
                ));
            }
        }
    }

    /**
     * Handles 20 TPS discrete look actions (gyro toggle button edge and flick stick triggers)
     * while continuous camera rotation (stick, gyro, trackpad) runs every render frame in
     * {@link #processPlayerLook(float)}.
     */
    protected void handleDiscreteLookTick(boolean isController) {
        LocalPlayer player = this.minecraft.player;

        if (!isController || !canProcessLookInput()) {
            lookInputX = 0;
            lookInputY = 0;
            return;
        }

        controller.gyro().ifPresent(gyro -> {
            GyroSettings settings = gyro.settings();
            if (settings.buttonMode.equals(GyroButtonMode.TOGGLE)
                    && ControlifyBindings.GYRO_BUTTON.on(controller).justPressed()) {
                gyroToggledOn = !gyroToggledOn;
            }
            if (settings.lookSensitivity > 0 && settings.flickStick) {
                handleFlickStick(player);
            }
        });
    }

    private void resetTrackball() {
        lookPadSamples.clear();
        lookPadApplied.clear();
        lookPadPending.set(0);
        lookPadWasTouching = false;
        lookPadSpeed = 0;
        lookPadLockUntil = 0;
        lookPadLockAccum.set(0);
        stopThrow();
    }

    private void stopThrow() {
        throwDirection.set(0);
        throwSpeed = 0;
        throwHapticAccum = 0f;
    }

    /** Release speed (deg/s) below which lifting the thumb never throws: slow adjustments stop dead. */
    private static final double THROW_MIN_SPEED = 220.0;
    /** Only motion in this window before lift counts towards the throw. */
    private static final long THROW_WINDOW_NANOS = 50_000_000L;
    /** If the thumb stopped this long before lifting, it was a placement, not a throw. */
    private static final long THROW_STALE_NANOS = 35_000_000L;
    /** Frame smoothing time constant: evens out touch-report vs render-frame aliasing, ~imperceptible latency. */
    private static final double LOOK_SMOOTH_SECONDS = 0.010;
    /** Press stabilization: how far back the thumb squish starts before the click registers. */
    private static final long SQUISH_WINDOW_NANOS = 100_000_000L;
    /** ...and how long the camera must have been still before that for the motion to count as squish. */
    private static final long REST_WINDOW_NANOS = 150_000_000L;
    private static final double REST_MAX_DEG = 0.6;
    private static final double SQUISH_MAX_DEG = 8.0;
    private static final long PRESS_LOCK_NANOS = 140_000_000L;
    private static final long RELEASE_LOCK_NANOS = 110_000_000L;
    /** Movement during a lock beyond this is a deliberate drag/aim and is let through. */
    private static final double LOCK_BREAKOUT_DEG = 2.5;
    private static final long APPLIED_HISTORY_NANOS = 400_000_000L;

    protected void handleTrackpadLook(Vector2d impulse, LocalPlayer player, float deltaTime) {
        TouchpadSettings tpSettings = controller.settings().touchpad;
        var touchpadOpt = controller.touchpad();
        if (!tpSettings.lookEnabled || touchpadOpt.isEmpty()) {
            resetTrackball();
            return;
        }
        Touchpads.Touchpad[] pads = touchpadOpt.get().touchpads();
        if (pads.length == 0) {
            resetTrackball();
            return;
        }
        // Dual-trackpad controllers (Steam Controller, Steam Deck): right trackpad looks
        Touchpads.Touchpad lookPad = pads.length >= 2 ? pads[1] : pads[0];
        var fingers = lookPad.liveFingersNow();
        boolean touching = !fingers.isEmpty();
        TrackballMode throwMode = tpSettings.trackballMode;
        long now = System.nanoTime();
        double dtSec = Math.max(deltaTime, 1e-4f) / 20.0;

        InputSettings inputSettings = controller.settings().input;
        float aimMultiplier = 1f;
        if (inputSettings.sensitivity.reduceAimingSensitivity && player.isUsingItem()) {
            aimMultiplier = switch (player.getUseItem().getUseAnimation()) {
                case BOW, CROSSBOW, SPEAR -> 0.6f;
                case SPYGLASS -> 0.2f;
                default -> 1f;
            };
        }

        // per-frame (not tick-latched) pad click, so stabilization reacts the moment the click registers
        boolean clickNow = controller.input()
                .map(i -> i.rawLiveStateNow().isButtonDown(GamepadInputs.TOUCHPAD_1_BUTTON)
                        || i.rawLiveStateNow().isButtonDown(GamepadInputs.TOUCHPAD_2_BUTTON))
                .orElse(false) && touching;
        boolean stabilize = tpSettings.clickStabilization;

        double yawDeg = 0.0;
        double pitchDeg = 0.0;
        boolean throwing = false;

        if (touching) {
            // touching the pad always stops any throw immediately
            stopThrow();

            Vector2f delta = lookPad.framePrimaryDelta();
            // thumb-arc compensation
            float angle = tpSettings.thumbAngle * Mth.DEG_TO_RAD;
            float cos = Mth.cos(angle), sin = Mth.sin(angle);
            float dx = delta.x * cos - delta.y * sin;
            float dy = delta.x * sin + delta.y * cos;

            // same response curve as the menu cursor, so the camera feels like the desktop pointer does
            double inst = Math.hypot(dx, dy) / dtSec;
            lookPadSpeed += (inst - lookPadSpeed) * (1.0 - Math.exp(-dtSec / CursorResponse.SPEED_SMOOTHING_SECONDS));
            double gain = tpSettings.lookResponse.gain(lookPadSpeed);

            double rawYaw = dx * 160.0 * tpSettings.lookSensitivity * aimMultiplier * gain;
            double rawPitch = dy * 160.0 * tpSettings.lookVerticalScale * tpSettings.lookSensitivity * aimMultiplier * gain;

            if (rawYaw != 0.0 || rawPitch != 0.0) {
                lookPadLastMoveNanos = now;
                lookPadSamples.addLast(new double[]{now, rawYaw, rawPitch});
            }
            while (!lookPadSamples.isEmpty() && now - (long) lookPadSamples.peekFirst()[0] > THROW_WINDOW_NANOS) {
                lookPadSamples.removeFirst();
            }

            if (stabilize) {
                // click edges: undo the squish that happened just before the click (only if the view was
                //    resting), then hold still briefly unless the thumb clearly keeps moving
                if (clickNow && !lookPadClickHeld) {
                    Vector2d squish = rewindableSquish(now);
                    if (squish != null) {
                        yawDeg -= squish.x;
                        pitchDeg -= squish.y;
                        // the undo is itself "applied" motion: keep history consistent
                        lookPadApplied.addLast(new double[]{now, -squish.x, -squish.y});
                    }
                    lookPadLockUntil = now + PRESS_LOCK_NANOS;
                    lookPadLockAccum.set(0);
                } else if (!clickNow && lookPadClickHeld) {
                    lookPadLockUntil = now + RELEASE_LOCK_NANOS;
                    lookPadLockAccum.set(0);
                }
                if (now < lookPadLockUntil) {
                    lookPadLockAccum.add(rawYaw, rawPitch);
                    if (lookPadLockAccum.length() > LOCK_BREAKOUT_DEG) {
                        rawYaw = lookPadLockAccum.x;
                        rawPitch = lookPadLockAccum.y;
                        lookPadLockUntil = 0;
                    } else {
                        rawYaw = 0;
                        rawPitch = 0;
                    }
                }
            }
            lookPadClickHeld = clickNow;

            // 1:1 displacement, lightly smoothed (total displacement is preserved exactly)
            lookPadPending.add(rawYaw, rawPitch);
            double alpha = 1.0 - Math.exp(-dtSec / LOOK_SMOOTH_SECONDS);
            double outYaw = lookPadPending.x * alpha;
            double outPitch = lookPadPending.y * alpha;
            lookPadPending.sub(outYaw, outPitch);
            yawDeg += outYaw;
            pitchDeg += outPitch;
            lookPadApplied.addLast(new double[]{now, outYaw, outPitch});
            while (!lookPadApplied.isEmpty() && now - (long) lookPadApplied.peekFirst()[0] > APPLIED_HISTORY_NANOS) {
                lookPadApplied.removeFirst();
            }
            lookPadWasTouching = true;
        } else {
            lookPadClickHeld = false;
            lookPadLockUntil = 0;
            lookPadSpeed = 0;
            lookPadApplied.clear();
            if (lookPadWasTouching) {
                lookPadWasTouching = false;
                // flush whatever the smoother still held so manual aim lands exactly where the thumb left it
                yawDeg += lookPadPending.x;
                pitchDeg += lookPadPending.y;
                lookPadPending.set(0);

                if (throwMode != TrackballMode.OFF && now - lookPadLastMoveNanos <= THROW_STALE_NANOS
                        && !lookPadSamples.isEmpty()) {
                    double sumYaw = 0, sumPitch = 0;
                    for (double[] sample : lookPadSamples) {
                        sumYaw += sample[1];
                        sumPitch += sample[2];
                    }
                    double span = Math.max((now - (long) lookPadSamples.peekFirst()[0]) / 1e9, 0.016);
                    double vYaw = sumYaw / span;
                    double vPitch = sumPitch / span;
                    double v0 = Math.hypot(vYaw, vPitch);
                    if (v0 >= THROW_MIN_SPEED) {
                        // distance grows with flick speed but is capped, so a throw only carries the turn a bit further.
                        // Duration is chosen so the glide starts at the release speed (no braking jolt) and then
                        // decelerates evenly to a stop.
                        // Glide starts at exactly the release speed. Vertical carries less so flicks stay level.
                        double dirYaw = vYaw / v0, dirPitch = vPitch / v0 * 0.5;
                        throwDirection.set(dirYaw, dirPitch);
                        throwSpeed = v0;
                        throwActiveMode = throwMode;
                    }
                }
                lookPadSamples.clear();
            }

            if (throwSpeed > 0) {
                // Friction dv/dt = -(a*v + b*v^2): every throw shares the same gentle exponential tail (a), and
                // fast flicks bleed off their extra speed early (b), so distance keeps growing with flick speed but
                // ever more slowly - no hard cap, no sudden stop. Integrated exactly, so it's frame-rate independent.
                double fa = 1.0 / throwTail(throwActiveMode);
                double fb = throwHighSpeedDrag(throwActiveMode);
                double v = throwSpeed;
                double decay = 1.0 - Math.exp(-fa * dtSec);
                double dist = Math.log1p(fb * v / fa * decay) / fb;
                double vNext = fa * v * (1.0 - decay) / (fa + fb * v * decay);
                yawDeg += throwDirection.x * dist;
                pitchDeg += throwDirection.y * dist;
                throwSpeed = vNext;
                throwing = true;
                if (throwSpeed < 3.0) { // imperceptibly slow: just stop, no remainder jump
                    stopThrow();
                }
            }
        }

        if (inputSettings.sensitivity.vLookInvert) {
            pitchDeg *= -1.0;
        }

        if (yawDeg == 0.0 && pitchDeg == 0.0) {
            return;
        }

        // Convert direct per-frame degree displacement to degrees-per-tick so LOOK_INPUT_MODIFIER
        // sees uniform units and multiplying back by deltaTime yields exact 1:1 displacement.
        impulse.x += yawDeg / deltaTime;
        impulse.y += pitchDeg / deltaTime;

        if (tpSettings.hapticFeedback) {
            if (throwing) {
                // light ticks while coasting; constant distance per tick so they space out as it slows
                throwHapticAccum += (float) Math.hypot(yawDeg, pitchDeg);
                if (throwHapticAccum >= 4f) {
                    throwHapticAccum %= 4f;
                    controller.steamHaptics().ifPresent(h -> h.playTrackpadTick(
                            SteamHapticReports.Output.TRACKPAD_RIGHT, 0.12f
                    ));
                }
            } else {
                trackpadLookHapticAccum += (float) Math.hypot(yawDeg, pitchDeg) / 160f / Math.max(tpSettings.lookSensitivity, 0.01f);
                if (trackpadLookHapticAccum >= 0.08f) {
                    trackpadLookHapticAccum %= 0.08f;
                    controller.steamHaptics().ifPresent(h -> h.playTrackpadTick(
                            SteamHapticReports.Output.TRACKPAD_RIGHT, 0.22f
                    ));
                }
            }
        }
    }

    /**
     * Camera displacement from the last ~100ms that should be undone because it was thumb squish:
     * only when the view had been resting before that, and only if it is small. Otherwise {@code null}.
     */
    private Vector2d rewindableSquish(long now) {
        double restYaw = 0, restPitch = 0, squishYaw = 0, squishPitch = 0;
        boolean restCovered = false;
        for (double[] e : lookPadApplied) {
            long age = now - (long) e[0];
            if (age <= SQUISH_WINDOW_NANOS) {
                squishYaw += e[1];
                squishPitch += e[2];
            } else if (age <= SQUISH_WINDOW_NANOS + REST_WINDOW_NANOS) {
                restYaw += Math.abs(e[1]);
                restPitch += Math.abs(e[2]);
                restCovered = true;
            }
        }
        // the thumb must have been on the pad and still before the press
        if (!restCovered || Math.hypot(restYaw, restPitch) > REST_MAX_DEG) return null;
        if (Math.hypot(squishYaw, squishPitch) > SQUISH_MAX_DEG) return null;
        if (squishYaw == 0 && squishPitch == 0) return null;
        return new Vector2d(squishYaw, squishPitch);
    }

    /** Time constant (s) of the glide's slow tail: how long a gentle throw keeps coasting. */
    private static double throwTail(TrackballMode mode) {
        return switch (mode) {
            case LOW -> 0.17;
            case MEDIUM -> 0.12;
            case HIGH -> 0.08;
            case OFF -> 0.01;
        };
    }

    /**
     * Extra drag at high speed (per degree). Throw distance is ln(1 + b*v0*tail)/b: roughly v0*tail for normal
     * flicks, growing only logarithmically for very hard ones (Medium: ~27 deg at 250 deg/s, ~81 deg at 1000,
     * ~128 deg at 2000).
     */
    private static double throwHighSpeedDrag(TrackballMode mode) {
        return switch (mode) {
            case LOW -> 0.006;
            case MEDIUM -> 0.009;
            case HIGH -> 0.014;
            case OFF -> 1.0;
        };
    }

    protected void handleRegularLook(InputComponent input, Vector2d impulse, boolean aiming, LocalPlayer player) {
        InputSettings settings = input.settings();

        // Live per-frame stick look input
        Vector2d regularImpulse = new Vector2d(
                ControlifyBindings.LOOK_RIGHT.on(controller).liveAnalogueNow()
                        - ControlifyBindings.LOOK_LEFT.on(controller).liveAnalogueNow(),
                ControlifyBindings.LOOK_DOWN.on(controller).liveAnalogueNow()
                        - ControlifyBindings.LOOK_UP.on(controller).liveAnalogueNow()
        );
        if (settings.sensitivity.vLookInvert) {
            regularImpulse.y *= -1;
        }

        if (!settings.sensitivity.isLCE) {
            // apply the easing on its length to preserve circularity
            regularImpulse = ControllerUtils.applyEasingToLength(
                    regularImpulse,
                    settings.sensitivity.lookInputCurve::apply
            );
        } else {
            // LCE uses a quadratic curve on each axis independently,
            // and its default turn speed was 7.5 degrees per tick at 100% sensitivity
            regularImpulse.x = regularImpulse.x * Math.abs(regularImpulse.x) * 0.75f;
            regularImpulse.y = regularImpulse.y * Math.abs(regularImpulse.y) * 0.75f;
        }

        if (settings.sensitivity.reduceAimingSensitivity && player.isUsingItem()) {
            float aimMultiplier = settings.sensitivity.isLCE
                    ? switch (player.getUseItem().getUseAnimation()) {
                        case BOW, CROSSBOW, SPEAR, SPYGLASS -> 0.15f;
                        default -> 1f;
                    }
                    : switch (player.getUseItem().getUseAnimation()) {
                        case BOW, CROSSBOW, SPEAR -> 0.6f;
                        case SPYGLASS -> 0.2f;
                        default -> 1f;
                    };
            regularImpulse.mul(aimMultiplier);
        }

        // 10 degrees per tick at 100% sensitivity
        regularImpulse.x *= settings.sensitivity.hLookSensitivity * 10f;
        regularImpulse.y *= settings.sensitivity.vLookSensitivity * 10f;

        impulse.add(regularImpulse);
    }

    protected void handleGyroLook(GyroComponent gyro, Vector2d impulse, boolean aiming, float deltaTime) {
        GyroSettings settings = gyro.settings();
        var gyroButton = ControlifyBindings.GYRO_BUTTON.on(controller);
        float buttonThreshold = controller.input().map(i -> i.settings().buttonActivationThreshold).orElse(0.5f);

        boolean aimingActive = settings.activeWhileAiming && aiming;
        boolean held = gyroButton.liveAnalogueNow() > buttonThreshold || isAnyGyroTouchActivatorTouched(settings);

        if (settings.buttonMode.equals(GyroButtonMode.ON) && (!held && !aimingActive)) {
            gyroInput.set(0);
        } else if (settings.buttonMode.equals(GyroButtonMode.INVERT) && (held && !aimingActive)) {
            gyroInput.set(0);
        } else if (settings.buttonMode.equals(GyroButtonMode.TOGGLE) && (!gyroToggledOn && !aimingActive)) {
            gyroInput.set(0);
        } else {
            if (settings.relativeMode)
                gyroInput.add(new GyroState(gyro.getState()).mul(0.1f * deltaTime));
            else
                gyroInput.set(gyro.getState());
        }

        // convert radians per second into degrees per tick
        GyroState thisInput = new GyroState(gyroInput)
                .mul(Mth.RAD_TO_DEG)
                .div(20)
                .mul(settings.lookSensitivity);

        impulse.y += -thisInput.pitch() * (settings.invertPitch ? -1 : 1);
        impulse.x += switch (settings.yawMode) {
            case YAW -> -thisInput.yaw();
            case ROLL -> -thisInput.roll();
            case BOTH -> -thisInput.yaw() - thisInput.roll();
        } * (settings.invertYaw ? -1 : 1);
    }

    private boolean isAnyGyroTouchActivatorTouched(GyroSettings settings) {
        if (settings.buttonMode == GyroButtonMode.TOGGLE || settings.touchActivators.isEmpty()) {
            return false;
        }
        CapSenseComponent capSense = controller.capSense().orElse(null);
        if (capSense == null) {
            return false;
        }
        for (var sensor : settings.touchActivators) {
            if (capSense.isTouched(sensor)) {
                return true;
            }
        }
        return false;
    }

    protected void handleFlickStick(LocalPlayer player) {
        float y = ControlifyBindings.LOOK_DOWN.on(controller).analogueNow()
                - ControlifyBindings.LOOK_UP.on(controller).analogueNow();
        float x = ControlifyBindings.LOOK_RIGHT.on(controller).analogueNow()
                - ControlifyBindings.LOOK_LEFT.on(controller).analogueNow();

        float flickAngle = Mth.wrapDegrees((float) Mth.atan2(y, x) * Mth.RAD_TO_DEG + 90f);

        if (!ControlifyBindings.LOOK_DOWN.on(controller).justPressed()
                && !ControlifyBindings.LOOK_UP.on(controller).justPressed()
                && !ControlifyBindings.LOOK_LEFT.on(controller).justPressed()
                && !ControlifyBindings.LOOK_RIGHT.on(controller).justPressed()
        ) {
            return;
        }

        if (flickAnimation != null && flickAnimation.isPlaying()) {
            flickAnimation.skipToEnd();
        }

        flickAnimation = Animation.of(8)
                .easing(EasingFunction.EASE_OUT_EXPO)
                .deltaConsumerD(angle -> player.turn(angle, 0), 0, flickAngle / 0.15)
                .play();
    }

    public void processPlayerLook(float deltaTime) {
        LocalPlayer player = minecraft.player;
        if (player == null || deltaTime <= 0f) {
            return;
        }

        boolean isController = ControllerPlayerMovement.shouldBeControllerInput();
        if (!isController || !canProcessLookInput()) {
            lookInputX = 0;
            lookInputY = 0;
            gyroInput.set(0);
            resetTrackball();
            aimAssist.reset();
            return;
        }

        boolean aiming = isAiming(player);

        Vector2d lookImpulse = new Vector2d();
        controller.gyro().ifPresent(gyro -> handleGyroLook(gyro, lookImpulse, aiming, deltaTime));
        handleTrackpadLook(lookImpulse, player, deltaTime);
        Vector2d nonStickImpulse = new Vector2d(lookImpulse);

        boolean flickStickEnabled = controller.gyro()
                .map(gyro -> gyro.settings().lookSensitivity > 0 && gyro.settings().flickStick)
                .orElse(false);
        Vector2d stickImpulse = new Vector2d();
        if (!flickStickEnabled) {
            controller.input().ifPresent(input -> handleRegularLook(input, stickImpulse, aiming, player));
        }

        // optional aim assist (slowdown + gentle tracking), applied to stick look by default
        float rawLookX = ControlifyBindings.LOOK_RIGHT.on(controller).liveAnalogueNow()
                - ControlifyBindings.LOOK_LEFT.on(controller).liveAnalogueNow();
        float rawLookY = ControlifyBindings.LOOK_DOWN.on(controller).liveAnalogueNow()
                - ControlifyBindings.LOOK_UP.on(controller).liveAnalogueNow();
        float rawMoveX = ControlifyBindings.WALK_RIGHT.on(controller).liveAnalogueNow()
                - ControlifyBindings.WALK_LEFT.on(controller).liveAnalogueNow();
        float rawMoveY = ControlifyBindings.WALK_BACKWARD.on(controller).liveAnalogueNow()
                - ControlifyBindings.WALK_FORWARD.on(controller).liveAnalogueNow();
        float stickMag = Math.min(1f, (float) Math.hypot(rawLookX, rawLookY));
        float moveMag = Math.min(1f, (float) Math.hypot(rawMoveX, rawMoveY));
        AimAssist.Result assist = aimAssist.update(
                controller.settings().aimAssist, player, stickMag, rawLookX, rawLookY, moveMag, deltaTime);
        stickImpulse.mul(assist.slowdown());
        var aimCfg = controller.settings().aimAssist.resolve();
        if (aimCfg != null && aimCfg.applyToGyroAndTrackpad()) {
            nonStickImpulse.mul(assist.slowdown());
        }
        lookImpulse.set(nonStickImpulse).add(stickImpulse);
        // Tracking is thumbstick-focused: it never steers while you're aiming with the trackpad or gyro
        // (or shortly after a pad stroke), unless "Apply to Gyro & Trackpad" is enabled.
        long nowNanos = System.nanoTime();
        boolean padTouching = controller.touchpad().map(tp -> {
            var pads = tp.touchpads();
            return pads.length > 0 && !(pads.length >= 2 ? pads[1] : pads[0]).liveFingersNow().isEmpty();
        }).orElse(false);
        if (nonStickImpulse.lengthSquared() > 1e-8 || padTouching) {
            lastPrecisionAimNanos = nowNanos;
        }
        boolean precisionAiming = nowNanos - lastPrecisionAimNanos < 400_000_000L;
        boolean allowNudge = aimCfg != null && (aimCfg.applyToGyroAndTrackpad() || !precisionAiming);
        if (allowNudge && (assist.nudgeYaw() != 0f || assist.nudgePitch() != 0f)) {
            player.turn(assist.nudgeYaw() / 0.15, assist.nudgePitch() / 0.15);
        }

        var modifier = new LookInputModifier(new Vector2f((float) lookImpulse.x, (float) lookImpulse.y), controller);
        ControlifyEvents.LOOK_INPUT_MODIFIER.invoke(modifier);
        lookImpulse.set(modifier.lookInput());

        lookInputX = lookImpulse.x;
        lookInputY = lookImpulse.y;
        wasAiming = aiming;

        if (lookInputX != 0.0 || lookInputY != 0.0) {
            double velX = lookInputX / 0.15 * deltaTime;
            double velY = lookInputY / 0.15 * deltaTime;
            //noinspection SuspiciousNameCombination
            player.turn(velX, velY);
            minecraft.getTutorial().onMouse(velX, velY);
        }
    }

    public boolean shouldShowPlayerList() {
        return this.shouldShowPlayerList;
    }

    public void preventFlyDrifting() {
        if (!controller.settings().generic.disableFlyDrifting || ServerPolicies.DISABLE_FLY_DRIFTING.get()) {
            return;
        }

        LocalPlayer player = minecraft.player;
        if (player != null && player.getAbilities().flying && !player.onGround()) {
            Vec3 motion = player.getDeltaMovement();
            double x = motion.x;
            double y = motion.y;
            double z = motion.z;

            //? if >=1.21.2 {
            boolean jumping = player.input.keyPresses.jump();
            boolean shiftKeyDown = player.input.keyPresses.shift();
            //?} else {
            /*boolean jumping = player.input.jumping;
            boolean shiftKeyDown = player.input.shiftKeyDown;
            *///?}

            if (!jumping)
                y = Math.min(y, 0);
            if (!shiftKeyDown)
                y = Math.max(y, 0);

            Vec2 moveVec = getMoveVec(player.input);
            if (moveVec.x == 0 && moveVec.y == 0) {
                x = 0;
                z = 0;
            }

            player.setDeltaMovement(x, y, z);
        }
    }

    private boolean isAiming(Player player) {
        return player.isUsingItem() && switch (player.getUseItem().getUseAnimation()) {
            case BOW, CROSSBOW, SPEAR, SPYGLASS -> true;
            default -> false;
        };
    }

    private boolean canProcessLookInput() {
        boolean mouseNotGrabbed = !minecraft.mouseHandler.isMouseGrabbed() && !controlify.config().getSettings().globalSettings().outOfFocusInput;
        boolean outOfFocus = !minecraft.isWindowActive() && !controlify.config().getSettings().globalSettings().outOfFocusInput;
        boolean screenVisible = minecraft.screen != null;
        boolean playerExists = minecraft.player != null;

        return !mouseNotGrabbed && !outOfFocus && !screenVisible && playerExists;
    }

    public static Vec2 getMoveVec(
            //? if >=1.21.2 {
            net.minecraft.client.player.ClientInput input
            //?} else {
            /*net.minecraft.client.player.Input input
            *///?}
    ) {
        //? if >=1.21.5 {
        return input.getMoveVector();
        //?} else {
        /*return new Vec2(input.leftImpulse, input.forwardImpulse);
        *///?}
    }
}
