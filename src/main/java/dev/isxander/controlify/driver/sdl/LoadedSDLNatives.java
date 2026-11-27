package dev.isxander.controlify.driver.sdl;

import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.utils.log.ControlifyLogger;
import dev.isxander.sdl3java.api.version.SdlVersionRecord;

import static dev.isxander.sdl3java.api.SdlInit.*;
import static dev.isxander.sdl3java.api.SdlSubSystemConst.*;
import static dev.isxander.sdl3java.api.error.SdlError.*;
import static dev.isxander.sdl3java.api.hints.SdlHintConsts.*;
import static dev.isxander.sdl3java.api.hints.SdlHints.*;
import static dev.isxander.sdl3java.api.version.SdlVersion.*;

/**
 * This class is only constructed in a state where SDL natives are loaded
 * and can be used.
 */
public class LoadedSDLNatives {
    private static final ControlifyLogger logger = CUtil.LOGGER.createSubLogger("LoadedSDLNatives");

    private boolean hasAttemptedLoad = false;

    private boolean hasAudio = false;

    void startSDL3() {
        if (hasAttemptedLoad) {
            logger.warn("SDL3 has already been started, not starting again");
            return;
        }
        hasAttemptedLoad = true;

        SDL_SetHint(SDL3Extra.SDL_HINT_JOYSTICK_GAMEINPUT, "1");
        SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI, "1");
        SDL_SetHint(SDL_HINT_JOYSTICK_ENHANCED_REPORTS, "1");
        SDL_SetHint(SDL_HINT_JOYSTICK_HIDAPI_STEAM, "1");
        SDL_SetHint(SDL_HINT_JOYSTICK_ROG_CHAKRAM, "1");
        SDL_SetHint(SDL_HINT_JOYSTICK_ALLOW_BACKGROUND_EVENTS, "1");
        SDL_SetHint(SDL_HINT_JOYSTICK_LINUX_DEADZONES, "1");

        // Steam sets SDL_GAMECONTROLLER_IGNORE_DEVICES when launched via the Steam client so
        // games read Steam Input instead of raw HID hardware. Override it so SDL opens Steam
        // Controllers and other HIDAPI devices natively (touchpads, gyro, CapSense, HD haptics).
        // Keep SDL_GAMECONTROLLER_ALLOW_STEAM_VIRTUAL_GAMEPAD intact so Xbox/generic controllers
        // wrapped by Steam Input when launched through Steam still appear; SDLControllerManager
        // deduplicates any Steam Virtual Gamepad whose physical controller is open via HIDAPI.
        SDL3Extra.SDL_SetHintWithPriority(SDL3Extra.SDL_HINT_GAMECONTROLLER_IGNORE_DEVICES, "", SDL3Extra.SDL_HINT_OVERRIDE);

        SdlVersionRecord nativesVersion = SdlVersionRecord.fromPacked(SDL_GetVersion());
        SdlVersionRecord javaVersion = SDL_GetJavaBindingsVersion();
        logger.log("Loading SDL3 version: {}. Base Java bindings targeting: {}", nativesVersion, javaVersion);
        if (nativesVersion.major() < javaVersion.major()
                || (nativesVersion.major() == javaVersion.major() && nativesVersion.minor() < javaVersion.minor())) {
            logger.warn("SDL3 NATIVE LIBRARY IS OLDER THAN EXPECTED! Loaded {} but expected at least {}. This may cause issues.", nativesVersion, javaVersion);
        }

        // initialise SDL with just joystick and gamecontroller subsystems
        if (!SDL_Init(SDL_INIT_JOYSTICK | SDL_INIT_GAMEPAD | SDL_INIT_EVENTS)) {
            logger.error("Failed to initialise SDL3: {}", SDL_GetError());
            throw new RuntimeException("Failed to initialise SDL3: " + SDL_GetError());
        }

        if (!SDL_InitSubSystem(SDL_INIT_AUDIO)) {
            logger.warn("Failed to initialise SDL3's audio subsystem, continuing without audio: {}", SDL_GetError());
            hasAudio = false;
        } else {
            hasAudio = true;
        }

        logger.log("Successfully initialised SDL subsystems");
    }

    public boolean hasAudio() {
        return hasAudio;
    }
}
