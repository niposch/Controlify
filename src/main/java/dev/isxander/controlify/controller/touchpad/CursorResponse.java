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
    public static final double SPEED_SMOOTHING_SECONDS = 0.06;

    /**
     * Gain for a (smoothed) thumb speed in pad widths per second. Precision is a gentle curve: slow, deliberate
     * motion a little finer, fast swipes a little quicker. Shared by the menu cursor and the camera.
     */
    public double gain(double padWidthsPerSecond) {
        if (this == LINEAR) return 1.0;
        double t = Math.min(Math.max((padWidthsPerSecond - 0.15) / 1.35, 0.0), 1.0);
        t = t * t * (3 - 2 * t);
        return 0.75 + (1.2 - 0.75) * t;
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
