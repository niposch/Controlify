package dev.isxander.controlify.driver.xinput;

import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.controller.battery.BatteryLevelComponent;
import dev.isxander.controlify.controller.battery.PowerState;
import dev.isxander.controlify.controller.impl.ControllerStateImpl;
import dev.isxander.controlify.controller.info.DriverNameComponent;
import dev.isxander.controlify.controller.info.GUIDComponent;
import dev.isxander.controlify.controller.info.UIDComponent;
import dev.isxander.controlify.controller.input.ControllerState;
import dev.isxander.controlify.controller.input.GamepadInputs;
import dev.isxander.controlify.controller.input.InputComponent;
import dev.isxander.controlify.controller.rumble.RumbleComponent;
import dev.isxander.controlify.driver.Driver;
import dev.isxander.controlify.rumble.RumbleState;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import static dev.isxander.controlify.utils.CUtil.negativeAxis;
import static dev.isxander.controlify.utils.CUtil.positiveAxis;

/**
 * Controlify {@link Driver} backed by {@link XInputBridgeClient} for a single Windows XInput slot (0..3).
 */
public class XInputBridgeDriver implements Driver {
    private static final int XINPUT_GAMEPAD_DPAD_UP = 0x0001;
    private static final int XINPUT_GAMEPAD_DPAD_DOWN = 0x0002;
    private static final int XINPUT_GAMEPAD_DPAD_LEFT = 0x0004;
    private static final int XINPUT_GAMEPAD_DPAD_RIGHT = 0x0008;
    private static final int XINPUT_GAMEPAD_START = 0x0010;
    private static final int XINPUT_GAMEPAD_BACK = 0x0020;
    private static final int XINPUT_GAMEPAD_LEFT_THUMB = 0x0040;
    private static final int XINPUT_GAMEPAD_RIGHT_THUMB = 0x0080;
    private static final int XINPUT_GAMEPAD_LEFT_SHOULDER = 0x0100;
    private static final int XINPUT_GAMEPAD_RIGHT_SHOULDER = 0x0200;
    private static final int XINPUT_GAMEPAD_GUIDE = 0x0400;
    private static final int XINPUT_GAMEPAD_A = 0x1000;
    private static final int XINPUT_GAMEPAD_B = 0x2000;
    private static final int XINPUT_GAMEPAD_X = 0x4000;
    private static final int XINPUT_GAMEPAD_Y = 0x8000;

    private final int slot;
    private final String guid;
    private final String uid;

    private InputComponent inputComponent;
    private RumbleComponent rumbleComponent;
    private BatteryLevelComponent batteryLevelComponent;

    public XInputBridgeDriver(int slot) {
        this.slot = slot;
        this.guid = "xinput-bridge-slot-" + slot;
        this.uid = UUID.nameUUIDFromBytes(("controlify:" + this.guid).getBytes(StandardCharsets.UTF_8))
                .toString()
                .replace("-", "");
    }

    @Override
    public void addComponents(ControllerEntity controller) {
        controller.setComponent(new DriverNameComponent("Xbox Controller (XInput #" + (slot + 1) + ")"));
        controller.setComponent(new GUIDComponent(this.guid));
        controller.setComponent(new UIDComponent(this.uid));
        controller.setComponent(this.batteryLevelComponent = new BatteryLevelComponent());
        this.batteryLevelComponent.setBatteryLevel(new PowerState.Unknown());
        controller.setComponent(this.rumbleComponent = new RumbleComponent());
        controller.setComponent(
                this.inputComponent = new InputComponent(
                        controller,
                        15,
                        10,
                        0,
                        true,
                        GamepadInputs.DEADZONE_GROUPS,
                        controller.info().type().mappingId()
                )
        );
    }

    @Override
    public void update(ControllerEntity controller, boolean outOfFocus) {
        this.inputComponent.pushState(readInputState());

        if (this.rumbleComponent != null) {
            Optional<RumbleState> rumbleOpt = this.rumbleComponent.consumeRumble();
            rumbleOpt.ifPresent(r -> XInputBridgeClient.setRumble(slot, r.strong(), r.weak()));
        }
    }

    @Override
    public void pollFrame(ControllerEntity controller, boolean outOfFocus) {
        this.inputComponent.pushFrameState(outOfFocus ? ControllerState.EMPTY : readInputState());
    }

    private ControllerStateImpl readInputState() {
        XInputBridgeClient.SlotState snap = XInputBridgeClient.getSlotState(slot);

        ControllerStateImpl state = new ControllerStateImpl();
        if (snap.connected()) {
            float lx = mapShortToFloat(snap.thumbLX());
            float ly = mapShortToFloat(snap.thumbLY());
            float rx = mapShortToFloat(snap.thumbRX());
            float ry = mapShortToFloat(snap.thumbRY());

            // Note: XInput uses +Y = UP and -Y = DOWN (opposite of SDL).
            state.setAxis(GamepadInputs.LEFT_STICK_AXIS_RIGHT, positiveAxis(lx));
            state.setAxis(GamepadInputs.LEFT_STICK_AXIS_LEFT, negativeAxis(lx));
            state.setAxis(GamepadInputs.LEFT_STICK_AXIS_UP, positiveAxis(ly));
            state.setAxis(GamepadInputs.LEFT_STICK_AXIS_DOWN, negativeAxis(ly));

            state.setAxis(GamepadInputs.RIGHT_STICK_AXIS_RIGHT, positiveAxis(rx));
            state.setAxis(GamepadInputs.RIGHT_STICK_AXIS_LEFT, negativeAxis(rx));
            state.setAxis(GamepadInputs.RIGHT_STICK_AXIS_UP, positiveAxis(ry));
            state.setAxis(GamepadInputs.RIGHT_STICK_AXIS_DOWN, negativeAxis(ry));

            state.setAxis(GamepadInputs.LEFT_TRIGGER_AXIS, snap.leftTrigger() / 255.0f);
            state.setAxis(GamepadInputs.RIGHT_TRIGGER_AXIS, snap.rightTrigger() / 255.0f);

            int b = snap.buttons();
            state.setButton(GamepadInputs.SOUTH_BUTTON, (b & XINPUT_GAMEPAD_A) != 0);
            state.setButton(GamepadInputs.EAST_BUTTON, (b & XINPUT_GAMEPAD_B) != 0);
            state.setButton(GamepadInputs.WEST_BUTTON, (b & XINPUT_GAMEPAD_X) != 0);
            state.setButton(GamepadInputs.NORTH_BUTTON, (b & XINPUT_GAMEPAD_Y) != 0);

            state.setButton(GamepadInputs.LEFT_SHOULDER_BUTTON, (b & XINPUT_GAMEPAD_LEFT_SHOULDER) != 0);
            state.setButton(GamepadInputs.RIGHT_SHOULDER_BUTTON, (b & XINPUT_GAMEPAD_RIGHT_SHOULDER) != 0);

            state.setButton(GamepadInputs.BACK_BUTTON, (b & XINPUT_GAMEPAD_BACK) != 0);
            state.setButton(GamepadInputs.START_BUTTON, (b & XINPUT_GAMEPAD_START) != 0);
            state.setButton(GamepadInputs.GUIDE_BUTTON, (b & XINPUT_GAMEPAD_GUIDE) != 0);

            state.setButton(GamepadInputs.DPAD_UP_BUTTON, (b & XINPUT_GAMEPAD_DPAD_UP) != 0);
            state.setButton(GamepadInputs.DPAD_DOWN_BUTTON, (b & XINPUT_GAMEPAD_DPAD_DOWN) != 0);
            state.setButton(GamepadInputs.DPAD_LEFT_BUTTON, (b & XINPUT_GAMEPAD_DPAD_LEFT) != 0);
            state.setButton(GamepadInputs.DPAD_RIGHT_BUTTON, (b & XINPUT_GAMEPAD_DPAD_RIGHT) != 0);

            state.setButton(GamepadInputs.LEFT_STICK_BUTTON, (b & XINPUT_GAMEPAD_LEFT_THUMB) != 0);
            state.setButton(GamepadInputs.RIGHT_STICK_BUTTON, (b & XINPUT_GAMEPAD_RIGHT_THUMB) != 0);
        }

        return state;
    }

    @Override
    public void close() {
        XInputBridgeClient.setRumble(slot, 0f, 0f);
    }

    private static float mapShortToFloat(short value) {
        return value < 0 ? value / 32768.0f : value / 32767.0f;
    }
}
