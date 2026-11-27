package dev.isxander.controlify.ingame.aimassist;

import com.mojang.serialization.Codec;
import dev.isxander.yacl3.api.NameableEnum;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;
import org.jspecify.annotations.NonNull;

public enum AimAssistTargets implements NameableEnum, StringRepresentable {
    HOSTILES_ONLY,
    ALL_MOBS,
    ALL_INCLUDING_PLAYERS;

    public static final Codec<AimAssistTargets> CODEC = StringRepresentable.fromEnum(AimAssistTargets::values);

    @Override
    public Component getDisplayName() {
        return Component.translatable("controlify.aim_assist_targets." + name().toLowerCase());
    }

    @Override
    public @NonNull String getSerializedName() {
        return name().toLowerCase();
    }
}
