package dev.isxander.controlify.controller.haptic;

import dev.isxander.controlify.config.settings.profile.HDHapticSettings;
import dev.isxander.controlify.config.settings.profile.RumbleSettings;
import dev.isxander.controlify.controller.impl.ECSComponentImpl;
import dev.isxander.controlify.driver.steam.SteamHapticReports;
import dev.isxander.controlify.rumble.RumbleSource;
import dev.isxander.controlify.utils.CUtil;
import net.minecraft.resources.Identifier;

/**
 * HD haptics component for the 2026 Steam Controller ("Triton").
 * Sends crisp HID output reports (ticks, clicks, tones, pulses, sweeps) directly to the
 * controller's dual trackpad and internal haptic actuators via {@code SDL_SendGamepadEffect}.
 */
public class SteamHapticsComponent extends ECSComponentImpl {
    public static final Identifier ID = CUtil.rl("steam_haptics");

    public static final int MIN_GAIN_DB = -40;

    @FunctionalInterface
    public interface ReportSender {
        boolean send(byte[] report);
    }

    private final ReportSender sender;
    private boolean failed;

    public SteamHapticsComponent(ReportSender sender) {
        this.sender = sender;
    }

    public boolean isWorking() {
        return !this.failed;
    }

    public boolean isActive() {
        return isWorking() && settings().enabled;
    }

    public void tone(byte side, int hz, int gainDb, int durationMs) {
        send(SteamHapticReports.Output.lfoTone(side, gainDb, hz, durationMs, 0, 0));
    }

    public void pulsingTone(byte side, int hz, int gainDb, int durationMs, int lfoHz, int lfoDepth) {
        send(SteamHapticReports.Output.lfoTone(side, gainDb, hz, durationMs, lfoHz, lfoDepth));
    }

    public void tick(byte side, int gainDb) {
        send(SteamHapticReports.Output.command(side, SteamHapticReports.TYPE_TICK, gainDb));
    }

    public void click(byte side, int gainDb) {
        send(SteamHapticReports.Output.command(side, SteamHapticReports.TYPE_CLICK, gainDb));
    }

    public void pulse(byte side, int onMicros, int offMicros, int repeatCount) {
        send(SteamHapticReports.Output.pulse(side, onMicros, offMicros, repeatCount));
    }

    public void sweep(byte side, int gainDb, int durationMs, int startHz, int endHz) {
        send(SteamHapticReports.Output.logSweep(side, gainDb, durationMs, startHz, endHz));
    }

    public void off(byte side) {
        send(SteamHapticReports.Output.command(side, SteamHapticReports.TYPE_OFF, 0));
    }

    /** Crisp UI navigation tick matching Controlify v4's {@code ui_navigate} effect. */
    public void playNavigateTick() {
        playTick(SteamHapticReports.Output.TRACKPAD_BOTH, 0.7f, RumbleSource.GUI);
    }

    /** Tactile trackpad tick (e.g., virtual mouse snap or scroll wheel detent). */
    public void playTrackpadTick(byte side, float intensity) {
        if (!isActive()) return;
        float scaled = intensity * sourceStrength(RumbleSource.GUI);
        int db = gainDb(scaled);
        if (db > MIN_GAIN_DB) {
            tick(side, db);
        }
    }

    public void playTick(byte side, float intensity, RumbleSource source) {
        if (!isActive()) return;
        float scaled = intensity * sourceStrength(source);
        int db = gainDb(scaled);
        if (db > MIN_GAIN_DB) {
            tick(side, db);
        }
    }

    public void playClick(byte side, float intensity, RumbleSource source) {
        if (!isActive()) return;
        float scaled = intensity * sourceStrength(source);
        int db = gainDb(scaled);
        if (db > MIN_GAIN_DB) {
            click(side, db);
        }
    }

    public void playSweep(byte side, float intensity, int durationMs, int startHz, int endHz, RumbleSource source) {
        if (!isActive()) return;
        float scaled = intensity * sourceStrength(source);
        int db = gainDb(scaled);
        if (db > MIN_GAIN_DB) {
            sweep(side, db, durationMs, startHz, endHz);
        }
    }

    public void playTone(byte side, float intensity, int hz, int durationMs, RumbleSource source) {
        if (!isActive()) return;
        float scaled = intensity * sourceStrength(source);
        int db = gainDb(scaled);
        if (db > MIN_GAIN_DB) {
            tone(side, hz, db, durationMs);
        }
    }

    public void playTestShowcase() {
        if (!isActive()) return;
        // Crisp stereo sweep on the trackpads so the user can immediately verify Steam HD haptics
        sweep(SteamHapticReports.Output.TRACKPAD_BOTH, gainDb(0.85f), 220, 120, 320);
    }

    private float sourceStrength(RumbleSource source) {
        RumbleSettings rumble = this.controller().settings().rumble;
        if (!rumble.enabled) {
            return 0f;
        }
        float master = rumble.vibrationStrengths.getOrDefault(RumbleSource.MASTER.id(), 1f);
        float perSource = source == RumbleSource.MASTER
                ? 1f
                : rumble.vibrationStrengths.getOrDefault(source.id(), 1f);
        return Math.min(1f, Math.max(0f, master * perSource));
    }

    private void send(byte[] report) {
        if (this.failed) {
            return;
        }
        if (!this.sender.send(report)) {
            this.failed = true;
            CUtil.LOGGER.warn("Controller rejected a Steam haptic report; Steam haptics are disabled for it.");
        }
    }

    public static int gainDb(float amp) {
        if (amp <= 0f) {
            return MIN_GAIN_DB;
        }
        return Math.max(MIN_GAIN_DB, Math.round(20f * (float) Math.log10(Math.min(amp, 1f))));
    }

    public HDHapticSettings settings() {
        return this.controller().settings().hdHaptic;
    }

    @Override
    public Identifier id() {
        return ID;
    }
}
