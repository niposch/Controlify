package dev.isxander.controlify.api.multiplayer;

import dev.isxander.controlify.Controlify;
import dev.isxander.controlify.InputMode;
import dev.isxander.controlify.bindings.ControlifyBindings;
import dev.isxander.controlify.controller.ControllerEntity;
import dev.isxander.controlify.controllermanager.ControllerManager;
import dev.isxander.controlify.gui.guide.InGameButtonGuide;
import dev.isxander.controlify.ingame.InGameInputHandler;
import dev.isxander.controlify.screenop.ScreenProcessorProvider;
import dev.isxander.controlify.screenop.keyboard.KeyboardOverlayManager;
import dev.isxander.controlify.virtualmouse.VirtualMouseHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default implementation of {@link ControlifyMultiplayerApi}, backed by {@link Controlify}.
 */
public final class ControlifyMultiplayerImpl implements ControlifyMultiplayerApi {
    private final Controlify controlify;
    private boolean multiplayerMode = false;
    private final Map<String, String> claimedControllers = new ConcurrentHashMap<>();
    private final Deque<SessionSnapshot> sessionStack = new ArrayDeque<>();

    public ControlifyMultiplayerImpl(Controlify controlify) {
        this.controlify = controlify;
    }

    @Override
    public boolean isMultiplayerMode() {
        return multiplayerMode;
    }

    @Override
    public void setMultiplayerMode(boolean enabled) {
        this.multiplayerMode = enabled;
    }

    @Override
    public @NotNull List<ControllerEntity> getConnectedControllers() {
        return controlify.getControllerManager()
                .map(ControllerManager::getConnectedControllers)
                .map(List::copyOf)
                .orElseGet(List::of);
    }

    @Override
    public @NotNull List<ControllerEntity> getUnclaimedControllers() {
        List<ControllerEntity> all = getConnectedControllers();
        if (all.isEmpty()) return List.of();
        List<ControllerEntity> unclaimed = new ArrayList<>();
        for (ControllerEntity controller : all) {
            if (!claimedControllers.containsKey(controller.uid())) {
                unclaimed.add(controller);
            }
        }
        return unclaimed;
    }

    @Override
    public boolean claimController(@NotNull String controllerUid, @NotNull String ownerId) {
        Objects.requireNonNull(controllerUid, "controllerUid");
        Objects.requireNonNull(ownerId, "ownerId");
        String existing = claimedControllers.putIfAbsent(controllerUid, ownerId);
        boolean claimed = existing == null || existing.equals(ownerId);
        if (claimed) {
            // Prevent the default single-player slot from also driving Player 1 with a claimed controller.
            controlify.getCurrentController().ifPresent(current -> {
                if (current.uid().equals(controllerUid)) {
                    controlify.setCurrentController(null, false);
                }
            });
        }
        return claimed;
    }

    @Override
    public void releaseController(@NotNull String controllerUid) {
        claimedControllers.remove(controllerUid);
    }

    @Override
    public void releaseAllControllers(@NotNull String ownerId) {
        claimedControllers.entrySet().removeIf(entry -> entry.getValue().equals(ownerId));
    }

    @Override
    public @NotNull Optional<String> getControllerOwner(@NotNull String controllerUid) {
        return Optional.ofNullable(claimedControllers.get(controllerUid));
    }

    @Override
    public boolean isControllerClaimed(@NotNull String controllerUid) {
        return claimedControllers.containsKey(controllerUid);
    }

    @Override
    public @NotNull ControlifyPlayerSession createSession(
            @NotNull String sessionId,
            @Nullable ControllerEntity controller,
            boolean allowKeyboardFallback
    ) {
        return new ControlifyPlayerSession(sessionId, controller, allowKeyboardFallback);
    }

    @Override
    public @NotNull SessionScope pushSession(@NotNull ControlifyPlayerSession session) {
        Objects.requireNonNull(session, "session");
        SessionSnapshot previous = controlify.captureMultiplayerSnapshot();
        sessionStack.push(previous);
        controlify.applyMultiplayerSession(session);
        return () -> {
            if (!sessionStack.isEmpty()) {
                SessionSnapshot restore = sessionStack.pop();
                controlify.restoreMultiplayerSnapshot(restore);
            }
        };
    }

    @Override
    public void tickSession(@NotNull ControlifyPlayerSession session, boolean outOfFocus) {
        try (SessionScope ignored = pushSession(session)) {
            session.controller().ifPresent(controller ->
                    controlify.tickSessionController(controller, outOfFocus));
        }
    }

    @Override
    public void processSessionLook(@NotNull ControlifyPlayerSession session, float deltaTicks) {
        try (SessionScope ignored = pushSession(session)) {
            session.inGameInputHandler().ifPresent(handler -> handler.processPlayerLook(deltaTicks));
        }
    }

    @Override
    public void renderSessionScreenOverlay(
            @NotNull ControlifyPlayerSession session,
            @NotNull GuiGraphics graphics,
            int mouseX,
            int mouseY,
            float partialTick
    ) {
        try (SessionScope ignored = pushSession(session)) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.screen == null) return;
            session.controller().ifPresent(controller -> {
                if (session.keyboardOverlay().isOpenFor(minecraft.screen)) {
                    session.keyboardOverlay().render(graphics, mouseX, mouseY, partialTick);
                    return;
                }
                session.virtualMouseHandler().renderVirtualMouse(graphics);
                ScreenProcessorProvider.provide(minecraft.screen).render(controller, graphics, partialTick);
            });
        }
    }

    @Override
    public void renderSessionHudGuide(
            @NotNull ControlifyPlayerSession session,
            @NotNull GuiGraphics graphics,
            float partialTick
    ) {
        try (SessionScope ignored = pushSession(session)) {
            session.inGameButtonGuide().ifPresent(guide -> guide.renderHud(graphics, partialTick));
        }
    }

    @Override
    public boolean isDropInButtonJustPressed(@NotNull ControllerEntity controller) {
        return ControlifyBindings.PAUSE.on(controller).justPressed();
    }

    @Override
    public boolean isKeyboardFallbackAllowed() {
        return controlify.isActiveKeyboardFallbackAllowed();
    }

    public record SessionSnapshot(
            @Nullable ControllerEntity currentController,
            @NotNull InputMode currentInputMode,
            @Nullable InGameInputHandler inGameInputHandler,
            @Nullable InGameButtonGuide inGameButtonGuide,
            @NotNull VirtualMouseHandler virtualMouseHandler,
            @NotNull KeyboardOverlayManager keyboardOverlay,
            boolean allowKeyboardFallback
    ) {}
}
