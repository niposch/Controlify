package dev.isxander.controlify.driver.sdl;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.ByteByReference;
import com.sun.jna.ptr.FloatByReference;
import com.sun.jna.ptr.IntByReference;
import dev.isxander.controlify.controller.capsense.CapSenseComponent;
import dev.isxander.controlify.controller.id.ControllerType;
import dev.isxander.controlify.controller.touchpad.TouchpadComponent;
import dev.isxander.controlify.controller.gyro.GyroComponent;
import dev.isxander.controlify.controller.gyro.GyroStateC;
import dev.isxander.controlify.controller.input.ControllerState;
import dev.isxander.controlify.controller.input.GamepadInputs;
import dev.isxander.controlify.controller.gyro.GyroState;
import dev.isxander.controlify.controller.*;
import dev.isxander.controlify.controller.impl.ControllerStateImpl;
import dev.isxander.controlify.controller.input.InputComponent;
import dev.isxander.controlify.controller.touchpad.Touchpads;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.utils.log.ControlifyLogger;
import dev.isxander.sdl3java.api.gamepad.SDL_Gamepad;
import dev.isxander.sdl3java.api.joystick.SDL_JoystickGUID;
import dev.isxander.sdl3java.api.joystick.SDL_JoystickID;
import dev.isxander.sdl3java.api.properties.SDL_PropertiesID;
import dev.isxander.sdl3java.api.sensor.SDL_SensorType;
import net.minecraft.resources.Identifier;
import org.joml.Vector2f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static dev.isxander.controlify.utils.CUtil.*;
import static dev.isxander.sdl3java.api.error.SdlError.*;
import static dev.isxander.sdl3java.api.gamepad.SDL_GamepadAxis.*;
import static dev.isxander.sdl3java.api.gamepad.SDL_GamepadButton.*;
import static dev.isxander.sdl3java.api.gamepad.SdlGamepad.*;
import static dev.isxander.sdl3java.api.sensor.SDL_SensorType.*;

public class SDL3GamepadDriver extends SDLCommonDriver<SDL_Gamepad> {
    
    private InputComponent inputComponent;
    private GyroComponent gyroComponent;
    private TouchpadComponent touchpadComponent;
    private CapSenseComponent capSenseComponent;

    private final boolean isGryoSupported;
    private final boolean isAccelSupported;

    private final int numTouchpads;
    private final Set<Identifier> supportedCapSensors;
    private final int[] supportedHardwareCapSenseIndices;

    // Reusable native scratch buffers to avoid per-frame allocations during high-FPS polling
    private final Memory sensorBuffer;
    private final float[] sensorScratch = new float[3];
    private final ByteByReference fingerStateRef = new ByteByReference();
    private final FloatByReference fingerXRef = new FloatByReference();
    private final FloatByReference fingerYRef = new FloatByReference();
    private final FloatByReference fingerPressureRef = new FloatByReference();
    /** Sticky latch for dual-touchpad click routing: bit 0 = left pad (TOUCHPAD_1), bit 1 = right pad (TOUCHPAD_2). */
    private int latchedTouchpadClickMask = 0;

    public SDL3GamepadDriver(SDL_Gamepad ptrController, SDL_JoystickID jid, ControllerType type, ControlifyLogger logger) {
        super(ptrController, jid, type, logger);

        this.isGryoSupported = SDL_GamepadHasSensor(ptrController, SDL_SensorType.SDL_SENSOR_GYRO);
        this.isAccelSupported = SDL_GamepadHasSensor(ptrController, SDL_SensorType.SDL_SENSOR_ACCEL);
        this.sensorBuffer = (this.isGryoSupported || this.isAccelSupported) ? new Memory(3L * Float.BYTES) : null;
        this.numTouchpads = SDL_GetNumGamepadTouchpads(ptrController);

        if (this.isGryoSupported) {
            SDL_SetGamepadSensorEnabled(ptrController, SDL_SensorType.SDL_SENSOR_GYRO, true);
        }
        if (this.isAccelSupported) {
            SDL_SetGamepadSensorEnabled(ptrController, SDL_SensorType.SDL_SENSOR_ACCEL, true);
        }

        Set<Identifier> capSensors = new LinkedHashSet<>();
        List<Integer> hwCapSense = new ArrayList<>();
        if (SDL3Extra.hasCapSenseSupport()) {
            for (int i = 0; i < SDL3Extra.SDL_GAMEPAD_CAPSENSE_COUNT; i++) {
                Identifier sensorId = capSenseIdForIndex(i);
                if (sensorId != null && SDL3Extra.SDL_GamepadHasCapSense(ptrController, i)) {
                    capSensors.add(sensorId);
                    hwCapSense.add(i);
                }
            }
        }
        for (int i = 0; i < this.numTouchpads; i++) {
            capSensors.add(GamepadInputs.touchpadCapSense(i));
        }
        this.supportedCapSensors = Set.copyOf(capSensors);
        this.supportedHardwareCapSenseIndices = hwCapSense.stream().mapToInt(Integer::intValue).toArray();

        logger.log(
                "SDL3 Gamepad capabilities: touchpads={}, gyro={}, accel={}, capsense={}, rumble={}",
                this.numTouchpads, this.isGryoSupported, this.isAccelSupported, this.supportedCapSensors, this.isRumbleSupported
        );
    }

    private static Identifier capSenseIdForIndex(int index) {
        return switch (index) {
            case SDL3Extra.SDL_GAMEPAD_CAPSENSE_LEFT_STICK -> GamepadInputs.LEFT_STICK_CAPSENSE;
            case SDL3Extra.SDL_GAMEPAD_CAPSENSE_RIGHT_STICK -> GamepadInputs.RIGHT_STICK_CAPSENSE;
            case SDL3Extra.SDL_GAMEPAD_CAPSENSE_LEFT_GRIP -> GamepadInputs.LEFT_GRIP_CAPSENSE;
            case SDL3Extra.SDL_GAMEPAD_CAPSENSE_RIGHT_GRIP -> GamepadInputs.RIGHT_GRIP_CAPSENSE;
            default -> null;
        };
    }

    @Override
    public void addComponents(ControllerEntity controller) {
        super.addComponents(controller);

        controller.setComponent(
                this.inputComponent = new InputComponent(
                        controller,
                        21,
                        10,
                        0,
                        true,
                        GamepadInputs.DEADZONE_GROUPS,
                        controller.info().type().mappingId()
                )
        );

        if (this.isGryoSupported) {
            controller.setComponent(this.gyroComponent = new GyroComponent());
        }

        if (!this.supportedCapSensors.isEmpty()) {
            controller.setComponent(this.capSenseComponent = new CapSenseComponent(this.supportedCapSensors));
        }

        if (this.numTouchpads > 0) {
            controller.setComponent(this.touchpadComponent = new TouchpadComponent(
                    new Touchpads(
                            IntStream.range(0, numTouchpads)
                                .mapToObj(i ->
                                        new Touchpads.Touchpad(
                                                SDL_GetNumGamepadTouchpadFingers(ptrController, i)
                                        )
                                ).toArray(Touchpads.Touchpad[]::new)
                    )
            ));
        }
    }

    @Override
    public void update(ControllerEntity controller, boolean outOfFocus) {
        super.update(controller, outOfFocus);

        // Update touchpad fingers first so dual-pad click routing knows which pad is touched/pressed
        this.updateTouchpad();
        this.updateInput(false);
        this.updateGyro();
        this.updateCapSense(false);
    }

    @Override
    public void pollFrame(ControllerEntity controller, boolean outOfFocus) {
        if (ptrController == null) {
            return;
        }
        if (outOfFocus) {
            this.latchedTouchpadClickMask = 0;
            this.inputComponent.pushFrameState(ControllerState.EMPTY);
            if (this.gyroComponent != null) {
                this.gyroComponent.setFrameState(GyroStateC.ZERO);
            }
            if (this.touchpadComponent != null) {
                for (Touchpads.Touchpad pad : this.touchpadComponent.touchpads()) {
                    pad.pushFrameFingers(List.of());
                }
            }
            return;
        }

        // Update live touchpad fingers first so dual-pad click routing has fresh touch/pressure data
        this.updateTouchpadFrame();
        this.inputComponent.pushFrameState(readInputState(true));
        this.updateGyroFrame();
        this.updateCapSense(true);
    }

    @Override
    public void close() {
        try {
            super.close();
        } finally {
            if (this.sensorBuffer != null) {
                this.sensorBuffer.close();
            }
        }
    }

    private void updateInput(boolean useLiveTouchpad) {
        this.inputComponent.pushState(readInputState(useLiveTouchpad));
    }

    private ControllerStateImpl readInputState(boolean useLiveTouchpad) {
        ControllerStateImpl state = new ControllerStateImpl();
        // Axis values are in the range [-32768, 32767] (short)
        // https://wiki.libsdl.org/SDL3/SDL_GameControllerGetAxis
        float leftX = mapShortToFloat(SDL_GetGamepadAxis(ptrController, SDL_GAMEPAD_AXIS_LEFTX));
        float leftY = mapShortToFloat(SDL_GetGamepadAxis(ptrController, SDL_GAMEPAD_AXIS_LEFTY));
        float rightX = mapShortToFloat(SDL_GetGamepadAxis(ptrController, SDL_GAMEPAD_AXIS_RIGHTX));
        float rightY = mapShortToFloat(SDL_GetGamepadAxis(ptrController, SDL_GAMEPAD_AXIS_RIGHTY));

        state.setAxis(GamepadInputs.LEFT_STICK_AXIS_RIGHT, positiveAxis(leftX));
        state.setAxis(GamepadInputs.LEFT_STICK_AXIS_LEFT, negativeAxis(leftX));
        state.setAxis(GamepadInputs.LEFT_STICK_AXIS_UP, negativeAxis(leftY));
        state.setAxis(GamepadInputs.LEFT_STICK_AXIS_DOWN, positiveAxis(leftY));

        state.setAxis(GamepadInputs.RIGHT_STICK_AXIS_RIGHT, positiveAxis(rightX));
        state.setAxis(GamepadInputs.RIGHT_STICK_AXIS_LEFT, negativeAxis(rightX));
        state.setAxis(GamepadInputs.RIGHT_STICK_AXIS_UP, negativeAxis(rightY));
        state.setAxis(GamepadInputs.RIGHT_STICK_AXIS_DOWN, positiveAxis(rightY));

        // Triggers are in the range [0, 32767] (thanks SDL!)
        state.setAxis(GamepadInputs.LEFT_TRIGGER_AXIS, mapShortToFloat(SDL_GetGamepadAxis(ptrController, SDL_GAMEPAD_AXIS_LEFT_TRIGGER)));
        state.setAxis(GamepadInputs.RIGHT_TRIGGER_AXIS, mapShortToFloat(SDL_GetGamepadAxis(ptrController, SDL_GAMEPAD_AXIS_RIGHT_TRIGGER)));

        state.setButton(GamepadInputs.SOUTH_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_SOUTH));
        state.setButton(GamepadInputs.EAST_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_EAST));
        state.setButton(GamepadInputs.WEST_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_WEST));
        state.setButton(GamepadInputs.NORTH_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_NORTH));

        state.setButton(GamepadInputs.LEFT_SHOULDER_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_LEFT_SHOULDER));
        state.setButton(GamepadInputs.RIGHT_SHOULDER_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER));

        state.setButton(GamepadInputs.BACK_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_BACK));
        state.setButton(GamepadInputs.START_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_START));
        state.setButton(GamepadInputs.GUIDE_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_GUIDE));

        state.setButton(GamepadInputs.DPAD_UP_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_DPAD_UP));
        state.setButton(GamepadInputs.DPAD_DOWN_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_DPAD_DOWN));
        state.setButton(GamepadInputs.DPAD_LEFT_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_DPAD_LEFT));
        state.setButton(GamepadInputs.DPAD_RIGHT_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_DPAD_RIGHT));

        state.setButton(GamepadInputs.LEFT_STICK_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_LEFT_STICK));
        state.setButton(GamepadInputs.RIGHT_STICK_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_RIGHT_STICK));

        // Additional inputs
        state.setButton(GamepadInputs.MISC_1_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_MISC1));
        state.setButton(GamepadInputs.MISC_2_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_MISC2));
        state.setButton(GamepadInputs.MISC_3_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_MISC3));
        state.setButton(GamepadInputs.MISC_4_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_MISC4));
        state.setButton(GamepadInputs.MISC_5_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_MISC5));
        state.setButton(GamepadInputs.MISC_6_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_MISC6));

        state.setButton(GamepadInputs.LEFT_PADDLE_1_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_LEFT_PADDLE1));
        state.setButton(GamepadInputs.LEFT_PADDLE_2_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_LEFT_PADDLE2));
        state.setButton(GamepadInputs.RIGHT_PADDLE_1_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_RIGHT_PADDLE1));
        state.setButton(GamepadInputs.RIGHT_PADDLE_2_BUTTON, SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_RIGHT_PADDLE2));

        boolean rawTouchpadClick = SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_TOUCHPAD)
                || (this.isSteamTriton() && SDL_GetGamepadButton(ptrController, SDL_GAMEPAD_BUTTON_MISC2));
        if (this.numTouchpads >= 2 && this.touchpadComponent != null) {
            // Dual-trackpad controllers (Steam Controller 2nd Gen, Steam Deck): route the unified SDL
            // touchpad click to TOUCHPAD_1 (left pad) or TOUCHPAD_2 (right pad) by active touch/pressure,
            // latching the chosen side until release so lifting the opposite thumb never flips sides.
            if (!rawTouchpadClick) {
                this.latchedTouchpadClickMask = 0;
            } else if (this.latchedTouchpadClickMask == 0) {
                Touchpads.Touchpad[] pads = this.touchpadComponent.touchpads();
                List<Touchpads.Finger> leftFingers = useLiveTouchpad ? pads[0].liveFingersNow() : pads[0].fingersNow();
                List<Touchpads.Finger> rightFingers = useLiveTouchpad ? pads[1].liveFingersNow() : pads[1].fingersNow();
                boolean leftTouch = !leftFingers.isEmpty();
                boolean rightTouch = !rightFingers.isEmpty();
                if (leftTouch && !rightTouch) {
                    this.latchedTouchpadClickMask = 1;
                } else if (rightTouch && !leftTouch) {
                    this.latchedTouchpadClickMask = 2;
                } else if (leftTouch) {
                    float leftPressure = leftFingers.get(0).pressure();
                    float rightPressure = rightFingers.get(0).pressure();
                    this.latchedTouchpadClickMask = leftPressure > rightPressure ? 1 : 2;
                } else {
                    this.latchedTouchpadClickMask = 2;
                }
            }
            state.setButton(GamepadInputs.TOUCHPAD_1_BUTTON, (this.latchedTouchpadClickMask & 1) != 0);
            state.setButton(GamepadInputs.TOUCHPAD_2_BUTTON, (this.latchedTouchpadClickMask & 2) != 0);
        } else {
            state.setButton(GamepadInputs.TOUCHPAD_1_BUTTON, rawTouchpadClick);
            state.setButton(GamepadInputs.TOUCHPAD_2_BUTTON, false);
        }

        return state;
    }

    private void updateGyro() {
        if (!isGryoSupported || sensorBuffer == null) return;

        if (isAccelSupported) {
            if (SDL_GetGamepadSensorData(ptrController, SDL_SENSOR_ACCEL, sensorBuffer, 3)) {
                sensorBuffer.read(0, sensorScratch, 0, 3);
                this.gyroComponent.updateAccel(sensorScratch[0], sensorScratch[1], sensorScratch[2]);
            }
        }

        if (SDL_GetGamepadSensorData(ptrController, SDL_SENSOR_GYRO, sensorBuffer, 3)) {
            sensorBuffer.read(0, sensorScratch, 0, 3);
            this.gyroComponent.setState(
                    new GyroState(sensorScratch[0], sensorScratch[1], sensorScratch[2])
            );
        } else {
            CUtil.LOGGER.error("Could not get gyro data: {}", SDL_GetError());
        }
    }

    private void updateGyroFrame() {
        if (!isGryoSupported || sensorBuffer == null) return;

        if (SDL_GetGamepadSensorData(ptrController, SDL_SENSOR_GYRO, sensorBuffer, 3)) {
            sensorBuffer.read(0, sensorScratch, 0, 3);
            this.gyroComponent.setFrameState(
                    new GyroState(sensorScratch[0], sensorScratch[1], sensorScratch[2])
            );
        }
    }

    private void updateCapSense(boolean useLiveTouchpad) {
        if (this.capSenseComponent == null) return;

        Set<Identifier> touched = new HashSet<>();
        for (int idx : this.supportedHardwareCapSenseIndices) {
            if (SDL3Extra.SDL_GetGamepadCapSense(ptrController, idx)) {
                Identifier id = capSenseIdForIndex(idx);
                if (id != null) {
                    touched.add(id);
                }
            }
        }
        if (this.touchpadComponent != null) {
            Touchpads.Touchpad[] pads = this.touchpadComponent.touchpads();
            for (int i = 0; i < pads.length; i++) {
                List<Touchpads.Finger> activeFingers = useLiveTouchpad ? pads[i].liveFingersNow() : pads[i].fingersNow();
                if (!activeFingers.isEmpty()) {
                    touched.add(GamepadInputs.touchpadCapSense(i));
                }
            }
        }
        this.capSenseComponent.updateTouched(touched);
    }

    private void updateTouchpad() {
        if (numTouchpads < 1) return;

        for (int touchpadIdx = 0; touchpadIdx < numTouchpads; touchpadIdx++) {
            Touchpads.Touchpad touchpad = this.touchpadComponent.touchpads()[touchpadIdx];
            touchpad.pushFingers(readTouchpadFingers(touchpadIdx, touchpad.maxFingers()));
        }
    }

    private void updateTouchpadFrame() {
        if (numTouchpads < 1) return;

        for (int touchpadIdx = 0; touchpadIdx < numTouchpads; touchpadIdx++) {
            Touchpads.Touchpad touchpad = this.touchpadComponent.touchpads()[touchpadIdx];
            touchpad.pushFrameFingers(readTouchpadFingers(touchpadIdx, touchpad.maxFingers()));
        }
    }

    private List<Touchpads.Finger> readTouchpadFingers(int touchpadIdx, int maxFingers) {
        List<Touchpads.Finger> fingers = new ArrayList<>(maxFingers);
        for (int fingerIdx = 0; fingerIdx < maxFingers; fingerIdx++) {
            if (!SDL3Extra.SDL_GetGamepadTouchpadFinger(ptrController, touchpadIdx, fingerIdx, fingerStateRef, fingerXRef, fingerYRef, fingerPressureRef)) {
                CUtil.LOGGER.error("Failed to fetch touchpad finger: {}", SDL_GetError());
            } else if (fingerStateRef.getValue() != 0) {
                fingers.add(
                        new Touchpads.Finger(
                                fingerIdx,
                                // SDL already returns the correct range for touchpad position and pressure
                                new Vector2f(fingerXRef.getValue(), fingerYRef.getValue()),
                                fingerPressureRef.getValue()
                        )
                );
            }
        }
        return fingers;
    }

    @Override
    protected SDL_PropertiesID SDL_GetControllerProperties(SDL_Gamepad ptrController) {
        return SDL_GetGamepadProperties(ptrController);
    }

    @Override
    protected String SDL_GetControllerName(SDL_Gamepad ptrController) {
        return SDL_GetGamepadName(ptrController);
    }

    @Override
    protected SDL_JoystickGUID SDL_GetControllerGUIDForID(SDL_JoystickID jid) {
        return SDL_GetGamepadGUIDForID(jid);
    }

    @Override
    protected String SDL_GetControllerSerial(SDL_Gamepad ptrController) {
        return SDL_GetGamepadSerial(ptrController);
    }

    @Override
    protected short SDL_GetControllerVendor(SDL_Gamepad ptrController) {
        return (short) SDL_GetGamepadVendor(ptrController);
    }

    @Override
    protected short SDL_GetControllerProduct(SDL_Gamepad ptrController) {
        return (short) SDL_GetGamepadProduct(ptrController);
    }

    @Override
    protected int SDL_GetControllerConnectionState(SDL_Gamepad ptrController) {
        return SDL_GetGamepadConnectionState(ptrController);
    }

    @Override
    protected boolean SDL_CloseController(SDL_Gamepad ptrController) {
        return SDL_CloseGamepad(ptrController);
    }

    @Override
    protected boolean SDL_RumbleController(SDL_Gamepad ptrController, float strong, float weak, int durationMs) {
        return SDL3Extra.SDL_RumbleGamepad(ptrController, (short) (strong * 0xFFFF), (short) (weak * 0xFFFF), durationMs);
    }

    @Override
    protected boolean SDL_RumbleControllerTriggers(SDL_Gamepad ptrController, float left, float right, int durationMs) {
        return SDL3Extra.SDL_RumbleGamepadTriggers(ptrController, (short) (left * 0xFFFF), (short) (right * 0xFFFF), durationMs);
    }

    @Override
    protected int SDL_GetControllerPowerInfo(SDL_Gamepad ptrController, IntByReference percent) {
        return SDL_GetGamepadPowerInfo(ptrController, percent);
    }

    @Override
    protected boolean SDL_SendControllerEffect(SDL_Gamepad ptrController, Pointer effect, int size) {
        return SDL3Extra.SDL_SendGamepadEffect(ptrController, effect, size);
    }

    @Override
    protected boolean SDL_SetControllerLED(SDL_Gamepad ptrController, byte red, byte green, byte blue) {
        return SDL_SetGamepadLED(ptrController, red, green, blue);
    }
}
