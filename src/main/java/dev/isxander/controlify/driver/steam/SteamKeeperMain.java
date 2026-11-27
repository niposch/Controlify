package dev.isxander.controlify.driver.steam;

import com.sun.jna.Function;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import com.sun.jna.WString;

import java.nio.charset.StandardCharsets;

/**
 * Tiny standalone helper process that initializes the Steamworks API out-of-process.
 * <p>
 * Running {@code SteamAPI_InitFlat} in a dedicated tiny child process keeps Steam's
 * in-process overlay/input hook library ({@code gameoverlayrenderer64.dll}) out of
 * Minecraft's JVM. That way:
 * <ul>
 *     <li>Steam still recognizes a game session and disables Desktop Mode (mouse/keyboard
 *     emulation) on Steam Controller and Steam Deck when Minecraft is launched standalone.</li>
 *     <li>Minecraft's own JVM keeps unhooked native Windows XInput / GameInput / RawInput
 *     access so Xbox and third-party XInput controllers work normally alongside Steam
 *     Controllers (both at startup and when hot-plugged).</li>
 * </ul>
 * The helper blocks on stdin EOF (and checks parent process liveness) so it exits
 * immediately whenever Minecraft closes or terminates unexpectedly.
 */
public final class SteamKeeperMain {
    private static final int STEAM_ERR_MSG_SIZE = 1024;
    private static final int K_E_STEAM_API_INIT_RESULT_OK = 0;
    private static final int K_E_STEAM_API_INIT_RESULT_NO_STEAM_CLIENT = 2;

    private SteamKeeperMain() {
    }

    public static void main(String[] args) {
        if (args.length < 2) {
            System.out.println("ERR:ARGS:Missing arguments");
            System.out.flush();
            return;
        }

        String steamLibPath = args[0];
        String appId = args[1];

        try {
            if (!appId.isEmpty() && !"-".equals(appId)) {
                setProcessEnv("SteamAppId", appId);
                setProcessEnv("SteamGameId", appId);
            }

            NativeLibrary steamLib = NativeLibrary.getInstance(steamLibPath);

            Function isSteamRunning = steamLib.getFunction("SteamAPI_IsSteamRunning");
            byte running = (byte) isSteamRunning.invoke(Byte.class, new Object[0]);
            if (running == 0) {
                System.out.println("NO_STEAM");
                System.out.flush();
                return;
            }

            Function initFlat = steamLib.getFunction("SteamAPI_InitFlat");
            byte[] errBuf = new byte[STEAM_ERR_MSG_SIZE];
            int res = (int) initFlat.invoke(Integer.class, new Object[]{ errBuf });

            if (res == K_E_STEAM_API_INIT_RESULT_OK) {
                System.out.println("OK");
                System.out.flush();
            } else if (res == K_E_STEAM_API_INIT_RESULT_NO_STEAM_CLIENT) {
                System.out.println("NO_STEAM");
                System.out.flush();
                return;
            } else {
                System.out.println("ERR:" + res + ":" + readCString(errBuf));
                System.out.flush();
                return;
            }

            Function runCallbacks = findOptional(steamLib, "SteamAPI_RunCallbacks");
            Function shutdown = findOptional(steamLib, "SteamAPI_Shutdown");

            // Exit promptly as soon as the parent JVM closes the pipe or crashes.
            Thread stdinWatcher = new Thread(() -> {
                try {
                    while (System.in.read() != -1) {
                        // Drain any bytes; EOF signals parent shutdown.
                    }
                } catch (Throwable ignored) {
                }
                safeShutdown(shutdown);
                Runtime.getRuntime().halt(0);
            }, "SteamKeeper-StdinWatcher");
            stdinWatcher.setDaemon(true);
            stdinWatcher.start();

            ProcessHandle parent = ProcessHandle.current().parent().orElse(null);
            while (parent == null || parent.isAlive()) {
                if (runCallbacks != null) {
                    try {
                        runCallbacks.invokeVoid(new Object[0]);
                    } catch (Throwable ignored) {
                    }
                }
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    break;
                }
            }

            safeShutdown(shutdown);
        } catch (Throwable t) {
            System.out.println("ERR:EXCEPTION:" + t.getClass().getSimpleName() + ": " + t.getMessage());
            System.out.flush();
        }
    }

    private static Function findOptional(NativeLibrary lib, String name) {
        try {
            return lib.getFunction(name);
        } catch (UnsatisfiedLinkError e) {
            return null;
        }
    }

    private static void safeShutdown(Function shutdown) {
        if (shutdown != null) {
            try {
                shutdown.invokeVoid(new Object[0]);
            } catch (Throwable ignored) {
            }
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
