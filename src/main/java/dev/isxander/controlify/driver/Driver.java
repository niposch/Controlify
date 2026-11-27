package dev.isxander.controlify.driver;

import dev.isxander.controlify.controller.ControllerEntity;

public interface Driver {
    default void addComponents(ControllerEntity controller) {}

    default void update(ControllerEntity controller, boolean outOfFocus) {}

    /**
     * Lightweight per-render-frame hardware poll for low-latency continuous inputs
     * (analogue sticks, gyro, touchpads, CapSense) and between-tick button press latching.
     * Slow/tick-rate operations (rumble, battery, LED, 20 TPS binding edges) stay in {@link #update}.
     */
    default void pollFrame(ControllerEntity controller, boolean outOfFocus) {}

    default void close() {}
}
