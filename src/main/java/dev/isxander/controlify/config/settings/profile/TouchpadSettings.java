package dev.isxander.controlify.config.settings.profile;

import dev.isxander.controlify.config.dto.profile.TouchpadConfig;
import dev.isxander.controlify.controller.touchpad.CursorResponse;
import dev.isxander.controlify.controller.touchpad.TrackballMode;

public class TouchpadSettings {
    public boolean virtualMouseEnabled;
    public float virtualMouseSensitivity;
    public boolean scrollEnabled;
    public float scrollSensitivity;
    public boolean lookEnabled;
    public float lookSensitivity;
    public boolean hapticFeedback;
    public TrackballMode trackballMode;
    public float lookVerticalScale;
    /** Thumb-arc compensation in degrees (positive rotates swipes clockwise). */
    public float thumbAngle;
    public CursorResponse cursorResponse;
    public boolean clickStabilization;
    public boolean snapToItemSlots;
    public CursorResponse lookResponse;

    public TouchpadSettings(
            boolean virtualMouseEnabled,
            float virtualMouseSensitivity,
            boolean scrollEnabled,
            float scrollSensitivity,
            boolean lookEnabled,
            float lookSensitivity,
            boolean hapticFeedback,
            TrackballMode trackballMode,
            float lookVerticalScale,
            float thumbAngle,
            CursorResponse cursorResponse,
            boolean clickStabilization,
            boolean snapToItemSlots,
            CursorResponse lookResponse
    ) {
        this.virtualMouseEnabled = virtualMouseEnabled;
        this.virtualMouseSensitivity = virtualMouseSensitivity;
        this.scrollEnabled = scrollEnabled;
        this.scrollSensitivity = scrollSensitivity;
        this.lookEnabled = lookEnabled;
        this.lookSensitivity = lookSensitivity;
        this.hapticFeedback = hapticFeedback;
        this.trackballMode = trackballMode;
        this.lookVerticalScale = lookVerticalScale;
        this.thumbAngle = thumbAngle;
        this.cursorResponse = cursorResponse;
        this.clickStabilization = clickStabilization;
        this.snapToItemSlots = snapToItemSlots;
        this.lookResponse = lookResponse;
    }

    public static TouchpadSettings fromDTO(TouchpadConfig dto) {
        return new TouchpadSettings(
                dto.virtualMouseEnabled(),
                dto.virtualMouseSensitivity(),
                dto.scrollEnabled(),
                dto.scrollSensitivity(),
                dto.lookEnabled(),
                dto.lookSensitivity(),
                dto.hapticFeedback(),
                dto.trackballMode(),
                dto.lookVerticalScale(),
                dto.thumbAngle(),
                dto.cursorResponse(),
                dto.clickStabilization(),
                dto.snapToItemSlots(),
                dto.lookResponse()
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
                hapticFeedback,
                trackballMode,
                lookVerticalScale,
                thumbAngle,
                cursorResponse,
                clickStabilization,
                snapToItemSlots,
                lookResponse
        );
    }
}
