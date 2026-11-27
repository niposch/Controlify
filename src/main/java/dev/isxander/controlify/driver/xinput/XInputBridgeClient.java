package dev.isxander.controlify.driver.xinput;

import com.sun.jna.Function;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import dev.isxander.controlify.utils.CUtil;
import dev.isxander.controlify.utils.log.ControlifyLogger;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * In-process manager for {@link XInputBridgeMain}.
 * <p>
 * Started on Windows only when {@code SteamAPI_InitFlat(480)} is active in-process,
 * allowing Controlify to read and rumble physical XInput/Xbox controllers that
 * {@code gameoverlayrenderer64.dll} hides from Minecraft's own JVM while keeping
 * Steam's Desktop Mode fully suppressed for Steam Controllers.
 */
public final class XInputBridgeClient {
    public static final int MAX_SLOTS = 4;
    private static final int ERROR_SUCCESS = 0;
    private static final long IN_PROCESS_PROBE_INTERVAL_MS = 250L;

    private static final ControlifyLogger LOGGER = CUtil.LOGGER.createSubLogger("XInputBridge");

    public record SlotState(
            boolean connected,
            int buttons,
            int leftTrigger,
            int rightTrigger,
            short thumbLX,
            short thumbLY,
            short thumbRX,
            short thumbRY
    ) {
        public static final SlotState DISCONNECTED = new SlotState(false, 0, 0, 0, (short) 0, (short) 0, (short) 0, (short) 0);
    }

    private static final AtomicReferenceArray<SlotState> SLOTS = new AtomicReferenceArray<>(MAX_SLOTS);
    static {
        for (int i = 0; i < MAX_SLOTS; i++) {
            SLOTS.set(i, SlotState.DISCONNECTED);
        }
    }

    private static volatile @Nullable Process bridgeProcess;
    private static volatile @Nullable BufferedWriter commandWriter;
    private static volatile boolean running = false;
    private static volatile boolean shutdownHookRegistered = false;

    private static volatile @Nullable Function inProcessXInputGetState;
    private static volatile boolean inProcessXInputProbed = false;
    private static final boolean[] cachedInProcessConnected = new boolean[MAX_SLOTS];
    private static long lastInProcessProbeMs = 0L;
    private static final byte[] inProcessProbeBuf = new byte[16];

    private XInputBridgeClient() {
    }

    public static synchronized void startIfNeeded() {
        if (!Platform.isWindows() || running) {
            return;
        }
        try {
            String javaBin = resolveJavaBinary();
            if (javaBin == null) {
                LOGGER.warn("Could not locate Java executable for XInput bridge helper");
                return;
            }
            Path jnaJar = resolveJnaJarPath();
            if (jnaJar == null || !Files.exists(jnaJar)) {
                LOGGER.warn("Could not locate JNA jar on disk for XInput bridge helper");
                return;
            }
            Path classDir = extractBridgeClass();
            if (classDir == null) {
                LOGGER.warn("Could not stage XInputBridgeMain class for XInput bridge helper");
                return;
            }

            String classpath = classDir.toAbsolutePath() + File.pathSeparator + jnaJar.toAbsolutePath();
            ProcessBuilder pb = new ProcessBuilder(
                    javaBin,
                    "-Xms8m",
                    "-Xmx16m",
                    "-XX:TieredStopAtLevel=1",
                    "-Djava.awt.headless=true",
                    "-cp",
                    classpath,
                    XInputBridgeMain.class.getName()
            );
            // Strip Steam environment variables so Steam never attaches gameoverlayrenderer64.dll
            // or Spacewar's XInput hook to the bridge helper process.
            Map<String, String> env = pb.environment();
            env.remove("SteamAppId");
            env.remove("SteamGameId");
            env.remove("SteamOverlayGameId");
            env.remove("EnableConfiguratorSupport");
            env.remove("SDL_GAMECONTROLLER_IGNORE_DEVICES");
            env.remove("SDL_GAMECONTROLLER_IGNORE_DEVICES_EXCEPT");
            env.remove("SteamVirtualGamepadInfo");

            Process proc = pb.start();

            Thread errDrainer = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getErrorStream(), StandardCharsets.UTF_8))) {
                    while (br.readLine() != null) {
                        // discard JVM native-access warnings
                    }
                } catch (Throwable ignored) {
                }
            }, "Controlify-XInputBridge-Err");
            errDrainer.setDaemon(true);
            errDrainer.start();

            CompletableFuture<Boolean> readyFuture = new CompletableFuture<>();
            Thread outReader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.startsWith("S ")) {
                            parseStateLine(line);
                        } else if (line.equals("READY")) {
                            readyFuture.complete(true);
                        } else if (line.startsWith("ERR:")) {
                            LOGGER.warn("XInput bridge helper reported error: {}", line);
                            readyFuture.complete(false);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    readyFuture.complete(false);
                    for (int i = 0; i < MAX_SLOTS; i++) {
                        SLOTS.set(i, SlotState.DISCONNECTED);
                    }
                    running = false;
                }
            }, "Controlify-XInputBridge-Out");
            outReader.setDaemon(true);
            outReader.start();

            boolean ready;
            try {
                ready = readyFuture.get(4, TimeUnit.SECONDS);
            } catch (Throwable t) {
                LOGGER.warn("Timed out waiting for XInput bridge helper", t);
                proc.destroyForcibly();
                return;
            }

            if (!ready) {
                proc.destroyForcibly();
                return;
            }

            bridgeProcess = proc;
            commandWriter = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
            running = true;

            if (!shutdownHookRegistered) {
                shutdownHookRegistered = true;
                Runtime.getRuntime().addShutdownHook(new Thread(XInputBridgeClient::shutdown, "Controlify-XInputBridge-Shutdown"));
            }

            LOGGER.log("Started unhooked XInput bridge helper (fallback for Xbox controllers hidden by Steam Spacewar hook)");
        } catch (Throwable t) {
            LOGGER.warn("Failed to start XInput bridge helper", t);
        }
    }

    public static synchronized void shutdown() {
        running = false;
        BufferedWriter writer = commandWriter;
        commandWriter = null;
        if (writer != null) {
            try {
                writer.close();
            } catch (Throwable ignored) {
            }
        }
        Process proc = bridgeProcess;
        bridgeProcess = null;
        if (proc != null) {
            try {
                if (!proc.waitFor(400, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                proc.destroyForcibly();
            } catch (Throwable ignored) {
                proc.destroyForcibly();
            }
        }
        for (int i = 0; i < MAX_SLOTS; i++) {
            SLOTS.set(i, SlotState.DISCONNECTED);
        }
    }

    public static boolean isRunning() {
        return running;
    }

    public static SlotState getSlotState(int slot) {
        if (slot < 0 || slot >= MAX_SLOTS) {
            return SlotState.DISCONNECTED;
        }
        SlotState state = SLOTS.get(slot);
        return state != null ? state : SlotState.DISCONNECTED;
    }

    /**
     * Returns true when slot {@code slot} is physically connected in the unhooked bridge
     * AND Minecraft's own JVM cannot see it via in-process XInput (because Steam's
     * {@code gameoverlayrenderer64.dll} hid it under AppID 480).
     */
    public static boolean shouldExposeBridgedSlot(int slot) {
        if (!running || slot < 0 || slot >= MAX_SLOTS) {
            return false;
        }
        if (!getSlotState(slot).connected()) {
            return false;
        }
        return !isInProcessXInputConnected(slot);
    }

    public static boolean isInProcessXInputConnected(int slot) {
        if (!Platform.isWindows() || slot < 0 || slot >= MAX_SLOTS) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastInProcessProbeMs >= IN_PROCESS_PROBE_INTERVAL_MS) {
            refreshInProcessXInputProbe();
            lastInProcessProbeMs = now;
        }
        return cachedInProcessConnected[slot];
    }

    private static void refreshInProcessXInputProbe() {
        if (!inProcessXInputProbed) {
            inProcessXInputProbed = true;
            for (String libName : new String[]{ "xinput1_4", "xinput1_3", "xinput9_1_0" }) {
                try {
                    NativeLibrary lib = NativeLibrary.getInstance(libName);
                    inProcessXInputGetState = lib.getFunction("XInputGetState");
                    break;
                } catch (UnsatisfiedLinkError ignored) {
                }
            }
        }
        Function fn = inProcessXInputGetState;
        if (fn == null) {
            for (int i = 0; i < MAX_SLOTS; i++) {
                cachedInProcessConnected[i] = false;
            }
            return;
        }
        for (int i = 0; i < MAX_SLOTS; i++) {
            try {
                int rc = (int) fn.invoke(Integer.class, new Object[]{ i, inProcessProbeBuf });
                cachedInProcessConnected[i] = (rc == ERROR_SUCCESS);
            } catch (Throwable ignored) {
                cachedInProcessConnected[i] = false;
            }
        }
    }

    public static synchronized void setRumble(int slot, float strong, float weak) {
        BufferedWriter writer = commandWriter;
        if (!running || writer == null || slot < 0 || slot >= MAX_SLOTS) {
            return;
        }
        int left = Math.round(Math.max(0f, Math.min(1f, strong)) * 65535f);
        int right = Math.round(Math.max(0f, Math.min(1f, weak)) * 65535f);
        try {
            writer.write("R " + slot + " " + left + " " + right);
            writer.newLine();
            writer.flush();
        } catch (IOException ignored) {
        }
    }

    private static void parseStateLine(String line) {
        String[] parts = line.split(" ");
        if (parts.length != 10) return;
        try {
            int slot = Integer.parseInt(parts[1]);
            if (slot < 0 || slot >= MAX_SLOTS) return;
            boolean conn = "1".equals(parts[2]);
            if (!conn) {
                SLOTS.set(slot, SlotState.DISCONNECTED);
                return;
            }
            int buttons = Integer.parseInt(parts[3]);
            int lt = Integer.parseInt(parts[4]);
            int rt = Integer.parseInt(parts[5]);
            short lx = (short) Integer.parseInt(parts[6]);
            short ly = (short) Integer.parseInt(parts[7]);
            short rx = (short) Integer.parseInt(parts[8]);
            short ry = (short) Integer.parseInt(parts[9]);
            SLOTS.set(slot, new SlotState(true, buttons, lt, rt, lx, ly, rx, ry));
        } catch (NumberFormatException ignored) {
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
        if (javaHome == null) return null;
        Path bin = Path.of(javaHome, "bin", Platform.isWindows() ? "javaw.exe" : "java");
        if (Files.isRegularFile(bin)) return bin.toAbsolutePath().toString();
        Path fallback = Path.of(javaHome, "bin", Platform.isWindows() ? "java.exe" : "java");
        return Files.isRegularFile(fallback) ? fallback.toAbsolutePath().toString() : null;
    }

    private static @Nullable Path resolveJnaJarPath() {
        try {
            URL location = Native.class.getProtectionDomain().getCodeSource().getLocation();
            if (location != null) {
                Path resolved = urlToLocalPath(location);
                if (resolved != null && Files.exists(resolved)) {
                    return resolved;
                }
            }
        } catch (Throwable ignored) {
        }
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

    private static @Nullable Path extractBridgeClass() throws IOException {
        String relPath = XInputBridgeMain.class.getName().replace('.', '/') + ".class";
        try (InputStream is = XInputBridgeMain.class.getClassLoader().getResourceAsStream(relPath)) {
            if (is == null) return null;
            Path tempRoot = Files.createTempDirectory("controlify-xinput-bridge-");
            tempRoot.toFile().deleteOnExit();
            Path classFile = tempRoot.resolve(relPath);
            Files.createDirectories(classFile.getParent());
            Files.copy(is, classFile, StandardCopyOption.REPLACE_EXISTING);
            classFile.toFile().deleteOnExit();
            return tempRoot;
        }
    }
}
