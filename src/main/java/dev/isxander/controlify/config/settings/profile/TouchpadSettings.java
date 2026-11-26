package dev.isxander.controlify.config.settings.profile;

import dev.isxander.controlify.config.dto.profile.TouchpadConfig;

public class TouchpadSettings {
    public boolean virtualMouseEnabled;
    public float virtualMouseSensitivity;
    public boolean scrollEnabled;
    public float scrollSensitivity;
    public boolean lookEnabled;
    public float lookSensitivity;
    public boolean hapticFeedback;

    public TouchpadSettings(
            boolean virtualMouseEnabled,
            float virtualMouseSensitivity,
            boolean scrollEnabled,
            float scrollSensitivity,
            boolean lookEnabled,
            float lookSensitivity,
            boolean hapticFeedback
    ) {
        this.virtualMouseEnabled = virtualMouseEnabled;
        this.virtualMouseSensitivity = virtualMouseSensitivity;
        this.scrollEnabled = scrollEnabled;
        this.scrollSensitivity = scrollSensitivity;
        this.lookEnabled = lookEnabled;
        this.lookSensitivity = lookSensitivity;
        this.hapticFeedback = hapticFeedback;
    }

    public static TouchpadSettings fromDTO(TouchpadConfig dto) {
        return new TouchpadSettings(
                dto.virtualMouseEnabled(),
                dto.virtualMouseSensitivity(),
                dto.scrollEnabled(),
                dto.scrollSensitivity(),
                dto.lookEnabled(),
                dto.lookSensitivity(),
                dto.hapticFeedback()
        );
    }

    public TouchpadConfig toDTO() {
        return new TouchpadConfig(
                virtualMouseEnabled,
                virtualMouseSensitivity,
                scrollEnabled,
                scrollSensitivity,
                lookEnabled,
                lookSensitivity,
                hapticFeedback
        );
    }
}
