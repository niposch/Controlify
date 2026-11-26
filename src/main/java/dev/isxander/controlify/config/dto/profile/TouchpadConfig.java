package dev.isxander.controlify.config.dto.profile;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

public record TouchpadConfig(
        boolean virtualMouseEnabled,
        float virtualMouseSensitivity,
        boolean scrollEnabled,
        float scrollSensitivity,
        boolean lookEnabled,
        float lookSensitivity,
        boolean hapticFeedback
) {
    public static final TouchpadConfig DEFAULT = new TouchpadConfig(
            true,
            1.0f,
            true,
            1.0f,
            true,
            1.0f,
            true
    );

    public static final Codec<TouchpadConfig> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.BOOL.optionalFieldOf("virtual_mouse_enabled", DEFAULT.virtualMouseEnabled).forGetter(TouchpadConfig::virtualMouseEnabled),
            Codec.FLOAT.optionalFieldOf("virtual_mouse_sensitivity", DEFAULT.virtualMouseSensitivity).forGetter(TouchpadConfig::virtualMouseSensitivity),
            Codec.BOOL.optionalFieldOf("scroll_enabled", DEFAULT.scrollEnabled).forGetter(TouchpadConfig::scrollEnabled),
            Codec.FLOAT.optionalFieldOf("scroll_sensitivity", DEFAULT.scrollSensitivity).forGetter(TouchpadConfig::scrollSensitivity),
            Codec.BOOL.optionalFieldOf("look_enabled", DEFAULT.lookEnabled).forGetter(TouchpadConfig::lookEnabled),
            Codec.FLOAT.optionalFieldOf("look_sensitivity", DEFAULT.lookSensitivity).forGetter(TouchpadConfig::lookSensitivity),
            Codec.BOOL.optionalFieldOf("haptic_feedback", DEFAULT.hapticFeedback).forGetter(TouchpadConfig::hapticFeedback)
    ).apply(instance, TouchpadConfig::new));
}
