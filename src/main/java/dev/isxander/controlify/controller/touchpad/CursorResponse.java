package dev.isxander.controlify.controller.touchpad;

import com.mojang.serialization.Codec;
import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;
import org.jspecify.annotations.NonNull;

public enum CursorResponse implements NameableEnum, StringRepresentable {
    PRECISION, LINEAR;

    public static final Codec<CursorResponse> CODEC = StringRepresentable.fromEnum(CursorResponse::values);

    /** Time constant for smoothing thumb speed before it feeds {@link #gain(double)}. */
    public static final double SPEED_SMOOTHING_SECONDS = 0.045;

    /**
     * Gain for a (smoothed) thumb speed in pad widths per second.
     * Precision scales slow, deliberate thumb motion down to 0.38x for effortless accuracy on small
     * inventory slots, while ramping smoothly up to 1.35x on fast swipes to cross the screen easily.
     */
    public double gain(double padWidthsPerSecond) {
        if (this == LINEAR) return 1.0;
        double t = Math.min(Math.max((padWidthsPerSecond - 0.10) / 1.50, 0.0), 1.0);
        t = t * t * (3 - 2 * t);
        return 0.38 + (1.35 - 0.38) * t;
    }

    @Override
    public Component getDisplayName() {
        return Component.translatable("controlify.cursor_response." + name().toLowerCase());
    }

    @Override
    public @NonNull String getSerializedName() {
        return name().toLowerCase();
    }
}
