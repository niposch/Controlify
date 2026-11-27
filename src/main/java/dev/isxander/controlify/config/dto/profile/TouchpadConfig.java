package dev.isxander.controlify.config.dto.profile;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.isxander.controlify.controller.touchpad.CursorResponse;
import dev.isxander.controlify.controller.touchpad.TrackballMode;

public record TouchpadConfig(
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
    public static final TouchpadConfig DEFAULT = new TouchpadConfig(
            true,
            1.0f,
            true,
            1.0f,
            true,
            1.0f,
            true,
            TrackballMode.MEDIUM,
            0.55f,
            0.0f,
            CursorResponse.PRECISION,
            true,
            true,
            CursorResponse.PRECISION
    );

    public static final Codec<TouchpadConfig> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.BOOL.optionalFieldOf("virtual_mouse_enabled", DEFAULT.virtualMouseEnabled).forGetter(TouchpadConfig::virtualMouseEnabled),
            Codec.FLOAT.optionalFieldOf("virtual_mouse_sensitivity", DEFAULT.virtualMouseSensitivity).forGetter(TouchpadConfig::virtualMouseSensitivity),
            Codec.BOOL.optionalFieldOf("scroll_enabled", DEFAULT.scrollEnabled).forGetter(TouchpadConfig::scrollEnabled),
            Codec.FLOAT.optionalFieldOf("scroll_sensitivity", DEFAULT.scrollSensitivity).forGetter(TouchpadConfig::scrollSensitivity),
            Codec.BOOL.optionalFieldOf("look_enabled", DEFAULT.lookEnabled).forGetter(TouchpadConfig::lookEnabled),
            Codec.FLOAT.optionalFieldOf("look_sensitivity", DEFAULT.lookSensitivity).forGetter(TouchpadConfig::lookSensitivity),
            Codec.BOOL.optionalFieldOf("haptic_feedback", DEFAULT.hapticFeedback).forGetter(TouchpadConfig::hapticFeedback),
            TrackballMode.CODEC.optionalFieldOf("trackball_mode", DEFAULT.trackballMode).forGetter(TouchpadConfig::trackballMode),
            Codec.FLOAT.optionalFieldOf("look_vertical_scale", DEFAULT.lookVerticalScale).forGetter(TouchpadConfig::lookVerticalScale),
            Codec.FLOAT.optionalFieldOf("thumb_angle", DEFAULT.thumbAngle).forGetter(TouchpadConfig::thumbAngle),
            CursorResponse.CODEC.optionalFieldOf("cursor_response", DEFAULT.cursorResponse).forGetter(TouchpadConfig::cursorResponse),
            Codec.BOOL.optionalFieldOf("click_stabilization", DEFAULT.clickStabilization).forGetter(TouchpadConfig::clickStabilization),
            Codec.BOOL.optionalFieldOf("snap_to_item_slots", DEFAULT.snapToItemSlots).forGetter(TouchpadConfig::snapToItemSlots),
            CursorResponse.CODEC.optionalFieldOf("look_response", DEFAULT.lookResponse).forGetter(TouchpadConfig::lookResponse)
    ).apply(instance, TouchpadConfig::new));
}
