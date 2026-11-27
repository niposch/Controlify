package dev.isxander.controlify.ingame.aimassist;

import com.mojang.serialization.Codec;
import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;
import org.jspecify.annotations.NonNull;

public enum AimAssistPreset implements NameableEnum, StringRepresentable {
    OFF,
    PRECISION,
    STANDARD,
    STRONG,
    CUSTOM;

    public static final Codec<AimAssistPreset> CODEC = StringRepresentable.fromEnum(AimAssistPreset::values);

    @Override
    public Component getDisplayName() {
        return Component.translatable("controlify.aim_assist_preset." + name().toLowerCase());
    }

    @Override
    public @NonNull String getSerializedName() {
        return name().toLowerCase();
    }
}
