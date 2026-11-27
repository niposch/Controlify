package dev.isxander.controlify.config.settings.profile;

import dev.isxander.controlify.config.dto.profile.AimAssistConfig;
import dev.isxander.controlify.ingame.aimassist.AimAssistContext;
import dev.isxander.controlify.ingame.aimassist.AimAssistPreset;
import dev.isxander.controlify.ingame.aimassist.AimAssistTargets;
import org.jetbrains.annotations.Nullable;

/**
 * Aim assist settings. A single switch turns it on; presets are templates: picking one fills in every value below it, and the values are
 * always what the engine uses. Editing a value away from its preset turns the preset into {@code CUSTOM}.
 */
public class AimAssistSettings {
    /** Master switch; off by default. */
    public boolean enabled;
    public AimAssistPreset preset;
    public AimAssistTargets targets;
    public AimAssistContext context;
    public float slowdownStrength;
    public float trackingStrength;
    public float meleeRange;
    public float rangedRange;
    public boolean applyToGyroAndTrackpad;

    public AimAssistSettings(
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
        this.enabled = enabled;
        this.preset = preset;
        this.targets = targets;
        this.context = context;
        this.slowdownStrength = slowdownStrength;
        this.trackingStrength = trackingStrength;
        this.meleeRange = meleeRange;
        this.rangedRange = rangedRange;
        this.applyToGyroAndTrackpad = applyToGyroAndTrackpad;
    }

    /** The parameters used by the aim assist engine. */
    public record Effective(
            AimAssistTargets targets,
            AimAssistContext context,
            float slowdown,
            float tracking,
            float meleeRange,
            float rangedRange,
            boolean applyToGyroAndTrackpad
    ) {
        public boolean matches(AimAssistTargets targets, AimAssistContext context, float slowdown, float tracking,
                               float meleeRange, float rangedRange, boolean applyToGyroAndTrackpad) {
            return this.targets == targets && this.context == context
                    && near(this.slowdown, slowdown) && near(this.tracking, tracking)
                    && near(this.meleeRange, meleeRange) && near(this.rangedRange, rangedRange)
                    && this.applyToGyroAndTrackpad == applyToGyroAndTrackpad;
        }

        private static boolean near(float a, float b) {
            return Math.abs(a - b) < 1e-3f;
        }
    }

    /** Values a named preset stands for, or {@code null} for OFF / CUSTOM. */
    public static @Nullable Effective template(AimAssistPreset preset) {
        return switch (preset) {
            case PRECISION -> new Effective(AimAssistTargets.HOSTILES_ONLY, AimAssistContext.WEAPONS_AND_SELF_DEFENSE,
                    0.8f, 0f, 7f, 64f, false);
            case STANDARD -> new Effective(AimAssistTargets.HOSTILES_ONLY, AimAssistContext.WEAPONS_AND_SELF_DEFENSE,
                    0.7f, 0.35f, 7f, 64f, false);
            case STRONG -> new Effective(AimAssistTargets.HOSTILES_ONLY, AimAssistContext.WEAPONS_AND_SELF_DEFENSE,
                    1.0f, 0.65f, 8f, 96f, false);
            case OFF, CUSTOM -> null;
        };
    }

    public void applyTemplate(Effective t) {
        this.targets = t.targets();
        this.context = t.context();
        this.slowdownStrength = t.slowdown();
        this.trackingStrength = t.tracking();
        this.meleeRange = t.meleeRange();
        this.rangedRange = t.rangedRange();
        this.applyToGyroAndTrackpad = t.applyToGyroAndTrackpad();
    }

    /** Effective values, or {@code null} when aim assist is off. */
    public @Nullable Effective resolve() {
        if (!enabled || preset == AimAssistPreset.OFF) return null;
        return new Effective(targets, context, slowdownStrength, trackingStrength,
                meleeRange, rangedRange, applyToGyroAndTrackpad);
    }

    public static AimAssistSettings fromDTO(AimAssistConfig dto) {
        boolean enabled = dto.enabled();
        AimAssistPreset preset = dto.preset();
        if (preset == AimAssistPreset.OFF) {
            // legacy: "off" used to be a preset; it is now the master switch
            enabled = false;
            preset = AimAssistPreset.STANDARD;
        }
        var settings = new AimAssistSettings(enabled, preset, dto.targets(), dto.context(), dto.slowdownStrength(),
                dto.trackingStrength(), dto.meleeRange(), dto.rangedRange(), dto.applyToGyroAndTrackpad());
        // a named preset is authoritative, so tuning a preset in an update reaches existing configs
        Effective t = template(preset);
        if (t != null) settings.applyTemplate(t);
        return settings;
    }

    public AimAssistConfig toDTO() {
        return new AimAssistConfig(enabled, preset, targets, context, slowdownStrength, trackingStrength,
                meleeRange, rangedRange, applyToGyroAndTrackpad);
    }
}
