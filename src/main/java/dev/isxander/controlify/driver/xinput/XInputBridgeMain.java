package dev.isxander.controlify.driver.xinput;

import com.sun.jna.Function;
import com.sun.jna.NativeLibrary;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Tiny standalone helper process that reads native Windows XInput controllers
 * outside Minecraft's JVM.
 * <p>
 * When Minecraft runs standalone while Steam is open, Controlify initializes
 * {@code SteamAPI_InitFlat(480)} in-process so Steam recognizes Minecraft's
 * foreground window PID and disables Desktop Mode (mouse/keyboard emulation) on
 * Steam Controllers and Steam Deck. On Windows, initializing Spacewar (AppID 480)
 * loads {@code gameoverlayrenderer64.dll} into Minecraft's JVM and hooks XInput,
 * hiding physical Xbox/XInput controllers with {@code ERROR_DEVICE_NOT_CONNECTED}.
 * <p>
 * Because this tiny helper process never loads {@code steam_api64.dll} or
 * {@code gameoverlayrenderer64.dll} and runs with Steam environment variables
 * stripped, Windows delivers unhooked {@code XInputGetState} and
 * {@code XInputSetState} access to all 4 XInput slots (0..3).
 * <p>
 * Protocol:
 * <ul>
 *     <li>stdout: {@code S <slot> <connected:0|1> <buttons> <lt> <rt> <lx> <ly> <rx> <ry>}</li>
 *     <li>stdout: {@code READY} after initial scan of all 4 slots</li>
 *     <li>stdin: {@code R <slot> <leftMotor:0..65535> <rightMotor:0..65535>} for rumble</li>
 * </ul>
 * Exits immediately on stdin EOF or when the parent JVM exits.
 */
public final class XInputBridgeMain {
    private static final int MAX_SLOTS = 4;
    private static final int ERROR_SUCCESS = 0;
    private static final int POLL_INTERVAL_MS = 4;
    private static final int DISCONNECTED_RESCAN_TICKS = 60; // ~240ms between scans of empty slots

    private static volatile Function xInputSetStateFn;

    private XInputBridgeMain() {
    }

    public static void main(String[] args) {
        NativeLibrary xinputLib = loadXInputLibrary();
        if (xinputLib == null) {
            System.out.println("ERR:NO_XINPUT");
            System.out.flush();
            return;
        }

        Function xInputGetState;
        try {
            xInputGetState = xinputLib.getFunction("XInputGetState");
        } catch (UnsatisfiedLinkError e) {
            System.out.println("ERR:NO_GET_STATE");
            System.out.flush();
            return;
        }

        try {
            xInputSetStateFn = xinputLib.getFunction("XInputSetState");
        } catch (UnsatisfiedLinkError ignored) {
            xInputSetStateFn = null;
        }

        // Read rumble commands from stdin; exit immediately on EOF when parent closes/crashes.
        Thread stdinReader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    handleCommand(line);
                }
            } catch (Throwable ignored) {
            }
            stopAllRumble();
            Runtime.getRuntime().halt(0);
        }, "XInputBridge-Stdin");
        stdinReader.setDaemon(true);
        stdinReader.start();

        boolean[] connected = new boolean[MAX_SLOTS];
        int[] lastButtons = new int[MAX_SLOTS];
        int[] lastLt = new int[MAX_SLOTS];
        int[] lastRt = new int[MAX_SLOTS];
        short[] lastLx = new short[MAX_SLOTS];
        short[] lastLy = new short[MAX_SLOTS];
        short[] lastRx = new short[MAX_SLOTS];
        short[] lastRy = new short[MAX_SLOTS];

        byte[] rawState = new byte[16];
        ByteBuffer stateBuf = ByteBuffer.wrap(rawState).order(ByteOrder.LITTLE_ENDIAN);

        // Initial synchronous scan of all 4 slots so parent knows what is connected immediately.
        for (int slot = 0; slot < MAX_SLOTS; slot++) {
            int rc = (int) xInputGetState.invoke(Integer.class, new Object[]{ slot, rawState });
            if (rc == ERROR_SUCCESS) {
                connected[slot] = true;
                int buttons = stateBuf.getShort(4) & 0xFFFF;
                int lt = stateBuf.get(6) & 0xFF;
                int rt = stateBuf.get(7) & 0xFF;
                short lx = stateBuf.getShort(8);
                short ly = stateBuf.getShort(10);
                short rx = stateBuf.getShort(12);
                short ry = stateBuf.getShort(14);
                lastButtons[slot] = buttons;
                lastLt[slot] = lt;
                lastRt[slot] = rt;
                lastLx[slot] = lx;
                lastLy[slot] = ly;
                lastRx[slot] = rx;
                lastRy[slot] = ry;
                emitState(slot, true, buttons, lt, rt, lx, ly, rx, ry);
            } else {
                connected[slot] = false;
                emitState(slot, false, 0, 0, 0, (short) 0, (short) 0, (short) 0, (short) 0);
            }
        }
        System.out.println("READY");
        System.out.flush();

        ProcessHandle parent = ProcessHandle.current().parent().orElse(null);
        int tick = 0;
        while (parent == null || parent.isAlive()) {
            boolean anyEmitted = false;
            boolean rescanDisconnected = (tick % DISCONNECTED_RESCAN_TICKS) == 0;
            tick++;

            for (int slot = 0; slot < MAX_SLOTS; slot++) {
                if (!connected[slot] && !rescanDisconnected) {
                    continue;
                }
                int rc = (int) xInputGetState.invoke(Integer.class, new Object[]{ slot, rawState });
                if (rc == ERROR_SUCCESS) {
                    int buttons = stateBuf.getShort(4) & 0xFFFF;
                    int lt = stateBuf.get(6) & 0xFF;
                    int rt = stateBuf.get(7) & 0xFF;
                    short lx = stateBuf.getShort(8);
                    short ly = stateBuf.getShort(10);
                    short rx = stateBuf.getShort(12);
                    short ry = stateBuf.getShort(14);

                    if (!connected[slot]
                            || buttons != lastButtons[slot]
                            || lt != lastLt[slot]
                            || rt != lastRt[slot]
                            || lx != lastLx[slot]
                            || ly != lastLy[slot]
                            || rx != lastRx[slot]
                            || ry != lastRy[slot]) {
                        connected[slot] = true;
                        lastButtons[slot] = buttons;
                        lastLt[slot] = lt;
                        lastRt[slot] = rt;
                        lastLx[slot] = lx;
                        lastLy[slot] = ly;
                        lastRx[slot] = rx;
                        lastRy[slot] = ry;
                        emitState(slot, true, buttons, lt, rt, lx, ly, rx, ry);
                        anyEmitted = true;
                    }
                } else if (connected[slot]) {
                    connected[slot] = false;
                    lastButtons[slot] = 0;
                    lastLt[slot] = 0;
                    lastRt[slot] = 0;
                    lastLx[slot] = 0;
                    lastLy[slot] = 0;
                    lastRx[slot] = 0;
                    lastRy[slot] = 0;
                    emitState(slot, false, 0, 0, 0, (short) 0, (short) 0, (short) 0, (short) 0);
                    anyEmitted = true;
                }
            }

            if (anyEmitted) {
                System.out.flush();
            }

            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException e) {
                break;
            }
        }

        stopAllRumble();
    }

    private static void emitState(int slot, boolean conn, int buttons, int lt, int rt, short lx, short ly, short rx, short ry) {
        StringBuilder sb = new StringBuilder(64);
        sb.append("S ").append(slot).append(' ')
                .append(conn ? '1' : '0').append(' ')
                .append(buttons).append(' ')
                .append(lt).append(' ')
                .append(rt).append(' ')
                .append(lx).append(' ')
                .append(ly).append(' ')
                .append(rx).append(' ')
                .append(ry);
        System.out.println(sb);
    }

    private static void handleCommand(String line) {
        if (!line.startsWith("R ")) return;
        Function fn = xInputSetStateFn;
        if (fn == null) return;
        String[] parts = line.split(" ");
        if (parts.length != 4) return;
        try {
            int slot = Integer.parseInt(parts[1]);
            if (slot < 0 || slot >= MAX_SLOTS) return;
            int left = Math.max(0, Math.min(65535, Integer.parseInt(parts[2])));
            int right = Math.max(0, Math.min(65535, Integer.parseInt(parts[3])));
            byte[] vib = new byte[4];
            ByteBuffer.wrap(vib).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort((short) left)
                    .putShort((short) right);
            fn.invoke(Integer.class, new Object[]{ slot, vib });
        } catch (Throwable ignored) {
        }
    }

    private static void stopAllRumble() {
        Function fn = xInputSetStateFn;
        if (fn == null) return;
        byte[] zero = new byte[4];
        for (int slot = 0; slot < MAX_SLOTS; slot++) {
            try {
                fn.invoke(Integer.class, new Object[]{ slot, zero });
            } catch (Throwable ignored) {
            }
        }
    }

    private static NativeLibrary loadXInputLibrary() {
        String[] candidates = { "xinput1_4", "xinput1_3", "xinput9_1_0" };
        for (String name : candidates) {
            try {
                return NativeLibrary.getInstance(name);
            } catch (UnsatisfiedLinkError ignored) {
            }
        }
        return null;
    }
}
