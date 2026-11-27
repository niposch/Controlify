package dev.isxander.controlify.driver.sdl;

import com.sun.jna.Function;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.ByteByReference;
import com.sun.jna.ptr.FloatByReference;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.utils.log.ControlifyLogger;
import dev.isxander.sdl3java.api.gamepad.SDL_Gamepad;
import dev.isxander.sdl3java.jna.SdlNativeLibraryLoader;
import org.jetbrains.annotations.Nullable;

/**
 * Extra SDL3 native bindings for features introduced after libsdl4j's 3.2.18 target
 * (Steam Controller 2026 / Triton capacitive touch sensors, hint/env overrides) and
 * C99-{@code bool}-safe wrappers for gamepad rumble, effects, and touchpad finger polling.
 * <p>
 * All C99 {@code bool} return values are read as {@code byte} to avoid garbage in upper
 * register bits on x86_64/aarch64.
 */
public final class SDL3Extra {
    private static final ControlifyLogger LOGGER = CUtil.LOGGER.createSubLogger("SDL3Extra");

    public static final int SDL_GAMEPAD_CAPSENSE_INVALID = -1;
    public static final int SDL_GAMEPAD_CAPSENSE_LEFT_STICK = 0;
    public static final int SDL_GAMEPAD_CAPSENSE_RIGHT_STICK = 1;
    public static final int SDL_GAMEPAD_CAPSENSE_LEFT_GRIP = 2;
    public static final int SDL_GAMEPAD_CAPSENSE_RIGHT_GRIP = 3;
    public static final int SDL_GAMEPAD_CAPSENSE_COUNT = 4;

    public static final String SDL_HINT_JOYSTICK_GAMEINPUT = "SDL_JOYSTICK_GAMEINPUT";
    public static final String SDL_HINT_GAMECONTROLLER_IGNORE_DEVICES = "SDL_GAMECONTROLLER_IGNORE_DEVICES";
    public static final int SDL_HINT_OVERRIDE = 2;

    private static volatile String loadedLibraryPath = SdlNativeLibraryLoader.SDL_LIBRARY_NAME;
    private static volatile boolean initialized = false;
    private static @Nullable Function fnGamepadHasCapSense;
    private static @Nullable Function fnGetGamepadCapSense;
    private static @Nullable Function fnSetHintWithPriority;
    private static @Nullable Function fnUnsetenvUnsafe;
    private static @Nullable Function fnSendGamepadEffect;
    private static @Nullable Function fnRumbleGamepad;
    private static @Nullable Function fnRumbleGamepadTriggers;
    private static @Nullable Function fnGetGamepadTouchpadFinger;
    private static @Nullable Function fnGetGamepadSteamHandle;

    private SDL3Extra() {
    }

    public static synchronized void setLoadedLibraryPath(String libraryPath) {
        loadedLibraryPath = libraryPath;
        initialized = false;
    }

    private static synchronized void ensureInitialized() {
        if (initialized) {
            return;
        }
        initialized = true;
        try {
            NativeLibrary lib = NativeLibrary.getInstance(loadedLibraryPath);
            fnGamepadHasCapSense = findFunction(lib, "SDL_GamepadHasCapSense");
            fnGetGamepadCapSense = findFunction(lib, "SDL_GetGamepadCapSense");
            fnSetHintWithPriority = findFunction(lib, "SDL_SetHintWithPriority");
            fnUnsetenvUnsafe = findFunction(lib, "SDL_unsetenv_unsafe");
            fnSendGamepadEffect = findFunction(lib, "SDL_SendGamepadEffect");
            fnRumbleGamepad = findFunction(lib, "SDL_RumbleGamepad");
            fnRumbleGamepadTriggers = findFunction(lib, "SDL_RumbleGamepadTriggers");
            fnGetGamepadTouchpadFinger = findFunction(lib, "SDL_GetGamepadTouchpadFinger");
            fnGetGamepadSteamHandle = findFunction(lib, "SDL_GetGamepadSteamHandle");
        } catch (Throwable t) {
            LOGGER.warn("Failed to resolve extra SDL3 functions from {}", loadedLibraryPath, t);
        }
    }

    private static @Nullable Function findFunction(NativeLibrary lib, String name) {
        try {
            return lib.getFunction(name);
        } catch (UnsatisfiedLinkError e) {
            LOGGER.debugLog("Optional SDL3 symbol not present: {}", name);
            return null;
        }
    }

    public static boolean hasCapSenseSupport() {
        ensureInitialized();
        return fnGamepadHasCapSense != null && fnGetGamepadCapSense != null;
    }

    public static boolean SDL_GamepadHasCapSense(SDL_Gamepad gamepad, int capsense) {
        ensureInitialized();
        if (fnGamepadHasCapSense == null || gamepad == null) {
            return false;
        }
        byte result = (byte) fnGamepadHasCapSense.invoke(Byte.class, new Object[]{ gamepad.getPointer(), capsense });
        return result != 0;
    }

    public static boolean SDL_GetGamepadCapSense(SDL_Gamepad gamepad, int capsense) {
        ensureInitialized();
        if (fnGetGamepadCapSense == null || gamepad == null) {
            return false;
        }
        byte result = (byte) fnGetGamepadCapSense.invoke(Byte.class, new Object[]{ gamepad.getPointer(), capsense });
        return result != 0;
    }

    public static boolean SDL_SetHintWithPriority(String name, String value, int priority) {
        ensureInitialized();
        if (fnSetHintWithPriority == null) {
            return false;
        }
        byte result = (byte) fnSetHintWithPriority.invoke(Byte.class, new Object[]{ name, value, priority });
        return result != 0;
    }

    public static int SDL_unsetenv_unsafe(String name) {
        ensureInitialized();
        if (fnUnsetenvUnsafe == null) {
            return -1;
        }
        return (int) fnUnsetenvUnsafe.invoke(Integer.class, new Object[]{ name });
    }

    public static boolean SDL_SendGamepadEffect(SDL_Gamepad gamepad, Pointer data, int size) {
        ensureInitialized();
        if (fnSendGamepadEffect == null || gamepad == null) {
            return false;
        }
        byte result = (byte) fnSendGamepadEffect.invoke(Byte.class, new Object[]{ gamepad.getPointer(), data, size });
        return result != 0;
    }

    public static boolean SDL_RumbleGamepad(SDL_Gamepad gamepad, short lowFreq, short highFreq, int durationMs) {
        ensureInitialized();
        if (fnRumbleGamepad == null || gamepad == null) {
            return false;
        }
        byte result = (byte) fnRumbleGamepad.invoke(Byte.class, new Object[]{ gamepad.getPointer(), lowFreq, highFreq, durationMs });
        return result != 0;
    }

    public static boolean SDL_RumbleGamepadTriggers(SDL_Gamepad gamepad, short left, short right, int durationMs) {
        ensureInitialized();
        if (fnRumbleGamepadTriggers == null || gamepad == null) {
            return false;
        }
        byte result = (byte) fnRumbleGamepadTriggers.invoke(Byte.class, new Object[]{ gamepad.getPointer(), left, right, durationMs });
        return result != 0;
    }

    public static boolean SDL_GetGamepadTouchpadFinger(
            SDL_Gamepad gamepad,
            int touchpad,
            int finger,
            ByteByReference down,
            FloatByReference x,
            FloatByReference y,
            FloatByReference pressure
    ) {
        ensureInitialized();
        if (fnGetGamepadTouchpadFinger == null || gamepad == null) {
            return false;
        }
        byte result = (byte) fnGetGamepadTouchpadFinger.invoke(
                Byte.class,
                new Object[]{ gamepad.getPointer(), touchpad, finger, down, x, y, pressure }
        );
        return result != 0;
    }

    /**
     * Returns the Steam Input handle for an opened gamepad if it is a Steam Virtual Gamepad
     * (or {@code 0L} for normal physical controllers).
     */
    public static long SDL_GetGamepadSteamHandle(SDL_Gamepad gamepad) {
        ensureInitialized();
        if (fnGetGamepadSteamHandle == null || gamepad == null) {
            return 0L;
        }
        return (long) fnGetGamepadSteamHandle.invoke(Long.class, new Object[]{ gamepad.getPointer() });
    }
}
