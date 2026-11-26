package dev.isxander.controlify.driver.steam;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Packed little-endian HID haptic reports for Valve controllers, matching SDL's
 * {@code controller_structs.h} and Controlify v4's {@code SteamHapticReports}.
 * <ul>
 *   <li>{@link Output}: HID output reports for the 2026 Steam Controller ("Triton"),
 *       sent directly via {@code SDL_SendGamepadEffect}.</li>
 *   <li>{@link Feature}: legacy HID feature reports (Steam Deck).</li>
 * </ul>
 */
public final class SteamHapticReports {
    public static final byte TYPE_OFF = 0;
    public static final byte TYPE_TICK = 1;
    public static final byte TYPE_CLICK = 2;
    public static final byte TYPE_TONE = 3;
    public static final byte TYPE_RUMBLE = 4;
    public static final byte TYPE_NOISE = 5;
    public static final byte TYPE_SCRIPT = 6;
    public static final byte TYPE_LOG_SWEEP = 7;

    /** Output reports of the 2026 Steam Controller ("Triton"). */
    public static final class Output {
        public static final byte TRACKPAD_LEFT = 0;
        public static final byte TRACKPAD_RIGHT = 1;
        public static final byte TRACKPAD_BOTH = 2;
        public static final byte INTERNAL_LEFT = 3;
        public static final byte INTERNAL_RIGHT = 4;
        public static final byte INTERNAL_BOTH = 5;

        /** Pulse reports swap the left/right trackpad indices; internal indices are unchanged. */
        public static final byte PULSE_TRACKPAD_LEFT = 1;
        public static final byte PULSE_TRACKPAD_RIGHT = 0;
        public static final byte PULSE_TRACKPAD_BOTH = 2;

        public static final byte ID_HAPTIC_RUMBLE = (byte) 0x80;
        public static final byte ID_HAPTIC_PULSE = (byte) 0x81;
        public static final byte ID_HAPTIC_COMMAND = (byte) 0x82;
        public static final byte ID_HAPTIC_LFO_TONE = (byte) 0x83;
        public static final byte ID_HAPTIC_LOG_SWEEP = (byte) 0x84;
        public static final byte ID_HAPTIC_SCRIPT = (byte) 0x85;

        /** {@code MsgHapticRumble} (10 bytes). */
        public static byte[] rumble(int leftSpeed, int rightSpeed) {
            byte[] buf = new byte[10];
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            bb.put(0, ID_HAPTIC_RUMBLE);
            bb.put(1, (byte) 0);
            bb.putShort(2, (short) 0);
            bb.putShort(4, (short) leftSpeed);
            bb.put(6, (byte) 0);
            bb.putShort(7, (short) rightSpeed);
            bb.put(9, (byte) 0);
            return buf;
        }

        /** {@code MsgHapticPulse} (8 bytes). */
        public static byte[] pulse(byte side, int onMicros, int offMicros, int repeatCount) {
            byte[] buf = new byte[8];
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            bb.put(0, ID_HAPTIC_PULSE);
            bb.put(1, side);
            bb.putShort(2, (short) onMicros);
            bb.putShort(4, (short) offMicros);
            bb.putShort(6, (short) repeatCount);
            return buf;
        }

        /** {@code MsgHapticCommand} (4 bytes). Supports trackpad targets and OFF/TICK/CLICK. */
        public static byte[] command(byte side, byte command, int gainDb) {
            byte[] buf = new byte[4];
            buf[0] = ID_HAPTIC_COMMAND;
            buf[1] = side;
            buf[2] = command;
            buf[3] = (byte) gainDb;
            return buf;
        }

        /** {@code MsgHapticLfoTone} (10 bytes). */
        public static byte[] lfoTone(byte side, int gainDb, int frequency, int durationMs, int lfoFrequency, int lfoDepth) {
            byte[] buf = new byte[10];
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            bb.put(0, ID_HAPTIC_LFO_TONE);
            bb.put(1, side);
            bb.put(2, (byte) gainDb);
            bb.putShort(3, (short) frequency);
            bb.putShort(5, (short) durationMs);
            bb.putShort(7, (short) lfoFrequency);
            bb.put(9, (byte) lfoDepth);
            return buf;
        }

        /** {@code MsgHapticLogSweep} (9 bytes). */
        public static byte[] logSweep(byte side, int gainDb, int durationMs, int startFrequency, int endFrequency) {
            byte[] buf = new byte[9];
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            bb.put(0, ID_HAPTIC_LOG_SWEEP);
            bb.put(1, side);
            bb.put(2, (byte) gainDb);
            bb.putShort(3, (short) durationMs);
            bb.putShort(5, (short) startFrequency);
            bb.putShort(7, (short) endFrequency);
            return buf;
        }

        /** {@code MsgHapticScript} (4 bytes). */
        public static byte[] script(byte side, int scriptId, int gainDb) {
            byte[] buf = new byte[4];
            buf[0] = ID_HAPTIC_SCRIPT;
            buf[1] = side;
            buf[2] = (byte) scriptId;
            buf[3] = (byte) gainDb;
            return buf;
        }

        private Output() {
        }
    }

    /** Legacy feature reports (Steam Deck). */
    public static final class Feature {
        public static final byte SIDE_LEFT = 0x01;
        public static final byte SIDE_RIGHT = 0x02;
        public static final byte SIDE_BOTH = 0x03;

        public static final int REPORT_BYTES = 65;

        public static final byte ID_TRIGGER_HAPTIC_PULSE = (byte) 0x8F;
        public static final byte ID_TRIGGER_HAPTIC_CMD = (byte) 0xEA;
        public static final byte ID_TRIGGER_RUMBLE_CMD = (byte) 0xEB;

        public static byte[] triggerHaptic(byte side, byte cmd, int gainDb, int frequency, int durationMs) {
            byte[] buf = new byte[REPORT_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            bb.put(1, ID_TRIGGER_HAPTIC_CMD);
            bb.put(2, (byte) 18); // payload size
            int base = 3;
            bb.put(base, side);
            bb.put(base + 1, cmd);
            bb.put(base + 3, (byte) gainDb);
            bb.putShort(base + 4, (short) frequency);
            bb.putShort(base + 6, (short) durationMs);
            return buf;
        }

        public static byte[] fireHapticPulse(byte pad, int durationMicros, int intervalMicros, int count, int gainDb) {
            byte[] buf = new byte[REPORT_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            bb.put(1, ID_TRIGGER_HAPTIC_PULSE);
            bb.put(2, (byte) 10);
            int base = 3;
            bb.put(base, pad);
            bb.putShort(base + 1, (short) durationMicros);
            bb.putShort(base + 3, (short) intervalMicros);
            bb.putShort(base + 5, (short) count);
            bb.putShort(base + 7, (short) gainDb);
            return buf;
        }

        private Feature() {
        }
    }

    private SteamHapticReports() {
    }
}
