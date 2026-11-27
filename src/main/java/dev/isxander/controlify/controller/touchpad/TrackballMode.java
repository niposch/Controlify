package dev.isxander.controlify.controller.touchpad;

import com.mojang.serialization.Codec;
import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;
import org.jspecify.annotations.NonNull;

public enum TrackballMode implements NameableEnum, StringRepresentable {
    OFF, LOW, MEDIUM, HIGH;

    public static final Codec<TrackballMode> CODEC = StringRepresentable.fromEnum(TrackballMode::values);

    @Override
    public Component getDisplayName() {
        return Component.translatable("controlify.trackball_mode." + name().toLowerCase());
    }

    @Override
    public @NonNull String getSerializedName() {
        return name().toLowerCase();
    }
}
