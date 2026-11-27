package dev.isxander.controlify.controller.touchpad;

import org.joml.Vector2f;
import org.joml.Vector2fc;

import java.util.ArrayList;
import java.util.List;

public record Touchpads(Touchpad[] touchpads) {
    public static final class Touchpad {
        /** Reject jumps larger than this in one tick (e.g. finger index reuse after rapid lift). */
        private static final float MAX_SINGLE_TICK_DELTA = 0.35f;
        /** Filter sub-millimetre micro-jitter when a thumb rests motionless on the pad (20 TPS tick delta). */
        private static final float MICRO_DEADZONE = 0.0015f;
        /** Residual micro-deadzone for high-rate per-frame deltas (filters resting noise without dropping slow motion). */
        private static final float FRAME_MICRO_DEADZONE = 0.0004f;

        private List<Finger> fingers;
        private List<Finger> prevFingers;

        private List<Finger> liveFingers;
        private final Vector2f framePrimaryDelta = new Vector2f();
        private final Vector2f frameTwoFingerDelta = new Vector2f();
        private int primaryResidualFingerId = -1;
        private final Vector2f primaryResidual = new Vector2f();
        private final Vector2f twoFingerResidual = new Vector2f();

        private final int maxFingers;

        public Touchpad(int maxFingers) {
            this.fingers = new ArrayList<>();
            this.prevFingers = new ArrayList<>();
            this.liveFingers = new ArrayList<>();
            this.maxFingers = maxFingers;
        }

        public List<Finger> fingersNow() {
            return fingers;
        }

        public List<Finger> fingersThen() {
            return prevFingers;
        }

        public List<Finger> liveFingersNow() {
            return liveFingers;
        }

        public void pushFingers(List<Finger> fingers) {
            prevFingers = this.fingers;
            this.fingers = List.copyOf(fingers);
        }

        /**
         * Updates live per-render-frame finger positions and computes residual-filtered
         * per-frame primary and two-finger deltas cleanly separate from the 20 TPS tick history.
         */
        public void pushFrameFingers(List<Finger> nextFingers) {
            List<Finger> prevLive = this.liveFingers;
            this.liveFingers = List.copyOf(nextFingers);

            // Primary finger delta with residual accumulator
            if (this.liveFingers.isEmpty() || prevLive.isEmpty()) {
                this.framePrimaryDelta.zero();
                this.primaryResidual.zero();
                this.primaryResidualFingerId = this.liveFingers.isEmpty() ? -1 : this.liveFingers.get(0).id();
            } else {
                Finger now = this.liveFingers.get(0);
                Finger prev = findFingerById(prevLive, now.id());
                if (prev == null) {
                    this.framePrimaryDelta.zero();
                    this.primaryResidual.zero();
                    this.primaryResidualFingerId = now.id();
                } else {
                    if (this.primaryResidualFingerId != now.id()) {
                        this.primaryResidual.zero();
                        this.primaryResidualFingerId = now.id();
                    }
                    float dx = now.position().x() - prev.position().x();
                    float dy = now.position().y() - prev.position().y();
                    if (Math.abs(dx) > MAX_SINGLE_TICK_DELTA || Math.abs(dy) > MAX_SINGLE_TICK_DELTA) {
                        this.framePrimaryDelta.zero();
                        this.primaryResidual.zero();
                    } else {
                        this.primaryResidual.add(dx, dy);
                        if (Math.hypot(this.primaryResidual.x, this.primaryResidual.y) >= FRAME_MICRO_DEADZONE) {
                            this.framePrimaryDelta.set(this.primaryResidual);
                            this.primaryResidual.zero();
                        } else {
                            this.framePrimaryDelta.zero();
                        }
                    }
                }
            }

            // Two-finger delta with residual accumulator
            if (this.liveFingers.size() < 2 || prevLive.size() < 2) {
                this.frameTwoFingerDelta.zero();
                this.twoFingerResidual.zero();
            } else {
                float sumX = 0f;
                float sumY = 0f;
                int matched = 0;
                for (Finger now : this.liveFingers) {
                    Finger prev = findFingerById(prevLive, now.id());
                    if (prev != null) {
                        float dx = now.position().x() - prev.position().x();
                        float dy = now.position().y() - prev.position().y();
                        if (Math.abs(dx) <= MAX_SINGLE_TICK_DELTA && Math.abs(dy) <= MAX_SINGLE_TICK_DELTA) {
                            sumX += dx;
                            sumY += dy;
                            matched++;
                        }
                    }
                }
                if (matched < 2) {
                    this.frameTwoFingerDelta.zero();
                    this.twoFingerResidual.zero();
                } else {
                    this.twoFingerResidual.add(sumX / matched, sumY / matched);
                    if (Math.hypot(this.twoFingerResidual.x, this.twoFingerResidual.y) >= FRAME_MICRO_DEADZONE) {
                        this.frameTwoFingerDelta.set(this.twoFingerResidual);
                        this.twoFingerResidual.zero();
                    } else {
                        this.frameTwoFingerDelta.zero();
                    }
                }
            }
        }

        /**
         * Returns the movement delta of the primary active finger since the previous render frame.
         */
        public Vector2f framePrimaryDelta() {
            return new Vector2f(framePrimaryDelta);
        }

        /**
         * Returns the average two-finger movement delta since the previous render frame.
         */
        public Vector2f frameTwoFingerDelta() {
            return new Vector2f(frameTwoFingerDelta);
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
