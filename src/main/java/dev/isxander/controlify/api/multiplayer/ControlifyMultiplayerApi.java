package dev.isxander.controlify.api.multiplayer;

import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.controller.ControllerEntity;
import net.minecraft.client.gui.GuiGraphics;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/**
 * Multi-player / split-screen integration API for Controlify.
 * Allows local co-op mods (such as Tandem Craft) to claim individual physical controllers,
 * prevent unclaimed controllers from stealing Player 1's active controller, and isolate
 * per-player input handlers, virtual cursors, button guides, and keyboard overlays.
 */
public interface ControlifyMultiplayerApi {
    /**
     * When enabled, Controlify suppresses automatic controller switching from unclaimed
     * controllers and allows external orchestration of secondary player sessions.
     */
    boolean isMultiplayerMode();

    void setMultiplayerMode(boolean enabled);

    /**
     * Returns true when Player 1 is assigned exclusively to Keyboard+Mouse while split-screen is active,
     * keeping Controlify's primary session in {@code KEYBOARD_MOUSE} mode without controller glyphs.
     */
    boolean isPrimaryUsesKeyboardMouse();

    void setPrimaryUsesKeyboardMouse(boolean kbOnly);

    /**
     * All currently connected controllers discovered by Controlify's ControllerManager.
     */
    @NotNull List<ControllerEntity> getConnectedControllers();

    /**
     * Connected controllers not currently claimed by any owner ID.
     */
    @NotNull List<ControllerEntity> getUnclaimedControllers();

    /**
     * Claims a controller UID for a specific owner (e.g. a split-screen player slot ID).
     *
     * @return true if newly claimed or already owned by {@code ownerId}; false if owned by someone else.
     */
    boolean claimController(@NotNull String controllerUid, @NotNull String ownerId);

    void releaseController(@NotNull String controllerUid);

    void releaseAllControllers(@NotNull String ownerId);

    @NotNull Optional<String> getControllerOwner(@NotNull String controllerUid);

    boolean isControllerClaimed(@NotNull String controllerUid);

    /**
     * Creates a new isolated player session for split-screen use.
     */
    @NotNull ControlifyPlayerSession createSession(
            @NotNull String sessionId,
            @Nullable ControllerEntity controller,
            boolean allowKeyboardFallback
    );

    /**
     * Pushes a player session onto Controlify's active state stack so that
     * {@link Controlify#getCurrentController()}, {@link Controlify#inGameInputHandler()},
     * {@link Controlify#virtualMouseHandler()}, etc. resolve to {@code session} until closed.
     * Passing {@code null} explicitly pushes a clean {@code KEYBOARD_MOUSE} (no-controller) scope.
     */
    @NotNull SessionScope pushSession(@Nullable ControlifyPlayerSession session);

    /**
     * Ticks a player session against the currently active {@code Minecraft.getInstance()}
     * player and screen context. Callers should enter their Minecraft player context first.
     */
    void tickSession(@NotNull ControlifyPlayerSession session, boolean outOfFocus);

    /**
     * Polls all connected hardware controllers once per render frame for low-latency continuous
     * inputs (sticks, gyro, touchpads, CapSense) and between-tick button press latching.
     * Call once per frame before iterating over player sessions with {@link #processSessionLook}.
     */
    default void pollFrame() {}

    /**
     * Applies per-frame smooth camera look input (right stick, gyro, touchpad) and per-frame
     * virtual mouse cursor movement for a session against the currently active
     * {@code Minecraft.getInstance()} player and screen.
     */
    void processSessionLook(@NotNull ControlifyPlayerSession session, float deltaTicks);

    /**
     * Renders the virtual mouse, keyboard overlay, and screen processor overlay for a session
     * on the currently active screen.
     */
    void renderSessionScreenOverlay(
            @NotNull ControlifyPlayerSession session,
            @NotNull GuiGraphics graphics,
            int mouseX,
            int mouseY,
            float partialTick
    );

    /**
     * Renders the in-game button guide for a session on the currently active HUD.
     */
    void renderSessionHudGuide(
            @NotNull ControlifyPlayerSession session,
            @NotNull GuiGraphics graphics,
            float partialTick
    );

    /**
     * Returns true if the given controller just pressed its Pause/Start button on this tick.
     * Useful for drop-in split-screen join triggers.
     */
    boolean isDropInButtonJustPressed(@NotNull ControllerEntity controller);

    /**
     * Whether the currently active session allows keyboard input to be combined with
     * controller movement (false for controller-only secondary split-screen players).
     */
    boolean isKeyboardFallbackAllowed();

    /**
     * Registers a synthetic virtual gamepad controller (primarily for automated integration tests).
     */
    @NotNull ControllerEntity registerVirtualController(@NotNull String uid, @NotNull String displayName);

    /**
     * Pushes a synthetic gamepad state snapshot (button names like "start", "east", "north",
     * and axis names like "left_stick_up", "right_stick_right") into a registered virtual controller.
     */
    void pushVirtualControllerState(
            @NotNull String uid,
            @NotNull java.util.Set<String> pressedButtonNames,
            @NotNull java.util.Map<String, Float> axisValues
    );

    /**
     * Pushes a live per-render-frame synthetic gamepad state snapshot into a registered virtual
     * controller (updating live stick/axis state and latching button presses for the next 20 TPS tick).
     */
    default void pushVirtualControllerFrameState(
            @NotNull String uid,
            @NotNull java.util.Set<String> pressedButtonNames,
            @NotNull java.util.Map<String, Float> axisValues
    ) {
        pushVirtualControllerState(uid, pressedButtonNames, axisValues);
    }

    void unregisterVirtualController(@NotNull String uid);

    static @NotNull ControlifyMultiplayerApi get() {
        return Controlify.instance().multiplayer();
    }

    @FunctionalInterface
    interface SessionScope extends AutoCloseable {
        @Override
        void close();
    }
}
