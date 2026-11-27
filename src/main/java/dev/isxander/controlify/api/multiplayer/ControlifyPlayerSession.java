package dev.isxander.controlify.api.multiplayer;

import dev.isxander.controlify.InputMode;
import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.gui.guide.InGameButtonGuide;
import dev.isxander.controlify.ingame.InGameInputHandler;
import dev.isxander.controlify.screenop.keyboard.KeyboardOverlayManager;
import dev.isxander.controlify.virtualmouse.VirtualMouseHandler;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;

/**
 * Per-player Controlify input & UI session for local split-screen / multi-client mods.
 * Holds all per-player state that Controlify normally stores as singleton fields.
 */
public final class ControlifyPlayerSession {
    private final String sessionId;
    private @Nullable ControllerEntity controller;
    private @NotNull InputMode inputMode;
    private boolean allowKeyboardFallback;

    private @Nullable InGameInputHandler inGameInputHandler;
    private @Nullable InGameButtonGuide inGameButtonGuide;
    private final VirtualMouseHandler virtualMouseHandler;
    private final KeyboardOverlayManager keyboardOverlay;

    public ControlifyPlayerSession(
            @NotNull String sessionId,
            @Nullable ControllerEntity controller,
            boolean allowKeyboardFallback
    ) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.allowKeyboardFallback = allowKeyboardFallback;
        this.virtualMouseHandler = new VirtualMouseHandler();
        this.keyboardOverlay = new KeyboardOverlayManager();
        this.inputMode = controller != null
                ? (allowKeyboardFallback ? InputMode.MIXED : InputMode.CONTROLLER)
                : InputMode.KEYBOARD_MOUSE;
        setController(controller);
    }

    public @NotNull String sessionId() {
        return sessionId;
    }

    public @NotNull Optional<ControllerEntity> controller() {
        return Optional.ofNullable(controller);
    }

    public void setController(@Nullable ControllerEntity controller) {
        this.controller = controller;
        if (controller == null) {
            this.inGameInputHandler = null;
            this.inGameButtonGuide = null;
            this.inputMode = InputMode.KEYBOARD_MOUSE;
        } else {
            this.inGameInputHandler = new InGameInputHandler(controller);
            this.inGameButtonGuide = new InGameButtonGuide(controller, Minecraft.getInstance());
            this.inputMode = allowKeyboardFallback ? InputMode.MIXED : InputMode.CONTROLLER;
            controller.input().ifPresent(input -> {
                input.rawStateNow().clearState();
                input.rawStateThen().clearState();
            });
        }
    }

    public @NotNull InputMode inputMode() {
        return inputMode;
    }

    public void setInputMode(@NotNull InputMode inputMode) {
        this.inputMode = Objects.requireNonNull(inputMode, "inputMode");
    }

    public boolean allowKeyboardFallback() {
        return allowKeyboardFallback;
    }

    public void setAllowKeyboardFallback(boolean allowKeyboardFallback) {
        this.allowKeyboardFallback = allowKeyboardFallback;
        if (this.controller != null) {
            this.inputMode = allowKeyboardFallback ? InputMode.MIXED : InputMode.CONTROLLER;
        }
    }

    public @NotNull Optional<InGameInputHandler> inGameInputHandler() {
        return Optional.ofNullable(inGameInputHandler);
    }

    public @NotNull Optional<InGameButtonGuide> inGameButtonGuide() {
        return Optional.ofNullable(inGameButtonGuide);
    }

    public @NotNull VirtualMouseHandler virtualMouseHandler() {
        return virtualMouseHandler;
    }

    public @NotNull KeyboardOverlayManager keyboardOverlay() {
        return keyboardOverlay;
    }
}
