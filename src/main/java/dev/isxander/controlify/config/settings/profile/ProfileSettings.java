package dev.isxander.controlify.config.settings.profile;

import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.config.dto.profile.ProfileConfig;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

public class ProfileSettings {
    public final GenericControllerSettings generic;
    public final InputSettings input;
    public final RumbleSettings rumble;
    public final HDHapticSettings hdHaptic;
    public final GyroSettings gyro;
    public final BluetoothDeviceSettings bluetoothDevice;
    public final TouchpadSettings touchpad;
    public final AimAssistSettings aimAssist;

    public ProfileSettings(
            GenericControllerSettings generic,
            InputSettings input,
            RumbleSettings rumble,
            HDHapticSettings hdHaptic,
            GyroSettings gyro,
            BluetoothDeviceSettings bluetoothDevice,
            TouchpadSettings touchpad,
            AimAssistSettings aimAssist
    ) {
        this.generic = generic;
        this.input = input;
        this.rumble = rumble;
        this.hdHaptic = hdHaptic;
        this.gyro = gyro;
        this.bluetoothDevice = bluetoothDevice;
        this.touchpad = touchpad;
        this.aimAssist = aimAssist;
    }

    public static ProfileSettings fromDTO(ProfileConfig dto) {
        return new ProfileSettings(
                GenericControllerSettings.fromDTO(dto.generic()),
                InputSettings.fromDTO(dto.input()),
                RumbleSettings.fromDTO(dto.rumble()),
                HDHapticSettings.fromDTO(dto.hdHaptic()),
                GyroSettings.fromDTO(dto.gyro()),
                BluetoothDeviceSettings.fromDTO(dto.bluetoothDevice()),
                TouchpadSettings.fromDTO(dto.touchpad()),
                AimAssistSettings.fromDTO(dto.aimAssist())
        );
    }

    public ProfileConfig toDTO() {
        return new ProfileConfig(
                generic.toDTO(),
                input.toDTO(),
                rumble.toDTO(),
                hdHaptic.toDTO(),
                gyro.toDTO(),
                bluetoothDevice.toDTO(),
                touchpad.toDTO(),
                aimAssist.toDTO()
        );
    }

    public static ProfileSettings createDefault(@Nullable Identifier controllerType) {
        var dto = Controlify.instance()
                .defaultConfigManager()
                .getDefaultForNamespace(controllerType);
        return ProfileSettings.fromDTO(dto);
    }
}
