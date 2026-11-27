package dev.isxander.controlify.config.dto.profile;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.isxander.controlify.ingame.aimassist.AimAssistContext;
import dev.isxander.controlify.ingame.aimassist.AimAssistPreset;
import dev.isxander.controlify.ingame.aimassist.AimAssistTargets;

public record AimAssistConfig(
        boolean enabled,
        AimAssistPreset preset,
        AimAssistTargets targets,
        AimAssistContext context,
        float slowdownStrength,
        float trackingStrength,
        float meleeRange,
        float rangedRange,
        boolean applyToGyroAndTrackpad
) {
    public static final AimAssistConfig DEFAULT = new AimAssistConfig(
            false,
            AimAssistPreset.STANDARD,
            AimAssistTargets.HOSTILES_ONLY,
            AimAssistContext.WEAPONS_AND_SELF_DEFENSE,
            0.7f,
            0.35f,
            7f,
            64f,
            false
    );

    public static final Codec<AimAssistConfig> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.BOOL.optionalFieldOf("enabled", DEFAULT.enabled).forGetter(AimAssistConfig::enabled),
            AimAssistPreset.CODEC.optionalFieldOf("preset", DEFAULT.preset).forGetter(AimAssistConfig::preset),
            AimAssistTargets.CODEC.optionalFieldOf("targets", DEFAULT.targets).forGetter(AimAssistConfig::targets),
            AimAssistContext.CODEC.optionalFieldOf("context", DEFAULT.context).forGetter(AimAssistConfig::context),
            Codec.FLOAT.optionalFieldOf("slowdown_strength", DEFAULT.slowdownStrength).forGetter(AimAssistConfig::slowdownStrength),
            Codec.FLOAT.optionalFieldOf("tracking_strength", DEFAULT.trackingStrength).forGetter(AimAssistConfig::trackingStrength),
            Codec.FLOAT.optionalFieldOf("melee_range", DEFAULT.meleeRange).forGetter(AimAssistConfig::meleeRange),
            Codec.FLOAT.optionalFieldOf("ranged_range", DEFAULT.rangedRange).forGetter(AimAssistConfig::rangedRange),
            Codec.BOOL.optionalFieldOf("apply_to_gyro_and_trackpad", DEFAULT.applyToGyroAndTrackpad).forGetter(AimAssistConfig::applyToGyroAndTrackpad)
    ).apply(instance, AimAssistConfig::new));
}
