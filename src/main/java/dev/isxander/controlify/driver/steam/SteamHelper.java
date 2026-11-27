package dev.isxander.controlify.driver.steam;

import com.sun.jna.Function;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import com.sun.jna.WString;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.utils.log.ControlifyLogger;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Steam API initialization is required when the game is launched without Steam launching it.
 * Without initialization, the Steam Client forces keyboard/mouse desktop emulation for
 * Steam Controller and Steam Deck instead of exposing the raw HID device cleanly to SDL.
 * <p>
 * On Windows, {@code SteamAPI_InitFlat} loads {@code gameoverlayrenderer64.dll} into the
 * calling process, which hooks Windows XInput/DirectInput/RawInput/GameInput and hides
 * physical Xbox controllers when running under AppID 480 (Spacewar). To avoid breaking
 * Xbox / mixed controllers while still suppressing Steam Desktop Mode for Steam Controllers,
 * Windows runs {@link SteamKeeperMain} in a tiny isolated helper subprocess.
 */
public final class SteamHelper {
    private static final ControlifyLogger LOGGER = CUtil.LOGGER.createSubLogger("SteamHelper");

    private static final int SPACEWAR_APP_ID = 480;
    private static final int STEAM_ERR_MSG_SIZE = 1024;
    private static final int K_E_STEAM_API_INIT_RESULT_OK = 0;
    private static final int K_E_STEAM_API_INIT_RESULT_NO_STEAM_CLIENT = 2;

    private static volatile @Nullable Process keeperProcess;
    private static volatile boolean shutdownHookRegistered = false;

    private SteamHelper() {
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
        Process proc = keeperProcess;
        keeperProcess = null;
        if (proc != null) {
            try {
                proc.getOutputStream().close();
            } catch (Throwable ignored) {
            }
            try {
                if (!proc.waitFor(500, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                proc.destroyForcibly();
            } catch (Throwable ignored) {
                proc.destroyForcibly();
            }
        }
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

        // On Windows, running SteamAPI_InitFlat in-process loads gameoverlayrenderer64.dll into
        // Minecraft's JVM and hooks XInput/GameInput/RawInput, hiding Xbox controllers under
        // Spacewar (AppID 480). Isolate SteamAPI_InitFlat in a tiny child process instead.
        if (Platform.isWindows() && tryStartIsolatedKeeper(extractedSteamLib, useSpacewar ? Integer.toString(SPACEWAR_APP_ID) : "-")) {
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
            LOGGER.log("Successfully initialised Steam API");
        } else if (res == K_E_STEAM_API_INIT_RESULT_NO_STEAM_CLIENT) {
            LOGGER.log("Steam is not running, skipping Steam API initialisation");
        } else {
            String errMsg = readCString(errBuf);
            LOGGER.error("Failed to initialise Steam API: {} / {}", res, errMsg);
        }
    }

    private static boolean tryStartIsolatedKeeper(Path extractedSteamLib, String appIdArg) {
        try {
            String javaBin = resolveJavaBinary();
            if (javaBin == null) {
                LOGGER.warn("Could not locate Java executable for isolated Steam helper; falling back to in-process init");
                return false;
            }

            Path jnaJar = resolveJnaJarPath();
            if (jnaJar == null || !Files.exists(jnaJar)) {
                LOGGER.warn("Could not locate JNA jar on disk for isolated Steam helper; falling back to in-process init");
                return false;
            }

            Path keeperClassDir = extractKeeperClass();
            if (keeperClassDir == null) {
                LOGGER.warn("Could not stage SteamKeeperMain class for isolated Steam helper; falling back to in-process init");
                return false;
            }

            String classpath = keeperClassDir.toAbsolutePath() + File.pathSeparator + jnaJar.toAbsolutePath();

            ProcessBuilder pb = new ProcessBuilder(
                    javaBin,
                    "-Xms8m",
                    "-Xmx16m",
                    "-XX:TieredStopAtLevel=1",
                    "-Djava.awt.headless=true",
                    "-cp",
                    classpath,
                    SteamKeeperMain.class.getName(),
                    extractedSteamLib.toAbsolutePath().toString(),
                    appIdArg
            );
            pb.redirectErrorStream(false);
            Process proc = pb.start();

            // Drain stderr asynchronously so the child process can never block on buffer fill.
            Thread errDrainer = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getErrorStream(), StandardCharsets.UTF_8))) {
                    while (br.readLine() != null) {
                        // discard JVM native-access warnings / Steam breakpad messages
                    }
                } catch (Throwable ignored) {
                }
            }, "Controlify-SteamKeeper-ErrDrainer");
            errDrainer.setDaemon(true);
            errDrainer.start();

            // Wait briefly for the keeper's single status line ("OK", "NO_STEAM", or "ERR:...")
            BufferedReader outReader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
            CompletableFuture<String> statusFuture = CompletableFuture.supplyAsync(() -> {
                try {
                    String line;
                    while ((line = outReader.readLine()) != null) {
                        if (line.equals("OK") || line.equals("NO_STEAM") || line.startsWith("ERR:")) {
                            return line;
                        }
                    }
                    return null;
                } catch (Throwable t) {
                    return "ERR:READ:" + t.getMessage();
                }
            });

            String status;
            try {
                status = statusFuture.get(5, TimeUnit.SECONDS);
            } catch (Throwable t) {
                LOGGER.warn("Timed out waiting for isolated Steam helper; terminating helper", t);
                proc.destroyForcibly();
                return false;
            }

            if ("OK".equals(status)) {
                // Keep draining stdout so Steam breakpad / IPC chatter can never fill the OS pipe buffer.
                Thread outDrainer = new Thread(() -> {
                    try (BufferedReader br = outReader) {
                        while (br.readLine() != null) {
                            // discard
                        }
                    } catch (Throwable ignored) {
                    }
                }, "Controlify-SteamKeeper-OutDrainer");
                outDrainer.setDaemon(true);
                outDrainer.start();

                keeperProcess = proc;
                if (!shutdownHookRegistered) {
                    shutdownHookRegistered = true;
                    Runtime.getRuntime().addShutdownHook(new Thread(SteamHelper::shutdownSteam, "Controlify-SteamKeeper-Shutdown"));
                }
                LOGGER.log("Successfully initialised Steam API in isolated helper process (keeping XInput/GameInput unhooked)");
                return true;
            } else if ("NO_STEAM".equals(status)) {
                LOGGER.log("Steam is not running, skipping Steam API initialisation");
                proc.destroy();
                return true;
            } else {
                LOGGER.warn("Isolated Steam helper reported '{}'; skipping in-process Steam init to protect XInput/Xbox controllers", status);
                proc.destroyForcibly();
                return true;
            }
        } catch (Throwable t) {
            LOGGER.warn("Failed to launch isolated Steam helper; falling back to in-process init", t);
            return false;
        }
    }

    private static @Nullable String resolveJavaBinary() {
        String current = ProcessHandle.current().info().command().orElse(null);
        if (current != null) {
            Path currentPath = Path.of(current);
            if (Platform.isWindows() && currentPath.getFileName() != null
                    && currentPath.getFileName().toString().equalsIgnoreCase("java.exe")) {
                Path javaw = currentPath.resolveSibling("javaw.exe");
                if (Files.isRegularFile(javaw)) {
                    return javaw.toAbsolutePath().toString();
                }
            }
            if (Files.isRegularFile(currentPath)) {
                return current;
            }
        }
        String javaHome = System.getProperty("java.home");
        if (javaHome == null) {
            return null;
        }
        Path bin = Path.of(javaHome, "bin", Platform.isWindows() ? "javaw.exe" : "java");
        if (Files.isRegularFile(bin)) {
            return bin.toAbsolutePath().toString();
        }
        Path fallback = Path.of(javaHome, "bin", Platform.isWindows() ? "java.exe" : "java");
        return Files.isRegularFile(fallback) ? fallback.toAbsolutePath().toString() : null;
    }

    private static @Nullable Path resolveJnaJarPath() {
        try {
            URL location = Native.class.getProtectionDomain().getCodeSource().getLocation();
            if (location == null) {
                return null;
            }
            Path resolved = urlToLocalPath(location);
            if (resolved != null && Files.exists(resolved)) {
                return resolved;
            }
        } catch (Throwable ignored) {
        }
        // Fallback: search java.class.path for a jna jar
        String cp = System.getProperty("java.class.path", "");
        for (String entry : cp.split(File.pathSeparator)) {
            if (entry.isEmpty()) continue;
            Path p = Path.of(entry);
            String name = p.getFileName() != null ? p.getFileName().toString().toLowerCase() : "";
            if (name.startsWith("jna-") && name.endsWith(".jar") && Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    private static @Nullable Path urlToLocalPath(URL url) {
        try {
            String raw = url.toString();
            // Handle NeoForge ModLauncher union:/C:/path/to/jna.jar%23123!/ or jar:file:/...!/
            if (raw.startsWith("jar:")) {
                raw = raw.substring("jar:".length());
                int bang = raw.indexOf("!/");
                if (bang >= 0) raw = raw.substring(0, bang);
            }
            if (raw.startsWith("union:")) {
                raw = raw.substring("union:".length());
                int bang = raw.indexOf("!/");
                if (bang >= 0) raw = raw.substring(0, bang);
                int hash = raw.lastIndexOf("%23");
                if (hash >= 0) raw = raw.substring(0, hash);
                int rawHash = raw.lastIndexOf('#');
                if (rawHash >= 0) raw = raw.substring(0, rawHash);
                String decoded = URLDecoder.decode(raw, StandardCharsets.UTF_8);
                if (Platform.isWindows() && decoded.startsWith("/") && decoded.length() > 2 && decoded.charAt(2) == ':') {
                    decoded = decoded.substring(1);
                }
                return Path.of(decoded);
            }
            if (raw.startsWith("file:")) {
                return Path.of(URI.create(raw));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static @Nullable Path extractKeeperClass() throws IOException {
        String relPath = SteamKeeperMain.class.getName().replace('.', '/') + ".class";
        try (InputStream is = SteamKeeperMain.class.getClassLoader().getResourceAsStream(relPath)) {
            if (is == null) {
                return null;
            }
            Path tempRoot = Files.createTempDirectory("controlify-steam-keeper-");
            tempRoot.toFile().deleteOnExit();
            Path classFile = tempRoot.resolve(relPath);
            Files.createDirectories(classFile.getParent());
            Files.copy(is, classFile, StandardCopyOption.REPLACE_EXISTING);
            classFile.toFile().deleteOnExit();
            return tempRoot;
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

    private static @Nullable Path extractSteamLibrary(String resourcePath) throws IOException {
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
