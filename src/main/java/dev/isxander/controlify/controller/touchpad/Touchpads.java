package dev.isxander.controlify.controller.touchpad;

import org.joml.Vector2f;
import org.joml.Vector2fc;

import java.util.ArrayList;
import java.util.List;

public record Touchpads(Touchpad[] touchpads) {
    public static final class Touchpad {
        /** Reject jumps larger than this in one tick (e.g. finger index reuse after rapid lift). */
        private static final float MAX_SINGLE_TICK_DELTA = 0.35f;
        /** Filter sub-millimetre micro-jitter when a thumb rests motionless on the pad. */
        private static final float MICRO_DEADZONE = 0.0015f;

        private List<Finger> fingers;
        private List<Finger> prevFingers;

        private final int maxFingers;

        public Touchpad(int maxFingers) {
            this.fingers = new ArrayList<>();
            this.prevFingers = new ArrayList<>();
            this.maxFingers = maxFingers;
        }

        public List<Finger> fingersNow() {
            return fingers;
        }

        public List<Finger> fingersThen() {
            return prevFingers;
        }

        public void pushFingers(List<Finger> fingers) {
            prevFingers = this.fingers;
            this.fingers = List.copyOf(fingers);
        }

        public int maxFingers() {
            return maxFingers;
        }

        /**
         * Returns the movement delta of the first active finger between the previous and current
         * tick, or (0, 0) if the finger just touched down or jumped discontinuously.
         */
        public Vector2f primaryFingerDelta() {
            if (fingers.isEmpty() || prevFingers.isEmpty()) {
                return new Vector2f();
            }
            Finger now = fingers.get(0);
            Finger prev = findFingerById(prevFingers, now.id());
            if (prev == null) {
                return new Vector2f();
            }
            return safeDelta(prev, now);
        }

        /**
         * Returns the average movement delta when at least two fingers are touching this pad
         * (useful for two-finger scroll on single-touchpad controllers like DualSense).
         */
        public Vector2f twoFingerDelta() {
            if (fingers.size() < 2 || prevFingers.size() < 2) {
                return new Vector2f();
            }
            float sumX = 0f;
            float sumY = 0f;
            int matched = 0;
            for (Finger now : fingers) {
                Finger prev = findFingerById(prevFingers, now.id());
                if (prev != null) {
                    Vector2f d = safeDelta(prev, now);
                    sumX += d.x;
                    sumY += d.y;
                    matched++;
                }
            }
            if (matched < 2) {
                return new Vector2f();
            }
            return new Vector2f(sumX / matched, sumY / matched);
        }

        private static Finger findFingerById(List<Finger> list, int id) {
            for (Finger f : list) {
                if (f.id() == id) {
                    return f;
                }
            }
            return null;
        }

        private static Vector2f safeDelta(Finger prev, Finger now) {
            float dx = now.position().x() - prev.position().x();
            float dy = now.position().y() - prev.position().y();
            if (Math.abs(dx) > MAX_SINGLE_TICK_DELTA || Math.abs(dy) > MAX_SINGLE_TICK_DELTA) {
                return new Vector2f();
            }
            if (Math.hypot(dx, dy) < MICRO_DEADZONE) {
                return new Vector2f();
            }
            return new Vector2f(dx, dy);
        }
    }

    /**
     * @param position position of finger on touchpad, in range [0, 1] where (0, 0) is top-left and (1, 1) is bottom-right
     * @param pressure pressure of finger on touchpad, in range [0, 1]. can be 0 if finger is resting on touchpad
     */
    public record Finger(int id, Vector2fc position, float pressure) {

    }
}
