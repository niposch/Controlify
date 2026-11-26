package dev.isxander.controlify.config.settings.profile;

import dev.isxander.controlify.config.dto.profile.GyroConfig;
import dev.isxander.controlify.controller.gyro.GyroButtonMode;
import dev.isxander.controlify.controller.gyro.GyroYawMode;
import net.minecraft.resources.Identifier;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class GyroSettings {
    public float lookSensitivity;
    public boolean relativeMode;
    public boolean invertPitch;
    public boolean invertYaw;
    public GyroButtonMode buttonMode;
    public GyroYawMode yawMode;
    public boolean flickStick;
    public boolean activeWhileAiming;
    public Set<Identifier> touchActivators;

    public GyroSettings(
            float lookSensitivity,
            boolean relativeMode,
            boolean invertPitch,
            boolean invertYaw,
            GyroButtonMode buttonMode,
            GyroYawMode yawMode,
            boolean flickStick,
            boolean activeWhileAiming,
            Set<Identifier> touchActivators
    ) {
        this.lookSensitivity = lookSensitivity;
        this.relativeMode = relativeMode;
        this.invertPitch = invertPitch;
        this.invertYaw = invertYaw;
        this.buttonMode = buttonMode;
        this.yawMode = yawMode;
        this.flickStick = flickStick;
        this.activeWhileAiming = activeWhileAiming;
        this.touchActivators = new LinkedHashSet<>(touchActivators);
    }

    public static GyroSettings fromDTO(GyroConfig dto) {
        return new GyroSettings(
                dto.lookSensitivity(),
                dto.relativeMode(),
                dto.invertPitch(),
                dto.invertYaw(),
                dto.buttonMode(),
                dto.yawMode(),
                dto.flickStick(),
                dto.activeWhileAiming(),
                new LinkedHashSet<>(dto.touchActivators())
        );
    }

    public GyroConfig toDTO() {
        return new GyroConfig(
                lookSensitivity,
                relativeMode,
                invertPitch,
                invertYaw,
                buttonMode,
                yawMode,
                flickStick,
                activeWhileAiming,
                List.copyOf(touchActivators)
        );
    }
}
