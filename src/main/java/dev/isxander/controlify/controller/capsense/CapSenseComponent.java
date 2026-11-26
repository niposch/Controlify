package dev.isxander.controlify.controller.capsense;

import dev.isxander.controlify.controller.impl.ECSComponentImpl;
import dev.isxander.controlify.utils.CUtil;
import net.minecraft.resources.Identifier;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Tracks live state of capacitive touch sensors (thumbstick touch, grip sense, touchpad touch).
 */
public class CapSenseComponent extends ECSComponentImpl {
    public static final Identifier ID = CUtil.rl("capsense");

    private final Set<Identifier> sensors;
    private Set<Identifier> touched = Set.of();

    public CapSenseComponent(Set<Identifier> sensors) {
        this.sensors = Set.copyOf(sensors);
    }

    public Set<Identifier> sensors() {
        return this.sensors;
    }

    public boolean isTouched(Identifier sensor) {
        return this.touched.contains(sensor);
    }

    public Set<Identifier> touched() {
        return Collections.unmodifiableSet(this.touched);
    }

    public void updateTouched(Set<Identifier> currentlyTouched) {
        this.touched = currentlyTouched.isEmpty() ? Set.of() : new HashSet<>(currentlyTouched);
    }

    @Override
    public Identifier id() {
        return ID;
    }
}
