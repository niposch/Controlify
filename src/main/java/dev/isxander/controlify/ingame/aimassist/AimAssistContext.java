package dev.isxander.controlify.ingame.aimassist;

import com.mojang.serialization.Codec;
import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;
import org.jspecify.annotations.NonNull;

public enum AimAssistContext implements NameableEnum, StringRepresentable {
    WEAPONS_AND_SELF_DEFENSE,
    WEAPONS_ONLY,
    RANGED_ONLY,
    ALWAYS;

    public static final Codec<AimAssistContext> CODEC = StringRepresentable.fromEnum(AimAssistContext::values);

    @Override
    public Component getDisplayName() {
        return Component.translatable("controlify.aim_assist_context." + name().toLowerCase());
    }

    @Override
    public @NonNull String getSerializedName() {
        return name().toLowerCase();
    }
}
