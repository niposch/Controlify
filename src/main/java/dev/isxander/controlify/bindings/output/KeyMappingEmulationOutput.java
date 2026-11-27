package dev.isxander.controlify.bindings.output;

import dev.isxander.controlify.api.ControlifyApi;
import dev.isxander.controlify.api.bind.InputBinding;
import dev.isxander.controlify.bindings.KeyMappingHandle;
import dev.isxander.controlify.bindings.StateAccess;
import dev.isxander.controlify.controller.ControllerEntity;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

import java.util.function.BooleanSupplier;

public class KeyMappingEmulationOutput implements DigitalOutput {
    private final ControllerEntity controller;
    private final StateAccess stateAccess;
    private final KeyMapping keyMapping;
    private boolean appliedDown;

    public KeyMappingEmulationOutput(ControllerEntity controller, InputBinding binding, KeyMapping keyMapping, BooleanSupplier toggleCondition) {
        this.controller = controller;
        this.stateAccess = binding.createStateAccess(2, state -> push());
        this.keyMapping = keyMapping;

        if (toggleCondition != null) {
            ((KeyMappingHandle) keyMapping).controlify$addToggleCondition(controller, toggleCondition);
        }
    }

    @Override
    public boolean get() {
        throw new IllegalStateException("Should never retrieve output of key mapping emulation!");
    }

    private void push() {
        if (ControlifyApi.get().multiplayer().isMultiplayerMode()) {
            return; // Managed multiplayer syncs emulated keybinds strictly inside each player's session scope.
        }
        boolean now = stateAccess.digital(0);
        boolean prev = stateAccess.digital(1);

        if (ControlifyApi.get().getCurrentController().orElse(null) != controller)
            return; // only emulate current controller

        if (Minecraft.getInstance().screen != null)
            return; // minecraft keybinds don't work in gui screens it conflicts

        KeyMappingHandle handle = (KeyMappingHandle) keyMapping;
        if (now && !prev) {
            handle.controlify$setPressed(true);
            appliedDown = true;
        } else if (prev && !now) {
            handle.controlify$setPressed(false);
            appliedDown = false;
        }
    }

    /**
     * Synchronizes this key mapping emulation inside a multiplayer player session tick,
     * after the player's {@link KeyMapping} state and bind contexts have been swapped in.
     */
    public void syncSessionEmulation() {
        if (ControlifyApi.get().getCurrentController().orElse(null) != controller)
            return;

        KeyMappingHandle handle = (KeyMappingHandle) keyMapping;
        boolean wantDown = !stateAccess.isSuppressed()
                && Minecraft.getInstance().screen == null
                && stateAccess.digital(0);

        if (wantDown && !appliedDown) {
            handle.controlify$setPressed(true);
            appliedDown = true;
        } else if (!wantDown && appliedDown) {
            handle.controlify$setPressed(false);
            appliedDown = false;
        }
    }
}
