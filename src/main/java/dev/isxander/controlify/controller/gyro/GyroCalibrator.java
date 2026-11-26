package dev.isxander.controlify.controller.gyro;

import org.joml.Vector3f;

/**
 * Implements rolling gyro calibration using exponential moving average
 * for background bias estimation during periods of stable angular velocity.
 * Backported from Controlify v4: uses accelerometer steadiness, stationary
 * sample spread, and a minimum stationary time window so smooth pans or high
 * sample rates are never mistakenly learned as bias.
 */
public class GyroCalibrator {
    private static final float EMA_ALPHA = 0.001f;
    private static final float STATIONARY_THRESHOLD = 0.02f;
    private static final int MIN_STATIONARY_SAMPLES = 10;
    private static final long MIN_STATIONARY_NANOS = 100_000_000L;
    private static final float ACCEL_STEADY_THRESHOLD = 0.5f;

    private final GyroState biasEstimate = new GyroState(0, 0, 0);

    private int stationarySampleCount = 0;
    private long stationaryStartNanos = 0L;
    private final Vector3f windowMin = new Vector3f();
    private final Vector3f windowMax = new Vector3f();

    private boolean hasAccelData = false;
    private final Vector3f latestAccel = new Vector3f();
    private boolean accelWindowValid = false;
    private final Vector3f accelWindowMin = new Vector3f();
    private final Vector3f accelWindowMax = new Vector3f();

    public void updateAccel(float x, float y, float z) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
            return;
        }
        this.hasAccelData = true;
        this.latestAccel.set(x, y, z);
        if (!this.accelWindowValid) {
            this.accelWindowMin.set(x, y, z);
            this.accelWindowMax.set(x, y, z);
            this.accelWindowValid = true;
        } else {
            this.accelWindowMin.min(this.latestAccel);
            this.accelWindowMax.max(this.latestAccel);
        }
    }

    private void resetAccelWindow() {
        this.accelWindowValid = this.hasAccelData;
        this.accelWindowMin.set(this.latestAccel);
        this.accelWindowMax.set(this.latestAccel);
    }

    private boolean isAccelSteady() {
        return !this.hasAccelData
                || (this.accelWindowMax.x - this.accelWindowMin.x < ACCEL_STEADY_THRESHOLD
                && this.accelWindowMax.y - this.accelWindowMin.y < ACCEL_STEADY_THRESHOLD
                && this.accelWindowMax.z - this.accelWindowMin.z < ACCEL_STEADY_THRESHOLD);
    }

    public void update(GyroStateC rawGyroState) {
        update(System.nanoTime(), rawGyroState);
    }

    public void update(long timeNanos, GyroStateC rawGyroState) {
        float x = rawGyroState.pitch();
        float y = rawGyroState.yaw();
        float z = rawGyroState.roll();
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
            this.stationarySampleCount = 0;
            return;
        }

        if (isStationary(x, y, z)) {
            if (this.stationarySampleCount == 0) {
                this.stationaryStartNanos = timeNanos;
            }
            this.stationarySampleCount++;

            if (this.stationarySampleCount >= MIN_STATIONARY_SAMPLES
                    && timeNanos - this.stationaryStartNanos >= MIN_STATIONARY_NANOS) {
                this.biasEstimate.x = (1 - EMA_ALPHA) * this.biasEstimate.x + EMA_ALPHA * x;
                this.biasEstimate.y = (1 - EMA_ALPHA) * this.biasEstimate.y + EMA_ALPHA * y;
                this.biasEstimate.z = (1 - EMA_ALPHA) * this.biasEstimate.z + EMA_ALPHA * z;
            }
        } else {
            this.stationarySampleCount = 0;
            this.windowMin.set(x, y, z);
            this.windowMax.set(x, y, z);
            this.resetAccelWindow();
        }
    }

    public GyroState applyCalibration(GyroStateC rawGyroState) {
        return new GyroState(
                rawGyroState.pitch() - biasEstimate.pitch(),
                rawGyroState.yaw() - biasEstimate.yaw(),
                rawGyroState.roll() - biasEstimate.roll()
        );
    }

    private boolean isStationary(float x, float y, float z) {
        if (Math.abs(x - this.biasEstimate.x) >= STATIONARY_THRESHOLD
                || Math.abs(y - this.biasEstimate.y) >= STATIONARY_THRESHOLD
                || Math.abs(z - this.biasEstimate.z) >= STATIONARY_THRESHOLD) {
            return false;
        }
        if (this.stationarySampleCount == 0) {
            this.windowMin.set(x, y, z);
            this.windowMax.set(x, y, z);
            this.resetAccelWindow();
        }
        this.windowMin.min(new Vector3f(x, y, z));
        this.windowMax.max(new Vector3f(x, y, z));
        return this.isAccelSteady()
                && this.windowMax.x - this.windowMin.x < STATIONARY_THRESHOLD
                && this.windowMax.y - this.windowMin.y < STATIONARY_THRESHOLD
                && this.windowMax.z - this.windowMin.z < STATIONARY_THRESHOLD;
    }

    public GyroStateC getCurrentBias() {
        return new GyroState(this.biasEstimate);
    }

    public void setBias(GyroStateC bias) {
        biasEstimate.set(bias.pitch(), bias.yaw(), bias.roll());
        stationarySampleCount = 0;
    }

    public void reset() {
        biasEstimate.set(0, 0, 0);
        stationarySampleCount = 0;
        hasAccelData = false;
        accelWindowValid = false;
    }
}
