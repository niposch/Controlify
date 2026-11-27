package dev.isxander.controlify.driver.steam;

import com.sun.jna.Function;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import com.sun.jna.WString;
import dev.isxander.controlify.driver.xinput.XInputBridgeClient;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.utils.log.ControlifyLogger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Steam API initialization is required when the game is launched without Steam launching it.
 * Without in-process initialization, Steam checks the foreground window PID, sees it is not
 * a Steam game, and keeps Steam Controller / Steam Deck in Desktop Mode (emulating the system
 * mouse and keyboard).
 * <p>
 * On Windows, initializing Spacewar (AppID 480) in-process loads {@code gameoverlayrenderer64.dll}
 * into Minecraft's JVM, which hooks XInput and hides physical Xbox controllers with
 * {@code ERROR_DEVICE_NOT_CONNECTED}. Whenever Spacewar initializes in-process on Windows,
 * Controlify starts {@link XInputBridgeClient} (an unhooked helper process) so Xbox / XInput
 * controllers remain fully usable alongside native HIDAPI Steam Controllers.
 */
public final class SteamHelper {
    private static final ControlifyLogger LOGGER = CUtil.LOGGER.createSubLogger("SteamHelper");

    private static final int SPACEWAR_APP_ID = 480;
    private static final int STEAM_ERR_MSG_SIZE = 1024;
    private static final int K_E_STEAM_API_INIT_RESULT_OK = 0;
    private static final int K_E_STEAM_API_INIT_RESULT_NO_STEAM_CLIENT = 2;

    private static volatile boolean inProcessSteamActive = false;

    private SteamHelper() {
    }

    public static boolean isInProcessSteamActive() {
        return inProcessSteamActive;
    }

    public static void initializeSteam() {
        try {
            initializeSteamUnsafe();
        } catch (Throwable e) {
            // A malformed SteamGameId or unsupported platform must never stop the game starting.
            LOGGER.error("Failed to initialise Steam API", e);
        }
    }

    public static synchronized void shutdownSteam() {
        XInputBridgeClient.shutdown();
    }

    private static void initializeSteamUnsafe() throws IOException {
        boolean shouldInitialiseSteam = true;
        boolean useSpacewar = false;

        String steamGameIdStr = System.getenv("SteamGameId");
        if (steamGameIdStr != null && !steamGameIdStr.isEmpty()) {
            long steamGameId = Long.parseUnsignedLong(steamGameIdStr);
            boolean isShortcut = ((steamGameId >>> 24) & 0xFF) == 0x2;
            // Only prevent initialization if the game id is specifically a Steam shortcut.
            shouldInitialiseSteam &= !isShortcut;
        } else {
            // Only set this app id if one is not already set.
            // 480 correlates to Spacewar, Valve's testing app id with all features enabled.
            useSpacewar = true;
        }

        if (!shouldInitialiseSteam) {
            LOGGER.debugLog("Launched via Steam shortcut (SteamGameId={}), skipping Steam API initialisation", steamGameIdStr);
            return;
        }

        String resourcePath = getNativeResourcePath();
        if (resourcePath == null) {
            LOGGER.debugLog("Unsupported platform for bundled Steamworks library, skipping Steam API initialisation");
            return;
        }

        Path extractedSteamLib = extractSteamLibrary(resourcePath);
        if (extractedSteamLib == null) {
            LOGGER.warn("Bundled Steamworks native library not found at {}, skipping Steam API initialisation", resourcePath);
            return;
        }

        if (useSpacewar) {
            String appId = Integer.toString(SPACEWAR_APP_ID);
            setProcessEnv("SteamAppId", appId);
            setProcessEnv("SteamGameId", appId);
        }

        NativeLibrary steamLib = NativeLibrary.getInstance(extractedSteamLib.toAbsolutePath().toString());

        Function isSteamRunning = steamLib.getFunction("SteamAPI_IsSteamRunning");
        byte running = (byte) isSteamRunning.invoke(Byte.class, new Object[0]);
        if (running == 0) {
            LOGGER.log("Steam is not running, skipping Steam API initialisation");
            return;
        }

        Function initFlat = steamLib.getFunction("SteamAPI_InitFlat");
        byte[] errBuf = new byte[STEAM_ERR_MSG_SIZE];
        int res = (int) initFlat.invoke(Integer.class, new Object[]{ errBuf });

        if (res == K_E_STEAM_API_INIT_RESULT_OK) {
            inProcessSteamActive = true;
            LOGGER.log("Successfully initialised Steam API in-process (Desktop Mode suppressed for this window)");
            if (Platform.isWindows() && useSpacewar) {
                XInputBridgeClient.startIfNeeded();
            }
        } else if (res == K_E_STEAM_API_INIT_RESULT_NO_STEAM_CLIENT) {
            LOGGER.log("Steam is not running, skipping Steam API initialisation");
        } else {
            String errMsg = readCString(errBuf);
            LOGGER.error("Failed to initialise Steam API: {} / {}", res, errMsg);
        }
    }

    private static String getNativeResourcePath() {
        if (Platform.isWindows() && Platform.is64Bit() && !Platform.isARM()) {
            return "steamworks-natives/win64/steam_api64.dll";
        } else if (Platform.isLinux() && Platform.is64Bit()) {
            return Platform.isARM()
                    ? "steamworks-natives/linuxarm64/libsteam_api.so"
                    : "steamworks-natives/linux64/libsteam_api.so";
        } else if (Platform.isMac()) {
            return "steamworks-natives/osx/libsteam_api.dylib";
        }
        return null;
    }

    private static Path extractSteamLibrary(String resourcePath) throws IOException {
        try (InputStream is = SteamHelper.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (is == null) {
                return null;
            }
            String fileName = resourcePath.substring(resourcePath.lastIndexOf('/') + 1);
            int dot = fileName.lastIndexOf('.');
            String prefix = dot > 0 ? fileName.substring(0, dot) + "-" : fileName + "-";
            String suffix = dot > 0 ? fileName.substring(dot) : ".tmp";
            Path tempFile = Files.createTempFile("controlify-" + prefix, suffix);
            Files.copy(is, tempFile, StandardCopyOption.REPLACE_EXISTING);
            tempFile.toFile().deleteOnExit();
            return tempFile;
        }
    }

    private static void setProcessEnv(String name, String value) {
        if (Platform.isWindows()) {
            NativeLibrary kernel32 = NativeLibrary.getInstance("kernel32");
            Function setEnvW = kernel32.getFunction("SetEnvironmentVariableW");
            int ok = (int) setEnvW.invoke(Integer.class, new Object[]{ new WString(name), new WString(value) });
            if (ok == 0) {
                throw new IllegalStateException("SetEnvironmentVariableW failed for " + name);
            }
        } else {
            NativeLibrary libc = NativeLibrary.getInstance(Platform.C_LIBRARY_NAME);
            Function setenv = libc.getFunction("setenv");
            int rc = (int) setenv.invoke(Integer.class, new Object[]{ name, value, 1 });
            if (rc != 0) {
                throw new IllegalStateException("setenv failed for " + name);
            }
        }
    }

    private static String readCString(byte[] buf) {
        int len = 0;
        while (len < buf.length && buf[len] != 0) {
            len++;
        }
        return new String(buf, 0, len, StandardCharsets.UTF_8);
    }
}
